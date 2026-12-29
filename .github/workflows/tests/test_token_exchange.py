# Licensed to the Apache Software Foundation (ASF) under one or more
# contributor license agreements.  See the NOTICE file distributed with
# this work for additional information regarding copyright ownership.
# The ASF licenses this file to you under the Apache License, Version 2.0
# (the "License"); you may not use this file except in compliance with
# the License.  You may obtain a copy of the License at
#
# http://www.apache.org/licenses/LICENSE-2.0
#
# Unless required by applicable law or agreed to in writing, software
# distributed under the License is distributed on an "AS IS" BASIS,
# WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
# See the License for the specific language governing permissions and
# limitations under the License.

"""End-to-end tests for RFC 8693 token exchange through a running Knox gateway.

These run in the default docker-compose build (no separate compose stack): the
subject token is a genuine Knox JWT minted by the KNOXIDF token endpoint on the
``knoxidf-ldap`` topology (a request with no grant_type falls through to the base
KNOXTOKEN minting path, issuing a standard token for the Basic-authenticated
user), then presented to the JWTProvider token-exchange endpoint. That topology
sets ``knoxidf.knox.token.limit.per.user=-1``, so minting repeatedly across tests
is not capped -- unlike the server-managed KNOXTOKEN service on ``knoxldap``,
whose gateway-wide per-user token limit is shared with every other test.
Because a Knox-issued token verifies against the gateway's own public key, no
trusted-issuer registration is needed (unlike the external-issuer k8s flow in
test_k8s_delegation.py).

The topologies exercised, all fronting the KNOXIDF token endpoint:
  - knoxidf-ldap                    -- mint endpoint; issues subject tokens with no
                                       aud claim (per-user limit -1, uncapped).
  - knoxidf-ldap-aud                -- mint endpoint that stamps a fixed aud claim
                                       (https://recipient1, https://recipient2) via
                                       the default 'static' audience validator.
  - knoxidf-token                   -- delegation disabled (the default); used for the
                                       same-subject happy path and to prove a delegation
                                       exchange is rejected outright.
  - knoxidf-token-delegation        -- delegation.server.enabled=true plus both
                                       requested-audience enforcement flags; used for the
                                       missing/multiple-audience rejections and to prove a
                                       same-subject exchange still succeeds there.
  - knoxidf-token-same-subject-aud  -- token.exchange.same.subject.requested.audience.enabled
                                       =true with a 'passthrough' audience validator
                                       (KNOX-3461); authorizes a requested audience on a
                                       same-subject exchange against the subject token's
                                       own aud claim.
  - knoxidf-token-passthrough       -- fail-safe control: same passthrough validator but
                                       the flag left off (default), so a requested audience
                                       is dropped rather than minted.
  - knoxidf-token-exchange-only     -- jwt.allowed.grant.types=token exchange only (KNOX-3578).
  - knoxauthtoken                   -- KNOX-AUTH-SERVICE with the k8s destination audience
                                       validator (KNOX-3568).

Covered acceptance criteria (parent KNOX-3455, split across sub-tasks that all land on
master):

KNOX-3465 -- backed by product code already on master:
  - same-subject exchange returns the expected sub / iss / issued_token_type;
  - a same-subject exchange whose subject token carries no act claim succeeds and the
    minted token likewise carries no act claim (the act-present permutation is covered
    by unit tests -- it needs a seeded delegation policy that has no REST admin API);
  - a delegation exchange with a missing audience is rejected (invalid_request);
  - a delegation exchange with more than one audience is rejected (invalid_request);
  - a delegation exchange against a delegation-disabled topology is rejected with
    "Delegation is not enabled for this topology";
  - a same-subject exchange against a delegation-enabled topology still succeeds.

KNOX-3466 -- same-subject requested-audience authorization, backed by the KNOX-3461
gateway code. These fail until KNOX-3461 is in the image:
  - flag on + requested audience carried by the subject token's aud -> succeeds and the
    exchanged token carries that audience;
  - flag on + requested audience NOT in the subject token's aud -> invalid_target;
  - flag on + subject token has no aud at all -> invalid_target;
  - flag off (the fail-safe default) + passthrough validator -> the requested audience is
    dropped, not minted, even though the validator would otherwise pass it through;
  - the flag is orthogonal to delegation: an actor_token exchange against the flag-on
    topology (which does not enable delegation) is still rejected outright.

KNOX-3467 -- requested-scope cases; deferred until scope support lands.

KNOX-3568 -- a token without an act claim leaves no delegated-token audit record, and its
audience check is recorded under its own event type.

KNOX-3578 -- a token endpoint restricted to token exchange:
  - a same-subject exchange still succeeds;
  - other grants are rejected before their credentials are checked, and audited;
  - a Bearer request with no grant_type is rejected instead of re-minting;
  - discovery advertises only token exchange.
"""

