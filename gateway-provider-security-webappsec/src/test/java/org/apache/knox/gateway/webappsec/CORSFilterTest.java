/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.apache.knox.gateway.webappsec;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletResponse;

import org.apache.knox.gateway.webappsec.filter.CORSFilter;
import org.apache.knox.test.mock.MockFilterConfig;
import org.apache.knox.test.mock.MockHttpServletRequest;
import org.apache.knox.test.mock.MockHttpServletResponse;
import org.junit.Assert;
import org.junit.Test;

public class CORSFilterTest {
  private static final String ALLOWED_ORIGIN = "https://app.example.com";
  private static final String OTHER_ORIGIN = "https://evil.example.org";

  @Test
  public void testRequestWithoutOriginPassesThrough() throws Exception {
    CORSFilter filter = createFilter(Collections.emptyMap());
    TestRequest request = new TestRequest("GET");
    TestResponse response = new TestResponse();
    TestFilterChain chain = new TestFilterChain();

    filter.doFilter(request, response, chain);

    Assert.assertTrue(chain.called);
    Assert.assertNull(response.getHeader("Access-Control-Allow-Origin"));
  }

  @Test
  public void testDefaultsAllowAnyOriginWithCredentials() throws Exception {
    CORSFilter filter = createFilter(Collections.emptyMap());
    TestRequest request = new TestRequest("GET").header("Origin", OTHER_ORIGIN);
    TestResponse response = new TestResponse();
    TestFilterChain chain = new TestFilterChain();

    filter.doFilter(request, response, chain);

    Assert.assertTrue(chain.called);
    Assert.assertEquals(OTHER_ORIGIN, response.getHeader("Access-Control-Allow-Origin"));
    Assert.assertEquals("true", response.getHeader("Access-Control-Allow-Credentials"));
    Assert.assertEquals("Origin", response.getHeader("Vary"));
  }

  @Test
  public void testAnyOriginWithoutCredentialsAllowsWildcard() throws Exception {
    CORSFilter filter = createFilter(Map.of("cors.supportscredentials", "false"));
    TestRequest request = new TestRequest("GET").header("Origin", OTHER_ORIGIN);
    TestResponse response = new TestResponse();

    filter.doFilter(request, response, new TestFilterChain());

    Assert.assertEquals("*", response.getHeader("Access-Control-Allow-Origin"));
    Assert.assertNull(response.getHeader("Access-Control-Allow-Credentials"));
  }

  @Test
  public void testActualRequestFromAllowedOrigin() throws Exception {
    CORSFilter filter = createFilter(Map.of(
        "cors.alloworigin", ALLOWED_ORIGIN + " https://other.example.com",
        "cors.exposedheaders", "X-Request-Id, X-Trace"));
    TestRequest request = new TestRequest("POST").header("Origin", ALLOWED_ORIGIN);
    TestResponse response = new TestResponse();
    TestFilterChain chain = new TestFilterChain();

    filter.doFilter(request, response, chain);

    Assert.assertTrue(chain.called);
    Assert.assertEquals(ALLOWED_ORIGIN, response.getHeader("Access-Control-Allow-Origin"));
    Assert.assertEquals("X-Request-Id, X-Trace", response.getHeader("Access-Control-Expose-Headers"));
  }

  @Test
  public void testActualRequestFromDisallowedOriginIsForbidden() throws Exception {
    CORSFilter filter = createFilter(Map.of("cors.alloworigin", ALLOWED_ORIGIN));
    TestRequest request = new TestRequest("GET").header("Origin", OTHER_ORIGIN);
    TestResponse response = new TestResponse();
    TestFilterChain chain = new TestFilterChain();

    filter.doFilter(request, response, chain);

    Assert.assertFalse(chain.called);
    Assert.assertEquals(HttpServletResponse.SC_FORBIDDEN, response.getStatus());
    Assert.assertTrue(response.body(), response.body().contains("CORS origin denied"));
    Assert.assertNull(response.getHeader("Access-Control-Allow-Origin"));
  }

