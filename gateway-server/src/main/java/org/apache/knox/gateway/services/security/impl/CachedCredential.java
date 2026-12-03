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
package org.apache.knox.gateway.services.security.impl;

import java.nio.file.Path;

final class CachedCredential {
  private final String value;
  private final Path source;
  private final KeyStoreFileStamp stamp;
  private final long validUntil;

  CachedCredential(String value, Path source, KeyStoreFileStamp stamp, long loadStartedAt) {
    this.value = value;
    this.source = source;
    this.stamp = stamp;
    this.validUntil = KeyStoreFileStamp.validUntil(stamp, loadStartedAt);
  }

  String getValue() {
    return value;
  }

  boolean isCurrent(Path source, KeyStoreFileStamp currentStamp) {
    return currentStamp != null
        && currentStamp.equals(stamp)
        && this.source.equals(source)
        && System.currentTimeMillis() < validUntil;
  }
}
