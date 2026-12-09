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

from common_utils import gateway_base_url, knox_delete, knox_get, knox_put

ADMIN_TOPOLOGY = os.environ.get("KNOX_ADMIN_TOPOLOGY", "knoxldap")
PROBE_TOPOLOGY = os.environ.get("KNOX_V2_PROBE_TOPOLOGY", "topologies-v2-probe")
ADMIN_AUTH = HTTPBasicAuth("admin", "admin-password")
XML = {"Content-Type": "application/xml"}

GOOD_TOPOLOGY = """<topology>
    <gateway>
        <provider>
            <role>authentication</role>
            <name>Anonymous</name>
            <enabled>true</enabled>
        </provider>
        <provider>
            <role>identity-assertion</role>
            <name>Default</name>
            <enabled>true</enabled>
        </provider>
    </gateway>
    <service>
        <role>HEALTH</role>
    </service>
</topology>
"""

BAD_REALM_TOPOLOGY = GOOD_TOPOLOGY.replace(
    """            <name>Anonymous</name>
            <enabled>true</enabled>
""",
    """            <name>ShiroProvider</name>
            <enabled>true</enabled>
            <param><name>main.ldapRealm</name><value>org.example.DoesNotExist</value></param>
            <param><name>urls./**</name><value>authcBasic</value></param>
""",
)

INVALID_CONTENT = {
    "malformed": ("<topology><gateway>", "Invalid topology XML"),
    "wrong root": ("<notatopology/>", "The root element must be <topology>"),
    "doctype": (
        '<!DOCTYPE x [<!ENTITY e SYSTEM "file:///etc/passwd">]><topology>&e;</topology>',
        "DOCTYPE is disallowed",
    ),
    "blank": (" ", "Topology content is empty"),
}


