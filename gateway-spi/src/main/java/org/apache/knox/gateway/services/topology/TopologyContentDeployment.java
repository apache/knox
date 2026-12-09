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

import java.util.Collections;
import java.util.List;

public class TopologyContentDeployment {

  private final boolean created;
  private final boolean changed;
  private final List<String> warnings;

  public TopologyContentDeployment(boolean created, boolean changed, List<String> warnings) {
    this.created = created;
    this.changed = changed;
    this.warnings = warnings == null ? Collections.emptyList() : Collections.unmodifiableList(warnings);
  }

  public boolean isCreated() {
    return created;
  }

  public boolean isChanged() {
    return changed;
  }

  public List<String> getWarnings() {
    return warnings;
  }
}