import unittest
import uuid

from requests.auth import HTTPBasicAuth

from common_utils import gateway_base_url, get_token_claim, knox_get, knox_post
from delegated_audit_helpers import audit_records_for, call_destination, records_with_action
from delegation_helpers import (
    ISSUED_TOKEN_TYPE_JWT,
    TOKEN_EXCHANGE_GRANT,
    DelegationPolicyAdmin,
    assert_oauth_error,
    aud_values,
    token_exchange,
)

# The demo LDAP 'guest' user; the knoxldap KNOXTOKEN service authenticates it via Basic.
GUEST_USER = "guest"
GUEST_PASSWORD = "guest-password"

# Fixed audiences stamped onto tokens minted by the knoxidf-ldap-aud topology
# (knoxidf.knox.token.audiences). The same-subject requested-audience tests request one of
# these (authorized against the subject token's aud) or UNAUTHORIZED_AUDIENCE (which the
# subject token does not carry, so it must be rejected).
SUBJECT_AUDIENCE = "https://recipient1"
OTHER_SUBJECT_AUDIENCE = "https://recipient2"
UNAUTHORIZED_AUDIENCE = "https://recipient3"

# The demo LDAP 'admin' principal -- the only one KNOXIDF_ADMIN.acl (admin;*;*) on the
# knoxidf-admin topology permits, and how the delegation-policy admin REST API is reached.
ADMIN_USER = "admin"
ADMIN_PASSWORD = "admin-password"

# ActorIdentity.fromJwt (gateway-provider-security-jwt) tags every non-k8s-serviceaccount JWT
# subject with the fixed authority "USER" and actorId = the JWT's own sub. Both the subject and
# actor tokens below are guest-minted, so the actor registers as (USER, guest) -- matching the
# subject name (guest) the policy must be allowed to act for.
DELEGATION_POLICY_ACTOR_AUTHORITY = "USER"
DELEGATION_POLICY_ACTOR_ID = GUEST_USER
DELEGATION_POLICY_RESOURCE = "https://delegated-resource"

DESTINATION_SERVICE = "secret-service.platform.svc.cluster.local"

EXCHANGE_ONLY_TOPOLOGY = "knoxidf-token-exchange-only"
GRANT_NOT_ALLOWED = "grant_type is not allowed on this endpoint"


