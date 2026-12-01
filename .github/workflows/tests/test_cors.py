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

"""CORS in the WebAppSec provider, exercised the way a browser would.

A browser sends an Origin header with every cross-origin request, and an OPTIONS
preflight before any request it does not consider simple. The gateway's side of CORS is
only those request and response headers, so plain HTTP requests are enough to check it.

The cors topology allows https://app.example.com and https://console.example.com (and
their subdomains) with credentials. The cors-strict topology allows any origin without
credentials and refuses requests that are not CORS requests.
"""

from __future__ import annotations

import unittest

import requests

from common_utils import KNOX_REQUEST_TIMEOUT, gateway_base_url, knox_get, knox_post

ALLOWED_ORIGIN = "https://app.example.com"
DISALLOWED_ORIGIN = "https://evil.example.org"


def knox_options(url: str, headers: dict[str, str]) -> requests.Response:
    """OPTIONS against Knox with verify=False and the default timeout."""
    return requests.options(url, headers=headers, verify=False, timeout=KNOX_REQUEST_TIMEOUT)


def preflight_headers(origin: str, method: str, request_headers: str | None = None) -> dict:
    """Headers a browser sends on a preflight for a cross-origin request."""
    headers = {"Origin": origin, "Access-Control-Request-Method": method}
    if request_headers is not None:
        headers["Access-Control-Request-Headers"] = request_headers
    return headers


class TestCors(unittest.TestCase):
    """A topology with CORS enabled serves CORS and non-CORS requests."""

    def setUp(self):
        self.ping_url = gateway_base_url() + "gateway/cors/v1/ping"

    def test_request_without_origin_is_served(self):
        """A non-browser client (no Origin) is served and gets no CORS headers (KNOX-3610)."""
        response = knox_get(self.ping_url)
        self.assertEqual(response.status_code, 200, msg=response.text)
        self.assertEqual(response.text.strip(), "OK")
        self.assertNotIn("Access-Control-Allow-Origin", response.headers)

    def test_preflight_from_allowed_origin(self):
        """A preflight from an allowed origin is answered with the configured policy."""
        response = knox_options(
            self.ping_url, preflight_headers(ALLOWED_ORIGIN, "GET", "Content-Type")
        )
        self.assertEqual(response.status_code, 200, msg=response.text)
        self.assertEqual(response.headers.get("Access-Control-Allow-Origin"), ALLOWED_ORIGIN)
        self.assertEqual(response.headers.get("Access-Control-Allow-Credentials"), "true")
        self.assertEqual(
            response.headers.get("Access-Control-Allow-Methods"), "GET, HEAD, OPTIONS"
        )
        self.assertEqual(
            response.headers.get("Access-Control-Allow-Headers"), "Content-Type, X-Requested-With"
        )
        self.assertEqual(response.headers.get("Access-Control-Max-Age"), "600")
        self.assertIn("Origin", response.headers.get("Vary", ""))

    def test_simple_request_from_allowed_origin(self):
        """A simple cross-origin GET is served with the CORS response headers."""
        response = knox_get(self.ping_url, headers={"Origin": ALLOWED_ORIGIN})
        self.assertEqual(response.status_code, 200, msg=response.text)
        self.assertEqual(response.text.strip(), "OK")
        self.assertEqual(response.headers.get("Access-Control-Allow-Origin"), ALLOWED_ORIGIN)
        self.assertEqual(response.headers.get("Access-Control-Allow-Credentials"), "true")
        self.assertEqual(response.headers.get("Access-Control-Expose-Headers"), "X-Knox-Trace-Id")

    def test_subdomain_of_allowed_origin(self):
        """cors.allowSubdomains admits a subdomain origin with the same scheme."""
        origin = "https://ui.console.example.com"
        response = knox_get(self.ping_url, headers={"Origin": origin})
        self.assertEqual(response.status_code, 200, msg=response.text)
        self.assertEqual(response.headers.get("Access-Control-Allow-Origin"), origin)

    def test_disallowed_origin_is_forbidden(self):
        """Requests and preflights from an origin not in cors.allowOrigin get 403."""
        response = knox_get(self.ping_url, headers={"Origin": DISALLOWED_ORIGIN})
        self.assertEqual(response.status_code, 403, msg=response.text)
        self.assertNotIn("Access-Control-Allow-Origin", response.headers)

        response = knox_options(self.ping_url, preflight_headers(DISALLOWED_ORIGIN, "GET"))
        self.assertEqual(response.status_code, 403, msg=response.text)
        self.assertNotIn("Access-Control-Allow-Origin", response.headers)

    def test_unsupported_method_is_rejected(self):
        """Methods outside cors.supportedMethods get 405, in a preflight or a request."""
        response = knox_options(self.ping_url, preflight_headers(ALLOWED_ORIGIN, "DELETE"))
        self.assertEqual(response.status_code, 405, msg=response.text)

        response = knox_post(self.ping_url, headers={"Origin": ALLOWED_ORIGIN})
        self.assertEqual(response.status_code, 405, msg=response.text)

    def test_unsupported_request_header_is_forbidden(self):
        """A preflight asking for a header outside cors.supportedHeaders gets 403."""
        response = knox_options(
            self.ping_url, preflight_headers(ALLOWED_ORIGIN, "GET", "Content-Type, X-Other")
        )
        self.assertEqual(response.status_code, 403, msg=response.text)


class TestCorsStrict(unittest.TestCase):
    """cors.allowGenericHttpRequests=false refuses requests that are not CORS requests."""

    def setUp(self):
        self.ping_url = gateway_base_url() + "gateway/cors-strict/v1/ping"

    def test_request_without_origin_is_forbidden(self):
        """A request without Origin is refused in strict mode."""
        response = knox_get(self.ping_url)
        self.assertEqual(response.status_code, 403, msg=response.text)

    def test_any_origin_without_credentials(self):
        """With any origin allowed and no credentials, the wildcard origin is returned."""
        response = knox_get(self.ping_url, headers={"Origin": DISALLOWED_ORIGIN})
        self.assertEqual(response.status_code, 200, msg=response.text)
        self.assertEqual(response.headers.get("Access-Control-Allow-Origin"), "*")
        self.assertNotIn("Access-Control-Allow-Credentials", response.headers)

        response = knox_options(self.ping_url, preflight_headers(DISALLOWED_ORIGIN, "POST"))
        self.assertEqual(response.status_code, 200, msg=response.text)
        self.assertEqual(response.headers.get("Access-Control-Allow-Origin"), "*")
        self.assertEqual(
            response.headers.get("Access-Control-Allow-Methods"), "GET, POST, HEAD, OPTIONS"
        )


if __name__ == "__main__":
    unittest.main()
