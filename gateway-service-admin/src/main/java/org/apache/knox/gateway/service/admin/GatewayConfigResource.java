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

import io.swagger.annotations.Api;
import io.swagger.annotations.ApiOperation;
import io.swagger.annotations.ApiParam;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.Response;
import org.apache.knox.gateway.config.GatewayConfig;
import org.apache.knox.gateway.i18n.GatewaySpiMessages;
import org.apache.knox.gateway.i18n.messages.MessagesFactory;
import org.apache.knox.gateway.util.JsonUtils;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static jakarta.ws.rs.core.MediaType.APPLICATION_JSON;

@Api(value = "gatewayconfig", description = "The Knox Admin API to query the effective gateway configuration.")
@Path("/api/v1")
public class GatewayConfigResource {

  private static final GatewaySpiMessages log = MessagesFactory.get(GatewaySpiMessages.class);

  @Context
  private HttpServletRequest request;

  @ApiOperation(value = "Get the queryable properties of the effective gateway configuration", response = String.class)
  @GET
  @Produces(APPLICATION_JSON)
  @Path("gatewayconfig")
  public Response getGatewayConfig(@ApiParam(value = "Property names to return; all queryable properties when omitted")
                                   @QueryParam("name") List<String> names) {
    final GatewayConfig config =
        (GatewayConfig) request.getServletContext().getAttribute(GatewayConfig.GATEWAY_CONFIG_ATTRIBUTE);
    if (config == null) {
      log.gatewayConfigNotAvailable();
      return Response.status(Response.Status.INTERNAL_SERVER_ERROR).build();
    }
    final Set<String> requested = parseNames(names);
    final Map<String, String> properties;
    try {
      properties = requested.isEmpty() && names != null && !names.isEmpty()
          ? Collections.emptyMap()
          : config.getQueryableConfigs(requested);
    } catch (RuntimeException e) {
      log.failedToQueryGatewayConfig(e);
      return Response.status(Response.Status.INTERNAL_SERVER_ERROR).build();
    }
    final String json = JsonUtils.renderAsJsonString(Collections.singletonMap("properties", properties), true);
    if (json == null) {
      return Response.status(Response.Status.INTERNAL_SERVER_ERROR).build();
    }
    return Response.ok(json, APPLICATION_JSON).build();
  }

  static Set<String> parseNames(List<String> names) {
    final Set<String> parsed = new LinkedHashSet<>();
    if (names != null) {
      for (String value : names) {
        if (value != null) {
          for (String name : value.split(",")) {
            final String trimmed = name.trim();
            if (!trimmed.isEmpty()) {
              parsed.add(trimmed);
            }
          }
        }
      }
    }
    return parsed;
  }
}
