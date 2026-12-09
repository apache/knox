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

# pylint: disable=missing-module-docstring,missing-class-docstring,missing-function-docstring

import os
import unittest

from requests.auth import HTTPBasicAuth

from common_utils import gateway_base_url, knox_get

ADMIN_TOPOLOGY = os.environ.get("KNOX_ADMIN_TOPOLOGY", "knoxldap")
ADMIN_AUTH = HTTPBasicAuth("admin", "admin-password")

DENIED_NAME_PARTS = ("password", "passphrase", "passwd", "pwd", "secret",
                     "credential", "token", "keystore", "truststore")

LDAP_PORT = "gateway.ldap.port"
LDAP_BASE_DN = "gateway.ldap.base.dn"
INTERCEPTOR_URL = "gateway.ldap.interceptor.demoldap.url"
GROUP_MAPPING = "gateway.group.config.hadoop.security.group.mapping"
SYSTEM_PASSWORD = "gateway.ldap.interceptor.demoldap.systemPassword"
KEYSTORE_PATH = "gateway.ldap.ssl.keystore.path"
KEYSTORE_PASSWORD_ALIAS = "gateway.ldap.ssl.keystore.password.alias"
RETRY_ATTEMPTS = "gateway.ldap.backend.password.alias.retry.attempts"
NOT_ALLOWED = "gateway.dispatch.whitelist.services"


class TestKnoxAdminGatewayConfig(unittest.TestCase):

    def setUp(self):
        self.url = gateway_base_url() + "gateway/" + ADMIN_TOPOLOGY + "/api/v1/gatewayconfig"

    def query(self, params=None, **kwargs):
        kwargs.setdefault("auth", ADMIN_AUTH)
        return knox_get(self.url, params=params, **kwargs)

    def properties(self, params=None):
        response = self.query(params)
        self.assertEqual(response.status_code, 200, msg=response.text)
        self.assertIn("application/json", response.headers.get("Content-Type", ""))
        return response.json()["properties"]

    def test_requires_authentication(self):
        self.assertEqual(self.query(auth=None).status_code, 401)
        self.assertEqual(self.query(auth=HTTPBasicAuth("admin", "wrong-password")).status_code, 401)

    def test_returns_all_queryable_properties(self):
        props = self.properties()
        self.assertEqual(props.get(LDAP_PORT), "33390")
        self.assertEqual(props.get(LDAP_BASE_DN), "dc=proxy,dc=org")
        self.assertEqual(props.get(INTERCEPTOR_URL), "ldaps://ldap:33389")
        self.assertEqual(props.get(GROUP_MAPPING), "org.apache.hadoop.security.LdapGroupsMapping")
        for name in props:
            self.assertTrue(name.startswith(("gateway.ldap.", "gateway.group.config.")), msg=name)
        self.assertNotIn(NOT_ALLOWED, props)

    def test_secret_like_properties_are_never_returned(self):
        props = self.properties()
        for name in props:
            self.assertFalse(any(part in name.lower() for part in DENIED_NAME_PARTS), msg=name)
        secret_names = [SYSTEM_PASSWORD, KEYSTORE_PATH, KEYSTORE_PASSWORD_ALIAS, RETRY_ATTEMPTS]
        self.assertEqual(self.properties({"name": ",".join(secret_names)}), {})
        self.assertNotIn("ALIAS=", self.query().text)

    def test_returns_requested_subset(self):
        expected = {LDAP_PORT: "33390", LDAP_BASE_DN: "dc=proxy,dc=org"}
        self.assertEqual(self.properties({"name": f"{LDAP_PORT}, {LDAP_BASE_DN}"}), expected)
        self.assertEqual(self.properties({"name": [LDAP_PORT, LDAP_BASE_DN]}), expected)

    def test_disallowed_requested_names_are_dropped(self):
        names = [LDAP_PORT, NOT_ALLOWED, SYSTEM_PASSWORD, "gateway.ldap.not.set", "gateway.ldap.*"]
        self.assertEqual(self.properties({"name": ",".join(names)}), {LDAP_PORT: "33390"})
        self.assertEqual(self.properties({"name": NOT_ALLOWED}), {})

    def test_blank_names_return_nothing(self):
        self.assertEqual(self.properties({"name": ""}), {})
        self.assertEqual(self.properties({"name": [" , ", ""]}), {})

    def test_response_is_pretty_printed_json_only(self):
        self.assertIn("\n", self.query({"name": LDAP_PORT}).text)
        self.assertEqual(self.query(headers={"Accept": "application/xml"}).status_code, 406)


if __name__ == "__main__":
    unittest.main()
