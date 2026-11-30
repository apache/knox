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
package org.apache.knox.gateway.webappsec.deploy;


import java.util.Arrays;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import jakarta.servlet.Filter;
import jakarta.servlet.http.HttpServletResponse;

import org.apache.knox.gateway.deploy.DeploymentContext;
import org.apache.knox.gateway.descriptor.FilterDescriptor;
import org.apache.knox.gateway.descriptor.FilterParamDescriptor;
import org.apache.knox.gateway.descriptor.GatewayDescriptor;
import org.apache.knox.gateway.descriptor.ResourceDescriptor;
import org.apache.knox.gateway.descriptor.impl.ResourceDescriptorImpl;
import org.apache.knox.gateway.topology.Provider;
import org.apache.knox.gateway.topology.Service;
import org.apache.knox.gateway.topology.Topology;
import org.apache.knox.test.mock.MockFilterConfig;
import org.apache.knox.test.mock.MockHttpServletRequest;
import org.apache.knox.test.mock.MockHttpServletResponse;
import org.apache.knox.gateway.webappsec.CORSFilterTest;
import org.easymock.EasyMock;
import org.junit.Assert;
import org.junit.Test;

public class WebAppSecContributorTest {
  private static final String ROLE = "webappsec";
  private static final String NAME = "WebAppSec";
  private static final String CSRF_SUFFIX = "_CSRF";
  private static final String CORS_SUFFIX = "_CORS";
  private static final String XFRAME_OPTIONS_SUFFIX = "_XFRAMEOPTIONS";
  private static final String XCONTENT_TYPE_OPTIONS_SUFFIX = "_XCONTENTTYPEOPTIONS";
  private static final String XSS_PROTECTION_SUFFIX = "_XSSPROTECTION";
  private static final String STRICT_TRANSPORT_SUFFIX = "_STRICTTRANSPORT";
  private static final String RATE_LIMITING_SUFFIX = "_RATE.LIMITING";
  private static final String SECURITY_HEADER_SUFFIX = "_SECURITY.HEADER";
  private static final String CONTENT_SECURITY_POLICY = "Content-Security-Policy";

  private DeploymentContext mockContext;
  private Topology mockTopology;
  private Provider mockProvider;
  private Service mockService;
  private GatewayDescriptor mockDescriptor;
  private ResourceDescriptor resourceDescriptor;

  private void mockContributor(Map<String, String> providerParams) {
    mockContext = EasyMock.createNiceMock(DeploymentContext.class);
    mockTopology = EasyMock.createNiceMock(Topology.class);
    mockProvider = EasyMock.createNiceMock(Provider.class);
    mockService = EasyMock.createNiceMock(Service.class);
    mockDescriptor = EasyMock.createNiceMock(GatewayDescriptor.class);
    EasyMock.expect(mockContext.getTopology()).andReturn(mockTopology).anyTimes();
    EasyMock.expect(mockTopology.getProvider(ROLE, NAME)).andReturn(mockProvider).anyTimes();
    EasyMock.expect(mockProvider.isEnabled()).andReturn(true).anyTimes();
    EasyMock.expect(mockProvider.getParams()).andReturn(providerParams).anyTimes();
    EasyMock.replay(mockContext, mockTopology, mockProvider, mockService, mockDescriptor);
    resourceDescriptor = new ResourceDescriptorImpl(mockDescriptor);
  }

