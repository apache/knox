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

"""End-to-end tests for the KNOX-3623 token-laundering defenses through a running gateway.

The laundering attack these defenses close: a user login token (issuer A) is run through
a plain same-subject RFC 8693 exchange, which normalizes the output's issuer and audience
to the exchange topology's own values. The result is indistinguishable from a token a
service legitimately obtained for itself, and can be presented to a registration endpoint
to register arbitrary OAuth clients, or to manage the user's tokens. The default-off
provenance defense is exercised here, each half proven both to bite and -- via a matched
control -- to leave the pre-existing behavior untouched when it should not: the exchange
stamps the subject's origin issuer into the minted token as the single-valued, sticky
knox_token_provenance claim (JWTProvider token.exchange.provenance.claim.enabled, mint side);
the KNOXIDF /client endpoints then refuse any caller whose token carries a provenance in
their denied list (knoxidf.client.registration.denied.provenance.issuers, enforcement side).

Every token here is a genuine Knox JWT minted by the KNOXIDF token endpoint on knoxidf-ldap
(a request with no grant_type falls through to the base minting path, issuing a standard
token for the Basic-authenticated guest), so it verifies against the gateway's own key and
carries the default issuer KNOXSSO -- which is therefore the value configured as the denied
provenance. knoxidf-ldap sets
knoxidf.knox.token.limit.per.user=-1, so repeated minting across tests is uncapped.

Topologies exercised (all default-off in production; enabled only on these CI topologies):
  - knoxidf-ldap                              -- mint endpoint; issues KNOXSSO-issued guest
                                                 tokens with no provenance claim.
  - knoxidf-token                             -- plain exchange (no defenses); same-subject
                                                 disabled-provenance control, and the
                                                 non-stamping hop that must still carry an
                                                 existing provenance forward.
  - knoxidf-token-provenance                  -- token.exchange.provenance.claim.enabled=true;
                                                 stamps knox_token_provenance. Its own /client
                                                 endpoint keeps the default (no denied list), so
                                                 it is the registration allowed-control.
  - knoxidf-provenance-denied                 -- knoxidf.client.registration.denied.provenance
                                                 .issuers=KNOXSSO; refuses a provenance-carrying
                                                 caller at /client/register and at the
                                                 /client token-management endpoints.
"""

import unittest

from requests.auth import HTTPBasicAuth

from client_endpoint_helpers import (
    assert_client_refusal_audited, call_client, client_token_calls, register_client,
    register_client_ok)
from common_utils import gateway_base_url, get_token_claim, knox_get
from delegation_helpers import ISSUED_TOKEN_TYPE_JWT, assert_oauth_error, token_exchange

# The demo LDAP 'guest' user; knoxidf-ldap authenticates it via Basic to mint a subject token.
GUEST_USER = "guest"
GUEST_PASSWORD = "guest-password"

# JWTokenAttributes.DEFAULT_ISSUER: every Knox token minted here carries this issuer (no topology
# overrides knox.token.issuer). It is thus the subject's origin issuer a same-subject exchange
# records as provenance, and the value configured as the denied provenance on the topologies above.
LOGIN_ISSUER = "KNOXSSO"

# CommonTokenConstants.TOKEN_EXCHANGE_PROVENANCE_CLAIM.
PROVENANCE_CLAIM = "knox_token_provenance"

# The topology that denies the KNOXSSO provenance, and the provenance-stamping topology itself
# (no denied list) as the allowed-control.
DENIED_TOPOLOGY = "knoxidf-provenance-denied"
ALLOWED_TOPOLOGY = "knoxidf-token-provenance"


