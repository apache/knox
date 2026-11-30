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

import org.apache.knox.gateway.services.ldap.KnoxLDAPService;
import org.apache.knox.gateway.services.ldap.UserLookupResult;

import java.util.HashMap;
import java.util.Map;

/**
 * Fetches user params from the Knox embedded LDAP server through the {@link KnoxLDAPService}: an in-process lookup
 * through the configured backend, so it needs no LDAP URL, bind user or password of its own.
 * The roles are the user's groups as the service resolves them (with the roles lookup interceptor, the user's roles).
 */
public class KnoxLdapServiceUserParamsProvider implements UserParamsProvider {
    private static final String[] ATTRIBUTES = {
            UserParamsClaims.CN, UserParamsClaims.SN, UserParamsClaims.GIVEN_NAME, UserParamsClaims.MAIL
    };

    private final KnoxLDAPService ldapService;

    KnoxLdapServiceUserParamsProvider(KnoxLDAPService ldapService) {
        this.ldapService = ldapService;
    }

    @Override
    public Map<String, Object> getParamsFor(String subjectName, String scope) {
        if ("anonymous".equalsIgnoreCase(subjectName)) {
            return new HashMap<>();
        }

        try {
            if (!UserParamsClaims.needsUserEntry(scope)) {
                return UserParamsClaims.subjectClaims(subjectName, scope);
            }
            final UserLookupResult user = ldapService.lookupUser(subjectName, ATTRIBUTES);
            if (!user.found()) {
                return new HashMap<>();
            }
            return UserParamsClaims.toClaims(subjectName, scope, user.attributes()::get, user::groups);
        } catch (Exception e) {
            throw new RuntimeException("Failed to fetch user parameters for " + subjectName, e);
        }
    }
}
