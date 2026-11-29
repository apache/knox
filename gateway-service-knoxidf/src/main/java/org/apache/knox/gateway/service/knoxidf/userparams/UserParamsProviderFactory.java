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

import org.apache.knox.gateway.config.GatewayConfig;
import org.apache.knox.gateway.i18n.messages.MessagesFactory;
import org.apache.knox.gateway.service.knoxidf.KnoxIDFMessages;
import org.apache.knox.gateway.services.GatewayServices;
import org.apache.knox.gateway.services.ServiceType;
import org.apache.knox.gateway.services.ldap.KnoxLDAPService;

import jakarta.servlet.ServletContext;

public class UserParamsProviderFactory {
    private static final KnoxIDFMessages LOG = MessagesFactory.get(KnoxIDFMessages.class);

    // Whether the token endpoint adds user params (e.g. LDAP name/email/roles) to the access token.
    // Disable it when clients read these claims from /userinfo, so token issuance never contacts LDAP.
    static final String TOKEN_USER_PARAMS_ENABLED = "knoxidf.token.user.params.enabled";
    // Whether user params are fetched through the Knox LDAP service (the embedded LDAP server) rather than over a
    // connection of their own. Takes precedence over user.params.provider.ldap.url; requires gateway.ldap.enabled.
    static final String USE_LDAP_SERVICE = "user.params.provider.ldap.use.ldap.service";

    public static UserParamsProvider getUserParamsProvider(ServletContext servletContext) {
        final boolean enabled = !"false".equalsIgnoreCase(servletContext.getInitParameter(TOKEN_USER_PARAMS_ENABLED));
        return getUserParamsProvider(servletContext, enabled);
    }

    public static UserParamsProvider getUserParamsProvider(ServletContext servletContext, boolean enabled) {
        if (enabled) {
            if (Boolean.parseBoolean(servletContext.getInitParameter(USE_LDAP_SERVICE))) {
                final KnoxLDAPService ldapService = getLdapService(servletContext);
                if (ldapService != null) {
                    LOG.usingKnoxLdapServiceForUserParams();
                    return new KnoxLdapServiceUserParamsProvider(ldapService);
                }
                LOG.knoxLdapServiceNotEnabledForUserParams(USE_LDAP_SERVICE);
            }
            final String ldapUrl = servletContext.getInitParameter(LdapUserParamsProvider.LDAP_URL);
            return ldapUrl == null ? new EmptyUserParamsProvider() : new LdapUserParamsProvider(servletContext);
        }
        return new EmptyUserParamsProvider();
    }

    private static KnoxLDAPService getLdapService(ServletContext servletContext) {
        final GatewayConfig gatewayConfig = (GatewayConfig) servletContext.getAttribute(GatewayConfig.GATEWAY_CONFIG_ATTRIBUTE);
        if (gatewayConfig == null || !gatewayConfig.isLDAPEnabled()) {
            return null;
        }
        final GatewayServices services = (GatewayServices) servletContext.getAttribute(GatewayServices.GATEWAY_SERVICES_ATTRIBUTE);
        return services == null ? null : services.getService(ServiceType.LDAP_SERVICE);
    }
}