  @Test
  public void testRateLimiting() {
    Map<String, String> providerParams = new HashMap<>();
    providerParams.put("rate.limiting.enabled", "true");
    providerParams.put("rate.limiting.maxRequestsPerSec", "5");
    providerParams.put("rate.limiting.delayMs", "1000");
    providerParams.put("rate.limiting.maxWaitMs", "2000");
    providerParams.put("rate.limiting.throttledRequests", "10");
    providerParams.put("rate.limiting.throttleMs", "3000");
    providerParams.put("rate.limiting.maxRequestMs", "4000");
    providerParams.put("rate.limiting.maxIdleTrackerMs", "5000");
    providerParams.put("rate.limiting.insertHeaders", "true");
    providerParams.put("rate.limiting.trackSessions", "true");
    providerParams.put("rate.limiting.remotePort", "true");
    providerParams.put("rate.limiting.ipWhitelist", "1.0.0.0,2.0.0.0");
    providerParams.put("rate.limiting.managedAttr", "true");
    mockContributor(providerParams);

    WebAppSecContributor webAppSecContributor = new WebAppSecContributor();
    webAppSecContributor.initializeContribution(mockContext);
    webAppSecContributor.contributeFilter(mockContext, mockProvider, mockService, resourceDescriptor, null);

    Assert.assertEquals(1, resourceDescriptor.filters().size());
    FilterDescriptor filterDescriptor = resourceDescriptor.filters().get(0);
    Assert.assertTrue(filterDescriptor.name().equals(NAME + RATE_LIMITING_SUFFIX));
    Assert.assertEquals(providerParams.size(), filterDescriptor.params().size());
    for (FilterParamDescriptor filterParamDescriptor : filterDescriptor.params()) {
      Assert.assertEquals(filterParamDescriptor.value(), providerParams.get("rate.limiting." + filterParamDescriptor.name()));
    }
  }

  @Test
  public void testCORS() {
    Map<String, String> providerParams = new HashMap<>();
    providerParams.put("cors.enabled", "true");
    providerParams.put("cors.allowgenerichttprequests", "true");
    providerParams.put("cors.alloworigin", "origin1 origin2");
    providerParams.put("cors.allowsubdomains", "true");
    providerParams.put("cors.supportedmethods", "GET");
    providerParams.put("cors.supportedheaders", "supportheader");
    providerParams.put("cors.exposedheaders", "exposeheader");
    providerParams.put("cors.supportscredentials", "true");
    providerParams.put("cors.maxage", "5");
    providerParams.put("cors.tagrequests", "true");
    mockContributor(providerParams);

    WebAppSecContributor webAppSecContributor = new WebAppSecContributor();
    webAppSecContributor.initializeContribution(mockContext);
    webAppSecContributor.contributeFilter(mockContext, mockProvider, mockService, resourceDescriptor, null);

    Assert.assertEquals(1, resourceDescriptor.filters().size());
    FilterDescriptor filterDescriptor = resourceDescriptor.filters().get(0);
    Assert.assertTrue(filterDescriptor.name().equals(NAME + CORS_SUFFIX));
    Assert.assertEquals(providerParams.size(), filterDescriptor.params().size());
    for (FilterParamDescriptor filterParamDescriptor : filterDescriptor.params()) {
      Assert.assertEquals(filterParamDescriptor.value(), providerParams.get(filterParamDescriptor.name()));
    }
  }

  /*
   * Loads, instantiates and runs the contributed CORS filter the way GatewayFilter does,
   * so a filter that does not implement jakarta.servlet.Filter fails the build.
   */
  @Test
  public void testContributedCORSFilterServesRequests() throws Exception {
    Map<String, String> providerParams = new HashMap<>();
    providerParams.put("cors.enabled", "true");
    providerParams.put("cors.allowOrigin", "https://app.example.com");
    providerParams.put("cors.supportedMethods", "GET, POST");
    providerParams.put("cors.maxAge", "600");
    mockContributor(providerParams);

    WebAppSecContributor webAppSecContributor = new WebAppSecContributor();
    webAppSecContributor.initializeContribution(mockContext);
    webAppSecContributor.contributeFilter(mockContext, mockProvider, mockService, resourceDescriptor, null);

    FilterDescriptor filterDescriptor = resourceDescriptor.filters().get(0);
    Map<String, String> filterParams = new HashMap<>();
    for (FilterParamDescriptor filterParamDescriptor : filterDescriptor.params()) {
      filterParams.put(filterParamDescriptor.name(), filterParamDescriptor.value());
    }
    Class<?> filterClass = Thread.currentThread().getContextClassLoader().loadClass(filterDescriptor.impl());
    Filter filter = (Filter) filterClass.getDeclaredConstructor().newInstance();
    filter.init(new CORSFilterTest.TestFilterConfig(filterParams));

    CORSFilterTest.TestRequest request = new CORSFilterTest.TestRequest("GET");
    CORSFilterTest.TestResponse response = new CORSFilterTest.TestResponse();
    CORSFilterTest.TestFilterChain chain = new CORSFilterTest.TestFilterChain();
    filter.doFilter(request, response, chain);
    Assert.assertTrue("A request without Origin must reach the service", chain.called);

    request = new CORSFilterTest.TestRequest("OPTIONS")
        .header("Origin", "https://app.example.com")
        .header("Access-Control-Request-Method", "POST");
    response = new CORSFilterTest.TestResponse();
    filter.doFilter(request, response, new CORSFilterTest.TestFilterChain());
    Assert.assertEquals("https://app.example.com", response.getHeader("Access-Control-Allow-Origin"));
    Assert.assertEquals("GET, POST", response.getHeader("Access-Control-Allow-Methods"));
    Assert.assertEquals("600", response.getHeader("Access-Control-Max-Age"));

    request = new CORSFilterTest.TestRequest("GET").header("Origin", "https://evil.example.org");
    response = new CORSFilterTest.TestResponse();
    filter.doFilter(request, response, new CORSFilterTest.TestFilterChain());
    Assert.assertEquals(HttpServletResponse.SC_FORBIDDEN, response.getStatus());
  }

