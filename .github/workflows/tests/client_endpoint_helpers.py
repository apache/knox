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

"""Shared KNOXIDF /client endpoint helpers for Knox gateway integration tests.

Extracted from test_delegation.py so that both that suite and the token-laundering
suite (test_token_exchange_laundering.py) register clients and drive the /client token
listing, revoke, enable and disable endpoints through a single implementation, and
assert the audit record a refused call leaves.
"""

from __future__ import annotations

import json
import uuid

from common_utils import gateway_base_url, knox_delete, knox_get, knox_post, knox_put
from delegated_audit_helpers import audit_records_for

CLIENT_PATH = "/gateway/{topology}/knoxidf/api/v1/client/"
CLIENT_REDIRECT_URI = "https://app.example.com/cb"
CLIENT_METHODS = {"GET": knox_get, "PUT": knox_put, "DELETE": knox_delete}


def register_client(topology, token):
    """Register a client at ``topology`` as ``token``; returns the raw response."""
    url = gateway_base_url() + CLIENT_PATH.format(topology=topology).lstrip("/") + "register"
    return knox_post(url, headers={"Authorization": f"Bearer {token}"},
                     data={"redirect_uris": CLIENT_REDIRECT_URI})


def register_client_ok(testcase, topology, token):
    """Register a client at ``topology`` as ``token``; assert 200 and return its client_id."""
    response = register_client(topology, token)
    testcase.assertEqual(response.status_code, 200, response.text)
    client_id = response.json().get("client_id")
    testcase.assertTrue(client_id, "registration did not return a client_id")
    return client_id


def client_token_calls(user_name, client_id, other_client_id):
    """(verb, audit event, method, path, body) of each /client token endpoint, in safe order."""
    batch = json.dumps([other_client_id])
    return [
        ("list", "client_token_listing", "GET", f"getUserTokens?userName={user_name}", None),
        ("disable", "client_disablement", "PUT", "disable", client_id),
        ("enable", "client_enablement", "PUT", "enable", client_id),
        ("disable", "client_disablement", "PUT", "disableTokens", batch),
        ("enable", "client_enablement", "PUT", "enableTokens", batch),
        ("revoke", "client_revocation", "DELETE", "revoke", client_id),
        ("revoke", "client_revocation", "DELETE", "revokeTokens", batch),
    ]


def call_client(topology, token, method, path, body):
    """Call a /client token endpoint as ``token``; returns the response and request URI."""
    separator = "&" if "?" in path else "?"
    uri = (f"{CLIENT_PATH.format(topology=topology)}{path}"
           f"{separator}audit_marker={uuid.uuid4()}")
    headers = {"Authorization": f"Bearer {token}"}
    if body is not None:
        headers["Content-Type"] = "application/json"
    response = CLIENT_METHODS[method](
        gateway_base_url() + uri.lstrip("/"), headers=headers, data=body)
    return response, uri


def assert_client_refusal_audited(testcase, uri, event, user, reason):
    """Assert the request to ``uri`` left one ``event`` authorization failure for ``reason``."""
    records = [record for record in audit_records_for(testcase, uri)
               if record.fields.get("event") == event]
    testcase.assertEqual(len(records), 1, f"expected one {event} record: {records}")
    record = records[0]
    testcase.assertEqual(record.action, "authorization", record.line)
    testcase.assertEqual(record.outcome, "failure", record.line)
    testcase.assertEqual(record.user, user, record.line)
    testcase.assertEqual(record.fields.get("reason"), reason, record.line)
