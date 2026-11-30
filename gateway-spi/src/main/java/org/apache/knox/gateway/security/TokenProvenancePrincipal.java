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
package org.apache.knox.gateway.security;

import java.security.Principal;

/**
 * Carries the origin issuer that an RFC 8693 token exchange stamped into a minted
 * token as the sticky {@code knox_token_provenance} claim.
 *
 * <p>The name is the issuer of the token that first entered the exchange chain for this
 * subject. It lets a downstream resource refuse a token whose provenance is a login
 * issuer that must never be exchangeable into a registration-capable credential.</p>
 */
public class TokenProvenancePrincipal implements Principal {
  private final String name;

  public TokenProvenancePrincipal(String name) {
    this.name = name;
  }

  @Override
  public String getName() {
    return name;
  }

  @Override
  public String toString() {
    return name;
  }

  @Override
  public boolean equals(Object o) {
    if (this == o) {
      return true;
    }
    if (o == null || getClass() != o.getClass()) {
      return false;
    }
    TokenProvenancePrincipal that = (TokenProvenancePrincipal) o;
    return name.equals(that.name);
  }

  @Override
  public int hashCode() {
    return name.hashCode();
  }
}