  @Test
  public void testActualRequestWithUnsupportedMethodIsRejected() throws Exception {
    CORSFilter filter = createFilter(Map.of("cors.supportedmethods", "GET, HEAD"));
    TestRequest request = new TestRequest("DELETE").header("Origin", ALLOWED_ORIGIN);
    TestResponse response = new TestResponse();
    TestFilterChain chain = new TestFilterChain();

    filter.doFilter(request, response, chain);

    Assert.assertFalse(chain.called);
    Assert.assertEquals(HttpServletResponse.SC_METHOD_NOT_ALLOWED, response.getStatus());
  }

  @Test
  public void testPreflightFromAllowedOrigin() throws Exception {
    CORSFilter filter = createFilter(Map.of(
        "cors.alloworigin", ALLOWED_ORIGIN,
        "cors.supportedmethods", "GET, POST",
        "cors.supportedheaders", "Content-Type, Authorization",
        "cors.maxage", "600"));
    TestRequest request = preflight(ALLOWED_ORIGIN, "post", "content-type,Authorization");
    TestResponse response = new TestResponse();
    TestFilterChain chain = new TestFilterChain();

    filter.doFilter(request, response, chain);

    Assert.assertFalse("A preflight is answered by the filter", chain.called);
    Assert.assertEquals(HttpServletResponse.SC_OK, response.getStatus());
    Assert.assertEquals(ALLOWED_ORIGIN, response.getHeader("Access-Control-Allow-Origin"));
    Assert.assertEquals("true", response.getHeader("Access-Control-Allow-Credentials"));
    Assert.assertEquals("GET, POST", response.getHeader("Access-Control-Allow-Methods"));
    Assert.assertEquals("Content-Type, Authorization", response.getHeader("Access-Control-Allow-Headers"));
    Assert.assertEquals("600", response.getHeader("Access-Control-Max-Age"));
  }

  @Test
  public void testPreflightEchoesRequestedHeadersWhenAnyHeaderIsSupported() throws Exception {
    CORSFilter filter = createFilter(Collections.emptyMap());
    TestRequest request = preflight(ALLOWED_ORIGIN, "GET", "X-Custom-One, X-Custom-Two");
    TestResponse response = new TestResponse();

    filter.doFilter(request, response, new TestFilterChain());

    Assert.assertEquals("X-Custom-One, X-Custom-Two", response.getHeader("Access-Control-Allow-Headers"));
    Assert.assertNull("Max age is unspecified by default", response.getHeader("Access-Control-Max-Age"));
  }

  @Test
  public void testPreflightFromDisallowedOriginIsForbidden() throws Exception {
    CORSFilter filter = createFilter(Map.of("cors.alloworigin", ALLOWED_ORIGIN));
    TestResponse response = new TestResponse();

    filter.doFilter(preflight(OTHER_ORIGIN, "GET", null), response, new TestFilterChain());

    Assert.assertEquals(HttpServletResponse.SC_FORBIDDEN, response.getStatus());
    Assert.assertNull(response.getHeader("Access-Control-Allow-Origin"));
  }

  @Test
  public void testPreflightWithUnsupportedMethodIsRejected() throws Exception {
    CORSFilter filter = createFilter(Map.of("cors.supportedmethods", "GET"));
    TestResponse response = new TestResponse();

    filter.doFilter(preflight(ALLOWED_ORIGIN, "PUT", null), response, new TestFilterChain());

    Assert.assertEquals(HttpServletResponse.SC_METHOD_NOT_ALLOWED, response.getStatus());
  }

  @Test
  public void testPreflightWithUnsupportedHeaderIsForbidden() throws Exception {
    CORSFilter filter = createFilter(Map.of("cors.supportedheaders", "Content-Type"));
    TestResponse response = new TestResponse();

    filter.doFilter(preflight(ALLOWED_ORIGIN, "GET", "Content-Type, X-Other"), response, new TestFilterChain());

    Assert.assertEquals(HttpServletResponse.SC_FORBIDDEN, response.getStatus());
  }

  @Test
  public void testPreflightWithInvalidHeaderIsBadRequest() throws Exception {
    CORSFilter filter = createFilter(Collections.emptyMap());
    TestResponse response = new TestResponse();

    filter.doFilter(preflight(ALLOWED_ORIGIN, "GET", "Bad Header"), response, new TestFilterChain());

    Assert.assertEquals(HttpServletResponse.SC_BAD_REQUEST, response.getStatus());
  }

