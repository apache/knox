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

"""Integration tests for Knox as an OIDC Identity Federation (IDF) provider."""

import unittest
import hashlib
import base64
from urllib.parse import urlparse, parse_qs
from requests.auth import HTTPBasicAuth

from common_utils import (
    gateway_base_url,
    knox_delete,
    knox_get,
    knox_post,
    get_token_claim,
)

# The claims the profile and email scopes map from a demo LDAP user's cn, sn, givenName and mail.
GUEST_USER_PARAMS = {
    "name": "Guest",
    "family_name": "User",
    "given_name": "Guest",
    "email": "guest@example.org",
    "email_verified": True,
}
SAM_USER_PARAMS = {
    "name": "Sam Peterson",
    "family_name": "Peterson",
    "given_name": "Sam",
    "email": "sam@example.org",
    "email_verified": True,
}


class TestKnoxIDF(unittest.TestCase):
    """OIDC provider tests covering discovery, client credentials, and auth code flows."""

    EXPECTED_TOKEN_TTL_SECONDS = 86400

    # Roles the access tokens of the authorization code flows must carry. None: the embedded LDAP
    # server has no roles-lookup interceptor in this stack, so the flows do not request roles.
    EXPECTED_ROLES = None

    # The topology whose token and /userinfo endpoints the flows use. Any KnoxIDF topology redeems
    # the codes knoxidf-ldap issues, not only the knoxidf-token one it advertises.
    TOKEN_TOPOLOGY = "knoxidf-token"

    USERNAME = "guest"
    PASSWORD = "guest-password"
    EXPECTED_USER_PARAMS = GUEST_USER_PARAMS

    def setUp(self):
        # Get the Knox Gateway URL from environment variables
        self.base_url = gateway_base_url()
        self.knoxidf_ldap_url = f"{self.base_url}gateway/knoxidf-ldap/"
        # The token topology knoxidf-ldap advertises (token.exchange.topology.name)
        self.advertised_token_url = f"{self.base_url}gateway/knoxidf-token/"
        self.knoxidf_token_url = f"{self.base_url}gateway/{self.TOKEN_TOPOLOGY}/"
        self.username = self.USERNAME
        self.password = self.PASSWORD
        # The tokens and codes issued to the user, revoked in tearDown: they count towards the
        # gateway-wide knox.token.limit.per.user that the other suites' knoxldap tokens share.
        self._issued_tokens = []

    def tearDown(self):
        revoke_url = f"{self.base_url}gateway/knoxldap/knoxtoken/api/v2/token/revoke"
        for token in self._issued_tokens:
            # Ignore failures: rotated refresh tokens and redeemed codes are already gone.
            knox_delete(revoke_url, data=token, auth=(self.username, self.password))

    def _track_tokens(self, tokens):
        """Revoke the access and refresh token of a token response in tearDown."""
        self._issued_tokens.extend(
            tokens[name] for name in ("access_token", "refresh_token") if name in tokens)
        return tokens

    def _assert_expires_in_relative_seconds(self, tokens):
        self.assertIn("expires_in", tokens)
        expires_in = tokens["expires_in"]
        self.assertIsInstance(expires_in, int)
        self.assertEqual(expires_in, self.EXPECTED_TOKEN_TTL_SECONDS)

    def test_discovery(self):
        """
        Test OIDC Discovery endpoint.
        """
        url = f"{self.knoxidf_ldap_url}knoxidf/api/v1/.well-known/openid-configuration"
        print(f"Testing Discovery URL: {url}")
        response = knox_get(url)
        self.assertEqual(response.status_code, 200)
        config = response.json()

        # Construct expected values based on dynamic base_url
        expected_issuer = f"{self.knoxidf_ldap_url}knoxidf"
        expected_auth_endpoint = f"{self.knoxidf_ldap_url}knoxidf/api/v1/authorize"
        expected_token_endpoint = f"{self.advertised_token_url}knoxidf/api/v1/token"
        expected_userinfo_endpoint = f"{self.advertised_token_url}knoxidf/api/v1/userinfo"
        expected_jwks_uri = f"{self.knoxidf_ldap_url}knoxidf/api/v1/jwks"

        self.assertEqual(config.get("issuer"), expected_issuer)
        self.assertEqual(config.get("authorization_endpoint"), expected_auth_endpoint)
        self.assertEqual(config.get("token_endpoint"), expected_token_endpoint)
        self.assertEqual(config.get("userinfo_endpoint"), expected_userinfo_endpoint)
        self.assertEqual(config.get("jwks_uri"), expected_jwks_uri)

        self.assertEqual(config.get("response_types_supported"), ["code"])
        self.assertEqual(
            config.get("grant_types_supported"),
            [
                "authorization_code",
                "refresh_token",
                "client_credentials",
                "urn:ietf:params:oauth:grant-type:token-exchange",
            ],
        )
        self.assertEqual(config.get("id_token_signing_alg_values_supported"), ["RS256"])
        # DEFAULT_SCOPES is an ImmutableSet, so discovery emits it in insertion order.
        self.assertEqual(
            config.get("scopes_supported"),
            ["openid", "profile", "email", "offline_access"],
        )

    def test_oauth_authorization_server_metadata(self):
        """
        Test the RFC 8414 OAuth 2.0 Authorization Server Metadata endpoint, served at both the
        KnoxIDF API path and the topology root. The two documents must be identical, must advertise
        the same authorization server as OIDC discovery, and must omit OIDC-only claims.
        """
        api_url = f"{self.knoxidf_ldap_url}knoxidf/api/v1/.well-known/oauth-authorization-server"
        root_url = f"{self.knoxidf_ldap_url}.well-known/oauth-authorization-server"

        api_response = knox_get(api_url)
        root_response = knox_get(root_url)
        self.assertEqual(api_response.status_code, 200)
        self.assertEqual(root_response.status_code, 200)
        self.assertIn("application/json", api_response.headers.get("Content-Type", ""))

        metadata = api_response.json()
        # Both placements return the byte-identical document.
        self.assertEqual(api_response.text, root_response.text)

        # Same authorization server as the OIDC discovery document (see test_discovery). The token
        # endpoint is advertised on the token-exchange topology (token.exchange.topology.name).
        expected_issuer = f"{self.knoxidf_ldap_url}knoxidf"
        expected_auth_endpoint = f"{self.knoxidf_ldap_url}knoxidf/api/v1/authorize"
        expected_token_endpoint = f"{self.advertised_token_url}knoxidf/api/v1/token"
        expected_jwks_uri = f"{self.knoxidf_ldap_url}knoxidf/api/v1/jwks"

        self.assertEqual(metadata.get("issuer"), expected_issuer)
        self.assertEqual(metadata.get("authorization_endpoint"), expected_auth_endpoint)
        self.assertEqual(metadata.get("token_endpoint"), expected_token_endpoint)
        self.assertEqual(metadata.get("jwks_uri"), expected_jwks_uri)
        self.assertEqual(metadata.get("response_types_supported"), ["code"])
        self.assertEqual(
            metadata.get("grant_types_supported"),
            [
                "authorization_code",
                "refresh_token",
                "client_credentials",
                "urn:ietf:params:oauth:grant-type:token-exchange",
            ],
        )
        self.assertEqual(metadata.get("code_challenge_methods_supported"), ["S256"])
        self.assertIn("client_secret_post", metadata.get("token_endpoint_auth_methods_supported"))

        # OIDC-only claims must NOT appear in the OAuth-only document.
        self.assertNotIn("userinfo_endpoint", metadata)
        self.assertNotIn("id_token_signing_alg_values_supported", metadata)
        self.assertNotIn("subject_types_supported", metadata)

    def test_client_credentials_flow(self):
        """
        Test OIDC Client Credentials Flow.
        """
        # 1. Register client
        client_id, client_secret = self._register_test_client()

        # 2. Get token via client_credentials
        token_url = f"{self.knoxidf_token_url}knoxidf/api/v1/token"
        print(f"Getting token at: {token_url}")
        data = {
            "grant_type": "client_credentials",
            "scope": "openid",
            "client_id": client_id,
            "client_secret": client_secret
        }
        # ClientCredentialsResource uses Basic Auth for client authentication
        response = knox_post(token_url, data=data, verify=False)
        if response.status_code != 200:
            print(f"Token error response: {response.text}")
        self.assertEqual(response.status_code, 200)
        tokens = response.json()
        self.assertIn("access_token", tokens)
        self.assertEqual(tokens["token_type"], "Bearer")
        self.assertEqual(tokens["issued_token_type"], "urn:ietf:params:oauth:token-type:jwt")
        self._assert_expires_in_relative_seconds(tokens)

    def test_authorization_code_flow(self):
        """
        Test OIDC Authorization Code Flow with Refresh Token.
        """
        # 1.-3. Register a client, authorize and exchange the code for tokens
        client_id, client_secret, tokens = self._authorization_code_tokens(
            self._scope("openid offline_access"))
        token_url = f"{self.knoxidf_token_url}knoxidf/api/v1/token"
        self.assertIn("access_token", tokens)
        self.assertIn("id_token", tokens)
        self.assertIn("refresh_token", tokens)
        self.assertEqual(tokens["issued_token_type"], "urn:ietf:params:oauth:token-type:jwt")
        self._assert_expires_in_relative_seconds(tokens)
        self._assert_roles(tokens)

        refresh_token = tokens["refresh_token"]
        print(f"Refresh token: {refresh_token}")
        print(f"Refresh token knox.id: {get_token_claim(refresh_token, 'knox.id')}")

        # 4. Refresh the token (rotation)
        print("Refreshing token...")
        data = {
            "grant_type": "refresh_token",
            "refresh_token": refresh_token,
            "client_id": client_id,
            "client_secret": client_secret
        }
        response = knox_post(token_url, data=data, verify=False)
        self.assertEqual(response.status_code, 200)
        new_tokens = self._track_tokens(response.json())
        self.assertIn("access_token", new_tokens)
        self.assertIn("refresh_token", new_tokens)
        self.assertEqual(new_tokens["issued_token_type"], "urn:ietf:params:oauth:token-type:jwt")
        self._assert_expires_in_relative_seconds(new_tokens)
        self._assert_roles(new_tokens)

        # Verify rotation: new refresh token should be different
        self.assertNotEqual(refresh_token, new_tokens["refresh_token"])

        # 5. Verify old refresh token is invalidated
        print("Verifying old refresh token is invalidated...")
        # Use same data (with old refresh_token)
        data_old = {
            "grant_type": "refresh_token",
            "refresh_token": refresh_token,
            "client_id": client_id,
            "client_secret": client_secret
        }
        response = knox_post(
            token_url,
            data=data_old,
            verify=False,
            headers={"Accept": "application/json"},
        )
        # On the refresh_token grant, JWTFederationFilter pulls the refresh_token from the
        # request body and validates it as an auth credential before TokenResource runs.
        # Rotation revoked this token, so that filter-level check fails and returns 401
        # Unauthorized (a plain sendError HTML page, not the JSON invalid_grant body the
        # resource would emit) -- the request never reaches handleRefreshToken.
        self.assertEqual(response.status_code, 401)

    def test_user_params_claims(self):
        """
        The access token and /userinfo carry the claims the profile and email scopes map from the
        user's LDAP entry, and the roles if the roles scope is requested.
        """
        _, _, tokens = self._authorization_code_tokens(self._scope("openid profile email"))
        access_token = tokens["access_token"]
        userinfo = self._userinfo(access_token)

        expected = {"sub": self.username, **self.EXPECTED_USER_PARAMS}
        for claim, value in expected.items():
            self.assertEqual(value, get_token_claim(access_token, claim), f"access token {claim}")
            self.assertEqual(value, userinfo.get(claim), f"/userinfo {claim}")

        self._assert_roles(tokens)
        if self.EXPECTED_ROLES is None:
            self.assertNotIn("roles", userinfo)
        else:
            self.assertEqual(sorted(self.EXPECTED_ROLES), sorted(userinfo.get("roles") or []))

    def test_authorization_code_flow_pkce_s256(self):
        """
        Test OIDC Authorization Code Flow with PKCE (S256).
        """
        # 1. Register client
        client_id, client_secret = self._register_test_client()

        # 2. PKCE Setup
        code_verifier = "thisshouldbealongandrandomstringthatissecure"
        code_challenge = self._s256_challenge(code_verifier)

        # 3. Authorize
        params = {
            "response_type": "code",
            "client_id": client_id,
            "redirect_uri": "http://localhost/callback",
            "scope": self._scope("openid"),
            "state": "pkce_state",
            "code_challenge": code_challenge,
            "code_challenge_method": "S256"
        }
        code = self._authorize_get_code(params)

        # 4. Token Exchange
        token_url = f"{self.knoxidf_token_url}knoxidf/api/v1/token"
        data = {
            "grant_type": "authorization_code",
            "code": code,
            "redirect_uri": "http://localhost/callback",
            "client_id": client_id,
            "client_secret": client_secret,
            "code_verifier": code_verifier
        }
        response = knox_post(token_url, data=data)
        self.assertEqual(response.status_code, 200)
        tokens = self._track_tokens(response.json())
        self.assertIn("access_token", tokens)
        self._assert_roles(tokens)

    def test_authorization_code_flow_pkce_plain_rejected(self):
        """
        The 'plain' PKCE code_challenge_method offers no protection and is rejected: the authorize
        endpoint must refuse to issue a code, returning invalid_request rather than redirecting.
        """
        # 1. Register client
        client_id, _ = self._register_test_client()

        # 2. PKCE Setup ('plain': challenge == verifier)
        code_challenge = "some-plain-verifier"

        # 3. Authorize with the unsupported method -> 400 invalid_request, no redirect
        auth_url = f"{self.knoxidf_ldap_url}knoxidf/api/v1/authorize"
        params = {
            "response_type": "code",
            "client_id": client_id,
            "redirect_uri": "http://localhost/callback",
            "scope": "openid",
            "state": "pkce_plain_state",
            "code_challenge": code_challenge,
            "code_challenge_method": "plain"
        }
        response = knox_get(
            auth_url,
            params=params,
            auth=(self.username, self.password),
            verify=False,
            allow_redirects=False,
        )
        self.assertEqual(response.status_code, 400)
        error_info = response.json()
        self.assertEqual(error_info["error"], "invalid_request")
        self.assertIn("S256", error_info["error_description"])

    def test_authorization_code_flow_pkce_failure(self):
        """
        Test PKCE Failure scenarios.
        """
        client_id, client_secret = self._register_test_client()
        code_verifier = "correct-verifier"
        code_challenge = self._s256_challenge(code_verifier)

        # Authorize
        params = {
            "response_type": "code",
            "client_id": client_id,
            "redirect_uri": "http://localhost/callback",
            "scope": "openid",
            "state": "pkce_fail",
            "code_challenge": code_challenge,
            "code_challenge_method": "S256"
        }
        code = self._authorize_get_code(params)

        token_url = f"{self.knoxidf_token_url}knoxidf/api/v1/token"

        # 1. Invalid verifier -> invalid_grant (HTTP 400)
        data = {
            "grant_type": "authorization_code",
            "code": code,
            "redirect_uri": "http://localhost/callback",
            "client_id": client_id,
            "client_secret": client_secret,
            "code_verifier": "wrong-verifier"
        }
        response = knox_post(token_url, data=data)
        self.assertEqual(response.status_code, 400)
        self.assertIn("Invalid code_verifier", response.json()["error_description"])

        # A code that fails validation is not consumed, but fetch a fresh one for a clean scenario.
        code = self._authorize_get_code(params)

        # 2. Missing verifier -> invalid_grant (HTTP 400)
        data = {
            "grant_type": "authorization_code",
            "code": code,
            "redirect_uri": "http://localhost/callback",
            "client_id": client_id,
            "client_secret": client_secret
        }
        response = knox_post(token_url, data=data)
        self.assertEqual(response.status_code, 400)
        self.assertIn("Missing code_verifier", response.json()["error_description"])

    def _register_test_client(self):
        reg_url = f"{self.knoxidf_ldap_url}knoxidf/api/v1/client/register"
        print(f"Registering client at: {reg_url}")
        data = {
            "redirect_uris": "http://localhost/callback",
            "allowed_scopes": "openid,profile,email,offline_access"
                              + ("" if self.EXPECTED_ROLES is None else ",roles")
        }
        response = knox_post(reg_url, data=data, auth=HTTPBasicAuth(self.username, self.password))
        self.assertEqual(response.status_code, 200)
        reg_info = response.json()
        print(f"Registration response: {reg_info}")
        return reg_info["client_id"], reg_info["client_secret"]

    def _authorization_code_tokens(self, scope, knoxidf_token_url=None):
        """
        Register a client and run an authorization code flow for scope, exchanging the code at the
        token endpoint of knoxidf_token_url (by default, of TOKEN_TOPOLOGY). Returns the client's
        id and secret and the token response.
        """
        client_id, client_secret = self._register_test_client()

        # Authorize (with Basic Auth for the user). Consent is auto-granted by the server
        # (knoxidf.auto.consent.enabled=true in the topology), not by any client parameter.
        params = {
            "response_type": "code",
            "client_id": client_id,
            "redirect_uri": "http://localhost/callback",
            "scope": scope,
            "state": "test_state",
        }
        code = self._authorize_get_code(params, expect_state="test_state")

        token_url = f"{knoxidf_token_url or self.knoxidf_token_url}knoxidf/api/v1/token"
        print(f"Exchanging code for tokens at: {token_url}")
        data = {
            "grant_type": "authorization_code",
            "code": code,
            "redirect_uri": "http://localhost/callback",
            "client_id": client_id,
            "client_secret": client_secret
        }
        response = knox_post(token_url, data=data, verify=False)
        if response.status_code != 200:
            print(f"Code exchange error: {response.text}")
        self.assertEqual(response.status_code, 200)
        return client_id, client_secret, self._track_tokens(response.json())

    def _userinfo(self, access_token, knoxidf_token_url=None):
        """GET /userinfo of knoxidf_token_url (by default, of TOKEN_TOPOLOGY) with access_token."""
        userinfo_url = f"{knoxidf_token_url or self.knoxidf_token_url}knoxidf/api/v1/userinfo"
        response = knox_get(userinfo_url, headers={"Authorization": f"Bearer {access_token}"})
        if response.status_code != 200:
            print(f"/userinfo error: {response.text}")
        self.assertEqual(response.status_code, 200)
        return response.json()

    def _scope(self, scope):
        """The scope an authorization code flow requests, plus roles if roles are expected."""
        return scope if self.EXPECTED_ROLES is None else f"{scope} roles"

    def _assert_roles(self, tokens):
        """The access token carries exactly the expected roles, if any are expected."""
        if self.EXPECTED_ROLES is not None:
            roles = get_token_claim(tokens["access_token"], "roles")
            self.assertEqual(sorted(self.EXPECTED_ROLES), sorted(roles or []))

    def _authorize_get_code(self, params, expect_state=None):
        """Hit the authorize endpoint and return the code from the redirect Location."""
        auth_url = f"{self.knoxidf_ldap_url}knoxidf/api/v1/authorize"
        print(f"Authorizing at: {auth_url}")
        # allow_redirects=False to catch the redirect to redirect_uri
        response = knox_get(
            auth_url,
            params=params,
            auth=(self.username, self.password),
            verify=False,
            allow_redirects=False,
        )
        self.assertEqual(response.status_code, 303)
        location = response.headers.get("Location")
        self.assertIsNotNone(location)
        self.assertTrue(location.startswith("http://localhost/callback"))

        query_params = parse_qs(urlparse(location).query)
        self.assertIn("code", query_params)
        if expect_state is not None:
            self.assertIn("state", query_params)
            self.assertEqual(query_params["state"][0], expect_state)
        code = query_params["code"][0]
        self._issued_tokens.append(code)
        return code

    @staticmethod
    def _s256_challenge(code_verifier):
        digest = hashlib.sha256(code_verifier.encode()).digest()
        return base64.urlsafe_b64encode(digest).decode().replace('=', '')


if __name__ == '__main__':
    unittest.main()
