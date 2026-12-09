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
package org.apache.knox.gateway.service.admin;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.ServletContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.core.Response;
import org.apache.knox.gateway.config.GatewayConfig;
import org.easymock.Capture;
import org.easymock.EasyMock;
import org.junit.Test;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class GatewayConfigResourceTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  private GatewayConfigResource resource(GatewayConfig config) throws Exception {
    final ServletContext context = EasyMock.createNiceMock(ServletContext.class);
    EasyMock.expect(context.getAttribute(GatewayConfig.GATEWAY_CONFIG_ATTRIBUTE)).andReturn(config).anyTimes();
    final HttpServletRequest request = EasyMock.createNiceMock(HttpServletRequest.class);
    EasyMock.expect(request.getServletContext()).andReturn(context).anyTimes();
    EasyMock.replay(context, request);
    final GatewayConfigResource resource = new GatewayConfigResource();
    final Field field = GatewayConfigResource.class.getDeclaredField("request");
    field.setAccessible(true);
    field.set(resource, request);
    return resource;
  }

  @SuppressWarnings("unchecked")
  private static Map<String, String> properties(Response response) throws Exception {
    final Map<String, Object> body = MAPPER.readValue((String) response.getEntity(), Map.class);
    return (Map<String, String>) body.get("properties");
  }

  @Test
  public void testNoNamesRequestsAllQueryable() throws Exception {
    final GatewayConfig config = EasyMock.createMock(GatewayConfig.class);
    final Capture<Collection<String>> requested = Capture.newInstance();
    EasyMock.expect(config.getQueryableConfigs(EasyMock.capture(requested)))
        .andReturn(Collections.singletonMap("gateway.ldap.port", "10389"));
    EasyMock.replay(config);

    final Response response = resource(config).getGatewayConfig(null);

    assertEquals(200, response.getStatus());
    assertTrue(requested.getValue().isEmpty());
    assertEquals(Collections.singletonMap("gateway.ldap.port", "10389"), properties(response));
    EasyMock.verify(config);
  }

  @Test
  public void testNamesAreSplitAndTrimmed() throws Exception {
    final GatewayConfig config = EasyMock.createMock(GatewayConfig.class);
    final Capture<Collection<String>> requested = Capture.newInstance();
    EasyMock.expect(config.getQueryableConfigs(EasyMock.capture(requested))).andReturn(Collections.emptyMap());
    EasyMock.replay(config);

    final Response response = resource(config)
        .getGatewayConfig(Arrays.asList(" gateway.ldap.port , gateway.port", "", "gateway.ldap.port,,gateway.ldap.base.dn"));

    assertEquals(200, response.getStatus());
    assertEquals(Arrays.asList("gateway.ldap.port", "gateway.port", "gateway.ldap.base.dn"),
        new ArrayList<>(requested.getValue()));
    assertTrue(properties(response).isEmpty());
    EasyMock.verify(config);
  }

  @Test
  public void testMissingConfigReturnsServerError() throws Exception {
    final List<String> names = Collections.singletonList("gateway.ldap.port");
    assertEquals(500, resource(null).getGatewayConfig(names).getStatus());
  }

  @Test
  public void testConfigFailureReturnsServerError() throws Exception {
    final GatewayConfig config = EasyMock.createMock(GatewayConfig.class);
    EasyMock.expect(config.getQueryableConfigs(EasyMock.anyObject()))
        .andThrow(new IllegalStateException("Variable substitution depth too large"));
    EasyMock.replay(config);

    assertEquals(500, resource(config).getGatewayConfig(null).getStatus());
    EasyMock.verify(config);
  }

  @Test
  public void testBlankNamesReturnNothing() throws Exception {
    final GatewayConfig config = EasyMock.createMock(GatewayConfig.class);
    EasyMock.replay(config);

    final Response response = resource(config).getGatewayConfig(Arrays.asList("", " , "));

    assertEquals(200, response.getStatus());
    assertTrue(properties(response).isEmpty());
    EasyMock.verify(config);
  }

  @Test
  public void testEmptyNameListRequestsAllQueryable() throws Exception {
    final GatewayConfig config = EasyMock.createMock(GatewayConfig.class);
    EasyMock.expect(config.getQueryableConfigs(EasyMock.anyObject()))
        .andReturn(Collections.singletonMap("gateway.ldap.port", "10389"));
    EasyMock.replay(config);

    final Response response = resource(config).getGatewayConfig(Collections.emptyList());

    assertEquals(Collections.singletonMap("gateway.ldap.port", "10389"), properties(response));
    EasyMock.verify(config);
  }
}
