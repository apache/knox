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
package org.apache.knox.gateway.services.topology.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.HashSet;

import org.apache.knox.gateway.config.GatewayConfig;
import org.apache.knox.gateway.services.topology.TopologyDeploymentStatus;
import org.easymock.EasyMock;
import org.junit.Test;

public class GatewayStatusServiceTest {

  @Test
  public void testReadyStatus() throws Exception {
    GatewayStatusService statusService = new GatewayStatusService();
    GatewayConfig config = EasyMock.createNiceMock(GatewayConfig.class);
    statusService.init(config, null);
    assertFalse(statusService.status());
    EasyMock.expect(config.getHealthCheckTopologies()).andReturn(new HashSet<>(Arrays.asList("t1", "t2"))).anyTimes();
    EasyMock.replay(config);
    statusService.initTopologiesToCheck();
    statusService.onTopologyReady("t1");
    assertFalse(statusService.status());
    statusService.onTopologyReady("t2");
    assertTrue(statusService.status());
  }

  @Test
  public void testHealthReportsTopologyWhoseRedeployFailed() throws Exception {
    GatewayStatusService statusService = new GatewayStatusService();
    GatewayConfig config = EasyMock.createNiceMock(GatewayConfig.class);
    EasyMock.expect(config.getHealthCheckTopologies()).andReturn(new HashSet<>(Arrays.asList("t1", "t2"))).anyTimes();
    EasyMock.replay(config);
    statusService.init(config, null);
    statusService.initTopologiesToCheck();
    statusService.onTopologyReady("t1");
    statusService.onTopologyReady("t2");
    assertTrue(statusService.status());

    statusService.onTopologyFailed("t2", new IllegalStateException("context failed to start"));
    assertFalse(statusService.status());

    statusService.onTopologyReady("t2");
    assertTrue(statusService.status());
  }

  @Test(timeout = 5000)
  public void testDeploymentStatusWithCyclicCauseChain() throws Exception {
    GatewayStatusService statusService = new GatewayStatusService();
    statusService.init(EasyMock.createNiceMock(GatewayConfig.class), null);
    IllegalStateException first = new IllegalStateException();
    IllegalArgumentException second = new IllegalArgumentException();
    first.initCause(second);
    second.initCause(first);

    statusService.onTopologyFailed("t1", first);

    TopologyDeploymentStatus status = statusService.getDeploymentStatus("t1");
    assertEquals(TopologyDeploymentStatus.State.FAILED, status.getState());
    assertEquals(IllegalArgumentException.class.getName(), status.getError());
  }

  @Test
  public void testDeploymentStatus() throws Exception {
    GatewayStatusService statusService = new GatewayStatusService();
    GatewayConfig config = EasyMock.createNiceMock(GatewayConfig.class);
    EasyMock.expect(config.getHealthCheckTopologies()).andReturn(new HashSet<>(Arrays.asList("t1"))).anyTimes();
    EasyMock.replay(config);
    statusService.init(config, null);
    statusService.initTopologiesToCheck();

    assertEquals(TopologyDeploymentStatus.State.UNKNOWN, statusService.getDeploymentStatus("t1").getState());

    statusService.onTopologyReady("t1");
    assertEquals(TopologyDeploymentStatus.State.DEPLOYED, statusService.getDeploymentStatus("t1").getState());
    assertNull(statusService.getDeploymentStatus("t1").getError());

    statusService.onTopologyFailed("t1", new IllegalStateException("outer", new IllegalArgumentException("root cause")));
    TopologyDeploymentStatus failed = statusService.getDeploymentStatus("t1");
    assertEquals(TopologyDeploymentStatus.State.FAILED, failed.getState());
    assertEquals("outer: root cause", failed.getError());
    assertFalse(statusService.status());

    statusService.onTopologyReady("t1");
    assertEquals(TopologyDeploymentStatus.State.DEPLOYED, statusService.getDeploymentStatus("t1").getState());
    assertTrue(statusService.status());

    statusService.onTopologyFailed("t1", new RuntimeException("Topology config error", new NullPointerException()));
    assertEquals("Topology config error", statusService.getDeploymentStatus("t1").getError());
    statusService.onTopologyFailed("t1", new RuntimeException((String) null, new IllegalArgumentException("root cause")));
    assertEquals("root cause", statusService.getDeploymentStatus("t1").getError());
    statusService.onTopologyFailed("t1", new IllegalStateException());
    assertEquals(IllegalStateException.class.getName(), statusService.getDeploymentStatus("t1").getError());
    statusService.onTopologyFailed("t1", new RuntimeException(new IllegalArgumentException("root cause")));
    assertEquals("root cause", statusService.getDeploymentStatus("t1").getError());
    statusService.onTopologyFailed("t1", new RuntimeException("Failed to start",
        new IllegalStateException("Failed to start", new ClassNotFoundException("org.example.DoesNotExist"))));
    assertEquals("Failed to start: org.example.DoesNotExist", statusService.getDeploymentStatus("t1").getError());
    statusService.onTopologyReady("t1");
    statusService.onTopologyDeleted("t1");
    assertEquals(TopologyDeploymentStatus.State.UNKNOWN, statusService.getDeploymentStatus("t1").getState());
    assertFalse(statusService.status());
  }
}