class TestTokenExchange(unittest.TestCase):  # pylint: disable=too-many-instance-attributes
    """RFC 8693 same-subject and delegation-gating behavior through Knox.

    The fixture fronts every KNOXIDF endpoint the suite touches -- seven mint/exchange
    topologies plus the delegation-policy admin API -- so it legitimately carries more
    than the default instance-attribute budget.
    """

    def setUp(self):
        base_url = gateway_base_url()
        # KNOXIDF token endpoint (Basic auth) on knoxidf-ldap, used only to mint a real Knox
        # JWT to exchange: a request with no grant_type falls through to the base KNOXTOKEN
        # minting path and issues a standard token for guest. This topology sets a per-user
        # token limit of -1, so repeated minting across tests is not capped (the server-managed
        # KNOXTOKEN service on knoxldap enforces a gateway-wide per-user limit shared by all tests).
        self.mint_url = base_url + "gateway/knoxidf-ldap/knoxidf/api/v1/token"
        # Same mint path but on a topology that stamps a fixed aud claim (SUBJECT_AUDIENCE,
        # OTHER_SUBJECT_AUDIENCE) onto every token, for the same-subject requested-audience tests.
        self.aud_mint_url = base_url + "gateway/knoxidf-ldap-aud/knoxidf/api/v1/token"
        # Token-exchange endpoints: delegation disabled vs. delegation enabled.
        self.exchange_url = base_url + "gateway/knoxidf-token/knoxidf/api/v1/token"
        self.delegation_exchange_url = (
            base_url + "gateway/knoxidf-token-delegation/knoxidf/api/v1/token"
        )
        # KNOX-3461 same-subject requested-audience exchange endpoints (both passthrough
        # validator): the flag is on for the first, off (fail-safe default) for the second.
        self.same_subject_aud_exchange_url = (
            base_url + "gateway/knoxidf-token-same-subject-aud/knoxidf/api/v1/token"
        )
        self.passthrough_exchange_url = (
            base_url + "gateway/knoxidf-token-passthrough/knoxidf/api/v1/token"
        )
        # KNOX-3578 token-exchange-only topology.
        self.exchange_only_url = (
            base_url + f"gateway/{EXCHANGE_ONLY_TOPOLOGY}/knoxidf/api/v1/token"
        )
        self.exchange_only_discovery_url = (
            base_url + f"gateway/{EXCHANGE_ONLY_TOPOLOGY}"
            "/knoxidf/api/v1/.well-known/openid-configuration"
        )
        # Delegation-policy admin REST API (KNOXIDF_ADMIN role on the knoxidf-admin topology).
        # The policy store it writes to is a gateway-wide singleton, so a policy registered here
        # is seen by the exchange performed on knoxidf-token-delegation.
        self.admin_policy_url = (
            base_url + "gateway/knoxidf-admin/knoxidf/admin/v1/delegation-policies"
        )
        self.guest_auth = HTTPBasicAuth(GUEST_USER, GUEST_PASSWORD)
        self.admin_auth = HTTPBasicAuth(ADMIN_USER, ADMIN_PASSWORD)
        # Shared client for the one (USER, guest) delegation policy this suite seeds; the
        # per-status helpers below delegate to it, so the KNOX-3475 test body is unchanged.
        self._policy_admin = DelegationPolicyAdmin(
            self, self.admin_policy_url, self.admin_auth,
            (DELEGATION_POLICY_ACTOR_AUTHORITY, DELEGATION_POLICY_ACTOR_ID),
        )

    def _mint_subject_token(self):
        """Mint and return a genuine Knox JWT for the guest user."""
        response = knox_get(self.mint_url, auth=self.guest_auth)
        self.assertEqual(
            response.status_code,
            200,
            msg=f"subject-token minting failed: {response.status_code} {response.text}",
        )
        access_token = response.json().get("access_token")
        self.assertTrue(access_token, "KNOXTOKEN did not return an access_token")
        return access_token

    def _mint_subject_token_with_aud(self):
        """Mint a guest JWT that carries the fixed aud claim from knoxidf-ldap-aud."""
        response = knox_get(self.aud_mint_url, auth=self.guest_auth)
        self.assertEqual(
            response.status_code,
            200,
            msg=f"aud subject-token minting failed: {response.status_code} {response.text}",
        )
        access_token = response.json().get("access_token")
        self.assertTrue(access_token, "KNOXTOKEN did not return an access_token")
        return access_token

    @staticmethod
    def _aud_values(token):
        """Return a token's aud claim as a list (delegates to the shared helper)."""
        return aud_values(token)

    def _exchange(self, url, subject_token, resources=None, actor_token=None):
        """POST an RFC 8693 token exchange, returning the raw response.

        Thin wrapper over ``delegation_helpers.token_exchange`` (shared with
        test_delegation.py): resources is conveyed as (possibly repeated) ``resource``
        form values; an actor_token (with its required type) turns the request into a
        delegation exchange.
        """
        return token_exchange(url, subject_token, resources=resources, actor_token=actor_token)

    def _assert_oauth_error(self, response, expected_status, expected_error, message_substring):
        """Assert an RFC 6749 §5.2 style JSON OAuth error (delegates to the shared helper)."""
        assert_oauth_error(self, response, expected_status, expected_error, message_substring)

    # ---- KNOX-3475: delegation-policy status (active/revoked) admin helpers ----
    # Thin wrappers over the shared DelegationPolicyAdmin client (self._policy_admin), which is
    # scoped to the one (USER, guest) actor this suite seeds; the per-status body (canActForUsers
    # =[guest], resourcePolicy={RESOURCE: []}) is supplied here so the client stays generic.

    def _find_policy_registration_id(self):
        """Return the registrationId of the (USER, guest) policy, or None."""
        return self._policy_admin.find_registration_id()

    def _delete_policy_if_present(self):
        """Best-effort cleanup: remove any existing (USER, guest) policy (idempotent)."""
        self._policy_admin.delete_if_present()

    def _register_policy(self, status):
        """POST a fresh delegation policy with the given status. Returns its registrationId."""
        return self._policy_admin.register(
            status=status, can_act_for_users=[GUEST_USER],
            resource_policy={DELEGATION_POLICY_RESOURCE: []},
        )

    def _set_policy_status(self, registration_id, status):
        """PUT a full-replace update of the (USER, guest) policy to the given status.

        Identity fields (actorAuthority/actorId/createdBy/createdAt) are immutable server-side,
        so this updates the same row rather than creating a new one -- the "revoked, not deleted"
        scenario the bug is about.
        """
        return self._policy_admin.update(
            registration_id, status=status, can_act_for_users=[GUEST_USER],
            resource_policy={DELEGATION_POLICY_RESOURCE: []},
        )

    def test_delegation_exchange_denied_after_policy_revoked(self):
        """KNOX-3475: an ACTIVE policy authorizes a delegation exchange; revoking the SAME policy
        (status="revoked", not deleted) denies the identical exchange.

        This is the first end-to-end happy-path delegation exchange in the suite -- it needs a
        seeded active policy, which the KNOXIDF_ADMIN REST API now provides.
        """
        # Known-clean start: (USER, guest) is a process-wide row in the gateway-wide H2 policy
        # store and could carry over from a previous run. Clean up afterwards regardless of outcome.
        self._delete_policy_if_present()
        self.addCleanup(self._delete_policy_if_present)

        registration_id = self._register_policy("active")

        subject_token = self._mint_subject_token()
        actor_token = self._mint_subject_token()

        # ACTIVE: the delegation exchange is authorized end to end.
        allowed = self._exchange(
            self.delegation_exchange_url, subject_token,
            resources=[DELEGATION_POLICY_RESOURCE], actor_token=actor_token,
        )
        self.assertEqual(allowed.status_code, 200, allowed.text)
        self.assertTrue(
            allowed.json().get("access_token"), "authorized exchange did not return an access_token"
        )

        # Revoke the SAME policy record (full-replace via PUT /{registrationId}) -- not deleted.
        revoked = self._set_policy_status(registration_id, "revoked")
        self.assertEqual(revoked.get("status"), "revoked", revoked)

        # REVOKED: the identical exchange (same tokens, same resource) is now denied by policy.
        # Reusing the same subject/actor tokens isolates the policy's status as the only variable
        # that changed between the two exchanges.
        denied = self._exchange(
            self.delegation_exchange_url, subject_token,
            resources=[DELEGATION_POLICY_RESOURCE], actor_token=actor_token,
        )
        self._assert_oauth_error(denied, 400, "invalid_request", "rejected by policy")

    def test_same_subject_exchange_returns_expected_claims(self):
        """A same-subject exchange succeeds and preserves the subject's identity."""
        subject_token = self._mint_subject_token()
        response = self._exchange(self.exchange_url, subject_token)
        self.assertEqual(response.status_code, 200, response.text)

        body = response.json()
        exchanged = body.get("access_token")
        self.assertTrue(exchanged, "exchange did not return an access_token")
        # A serialized JWS has three dot-separated segments (header.payload.signature).
        self.assertEqual(len(exchanged.split(".")), 3, "access_token is not a JWT")
        # RFC 8693: KNOXIDF always mints a JWT, so it advertises the JWT URN.
        self.assertEqual(body.get("issued_token_type"), ISSUED_TOKEN_TYPE_JWT, response.text)

        # sub is preserved from the subject token; iss is present on the minted token.
        self.assertEqual(get_token_claim(exchanged, "sub"), GUEST_USER)
        self.assertTrue(get_token_claim(exchanged, "iss"), "minted token has no iss claim")

    def test_same_subject_exchange_without_act_claim_succeeds(self):
        """no-act permutation: a subject token with no act claim exchanges cleanly.

        The minted token likewise carries no act claim -- a same-subject exchange does
        not introduce an actor chain. (The act-present permutation is exercised by the
        TokenExchangeHandler unit tests; producing an act-carrying token end-to-end
        needs a seeded delegation policy, for which there is no REST admin API.)
        """
        subject_token = self._mint_subject_token()
        self.assertIsNone(get_token_claim(subject_token, "act"),
                          "precondition: freshly minted subject token must have no act claim")

        response = self._exchange(self.exchange_url, subject_token)
        self.assertEqual(response.status_code, 200, response.text)
        exchanged = response.json().get("access_token")
        self.assertTrue(exchanged, "exchange did not return an access_token")
        self.assertIsNone(get_token_claim(exchanged, "act"),
                          "same-subject exchange must not add an act claim")

        # The audience check of a token with no act claim is recorded under its own event type,
        # with no actor chain, and leaves the authentication success record untouched.
        response, uri = call_destination(exchanged, DESTINATION_SERVICE)
        self.assertEqual(response.status_code, 200, response.text)
        records = audit_records_for(self, uri)
        checks = records_with_action(records, "audience-validation")
        self.assertEqual(len(checks), 1, records)
        self.assertEqual(checks[0].outcome, "success", checks[0].line)
        self.assertEqual(checks[0].fields.get("event_type"), "audience_check", checks[0].line)
        # This topology sets validate.audiences.without.act.claim false, so the fixed list decides
        # for a token with no act claim and the audited rule says so.
        self.assertEqual(checks[0].fields.get("aud_validation_rule"), "configured_audiences",
                         checks[0].line)
        self.assertNotIn("act_chain", checks[0].fields, checks[0].line)
        authentications = records_with_action(records, "authentication")
        self.assertEqual([(record.outcome, record.message) for record in authentications],
                         [("success", "")], records)

    def test_delegation_exchange_rejected_when_delegation_disabled(self):
        """An actor_token exchange against a delegation-disabled topology is rejected."""
        subject_token = self._mint_subject_token()
        actor_token = self._mint_subject_token()
        response = self._exchange(
            self.exchange_url, subject_token, resources=["https://recipient"],
            actor_token=actor_token,
        )
        self._assert_oauth_error(response, 400, "invalid_request",
                                 "Delegation is not enabled for this topology")

    def test_delegation_exchange_missing_audience_rejected(self):
        """On a delegation topology enforcing audience-required, a missing audience is rejected."""
        subject_token = self._mint_subject_token()
        actor_token = self._mint_subject_token()
        response = self._exchange(
            self.delegation_exchange_url, subject_token, actor_token=actor_token,
        )
        self._assert_oauth_error(response, 400, "invalid_request",
                                 "audience or resource value is required")

    def test_delegation_exchange_multiple_audiences_rejected(self):
        """On a delegation topology enforcing max-one, more than one audience is rejected."""
        subject_token = self._mint_subject_token()
        actor_token = self._mint_subject_token()
        response = self._exchange(
            self.delegation_exchange_url, subject_token,
            resources=["https://recipient1", "https://recipient2"], actor_token=actor_token,
        )
        self._assert_oauth_error(response, 400, "invalid_request",
                                 "Exactly one combined audience or resource value is allowed")

    def test_same_subject_exchange_succeeds_on_delegation_enabled_topology(self):
        """A same-subject exchange is unaffected by the delegation flags and still succeeds."""
        subject_token = self._mint_subject_token()
        response = self._exchange(self.delegation_exchange_url, subject_token)
        self.assertEqual(response.status_code, 200, response.text)
        body = response.json()
        self.assertTrue(body.get("access_token"), "exchange did not return an access_token")
        self.assertEqual(body.get("issued_token_type"), ISSUED_TOKEN_TYPE_JWT, response.text)
        self.assertEqual(get_token_claim(body["access_token"], "sub"), GUEST_USER)

    # ---- KNOX-3466: same-subject requested-audience authorization (KNOX-3461 code) ----
    # These exercise token.exchange.same.subject.requested.audience.enabled and therefore fail
    # until the KNOX-3461 gateway code is present in the image.

    def test_same_subject_requested_audience_authorized_succeeds(self):
        """Flag on: a requested audience the subject token already carries is honored and minted."""
        subject_token = self._mint_subject_token_with_aud()
        # Precondition: the subject token carries the audience we will request AND a second,
        # unrequested one -- so asserting the exchanged token carries *exactly* the requested
        # audience below rules out an implementation that ignores the request and simply copies
        # the subject token's whole aud set through.
        subject_auds = self._aud_values(subject_token)
        self.assertIn(SUBJECT_AUDIENCE, subject_auds,
                      "precondition: subject token must carry the requested audience in its aud")
        self.assertIn(OTHER_SUBJECT_AUDIENCE, subject_auds,
                      "precondition: subject token must also carry a second, unrequested audience")

        response = self._exchange(
            self.same_subject_aud_exchange_url, subject_token, resources=[SUBJECT_AUDIENCE],
        )
        self.assertEqual(response.status_code, 200, response.text)
        exchanged = response.json().get("access_token")
        self.assertTrue(exchanged, "exchange did not return an access_token")
        self.assertEqual(get_token_claim(exchanged, "sub"), GUEST_USER)
        # Only the requested audience is minted onto the exchanged token -- not the subject
        # token's full aud set. Equality (not membership) is what distinguishes "honored the
        # request" from "passed every subject audience through, ignoring the request".
        self.assertEqual(set(self._aud_values(exchanged)), {SUBJECT_AUDIENCE},
                         "exchanged token must carry exactly the requested audience")

    def test_same_subject_requested_audience_unauthorized_rejected(self):
        """Flag on: a requested audience the subject token does not carry is rejected."""
        subject_token = self._mint_subject_token_with_aud()
        # The subject token must carry a non-empty aud, just not the one we request. Asserting it
        # is non-empty keeps this distinct from the has-no-aud-at-all boundary case below: here the
        # rejection is specifically "this audience isn't among the subject's", not "no aud exists".
        subject_auds = self._aud_values(subject_token)
        self.assertTrue(subject_auds,
                        "precondition: subject token must carry at least one audience")
        self.assertNotIn(UNAUTHORIZED_AUDIENCE, subject_auds,
                         "precondition: subject token must NOT carry the unauthorized audience")

        response = self._exchange(
            self.same_subject_aud_exchange_url, subject_token, resources=[UNAUTHORIZED_AUDIENCE],
        )
        self._assert_oauth_error(response, 400, "invalid_target",
                                 "The requested audience is not authorized for this subject")

    def test_same_subject_requested_audience_rejected_when_subject_has_no_aud(self):
        """Flag on: requesting any audience when the subject token has no aud at all is rejected."""
        subject_token = self._mint_subject_token()
        self.assertEqual(self._aud_values(subject_token), [],
                         "precondition: subject token must carry no aud claim")

        response = self._exchange(
            self.same_subject_aud_exchange_url, subject_token, resources=[SUBJECT_AUDIENCE],
        )
        self._assert_oauth_error(response, 400, "invalid_target",
                                 "The requested audience is not authorized for this subject")

    def test_same_subject_requested_audience_dropped_when_disabled(self):
        """Fail-safe default: with the flag off, a passthrough validator still drops the audience.

        The exchange succeeds but the requested audience is NOT minted onto the exchanged token --
        a passthrough validator alone cannot mint an arbitrarily-audienced token.
        """
        subject_token = self._mint_subject_token_with_aud()
        response = self._exchange(
            self.passthrough_exchange_url, subject_token, resources=[SUBJECT_AUDIENCE],
        )
        self.assertEqual(response.status_code, 200, response.text)
        exchanged = response.json().get("access_token")
        self.assertTrue(exchanged, "exchange did not return an access_token")
        self.assertNotIn(SUBJECT_AUDIENCE, self._aud_values(exchanged),
                         "with the flag off the requested audience must be dropped, not minted")

    def test_delegation_exchange_rejected_on_same_subject_audience_topology(self):
        """The same-subject flag is orthogonal to delegation: actor_token exchange still rejected.

        knoxidf-token-same-subject-aud enables the requested-audience flag but NOT
        delegation.server.enabled, so a delegation (actor_token) exchange must still be refused.
        """
        subject_token = self._mint_subject_token_with_aud()
        actor_token = self._mint_subject_token_with_aud()
        response = self._exchange(
            self.same_subject_aud_exchange_url, subject_token, resources=[SUBJECT_AUDIENCE],
            actor_token=actor_token,
        )
        self._assert_oauth_error(response, 400, "invalid_request",
                                 "Delegation is not enabled for this topology")

    # ---- KNOX-3578: token endpoint restricted to the token-exchange grant ----

    def test_same_subject_exchange_succeeds_on_exchange_only_topology(self):
        """The allowed grant still works."""
        subject_token = self._mint_subject_token()
        response = self._exchange(self.exchange_only_url, subject_token)
        self.assertEqual(response.status_code, 200, response.text)
        exchanged = response.json().get("access_token")
        self.assertTrue(exchanged, "exchange did not return an access_token")
        self.assertEqual(get_token_claim(exchanged, "sub"), GUEST_USER)

    def test_disallowed_grants_rejected_on_exchange_only_topology(self):
        """Other grants get 400, not the 401 their bogus credentials would get on knoxidf-token."""
        requests_by_grant = {
            "refresh_token": {"refresh_token": "not-a-refresh-token"},
            "client_credentials": {"client_id": "not-a-client", "client_secret": "not-a-passcode"},
            "authorization_code": {
                "code": "not-a-code",
                "client_id": "not-a-client",
                "redirect_uri": "https://localhost/callback",
            },
        }
        for grant_type, params in requests_by_grant.items():
            with self.subTest(grant_type=grant_type):
                response = knox_post(self.exchange_only_url,
                                     data={"grant_type": grant_type, **params})
                self._assert_oauth_error(response, 400, "unsupported_grant_type",
                                         GRANT_NOT_ALLOWED)

    def test_disallowed_grant_rejection_is_audited(self):
        """The rejected grant is audited."""
        uri = (f"/gateway/{EXCHANGE_ONLY_TOPOLOGY}/knoxidf/api/v1/token"
               f"?audit_marker={uuid.uuid4()}")
        response = knox_post(gateway_base_url() + uri.lstrip("/"),
                             data={"grant_type": "refresh_token",
                                   "refresh_token": "not-a-refresh-token"})
        self._assert_oauth_error(response, 400, "unsupported_grant_type", GRANT_NOT_ALLOWED)

        records = audit_records_for(self, uri)
        rejections = [(record.outcome, record.fields)
                      for record in records_with_action(records, "authentication")]
        self.assertIn(("failure", {"event": "token_grant", "grant_type": "refresh_token",
                                   "reason": "grant_type_not_allowed"}),
                      rejections, records)

    def test_bearer_without_grant_type_rejected_on_exchange_only_topology(self):
        """A Bearer request with no grant_type re-mints on knoxidf-token but is rejected here."""
        subject_token = self._mint_subject_token()
        headers = {"Authorization": f"Bearer {subject_token}"}

        unrestricted = knox_get(self.exchange_url, headers=headers)
        self.assertEqual(unrestricted.status_code, 200,
                         msg=f"{unrestricted.status_code} {unrestricted.text}")

        response = knox_get(self.exchange_only_url, headers=headers)
        self._assert_oauth_error(response, 400, "unsupported_grant_type", "Missing grant_type")

    def test_discovery_advertises_only_token_exchange(self):
        """Discovery lists only token exchange and no auth-code endpoints."""
        response = knox_get(self.exchange_only_discovery_url)
        self.assertEqual(response.status_code, 200, response.text)
        config = response.json()

        self.assertEqual(config.get("grant_types_supported"), [TOKEN_EXCHANGE_GRANT], config)
        self.assertTrue(config.get("token_endpoint"), config)
        self.assertTrue(config.get("jwks_uri"), config)
        for endpoint in ("authorization_endpoint", "registration_endpoint", "userinfo_endpoint"):
            self.assertNotIn(endpoint, config)


if __name__ == "__main__":
    unittest.main()