  @Test
  public void testCRSF() {
    Map<String, String> providerParams = new HashMap<>();
    providerParams.put("csrf.enabled", "true");
    providerParams.put("csrf.customheader", "X-XSRF");
    providerParams.put("csrf.methodstoignore", "GET,POST");
    mockContributor(providerParams);

    WebAppSecContributor webAppSecContributor = new WebAppSecContributor();
    webAppSecContributor.initializeContribution(mockContext);
    webAppSecContributor.contributeFilter(mockContext, mockProvider, mockService, resourceDescriptor, null);

    Assert.assertEquals(1, resourceDescriptor.filters().size());
    FilterDescriptor filterDescriptor = resourceDescriptor.filters().get(0);
    Assert.assertTrue(filterDescriptor.name().equals(NAME + CSRF_SUFFIX));
    Assert.assertEquals(providerParams.size(), filterDescriptor.params().size());
    for (FilterParamDescriptor filterParamDescriptor : filterDescriptor.params()) {
      Assert.assertEquals(filterParamDescriptor.value(), providerParams.get(filterParamDescriptor.name()));
    }
  }

  @Test
  public void testXFrame() {
    Map<String, String> providerParams = new HashMap<>();
    providerParams.put("xframe.options.enabled", "true");
    providerParams.put("xframe.options.value", "SAMEORIGIN");
    mockContributor(providerParams);

    WebAppSecContributor webAppSecContributor = new WebAppSecContributor();
    webAppSecContributor.initializeContribution(mockContext);
    webAppSecContributor.contributeFilter(mockContext, mockProvider, mockService, resourceDescriptor, null);

    Assert.assertEquals(1, resourceDescriptor.filters().size());
    FilterDescriptor filterDescriptor = resourceDescriptor.filters().get(0);
    Assert.assertTrue(filterDescriptor.name().equals(NAME + XFRAME_OPTIONS_SUFFIX));
    Assert.assertEquals(providerParams.size(), filterDescriptor.params().size());
    for (FilterParamDescriptor filterParamDescriptor : filterDescriptor.params()) {
      Assert.assertEquals(filterParamDescriptor.value(), providerParams.get(filterParamDescriptor.name()));
    }
  }

  @Test
  public void testXContent() {
    Map<String, String> providerParams = new HashMap<>();
    providerParams.put("xcontent-type.options.enabled", "true");
    providerParams.put("xcontent-type.options", "nosniff");
    mockContributor(providerParams);

    WebAppSecContributor webAppSecContributor = new WebAppSecContributor();
    webAppSecContributor.initializeContribution(mockContext);
    webAppSecContributor.contributeFilter(mockContext, mockProvider, mockService, resourceDescriptor, null);

    Assert.assertEquals(1, resourceDescriptor.filters().size());
    FilterDescriptor filterDescriptor = resourceDescriptor.filters().get(0);
    Assert.assertTrue(filterDescriptor.name().equals(NAME + XCONTENT_TYPE_OPTIONS_SUFFIX));
    Assert.assertEquals(providerParams.size(), filterDescriptor.params().size());
    for (FilterParamDescriptor filterParamDescriptor : filterDescriptor.params()) {
      Assert.assertEquals(filterParamDescriptor.value(), providerParams.get(filterParamDescriptor.name()));
    }
  }