class TestKnoxAdminTopologiesV2(unittest.TestCase):

    def setUp(self):
        self.base_url = gateway_base_url() + "gateway/"
        self.v2_url = self.base_url + ADMIN_TOPOLOGY + "/api/v2/topologies/"
        self.v1_url = self.base_url + ADMIN_TOPOLOGY + "/api/v1/topologies/"
        self.health_url = self.base_url + "health/v1/gateway-status"
        self.created = []

    def tearDown(self):
        for name in self.created:
            knox_delete(self.v2_url + name, auth=ADMIN_AUTH)

    def put(self, name, content, auth=ADMIN_AUTH):
        if name not in self.created and name not in ("admin", PROBE_TOPOLOGY):
            self.created.append(name)
        return knox_put(self.v2_url + name, data=content.encode("utf-8"), headers=XML, auth=auth)

    def get(self, name):
        return knox_get(self.v2_url + name, headers={"Accept": "application/xml"}, auth=ADMIN_AUTH)

    def ping(self, name):
        return knox_get(self.base_url + name + "/v1/ping")

    def health(self):
        return knox_get(self.health_url).text.strip()

    def assert_deployment(self, response, status_code, state, changed=None):
        self.assertEqual(response.status_code, status_code, msg=response.text)
        body = response.json()
        self.assertEqual(body["deployment"]["status"], state, msg=response.text)
        if changed is not None:
            self.assertEqual(body["changed"], changed, msg=response.text)
        return body

    def test_requires_authentication(self):
        self.assertEqual(self.put("v2-anonymous", GOOD_TOPOLOGY, auth=None).status_code, 401)
        self.assertEqual(knox_get(self.v2_url + "health").status_code, 401)
        self.assertEqual(knox_delete(self.v2_url + "health").status_code, 401)

    def test_topology_lifecycle(self):
        name = "v2-lifecycle"
        response = self.put(name, GOOD_TOPOLOGY)
        body = self.assert_deployment(response, 201, "DEPLOYED", changed=True)
        self.assertEqual(body["name"], name)
        self.assertEqual(body["warnings"], [])

        response = self.get(name)
        self.assertEqual(response.status_code, 200)
        self.assertEqual(response.text, GOOD_TOPOLOGY)

        response = self.ping(name)
        self.assertEqual(response.status_code, 200, msg=response.text)
        self.assertEqual(response.text.strip(), "OK")

        self.assert_deployment(self.put(name, GOOD_TOPOLOGY), 200, "DEPLOYED", changed=False)

        self.assertEqual(knox_delete(self.v2_url + name, auth=ADMIN_AUTH).status_code, 204)
        self.assertEqual(self.get(name).status_code, 404)
        self.assertEqual(self.ping(name).status_code, 404)
        self.assertEqual(knox_delete(self.v2_url + name, auth=ADMIN_AUTH).status_code, 404)

    def test_failed_deployment_returns_unprocessable_entity(self):
        name = "v2-failed"
        response = self.put(name, BAD_REALM_TOPOLOGY)
        body = self.assert_deployment(response, 422, "FAILED", changed=True)
        self.assertIn("org.example.DoesNotExist", body["deployment"]["error"])
        self.assertEqual(self.get(name).text, BAD_REALM_TOPOLOGY)

        self.assert_deployment(self.put(name, GOOD_TOPOLOGY), 200, "DEPLOYED", changed=True)
        self.assertEqual(self.ping(name).status_code, 200)

    def test_failed_redeploy_of_healthy_topology(self):
        name = "v2-redeploy"
        self.assert_deployment(self.put(name, GOOD_TOPOLOGY), 201, "DEPLOYED")
        self.assert_deployment(self.put(name, BAD_REALM_TOPOLOGY), 422, "FAILED", changed=True)
        self.assert_deployment(self.put(name, BAD_REALM_TOPOLOGY), 422, "FAILED", changed=False)
        self.assert_deployment(self.put(name, GOOD_TOPOLOGY), 200, "DEPLOYED", changed=True)
        self.assertEqual(self.ping(name).status_code, 200)

    def test_invalid_content_is_rejected(self):
        for label, (content, error) in INVALID_CONTENT.items():
            with self.subTest(content=label):
                response = self.put("v2-invalid", content)
                self.assertEqual(response.status_code, 400, msg=response.text)
                errors = response.json()["errors"]
                self.assertTrue(any(error in e for e in errors), msg=response.text)
        self.assertEqual(self.get("v2-invalid").status_code, 404)

    def test_invalid_content_keeps_existing_topology(self):
        name = "v2-keep"
        self.assert_deployment(self.put(name, GOOD_TOPOLOGY), 201, "DEPLOYED")
        for label, (content, _) in INVALID_CONTENT.items():
            with self.subTest(content=label):
                self.assertEqual(self.put(name, content).status_code, 400)
        self.assertEqual(self.get(name).text, GOOD_TOPOLOGY)
        self.assertEqual(self.ping(name).status_code, 200)

    def test_invalid_names_are_rejected(self):
        for name in ("v2-name.xml", "..%2Fv2-escape"):
            with self.subTest(name=name):
                self.assertEqual(self.put(name, GOOD_TOPOLOGY).status_code, 400)

    def test_admin_topology_is_read_only(self):
        response = self.put("admin", GOOD_TOPOLOGY)
        self.assertEqual(response.status_code, 403, msg=response.text)
        self.assertEqual(response.json()["errors"], ["Cannot overwrite read-only topology: admin"])

        response = knox_delete(self.v2_url + "admin", auth=ADMIN_AUTH)
        self.assertEqual(response.status_code, 403, msg=response.text)

        topology = knox_get(
            self.v1_url + "health", headers={"Accept": "application/json"}, auth=ADMIN_AUTH
        )
        self.assertEqual(topology.status_code, 200, msg=topology.text)
        for name in ("admin", "admin.xml"):
            with self.subTest(api="v1", name=name):
                response = knox_put(
                    self.v1_url + name,
                    data=topology.content,
                    headers={"Content-Type": "application/json"},
                    auth=ADMIN_AUTH,
                )
                self.assertEqual(response.status_code, 403, msg=response.text)

    def test_v1_reads_topology_deployed_through_v2(self):
        name = "v2-cross"
        self.assert_deployment(self.put(name, GOOD_TOPOLOGY), 201, "DEPLOYED")
        response = knox_get(
            self.v1_url + name, headers={"Accept": "application/json"}, auth=ADMIN_AUTH
        )
        self.assertEqual(response.status_code, 200, msg=response.text)
        self.assertEqual(response.json()["topology"]["name"], name)

    def test_health_reports_failed_redeploy(self):
        original = self.get(PROBE_TOPOLOGY)
        if original.status_code != 200:
            self.skipTest(f"health check probe topology {PROBE_TOPOLOGY} is not deployed")
        if self.health() != "OK":
            self.skipTest("gateway health is not OK before the test")
        self.addCleanup(self.put, PROBE_TOPOLOGY, original.text)

        self.assert_deployment(self.put(PROBE_TOPOLOGY, BAD_REALM_TOPOLOGY), 422, "FAILED")
        self.assertEqual(self.health(), "PENDING")

        self.assert_deployment(self.put(PROBE_TOPOLOGY, original.text), 200, "DEPLOYED")
        self.assertEqual(self.health(), "OK")


if __name__ == "__main__":
    unittest.main()
