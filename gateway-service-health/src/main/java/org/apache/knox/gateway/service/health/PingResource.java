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

import org.apache.knox.gateway.i18n.messages.MessagesFactory;
import org.apache.knox.gateway.services.GatewayServices;
import org.apache.knox.gateway.services.ServiceType;
import org.apache.knox.gateway.services.topology.TopologyDeploymentStatus;
import org.apache.knox.gateway.services.topology.impl.GatewayStatusService;

import jakarta.servlet.ServletContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.Response;
import java.io.IOException;
import java.io.PrintWriter;
import java.util.Locale;
import java.util.regex.Pattern;

import static jakarta.ws.rs.core.MediaType.APPLICATION_JSON;
import static jakarta.ws.rs.core.MediaType.TEXT_PLAIN;


@Path(PingResource.RESOURCE_PATH)
public class PingResource {
  static final String VERSION_TAG = "v1";
  static final String RESOURCE_PATH = "/" + VERSION_TAG;
  public static final String OK = "OK";
  public static final String PENDING = "PENDING";
  public static final String FAILED = "FAILED";
  static final String INVALID_TOPOLOGY_NAME = "Invalid topology name";
  private static final Pattern TOPOLOGY_NAME = Pattern.compile("^[A-Za-z0-9._-]{1,255}$");
  private static HealthServiceMessages log = MessagesFactory.get(HealthServiceMessages.class);
  private static final String CONTENT_TYPE = "text/plain";
  private static final String CACHE_CONTROL = "Cache-Control";
  private static final String NO_CACHE = "must-revalidate,no-cache,no-store";

  @Context
  HttpServletRequest request;

  @Context
  private HttpServletResponse response;

  @Context
  ServletContext context;

  @GET
  @Produces({APPLICATION_JSON, TEXT_PLAIN})
  @Path("ping")
  public Response doGet() {
    return getPingResponse();
  }

  @POST
  @Produces({APPLICATION_JSON, TEXT_PLAIN})
  @Path("ping")
  public Response doPost() {
    return getPingResponse();
  }

  private Response getPingResponse() {
    response.setStatus(HttpServletResponse.SC_OK);
    response.setHeader(CACHE_CONTROL, NO_CACHE);
    response.setContentType(CONTENT_TYPE);
    try (PrintWriter writer = response.getWriter()) {
      writer.println(getPingContent());
    } catch (IOException ioe) {
      log.logException("ping", ioe);
      return Response.serverError().entity(String.format(Locale.ROOT, "Failed to reply correctly due to : %s ", ioe)).build();
    }
    return Response.ok().build();
  }

  String getPingContent() {
    return OK;
  }

  @GET
  @Produces({TEXT_PLAIN})
  @Path("gateway-status")
  public Response status() {
    response.setStatus(HttpServletResponse.SC_OK);
    response.setHeader(CACHE_CONTROL, NO_CACHE);
    response.setContentType(CONTENT_TYPE);
    GatewayStatusService statusService = getStatusService();
    try (PrintWriter writer = response.getWriter()) {
      writer.println(statusService.status() ? OK : PENDING);
    } catch (IOException e) {
      log.logException("status", e);
      return Response.serverError().entity(String.format(Locale.ROOT, "Failed to reply correctly due to : %s ", e)).build();
    }
    return Response.ok().build();
  }

  @GET
  @Produces({TEXT_PLAIN})
  @Path("gateway-status/{topology}")
  public Response topologyStatus(@PathParam("topology") String topology) {
    if (topology == null || !TOPOLOGY_NAME.matcher(topology).matches()) {
      return textResponse(Response.Status.BAD_REQUEST, INVALID_TOPOLOGY_NAME);
    }
    final GatewayStatusService statusService = getStatusService();
    if (statusService == null) {
      return textResponse(Response.Status.SERVICE_UNAVAILABLE, PENDING);
    }
    final TopologyDeploymentStatus status = statusService.getDeploymentStatus(topology);
    switch (status.getState()) {
      case DEPLOYED:
        return textResponse(Response.Status.OK, OK);
      case FAILED:
        return textResponse(Response.Status.SERVICE_UNAVAILABLE, FAILED);
      default:
        return textResponse(Response.Status.SERVICE_UNAVAILABLE, PENDING);
    }
  }

  private static Response textResponse(Response.Status status, String body) {
    return Response.status(status)
        .entity(body)
        .type(TEXT_PLAIN)
        .header(CACHE_CONTROL, NO_CACHE)
        .build();
  }

  private GatewayStatusService getStatusService() {
    final GatewayServices services = (GatewayServices) request.getServletContext()
        .getAttribute(GatewayServices.GATEWAY_SERVICES_ATTRIBUTE);
    return services == null ? null : services.getService(ServiceType.GATEWAY_STATUS_SERVICE);
  }
}