  @Test
  public void testXSSProtection() {
    Map<String, String> providerParams = new HashMap<>();
    providerParams.put("xss.protection.enabled", "true");
    mockContributor(providerParams);

    WebAppSecContributor webAppSecContributor = new WebAppSecContributor();
    webAppSecContributor.initializeContribution(mockContext);
    webAppSecContributor.contributeFilter(mockContext, mockProvider, mockService, resourceDescriptor, null);

    Assert.assertEquals(1, resourceDescriptor.filters().size());
    FilterDescriptor filterDescriptor = resourceDescriptor.filters().get(0);
    Assert.assertTrue(filterDescriptor.name().equals(NAME + XSS_PROTECTION_SUFFIX));
    Assert.assertEquals(providerParams.size(), filterDescriptor.params().size());
    for (FilterParamDescriptor filterParamDescriptor : filterDescriptor.params()) {
      Assert.assertEquals(filterParamDescriptor.value(), providerParams.get(filterParamDescriptor.name()));
    }
  }

  @Test
  public void testStrictTransportSecurity() {
    Map<String, String> providerParams = new HashMap<>();
    providerParams.put("strict.transport.enabled", "true");
    providerParams.put("strict.transport", "max-age=30000");
    mockContributor(providerParams);

    WebAppSecContributor webAppSecContributor = new WebAppSecContributor();
    webAppSecContributor.initializeContribution(mockContext);
    webAppSecContributor.contributeFilter(mockContext, mockProvider, mockService, resourceDescriptor, null);

    Assert.assertEquals(1, resourceDescriptor.filters().size());
    FilterDescriptor filterDescriptor = resourceDescriptor.filters().get(0);
    Assert.assertTrue(filterDescriptor.name().equals(NAME + STRICT_TRANSPORT_SUFFIX));
    Assert.assertEquals(providerParams.size(), filterDescriptor.params().size());
    for (FilterParamDescriptor filterParamDescriptor : filterDescriptor.params()) {
      Assert.assertEquals(filterParamDescriptor.value(), providerParams.get(filterParamDescriptor.name()));
    }
  }

  @Test
  public void testAllFiltersAdded() {
    Map<String, String> providerParams = new HashMap<>();
    providerParams.put("rate.limiting.enabled", "true");
    providerParams.put("cors.enabled", "true");
    providerParams.put("csrf.enabled", "true");
    providerParams.put("xframe.options.enabled", "true");
    providerParams.put("xcontent-type.options.enabled", "true");
    providerParams.put("xss.protection.enabled", "true");
    providerParams.put("strict.transport.enabled", "true");
    providerParams.put("security.header.enabled", "true");
    mockContributor(providerParams);

    WebAppSecContributor webAppSecContributor = new WebAppSecContributor();
    webAppSecContributor.initializeContribution(mockContext);
    webAppSecContributor.contributeFilter(mockContext, mockProvider, mockService, resourceDescriptor, null);

    List<String> filterNames = Arrays.asList(NAME + RATE_LIMITING_SUFFIX, NAME + CORS_SUFFIX,
            NAME + CSRF_SUFFIX, NAME + XFRAME_OPTIONS_SUFFIX, NAME + XCONTENT_TYPE_OPTIONS_SUFFIX, NAME + XSS_PROTECTION_SUFFIX, NAME + STRICT_TRANSPORT_SUFFIX,
            NAME + SECURITY_HEADER_SUFFIX);

    Assert.assertEquals(filterNames.size(), resourceDescriptor.filters().size());

    for (FilterDescriptor filterDescriptor : resourceDescriptor.filters()) {
      Assert.assertTrue(filterNames.contains(filterDescriptor.name()));
    }
  }