  @Test
  public void testSubdomainsAreAllowedOnlyWhenConfigured() throws Exception {
    TestRequest request = new TestRequest("GET").header("Origin", "https://ui.app.example.com");

    TestResponse response = new TestResponse();
    createFilter(Map.of("cors.alloworigin", ALLOWED_ORIGIN)).doFilter(request, response, new TestFilterChain());
    Assert.assertEquals(HttpServletResponse.SC_FORBIDDEN, response.getStatus());

    response = new TestResponse();
    TestFilterChain chain = new TestFilterChain();
    createFilter(Map.of("cors.alloworigin", ALLOWED_ORIGIN, "cors.allowsubdomains", "true"))
        .doFilter(request, response, chain);
    Assert.assertTrue(chain.called);
    Assert.assertEquals("https://ui.app.example.com", response.getHeader("Access-Control-Allow-Origin"));

    // A different scheme is not a subdomain origin
    response = new TestResponse();
    createFilter(Map.of("cors.alloworigin", ALLOWED_ORIGIN, "cors.allowsubdomains", "true"))
        .doFilter(new TestRequest("GET").header("Origin", "http://ui.app.example.com"), response, new TestFilterChain());
    Assert.assertEquals(HttpServletResponse.SC_FORBIDDEN, response.getStatus());
  }

  @Test
  public void testGenericRequestsAreForbiddenInStrictMode() throws Exception {
    CORSFilter filter = createFilter(Map.of("cors.allowgenerichttprequests", "false"));
    TestResponse response = new TestResponse();
    TestFilterChain chain = new TestFilterChain();

    filter.doFilter(new TestRequest("GET"), response, chain);

    Assert.assertFalse(chain.called);
    Assert.assertEquals(HttpServletResponse.SC_FORBIDDEN, response.getStatus());
    Assert.assertTrue(response.body(), response.body().contains("Generic HTTP requests not allowed"));
  }

  @Test
  public void testSameOriginRequestIsNotACorsRequest() throws Exception {
    CORSFilter filter = createFilter(Map.of("cors.alloworigin", ALLOWED_ORIGIN));
    TestRequest request = new TestRequest("GET")
        .header("Origin", "https://knox.example.com:8443")
        .header("Host", "knox.example.com:8443");
    TestResponse response = new TestResponse();
    TestFilterChain chain = new TestFilterChain();

    filter.doFilter(request, response, chain);

    Assert.assertTrue(chain.called);
    Assert.assertNull(response.getHeader("Access-Control-Allow-Origin"));
  }

  @Test
  public void testRequestTagging() throws Exception {
    CORSFilter filter = createFilter(Map.of("cors.tagrequests", "true"));

    TestRequest request = preflight(ALLOWED_ORIGIN, "GET", "Content-Type");
    filter.doFilter(request, new TestResponse(), new TestFilterChain());
    Assert.assertEquals(true, request.getAttribute("cors.isCorsRequest"));
    Assert.assertEquals(ALLOWED_ORIGIN, request.getAttribute("cors.origin"));
    Assert.assertEquals("preflight", request.getAttribute("cors.requestType"));
    Assert.assertEquals("Content-Type", request.getAttribute("cors.requestHeaders"));

    request = new TestRequest("GET");
    filter.doFilter(request, new TestResponse(), new TestFilterChain());
    Assert.assertEquals(false, request.getAttribute("cors.isCorsRequest"));
  }

  @Test
  public void testParameterNamesAreCaseInsensitive() throws Exception {
    CORSFilter filter = createFilter(Map.of("cors.allowOrigin", ALLOWED_ORIGIN));
    TestResponse response = new TestResponse();

    filter.doFilter(new TestRequest("GET").header("Origin", OTHER_ORIGIN), response, new TestFilterChain());

    Assert.assertEquals(HttpServletResponse.SC_FORBIDDEN, response.getStatus());
  }

