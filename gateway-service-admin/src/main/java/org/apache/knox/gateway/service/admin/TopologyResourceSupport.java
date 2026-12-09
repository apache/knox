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

import org.apache.commons.io.FilenameUtils;
import org.apache.knox.gateway.config.GatewayConfig;
import org.apache.knox.gateway.services.GatewayServices;
import org.apache.knox.gateway.services.ServiceType;
import org.apache.knox.gateway.services.topology.TopologyService;
import org.apache.knox.gateway.topology.Topology;

import jakarta.servlet.http.HttpServletRequest;

final class TopologyResourceSupport {

  static final String ADMIN_TOPOLOGY_NAME = "admin";

  private TopologyResourceSupport() {
  }

  static TopologyService getTopologyService(HttpServletRequest request) {
    final GatewayServices services =
        (GatewayServices) request.getServletContext().getAttribute(GatewayServices.GATEWAY_SERVICES_ATTRIBUTE);
    return services.getService(ServiceType.TOPOLOGY_SERVICE);
  }

  static Topology findTopology(TopologyService ts, String name) {
    for (Topology topology : ts.getTopologies()) {
      if (name.equals(topology.getName())) {
        return topology;
      }
    }
    return null;
  }

  static boolean isReadOnlyTopology(HttpServletRequest request, String name) {
    if (ADMIN_TOPOLOGY_NAME.equals(FilenameUtils.getBaseName(name))) {
      return true;
    }
    final GatewayConfig config =
        (GatewayConfig) request.getServletContext().getAttribute(GatewayConfig.GATEWAY_CONFIG_ATTRIBUTE);
    return config != null && config.getReadOnlyOverrideTopologyNames().contains(FilenameUtils.getBaseName(name));
  }
}
