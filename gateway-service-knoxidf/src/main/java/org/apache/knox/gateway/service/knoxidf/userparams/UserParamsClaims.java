/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements. See the NOTICE file distributed with this
 * work for additional information regarding copyright ownership. The ASF
 * licenses this file to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 * <p>
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations under
 * the License.
 */
package org.apache.knox.gateway.service.knoxidf.userparams;

import org.apache.knox.gateway.service.knoxidf.OIDCScope;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Maps a user's LDAP entry to the OIDC claims the requested scopes ask for. Shared by the user params providers so
 * that they issue the same claims for the same user entry.
 */
final class UserParamsClaims {
    static final String CN = "cn";
    static final String SN = "sn";
    static final String GIVEN_NAME = "givenName";
    static final String MAIL = "mail";

    /** Looks up the (first) value of a user attribute, or null if the user entry has none. */
    @FunctionalInterface
    interface AttributeLookup {
        String get(String attributeName) throws Exception;
    }

    /** Looks up the user's roles; only called if the roles claim is requested. */
    @FunctionalInterface
    interface RolesLookup {
        List<String> get() throws Exception;
    }

    private UserParamsClaims() {
    }

    static Map<String, Object> toClaims(String subjectName, String scope, AttributeLookup attributes, RolesLookup roles) throws Exception {
        final Set<String> requestedClaims = OIDCScope.claimsForScopes(scope);
        final Map<String, Object> claims = new HashMap<>();

        // --- OIDC standard claims ---
        if (requestedClaims.contains("sub")) {
            claims.put("sub", subjectName);
        }
        if (requestedClaims.contains("name")) {
            claims.put("name", attributes.get(CN));
        }
        if (requestedClaims.contains("family_name")) {
            claims.put("family_name", attributes.get(SN));
        }
        if (requestedClaims.contains("given_name")) {
            claims.put("given_name", attributes.get(GIVEN_NAME));
        }
        if (requestedClaims.contains("email")) {
            claims.put("email", attributes.get(MAIL));
        }
        if (requestedClaims.contains("email_verified")) {
            claims.put("email_verified", Boolean.TRUE);
        }

        // --- Custom: roles ---
        if (requestedClaims.contains("roles")) {
            claims.put("roles", roles.get());
        }
        return claims;
    }
}