  @Test
  public void testCorsHeadersSurviveResponseReset() throws Exception {
    CORSFilter filter = createFilter(Map.of("cors.alloworigin", ALLOWED_ORIGIN));
    TestResponse response = new TestResponse();
    FilterChain resettingChain = (req, res) -> {
      ((HttpServletResponse) res).setHeader("X-Backend", "value");
      res.reset();
    };

    filter.doFilter(new TestRequest("GET").header("Origin", ALLOWED_ORIGIN), response, resettingChain);

    Assert.assertEquals(ALLOWED_ORIGIN, response.getHeader("Access-Control-Allow-Origin"));
    Assert.assertNull(response.getHeader("X-Backend"));
  }

  @Test
  public void testInvalidConfigurationFailsInit() {
    assertInitFails(Map.of("cors.alloworigin", "not-an-origin"), "cors.allowOrigin");
    assertInitFails(Map.of("cors.maxage", "ten"), "cors.maxAge");
    assertInitFails(Map.of("cors.supportscredentials", "yes"), "cors.supportsCredentials");
    assertInitFails(Map.of("cors.exposedheaders", "Bad(Header)"), "cors.exposedHeaders");
  }

  private static void assertInitFails(Map<String, String> params, String property) {
    try {
      createFilter(params);
      Assert.fail("Expected init to fail for " + params);
    } catch (ServletException e) {
      Assert.assertTrue(e.getMessage(), e.getMessage().contains(property));
    }
  }

  private static CORSFilter createFilter(Map<String, String> params) throws ServletException {
    CORSFilter filter = new CORSFilter();
    filter.init(new TestFilterConfig(params));
    return filter;
  }

  private static TestRequest preflight(String origin, String method, String headers) {
    TestRequest request = new TestRequest("OPTIONS")
        .header("Origin", origin)
        .header("Access-Control-Request-Method", method);
    if (headers != null) {
      request.header("Access-Control-Request-Headers", headers);
    }
    return request;
  }

  public static class TestFilterConfig extends MockFilterConfig {
    private final Map<String, String> params;

    public TestFilterConfig(Map<String, String> params) {
      this.params = params;
    }

    @Override
    public String getInitParameter(String name) {
      return params.get(name);
    }

    @Override
    public Enumeration<String> getInitParameterNames() {
      return Collections.enumeration(params.keySet());
    }
  }

  public static class TestFilterChain implements FilterChain {
    public boolean called;

    @Override
    public void doFilter(ServletRequest request, ServletResponse response) {
      called = true;
    }
  }

  public static class TestRequest extends MockHttpServletRequest {
    private final Map<String, String> headers = new HashMap<>();
    private final Map<String, Object> attributes = new HashMap<>();

    public TestRequest(String method) {
      setMethod(method);
    }

    public TestRequest header(String name, String value) {
      headers.put(name.toLowerCase(Locale.ROOT), value);
      return this;
    }

    @Override
    public String getHeader(String name) {
      return headers.get(name.toLowerCase(Locale.ROOT));
    }

    @Override
    public String getScheme() {
      return "https";
    }

    @Override
    public Object getAttribute(String name) {
      return attributes.get(name);
    }

    @Override
    public void setAttribute(String name, Object value) {
      attributes.put(name, value);
    }
  }

  public static class TestResponse extends MockHttpServletResponse {
    private final Map<String, List<String>> headers = new LinkedHashMap<>();
    private final StringWriter body = new StringWriter();
    private int status = SC_OK;

    String body() {
      return body.toString();
    }

    @Override
    public void addHeader(String name, String value) {
      headers.computeIfAbsent(name, k -> new ArrayList<>()).add(value);
    }

    @Override
    public void setHeader(String name, String value) {
      headers.put(name, new ArrayList<>(List.of(value)));
    }

    @Override
    public boolean containsHeader(String name) {
      return headers.containsKey(name);
    }

    @Override
    public String getHeader(String name) {
      List<String> values = headers.get(name);
      return values == null ? null : values.get(0);
    }

    @Override
    public Collection<String> getHeaders(String name) {
      return headers.getOrDefault(name, Collections.emptyList());
    }

    @Override
    public Collection<String> getHeaderNames() {
      return new ArrayList<>(headers.keySet());
    }

    @Override
    public void setStatus(int status) {
      this.status = status;
    }

    @Override
    public int getStatus() {
      return status;
    }

    @Override
    public PrintWriter getWriter() {
      return new PrintWriter(body, true);
    }

    @Override
    public void reset() {
      headers.clear();
      status = SC_OK;
    }
  }
}
