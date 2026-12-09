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

import io.swagger.annotations.Api;
import io.swagger.annotations.ApiOperation;

import org.apache.commons.io.FileUtils;
import org.apache.knox.gateway.i18n.GatewaySpiMessages;
import org.apache.knox.gateway.i18n.messages.MessagesFactory;
import org.apache.knox.gateway.services.topology.InvalidTopologyException;
import org.apache.knox.gateway.services.topology.TopologyContentDeployment;
import org.apache.knox.gateway.services.topology.TopologyDeploymentStatus;
import org.apache.knox.gateway.services.topology.TopologyService;
import org.apache.knox.gateway.topology.Topology;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.Response;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static jakarta.ws.rs.core.MediaType.APPLICATION_JSON;
import static jakarta.ws.rs.core.MediaType.APPLICATION_XML;
import static jakarta.ws.rs.core.MediaType.TEXT_XML;
import static org.apache.knox.gateway.service.admin.TopologyResourceSupport.findTopology;
import static org.apache.knox.gateway.service.admin.TopologyResourceSupport.getTopologyService;
import static org.apache.knox.gateway.service.admin.TopologyResourceSupport.isReadOnlyTopology;

@Api(value = "topology-v2", description = "The Knox Admin API to manage topologies as raw XML.")
@Path("/api/v2")
public class TopologiesV2Resource {

  private static final String SINGLE_TOPOLOGY_API_PATH = "topologies/{name}";
  private static final String XML_EXT = ".xml";
  private static final int UNPROCESSABLE_ENTITY = 422;

  private static final GatewaySpiMessages log = MessagesFactory.get(GatewaySpiMessages.class);
  private static final ObjectMapper MAPPER = new ObjectMapper();

  @Context
  private HttpServletRequest request;

  @ApiOperation(value = "Get the stored XML of a topology", response = String.class)
  @GET
  @Produces({APPLICATION_XML, APPLICATION_JSON})
  @Path(SINGLE_TOPOLOGY_API_PATH)
  public Response getTopology(@PathParam("name") String name) {
    if (!isValidTopologyName(name)) {
      return errors(Response.Status.BAD_REQUEST, "Invalid topology name: " + name);
    }
    final Topology topology = findTopology(getTopologyService(request), name);
    if (topology == null || topology.getUri() == null) {
      return errors(Response.Status.NOT_FOUND, "Topology not found: " + name);
    }
    final File file = new File(topology.getUri());
    try {
      return Response.ok(FileUtils.readFileToString(file, StandardCharsets.UTF_8), APPLICATION_XML).build();
    } catch (IOException e) {
      log.failedToReadConfigurationFile(file.getAbsolutePath(), e);
      return errors(Response.Status.INTERNAL_SERVER_ERROR, "Failed to read topology: " + name);
    }
  }

  @ApiOperation(value = "Create or replace a topology with the given XML, stored exactly as sent", response = String.class)
  @PUT
  @Consumes({APPLICATION_XML, TEXT_XML})
  @Produces({APPLICATION_JSON})
  @Path(SINGLE_TOPOLOGY_API_PATH)
  public Response putTopology(@PathParam("name") String name, String content) {
    if (!isValidTopologyName(name)) {
      log.invalidResourceName(name);
      return errors(Response.Status.BAD_REQUEST, "Invalid topology name: " + name);
    }
    if (isReadOnlyTopology(request, name)) {
      log.disallowedOverwritingReadOnlyTopology(name);
      return errors(Response.Status.FORBIDDEN, "Cannot overwrite read-only topology: " + name);
    }

    final TopologyService ts = getTopologyService(request);
    final Topology existing = findTopology(ts, name);
    if (existing != null && existing.isGenerated()) {
      log.disallowedOverwritingGeneratedTopology(name);
      return errors(Response.Status.CONFLICT, "Cannot overwrite topology generated from a descriptor: " + name);
    }

    final TopologyContentDeployment deployment;
    try {
      deployment = ts.deployTopologyContent(name, content);
    } catch (InvalidTopologyException e) {
      return errors(Response.Status.BAD_REQUEST, e.getErrors());
    } catch (IOException e) {
      return errors(Response.Status.INTERNAL_SERVER_ERROR, "Failed to write topology: " + name);
    }

    final Map<String, Object> body = new LinkedHashMap<>();
    body.put("name", name);
    body.put("changed", deployment.isChanged());
    body.put("warnings", deployment.getWarnings());
    final TopologyDeploymentStatus status = ts.getDeploymentStatus(name);
    body.put("deployment", deploymentStatus(status));
    if (status.getState() == TopologyDeploymentStatus.State.FAILED) {
      return json(UNPROCESSABLE_ENTITY, body);
    }
    return json(deployment.isCreated() ? Response.Status.CREATED : Response.Status.OK, body);
  }

  @ApiOperation(value = "Delete a topology")
  @DELETE
  @Produces({APPLICATION_JSON})
  @Path(SINGLE_TOPOLOGY_API_PATH)
  public Response deleteTopology(@PathParam("name") String name) {
    if (!isValidTopologyName(name)) {
      log.invalidResourceName(name);
      return errors(Response.Status.BAD_REQUEST, "Invalid topology name: " + name);
    }
    if (isReadOnlyTopology(request, name)) {
      return errors(Response.Status.FORBIDDEN, "Cannot delete read-only topology: " + name);
    }
    final TopologyService ts = getTopologyService(request);
    final Topology topology = findTopology(ts, name);
    if (topology == null) {
      return errors(Response.Status.NOT_FOUND, "Topology not found: " + name);
    }
    ts.deleteTopology(topology);
    return Response.noContent().build();
  }

  static boolean isValidTopologyName(String name) {
    return TopologiesResource.isValidResourceName(name) && !name.toLowerCase(Locale.ROOT).endsWith(XML_EXT);
  }

  private static Map<String, Object> deploymentStatus(TopologyDeploymentStatus status) {
    final Map<String, Object> result = new LinkedHashMap<>();
    result.put("status", status.getState().name());
    if (status.getError() != null) {
      result.put("error", status.getError());
    }
    return result;
  }

  private static Response errors(Response.Status status, String error) {
    return errors(status, Collections.singletonList(error));
  }

  private static Response errors(Response.Status status, List<String> errors) {
    return json(status, Collections.singletonMap("errors", errors));
  }

  private static Response json(Response.Status status, Map<String, ?> body) {
    return json(status.getStatusCode(), body);
  }

  private static Response json(int status, Map<String, ?> body) {
    try {
      return Response.status(status).type(APPLICATION_JSON).entity(MAPPER.writeValueAsString(body)).build();
    } catch (IOException e) {
      return Response.status(Response.Status.INTERNAL_SERVER_ERROR).build();
    }
  }
}
