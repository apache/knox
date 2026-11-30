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
package org.apache.knox.gateway.services.ldap;

import org.apache.knox.gateway.config.GatewayConfig;
import org.apache.knox.gateway.config.GatewayConfigChangeListener;
import org.apache.knox.gateway.i18n.messages.MessagesFactory;
import org.apache.knox.gateway.services.GatewayServices;
import org.apache.knox.gateway.services.Service;
import org.apache.knox.gateway.services.ServiceLifecycleException;
import org.apache.knox.gateway.services.security.AliasService;

import java.util.List;
import java.util.Map;

/**
 * Knox LDAP Service - provides an embedded LDAP server with pluggable backends
 * for user and group lookups.
 */
public class KnoxLDAPService implements Service, GatewayConfigChangeListener {
    private static final LdapMessages LOG = MessagesFactory.get(LdapMessages.class);

    /**
     * Service option that, when set to {@code true}, disables the backend password alias retry
     * ({@code gateway.ldap.backend.password.alias.retry.attempts}). Set by the Knox CLI: it has no
     * startup race to wait out, and waiting there would stall every command - including the
     * {@code create-alias} that would provide the missing alias.
     */
    public static final String DISABLE_PASSWORD_ALIAS_RETRY_OPTION = "ldap.backend.password.alias.retry.disabled";

    KnoxLDAPServerManager ldapServerManager;
    AliasService aliasService;
    private GatewayServices gatewayServices;
    private boolean enabled;
    private boolean passwordAliasRetryEnabled = true;

    @Override
    public void init(GatewayConfig config, Map<String, String> options) throws ServiceLifecycleException {
        this.enabled = config.isLDAPEnabled();
        this.passwordAliasRetryEnabled = options == null || !Boolean.parseBoolean(options.get(DISABLE_PASSWORD_ALIAS_RETRY_OPTION));

        if (!enabled) {
            return;
        }

        try {
            // Initialize the LDAP server manager with configuration
            ldapServerManager = new KnoxLDAPServerManager(aliasService, gatewayServices);
            ldapServerManager.setPasswordAliasRetryEnabled(passwordAliasRetryEnabled);
            ldapServerManager.initialize(config);
        } catch (Exception e) {
            throw new ServiceLifecycleException("Failed to initialize LDAP service", e);
        }
    }

    public void setAliasService(AliasService aliasService) {
        this.aliasService = aliasService;
    }

    public void setGatewayServices(GatewayServices gatewayServices) {
        this.gatewayServices = gatewayServices;
    }

    @Override
    public void start() throws ServiceLifecycleException {
        if (!enabled) {
            return;
        }

        try {
            // Start the LDAP server
            ldapServerManager.start();
        } catch (Exception e) {
            LOG.ldapServiceStartFailed(e);
            throw new ServiceLifecycleException("Failed to start LDAP service", e);
        }
    }

    @Override
    public void stop() throws ServiceLifecycleException {
        if (!enabled || ldapServerManager == null) {
            return;
        }

        try {
            ldapServerManager.stop();
        } catch (Exception e) {
            LOG.ldapServiceStopFailed(e);
            throw new ServiceLifecycleException("Failed to stop LDAP service", e);
        }
    }

    @Override
    public void onGatewayConfigChanged(GatewayConfig config) {
        LOG.ldapReloadingConfig();
        try {
            this.enabled = config.isLDAPEnabled();

            if (this.enabled) {
                this.ldapServerManager = this.ldapServerManager == null ? new KnoxLDAPServerManager(aliasService, gatewayServices) : this.ldapServerManager;
                ldapServerManager.setPasswordAliasRetryEnabled(passwordAliasRetryEnabled);
                ldapServerManager.stop();
                ldapServerManager.initialize(config);
                ldapServerManager.start();
                //LDAP roles lookup service also implements onGatewayConfigChanged -> no need to do anything here
            } else if (ldapServerManager != null) {
                ldapServerManager.stop();
                ldapServerManager = null;
            }
        } catch (Exception e) {
            LOG.ldapServiceReloadFailed(e);
        }
    }

    /**
     * Get the port the LDAP server is listening on
     */
    public int getLdapPort() {
        return ldapServerManager != null ? ldapServerManager.getPort() : -1;
    }

    /**
     * Get the base DN for LDAP entries
     */
    public String getBaseDn() {
        return ldapServerManager != null ? ldapServerManager.getBaseDn() : null;
    }

    /**
     * Check if the LDAP service is enabled
     */
    public boolean isEnabled() {
        return enabled;
    }

    /**
     * Get groups for a user from the configured backend
     * @param username The username
     * @return List of group names
     */
    public List<String> getUserGroups(String username) throws Exception {
        return ldapServerManager == null ? List.of() : ldapServerManager.getUserGroups(username);
    }

    /**
     * Get groups for a user from the configured backend, along with whether the roles lookup
     * interceptor ran the roles lookup for that user
     * @param username The username
     * @return the group names and whether the roles lookup was applied
     */
    public UserGroupsLookupResult lookupUserGroups(String username) throws Exception {
        return ldapServerManager == null ? new UserGroupsLookupResult(List.of(), false) : ldapServerManager.lookupUserGroups(username);
    }

    /**
     * Get a user's entry from the configured backend: the requested attributes, the groups and whether
     * the roles lookup interceptor ran the roles lookup for that user
     * @param username The username
     * @param attributeNames The attributes to return, if the user entry has them
     * @return the user's attributes, groups and whether the roles lookup was applied
     */
    public UserLookupResult lookupUser(String username, String... attributeNames) throws Exception {
        return ldapServerManager == null ? UserLookupResult.notFound() : ldapServerManager.lookupUser(username, attributeNames);
    }
}