  @Test
  public void testContributedXFrameOptionsFilterUsesConfiguredValue() throws Exception {
    Map<String, String> providerParams = new HashMap<>();
    providerParams.put("xframe.options.enabled", "true");
    providerParams.put("xframe.options.value", "SAMEORIGIN");

    Map<String, String> headers = runContributedFilter(providerParams, NAME + XFRAME_OPTIONS_SUFFIX);
    Assert.assertEquals("SAMEORIGIN", headers.get("X-Frame-Options"));
  }

  @Test
  public void testContributedXFrameOptionsFilterDefaultValue() throws Exception {
    Map<String, String> providerParams = new HashMap<>();
    providerParams.put("xframe.options.enabled", "true");

    Map<String, String> headers = runContributedFilter(providerParams, NAME + XFRAME_OPTIONS_SUFFIX);
    Assert.assertEquals("DENY", headers.get("X-Frame-Options"));
  }

  @Test
  public void testSecurityHeader() throws Exception {
    Map<String, String> providerParams = new HashMap<>();
    providerParams.put("security.header.enabled", "true");
    providerParams.put("security.header." + CONTENT_SECURITY_POLICY, "default-src 'self'");

    Map<String, String> headers = runContributedFilter(providerParams, NAME + SECURITY_HEADER_SUFFIX);
    Assert.assertEquals(Collections.singletonMap(CONTENT_SECURITY_POLICY, "default-src 'self'"), headers);
  }

  @Test
  public void testSecurityHeaderLegacyEnabledParam() throws Exception {
    Map<String, String> providerParams = new HashMap<>();
    providerParams.put("security.header..enabled", "true");
    providerParams.put("security.header." + CONTENT_SECURITY_POLICY, "default-src 'self'");

    Map<String, String> headers = runContributedFilter(providerParams, NAME + SECURITY_HEADER_SUFFIX);
    Assert.assertEquals(Collections.singletonMap(CONTENT_SECURITY_POLICY, "default-src 'self'"), headers);
  }

  @Test
  public void testSecurityHeaderDisabled() {
    Map<String, String> providerParams = new HashMap<>();
    providerParams.put("security.header.enabled", "false");
    providerParams.put("security.header." + CONTENT_SECURITY_POLICY, "default-src 'self'");
    mockContributor(providerParams);

    WebAppSecContributor webAppSecContributor = new WebAppSecContributor();
    webAppSecContributor.initializeContribution(mockContext);
    webAppSecContributor.contributeFilter(mockContext, mockProvider, mockService, resourceDescriptor, null);

    Assert.assertTrue(resourceDescriptor.filters().isEmpty());
  }

  /*
   * Contributes the filters for the given provider params, then loads, initializes and runs
   * the named one the way GatewayFilter does. Returns the response headers it set.
   */
  private Map<String, String> runContributedFilter(Map<String, String> providerParams, String filterName)
      throws Exception {
    mockContributor(providerParams);
    WebAppSecContributor webAppSecContributor = new WebAppSecContributor();
    webAppSecContributor.initializeContribution(mockContext);
    webAppSecContributor.contributeFilter(mockContext, mockProvider, mockService, resourceDescriptor, null);

    Assert.assertEquals(1, resourceDescriptor.filters().size());
    FilterDescriptor filterDescriptor = resourceDescriptor.filters().get(0);
    Assert.assertEquals(filterName, filterDescriptor.name());

    Map<String, String> initParams = new HashMap<>();
    for (FilterParamDescriptor param : filterDescriptor.params()) {
      initParams.put(param.name(), param.value());
    }
    Filter filter = (Filter) Thread.currentThread().getContextClassLoader()
        .loadClass(filterDescriptor.impl()).getDeclaredConstructor().newInstance();
    filter.init(new MockFilterConfig() {
      @Override
      public String getInitParameter(String name) {
        return initParams.get(name);
      }

      @Override
      public Enumeration<String> getInitParameterNames() {
        return Collections.enumeration(initParams.keySet());
      }
    });

    Map<String, String> headers = new LinkedHashMap<>();
    MockHttpServletResponse response = new MockHttpServletResponse() {
      @Override
      public void setHeader(String name, String value) {
        headers.put(name, value);
      }

      @Override
      public void addHeader(String name, String value) {
        headers.put(name, value);
      }
    };
    filter.doFilter(new MockHttpServletRequest(), response, (req, res) -> { });
    return headers;
  }
}
