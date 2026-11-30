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

import java.util.Collections;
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

    // The claims that come from the subject itself rather than from the user entry
    private static final Set<String> SUBJECT_CLAIMS = Collections.singleton("sub");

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

    /**
     * Whether the requested scopes ask for a claim from the user entry. With only openid requested, the claims are
     * those of the subject, so the user entry needs no lookup.
     */
    static boolean needsUserEntry(String scope) {
        return !SUBJECT_CLAIMS.containsAll(OIDCScope.claimsForScopes(scope));
    }

    /** The claims of the requested scopes that come from the subject alone. */
    static Map<String, Object> subjectClaims(String subjectName, String scope) throws Exception {
        return toClaims(subjectName, scope, attributeName -> null, Collections::emptyList);
    }

    /**
     * The claims of the requested scopes. A claim the user entry has no value for is left out rather than issued
     * as null, as OIDC requires.
     */
    static Map<String, Object> toClaims(String subjectName, String scope, AttributeLookup attributes, RolesLookup roles) throws Exception {
        final Set<String> requestedClaims = OIDCScope.claimsForScopes(scope);
        final Map<String, Object> claims = new HashMap<>();

        // --- OIDC standard claims ---
        if (requestedClaims.contains("sub")) {
            claims.put("sub", subjectName);
        }
        if (requestedClaims.contains("name")) {
            putIfPresent(claims, "name", attributes.get(CN));
        }
        if (requestedClaims.contains("family_name")) {
            putIfPresent(claims, "family_name", attributes.get(SN));
        }
        if (requestedClaims.contains("given_name")) {
            putIfPresent(claims, "given_name", attributes.get(GIVEN_NAME));
        }
        final String email = requestedClaims.contains("email") ? attributes.get(MAIL) : null;
        putIfPresent(claims, "email", email);
        // email_verified states that the email is verified, so a user without an email gets neither
        if (email != null && requestedClaims.contains("email_verified")) {
            claims.put("email_verified", Boolean.TRUE);
        }

        // --- Custom: roles ---
        if (requestedClaims.contains("roles")) {
            claims.put("roles", roles.get());
        }
        return claims;
    }

    private static void putIfPresent(Map<String, Object> claims, String claim, String value) {
        if (value != null) {
            claims.put(claim, value);
        }
    }
}
