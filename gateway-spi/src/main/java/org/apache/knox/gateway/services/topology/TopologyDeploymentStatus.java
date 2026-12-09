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
package org.apache.knox.gateway.services.topology;

public final class TopologyDeploymentStatus {

  public enum State { DEPLOYED, FAILED, UNKNOWN }

  private static final TopologyDeploymentStatus DEPLOYED = new TopologyDeploymentStatus(State.DEPLOYED, null);
  private static final TopologyDeploymentStatus UNKNOWN = new TopologyDeploymentStatus(State.UNKNOWN, null);

  private final State state;
  private final String error;

  private TopologyDeploymentStatus(State state, String error) {
    this.state = state;
    this.error = error;
  }

  public static TopologyDeploymentStatus deployed() {
    return DEPLOYED;
  }

  public static TopologyDeploymentStatus unknown() {
    return UNKNOWN;
  }

  public static TopologyDeploymentStatus failed(String error) {
    return new TopologyDeploymentStatus(State.FAILED, error);
  }

  public State getState() {
    return state;
  }

  public String getError() {
    return error;
  }
}