class TestTokenExchangeLaundering(unittest.TestCase):
    """KNOX-3623 provenance defense against same-subject laundering."""

    def setUp(self):
        base_url = gateway_base_url()
        # Mint endpoint (uncapped) used to obtain a genuine KNOXSSO-issued guest token.
        self.mint_url = base_url + "gateway/knoxidf-ldap/knoxidf/api/v1/token"
        # Provenance-stamping exchange.
        self.provenance_exchange_url = (
            base_url + "gateway/knoxidf-token-provenance/knoxidf/api/v1/token"
        )
        self.guest_auth = HTTPBasicAuth(GUEST_USER, GUEST_PASSWORD)

    def _mint_subject_token(self):
        """Mint and return a genuine KNOXSSO-issued Knox JWT for the guest user."""
        response = knox_get(self.mint_url, auth=self.guest_auth)
        self.assertEqual(
            response.status_code, 200,
            msg=f"subject-token minting failed: {response.status_code} {response.text}")
        access_token = response.json().get("access_token")
        self.assertTrue(access_token, "KNOXIDF did not return an access_token")
        return access_token

    def _exchange_same_subject(self, url, subject_token):
        """Perform a plain same-subject exchange (no actor_token), returning the raw response."""
        return token_exchange(url, subject_token)

    def _exchanged_token(self, url, subject_token):
        """Perform a same-subject exchange, assert 200 + a JWT, and return the minted token."""
        response = self._exchange_same_subject(url, subject_token)
        self.assertEqual(response.status_code, 200, response.text)
        body = response.json()
        exchanged = body.get("access_token")
        self.assertTrue(exchanged, "exchange did not return an access_token")
        self.assertEqual(body.get("issued_token_type"), ISSUED_TOKEN_TYPE_JWT, response.text)
        self.assertEqual(get_token_claim(exchanged, "sub"), GUEST_USER, response.text)
        return exchanged

    # ---- Mint side ----

    def test_exchange_stamps_provenance_claim_when_enabled(self):
        """With the flag on, the exchange records the subject's origin issuer as provenance."""
        subject_token = self._mint_subject_token()
        self.assertIsNone(get_token_claim(subject_token, PROVENANCE_CLAIM),
                          "precondition: a freshly minted token must carry no provenance claim")

        exchanged = self._exchanged_token(self.provenance_exchange_url, subject_token)
        self.assertEqual(get_token_claim(exchanged, PROVENANCE_CLAIM), LOGIN_ISSUER,
                         "exchange must stamp the subject's origin issuer as provenance")

    def test_exchange_omits_provenance_claim_when_disabled(self):
        """Fail-safe default: the plain exchange topology stamps no provenance claim."""
        # Plain exchange (no defenses) -- the disabled-provenance control.
        plain_exchange_url = gateway_base_url() + "gateway/knoxidf-token/knoxidf/api/v1/token"
        subject_token = self._mint_subject_token()
        exchanged = self._exchanged_token(plain_exchange_url, subject_token)
        self.assertIsNone(get_token_claim(exchanged, PROVENANCE_CLAIM),
                          "with the flag off no provenance claim must be stamped")

    def test_double_exchange_carries_provenance_forward(self):
        """Laundering through a second same-subject exchange still names the original issuer.

        A single-valued, sticky provenance claim must survive a second hop so a token cannot
        shed its origin by being exchanged again. The first hop records KNOXSSO; feeding that
        token back through the same exchange carries KNOXSSO forward rather than dropping it.
        (That the inherited claim wins over the intermediate token's own issuer -- the
        sticky-vs-rederived distinction, which needs distinct issuers -- is covered by the
        TokenExchangeHandler unit tests.)
        """
        subject_token = self._mint_subject_token()
        first_hop = self._exchanged_token(self.provenance_exchange_url, subject_token)
        self.assertEqual(get_token_claim(first_hop, PROVENANCE_CLAIM), LOGIN_ISSUER,
                         "precondition: the first exchange must record the origin issuer")

        second_hop = self._exchanged_token(self.provenance_exchange_url, first_hop)
        self.assertEqual(get_token_claim(second_hop, PROVENANCE_CLAIM), LOGIN_ISSUER,
                         "a second same-subject exchange must carry the provenance forward")

    def test_non_stamping_exchange_carries_provenance_forward(self):
        """A topology that does not stamp still keeps a provenance the subject token carries.

        Otherwise a stamped token could shed its origin by being re-exchanged at any exchange
        topology with the flag off (knoxidf-token here), defeating the downstream deny-list.
        """
        subject_token = self._mint_subject_token()
        first_hop = self._exchanged_token(self.provenance_exchange_url, subject_token)
        self.assertEqual(get_token_claim(first_hop, PROVENANCE_CLAIM), LOGIN_ISSUER,
                         "precondition: the first exchange must record the origin issuer")

        plain_exchange_url = gateway_base_url() + "gateway/knoxidf-token/knoxidf/api/v1/token"
        second_hop = self._exchanged_token(plain_exchange_url, first_hop)
        self.assertEqual(get_token_claim(second_hop, PROVENANCE_CLAIM), LOGIN_ISSUER,
                         "a non-stamping exchange must carry an existing provenance forward")

    # ---- Enforcement side ----

    def test_laundered_token_refused_at_registration(self):
        """A caller whose token carries a denied provenance cannot register a client."""
        laundered = self._exchanged_token(self.provenance_exchange_url, self._mint_subject_token())
        self.assertEqual(get_token_claim(laundered, PROVENANCE_CLAIM), LOGIN_ISSUER,
                         "precondition: the laundered token must carry the denied provenance")

        response = register_client(DENIED_TOPOLOGY, laundered)
        assert_oauth_error(self, response, 403, "access_denied",
                           "A token whose origin issuer is denied cannot register a client.")

    def test_laundered_token_registers_where_provenance_not_denied(self):
        """Control: the same laundered token registers on a topology with no denied list.

        This proves the 403 above is the provenance guard, not something intrinsic to the token.
        """
        laundered = self._exchanged_token(self.provenance_exchange_url, self._mint_subject_token())

        register_client_ok(self, ALLOWED_TOPOLOGY, laundered)

    def test_token_without_provenance_registers_at_denied_topology(self):
        """Control: the denied list bites only tokens carrying the denied provenance.

        A plain minted token has no provenance claim, so it registers normally even on the
        topology that denies the KNOXSSO provenance.
        """
        plain_token = self._mint_subject_token()
        self.assertIsNone(get_token_claim(plain_token, PROVENANCE_CLAIM),
                          "precondition: a plain minted token must carry no provenance claim")

        register_client_ok(self, DENIED_TOPOLOGY, plain_token)


    def test_laundered_token_refused_at_client_token_endpoints(self):
        """A denied-provenance caller cannot list, revoke, enable or disable the user's tokens.

        The plain guest token reaches every endpoint, so the 403s come from the provenance check.
        """
        laundered = self._exchanged_token(self.provenance_exchange_url, self._mint_subject_token())
        self.assertEqual(get_token_claim(laundered, PROVENANCE_CLAIM), LOGIN_ISSUER,
                         "precondition: the laundered token must carry the denied provenance")
        # The plain guest token registers the clients the laundered token then tries to act on.
        plain_token = self._mint_subject_token()
        client_id = register_client_ok(self, DENIED_TOPOLOGY, plain_token)
        other_client_id = register_client_ok(self, DENIED_TOPOLOGY, plain_token)

        calls = client_token_calls(GUEST_USER, client_id, other_client_id)
        for verb, event, method, path, body in calls:
            with self.subTest(path=path):
                response, uri = call_client(DENIED_TOPOLOGY, laundered, method, path, body)
                assert_oauth_error(self, response, 403, "access_denied",
                                   f"A token whose origin issuer is denied cannot {verb} tokens.")
                assert_client_refusal_audited(self, uri, event, GUEST_USER,
                                              "provenance_denied")

        for _, _, method, path, body in calls:
            with self.subTest(path=path, caller="plain"):
                response, _ = call_client(DENIED_TOPOLOGY, plain_token, method, path, body)
                self.assertEqual(response.status_code, 200, response.text)


if __name__ == "__main__":
    unittest.main()
