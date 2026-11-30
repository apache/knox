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
"""KnoxIDF tests with the user params read through the Knox LDAP service.

knoxidf-token-ldap-service is knoxidf-token with user.params.provider.ldap.use.ldap.service=true in
place of the LDAP URL, bind user and password alias, so its tokens and /userinfo are enriched from
the user entry the embedded Knox LDAP server returns in-process. Every TestKnoxIDF test runs again
with the codes redeemed there, and the claims must match those knoxidf-token reads from the same
embedded server over an LDAP connection.
"""

import unittest

from common_utils import get_token_claim
from test_knoxidf import SAM_USER_PARAMS, TestKnoxIDF

# The claims a user params provider adds to the access token.
USER_PARAMS_CLAIMS = (
    "sub", "name", "family_name", "given_name", "email", "email_verified", "roles",
)


class TestKnoxIDFLdapService(TestKnoxIDF):
    """guest's user params, read through the Knox LDAP service."""

    TOKEN_TOPOLOGY = "knoxidf-token-ldap-service"

    def test_claims_match_ldap_url_provider(self):
        """
        The Knox LDAP service yields the same access token claims and /userinfo as the LDAP URL
        provider of knoxidf-token, which reads the same user from the embedded LDAP server.
        """
        scope = self._scope("openid profile email")
        ldap_service_claims, ldap_service_userinfo = self._user_params(
            scope, self.knoxidf_token_url)
        ldap_url_claims, ldap_url_userinfo = self._user_params(
            scope, f"{self.base_url}gateway/knoxidf-token/")

        self.assertEqual(self.username, ldap_service_claims["sub"])
        self.assertIn("email", ldap_service_userinfo)
        self.assertEqual(ldap_url_claims, ldap_service_claims)
        self.assertEqual(ldap_url_userinfo, ldap_service_userinfo)

    def _user_params(self, scope, knoxidf_token_url):
        """The user params claims of an access token issued there, and its /userinfo."""
        _, _, tokens = self._authorization_code_tokens(scope, knoxidf_token_url)
        access_token = tokens["access_token"]
        claims = {claim: get_token_claim(access_token, claim) for claim in USER_PARAMS_CLAIMS}
        userinfo = self._userinfo(access_token, knoxidf_token_url)
        # The providers need not list the roles in the same order.
        for params in (claims, userinfo):
            if params.get("roles") is not None:
                params["roles"] = sorted(params["roles"])
        return claims, userinfo


class TestKnoxIDFLdapServiceSam(TestKnoxIDFLdapService):
    """sam's user params, read through the Knox LDAP service."""

    USERNAME = "sam"
    PASSWORD = "sam-password"
    EXPECTED_USER_PARAMS = SAM_USER_PARAMS
del TestKnoxIDF


if __name__ == "__main__":
    unittest.main()
