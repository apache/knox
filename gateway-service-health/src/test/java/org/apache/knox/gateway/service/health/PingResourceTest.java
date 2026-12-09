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
package org.apache.knox.gateway.service.health;

import jakarta.servlet.ServletContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.core.Response;
import org.apache.knox.gateway.services.GatewayServices;
import org.apache.knox.gateway.services.ServiceType;
import org.apache.knox.gateway.services.topology.TopologyDeploymentStatus;
import org.apache.knox.gateway.services.topology.impl.GatewayStatusService;
import org.easymock.EasyMock;
import org.junit.Assert;
import org.junit.Test;

public class PingResourceTest {
  private static final String TOPOLOGY = "sandbox";

  @Test
  public void testPingCdoGetontent() {
    PingResource pr = new PingResource();
    Assert.assertEquals(pr.getPingContent(), pr.OK);
  }

  @Test
  public void testTopologyStatusDeployed() {
    final Response response = resourceWith(TopologyDeploymentStatus.deployed()).topologyStatus(TOPOLOGY);
    assertResponse(response, 200, PingResource.OK);
  }

  @Test
  public void testTopologyStatusUnknown() {
    final Response response = resourceWith(TopologyDeploymentStatus.unknown()).topologyStatus(TOPOLOGY);
    assertResponse(response, 503, PingResource.PENDING);
  }

  @Test
  public void testTopologyStatusFailedDoesNotLeakCause() {
    final Response response = resourceWith(TopologyDeploymentStatus.failed("secret cause")).topologyStatus(TOPOLOGY);
    assertResponse(response, 503, PingResource.FAILED);
    Assert.assertFalse(String.valueOf(response.getEntity()).contains("secret"));
  }

  @Test
  public void testTopologyStatusWithoutStatusServiceIsPending() {
    final GatewayServices services = EasyMock.createNiceMock(GatewayServices.class);
    EasyMock.expect(services.getService(ServiceType.GATEWAY_STATUS_SERVICE)).andReturn(null).anyTimes();
    assertResponse(resourceWithServices(services).topologyStatus(TOPOLOGY), 503, PingResource.PENDING);
  }

  @Test
  public void testTopologyStatusWithoutGatewayServicesIsPending() {
    assertResponse(resourceWithServices(null).topologyStatus(TOPOLOGY), 503, PingResource.PENDING);
  }

  @Test
  public void testTopologyStatusInvalidNames() {
    final PingResource resource = new PingResource();
    final StringBuilder tooLong = new StringBuilder();
    for (int i = 0; i < 256; i++) {
      tooLong.append('a');
    }
    for (String name : new String[]{null, "", "a/b", "..%2f", "a b", "<script>", tooLong.toString()}) {
      assertResponse(resource.topologyStatus(name), 400, PingResource.INVALID_TOPOLOGY_NAME);
    }
  }

  private static PingResource resourceWith(TopologyDeploymentStatus status) {
    final GatewayStatusService statusService = EasyMock.createNiceMock(GatewayStatusService.class);
    EasyMock.expect(statusService.getDeploymentStatus(TOPOLOGY)).andReturn(status).anyTimes();
    final GatewayServices services = EasyMock.createNiceMock(GatewayServices.class);
    EasyMock.expect(services.getService(ServiceType.GATEWAY_STATUS_SERVICE)).andReturn(statusService).anyTimes();
    EasyMock.replay(statusService);
    return resourceWithServices(services);
  }

  private static PingResource resourceWithServices(GatewayServices services) {
    final ServletContext context = EasyMock.createNiceMock(ServletContext.class);
    EasyMock.expect(context.getAttribute(GatewayServices.GATEWAY_SERVICES_ATTRIBUTE)).andReturn(services).anyTimes();
    final HttpServletRequest request = EasyMock.createNiceMock(HttpServletRequest.class);
    EasyMock.expect(request.getServletContext()).andReturn(context).anyTimes();
    if (services != null) {
      EasyMock.replay(services);
    }
    EasyMock.replay(context, request);

    final PingResource resource = new PingResource();
    resource.request = request;
    return resource;
  }

  private static void assertResponse(Response response, int status, String body) {
    Assert.assertEquals(status, response.getStatus());
    Assert.assertEquals(body + System.lineSeparator(), response.getEntity());
    Assert.assertEquals("text/plain;charset=iso-8859-1", response.getHeaderString("Content-Type"));
    Assert.assertEquals("must-revalidate,no-cache,no-store", response.getHeaderString("Cache-Control"));
  }
}
