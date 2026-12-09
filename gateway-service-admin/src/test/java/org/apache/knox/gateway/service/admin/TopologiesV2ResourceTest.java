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
import org.apache.commons.io.FileUtils;
import org.apache.knox.gateway.config.GatewayConfig;
import org.apache.knox.gateway.services.GatewayServices;
import org.apache.knox.gateway.services.ServiceType;
import org.apache.knox.gateway.services.topology.InvalidTopologyException;
import org.apache.knox.gateway.services.topology.TopologyContentDeployment;
import org.apache.knox.gateway.services.topology.TopologyDeploymentStatus;
import org.apache.knox.gateway.services.topology.TopologyService;
import org.apache.knox.gateway.topology.Topology;
import org.easymock.EasyMock;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class TopologiesV2ResourceTest {

  private static final String CONTENT = "<topology><!-- raw --></topology>";

  private TopologyService ts;
  private GatewayConfig config;
  private File tempDir;

  @Before
  public void setUp() throws Exception {
    ts = EasyMock.createMock(TopologyService.class);
    config = EasyMock.createNiceMock(GatewayConfig.class);
    EasyMock.expect(config.getReadOnlyOverrideTopologyNames()).andReturn(Collections.singletonList("manager")).anyTimes();
    tempDir = Files.createTempDirectory("topologies-v2").toFile();
  }

  @After
  public void tearDown() {
    FileUtils.deleteQuietly(tempDir);
  }

  @Test
  public void testPutCreatesTopologyAndReportsDeployment() throws Exception {
    expectTopologies();
    EasyMock.expect(ts.deployTopologyContent("sandbox", CONTENT))
        .andReturn(new TopologyContentDeployment(true, true, Collections.singletonList("warning")));
    EasyMock.expect(ts.getDeploymentStatus("sandbox")).andReturn(TopologyDeploymentStatus.deployed());

    Response response = resource().putTopology("sandbox", CONTENT);

    assertEquals(Response.Status.CREATED.getStatusCode(), response.getStatus());
    Map<String, Object> body = body(response);
    assertEquals("sandbox", body.get("name"));
    assertEquals(Boolean.TRUE, body.get("changed"));
    assertEquals(Collections.singletonList("warning"), body.get("warnings"));
    assertEquals("DEPLOYED", ((Map<?, ?>) body.get("deployment")).get("status"));
    EasyMock.verify(ts);
  }

  @Test
  public void testPutUnchangedReturnsOk() throws Exception {
    expectTopologies(topology("sandbox", false, null));
    EasyMock.expect(ts.deployTopologyContent("sandbox", CONTENT))
        .andReturn(new TopologyContentDeployment(false, false, Collections.emptyList()));
    EasyMock.expect(ts.getDeploymentStatus("sandbox")).andReturn(TopologyDeploymentStatus.unknown());

    Response response = resource().putTopology("sandbox", CONTENT);

    assertEquals(Response.Status.OK.getStatusCode(), response.getStatus());
    Map<String, Object> body = body(response);
    assertEquals(Boolean.FALSE, body.get("changed"));
    assertEquals("UNKNOWN", ((Map<?, ?>) body.get("deployment")).get("status"));
  }

  @Test
  public void testPutReportsFailedDeployment() throws Exception {
    expectTopologies();
    EasyMock.expect(ts.deployTopologyContent("sandbox", CONTENT))
        .andReturn(new TopologyContentDeployment(false, true, Collections.emptyList()));
    EasyMock.expect(ts.getDeploymentStatus("sandbox"))
        .andReturn(TopologyDeploymentStatus.failed("No providers found inside topology."));

    Response response = resource().putTopology("sandbox", CONTENT);

    assertEquals(422, response.getStatus());
    Map<?, ?> deployment = (Map<?, ?>) body(response).get("deployment");
    assertEquals("FAILED", deployment.get("status"));
    assertEquals("No providers found inside topology.", deployment.get("error"));
  }

  @Test
  public void testPutInvalidContentReturnsBadRequest() throws Exception {
    expectTopologies();
    EasyMock.expect(ts.deployTopologyContent("sandbox", CONTENT))
        .andThrow(new InvalidTopologyException(Arrays.asList("first", "second")));

    Response response = resource().putTopology("sandbox", CONTENT);

    assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), response.getStatus());
    assertEquals(Arrays.asList("first", "second"), body(response).get("errors"));
  }

  @Test
  public void testPutWriteFailureReturnsServerError() throws Exception {
    expectTopologies();
    EasyMock.expect(ts.deployTopologyContent("sandbox", CONTENT)).andThrow(new IOException("disk full"));

    Response response = resource().putTopology("sandbox", CONTENT);

    assertEquals(Response.Status.INTERNAL_SERVER_ERROR.getStatusCode(), response.getStatus());
  }

  @Test
  public void testPutRejectsInvalidNames() throws Exception {
    expectTopologies();
    TopologiesV2Resource resource = resource();

    for (String name : Arrays.asList("../evil", "bad name", "sandbox.xml", "SANDBOX.XML", "")) {
      assertEquals(name, Response.Status.BAD_REQUEST.getStatusCode(), resource.putTopology(name, CONTENT).getStatus());
    }
    EasyMock.verify(ts);
  }

  @Test
  public void testPutRefusesReadOnlyTopology() throws Exception {
    expectTopologies();

    Response response = resource().putTopology("manager", CONTENT);

    assertEquals(Response.Status.FORBIDDEN.getStatusCode(), response.getStatus());
    EasyMock.verify(ts);
  }

  @Test
  public void testPutRefusesAdminTopology() throws Exception {
    expectTopologies(topology("admin", false, null));

    Response response = resource().putTopology("admin", CONTENT);

    assertEquals(Response.Status.FORBIDDEN.getStatusCode(), response.getStatus());
    assertEquals(Collections.singletonList("Cannot overwrite read-only topology: admin"), body(response).get("errors"));
    EasyMock.verify(ts);
  }

  @Test
  public void testPutRefusesGeneratedTopology() throws Exception {
    expectTopologies(topology("generated", true, null));

    Response response = resource().putTopology("generated", CONTENT);

    assertEquals(Response.Status.CONFLICT.getStatusCode(), response.getStatus());
    EasyMock.verify(ts);
  }

  @Test
  public void testGetReturnsStoredContent() throws Exception {
    File file = new File(tempDir, "sandbox.xml");
    FileUtils.writeStringToFile(file, CONTENT, StandardCharsets.UTF_8);
    expectTopologies(topology("sandbox", false, file));

    Response response = resource().getTopology("sandbox");

    assertEquals(Response.Status.OK.getStatusCode(), response.getStatus());
    assertEquals(CONTENT, response.getEntity());
    assertEquals("application/xml", response.getMediaType().toString());
  }

  @Test
  public void testGetMissingTopologyReturnsNotFound() throws Exception {
    expectTopologies();

    assertEquals(Response.Status.NOT_FOUND.getStatusCode(), resource().getTopology("missing").getStatus());
  }

  @Test
  public void testDeleteTopology() throws Exception {
    Topology topology = topology("sandbox", false, null);
    expectTopologies(topology);
    ts.deleteTopology(topology);
    EasyMock.expectLastCall().once();

    Response response = resource().deleteTopology("sandbox");

    assertEquals(Response.Status.NO_CONTENT.getStatusCode(), response.getStatus());
    assertNull(response.getEntity());
    EasyMock.verify(ts);
  }

  @Test
  public void testDeleteMissingTopologyReturnsNotFound() throws Exception {
    expectTopologies();

    assertEquals(Response.Status.NOT_FOUND.getStatusCode(), resource().deleteTopology("missing").getStatus());
    EasyMock.verify(ts);
  }

  @Test
  public void testDeleteRefusesAdminAndReadOnlyTopologies() throws Exception {
    expectTopologies(topology("admin", false, null), topology("manager", false, null));
    TopologiesV2Resource resource = resource();

    assertEquals(Response.Status.FORBIDDEN.getStatusCode(), resource.deleteTopology("admin").getStatus());
    assertEquals(Response.Status.FORBIDDEN.getStatusCode(), resource.deleteTopology("manager").getStatus());
    EasyMock.verify(ts);
  }

  @Test
  public void testTopologyNameValidation() {
    assertTrue(TopologiesV2Resource.isValidTopologyName("my-topology_1.v2"));
    assertFalse(TopologiesV2Resource.isValidTopologyName("my-topology.xml"));
    assertFalse(TopologiesV2Resource.isValidTopologyName(".."));
    assertFalse(TopologiesV2Resource.isValidTopologyName(null));
  }

  private void expectTopologies(Topology... topologies) {
    Collection<Topology> all = Arrays.asList(topologies);
    EasyMock.expect(ts.getTopologies()).andReturn(all).anyTimes();
  }

  private static Topology topology(String name, boolean generated, File file) {
    Topology topology = new Topology();
    topology.setName(name);
    topology.setGenerated(generated);
    if (file != null) {
      topology.setUri(file.toURI());
    }
    return topology;
  }

  private TopologiesV2Resource resource() throws Exception {
    GatewayServices gs = EasyMock.createNiceMock(GatewayServices.class);
    EasyMock.expect(gs.getService(ServiceType.TOPOLOGY_SERVICE)).andReturn(ts).anyTimes();

    ServletContext context = EasyMock.createNiceMock(ServletContext.class);
    EasyMock.expect(context.getAttribute(GatewayServices.GATEWAY_SERVICES_ATTRIBUTE)).andReturn(gs).anyTimes();
    EasyMock.expect(context.getAttribute(GatewayConfig.GATEWAY_CONFIG_ATTRIBUTE)).andReturn(config).anyTimes();
    HttpServletRequest request = EasyMock.createNiceMock(HttpServletRequest.class);
    EasyMock.expect(request.getServletContext()).andReturn(context).anyTimes();
    EasyMock.replay(ts, gs, config, context, request);

    TopologiesV2Resource resource = new TopologiesV2Resource();
    Field field = TopologiesV2Resource.class.getDeclaredField("request");
    field.setAccessible(true);
    field.set(resource, request);
    return resource;
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> body(Response response) throws IOException {
    return new ObjectMapper().readValue((String) response.getEntity(), Map.class);
  }
}
