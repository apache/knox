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

import com.google.common.annotations.VisibleForTesting;
import org.apache.commons.lang3.StringUtils;
import org.apache.directory.api.ldap.codec.api.LdapApiService;
import org.apache.directory.api.ldap.codec.api.LdapApiServiceFactory;
import org.apache.directory.api.ldap.model.cursor.Cursor;
import org.apache.directory.api.ldap.model.entry.Attribute;
import org.apache.directory.api.ldap.model.entry.DefaultEntry;
import org.apache.directory.api.ldap.model.entry.Entry;
import org.apache.directory.api.ldap.model.entry.Value;
import org.apache.directory.api.ldap.model.exception.LdapException;
import org.apache.directory.api.ldap.model.exception.LdapInvalidDnException;
import org.apache.directory.api.ldap.model.filter.FilterEncoder;
import org.apache.directory.api.ldap.model.message.SearchRequest;
import org.apache.directory.api.ldap.model.message.SearchRequestImpl;
import org.apache.directory.api.ldap.model.message.SearchScope;
import org.apache.directory.api.ldap.model.name.Dn;
import org.apache.directory.api.ldap.model.schema.SchemaManager;
import org.apache.directory.server.core.DefaultDirectoryService;
import org.apache.directory.server.core.api.DirectoryService;
import org.apache.directory.server.core.api.DnFactory;
import org.apache.directory.server.core.api.InstanceLayout;
import org.apache.directory.server.core.api.InterceptorEnum;
import org.apache.directory.server.core.api.interceptor.Interceptor;
import org.apache.directory.server.core.api.schema.SchemaPartition;
import org.apache.directory.server.core.authn.AuthenticationInterceptor;
import org.apache.directory.server.core.authn.Authenticator;
import org.apache.directory.server.core.partition.impl.btree.jdbm.JdbmPartition;
import org.apache.directory.server.core.partition.ldif.LdifPartition;
import org.apache.directory.server.ldap.LdapServer;
import org.apache.directory.server.protocol.shared.transport.TcpTransport;
import org.apache.knox.gateway.config.GatewayConfig;
import org.apache.knox.gateway.i18n.messages.MessagesFactory;
import org.apache.knox.gateway.services.GatewayServices;
import org.apache.knox.gateway.services.ldap.authn.InMemoryBindAuthenticator;
import org.apache.knox.gateway.services.ldap.control.RolesLookupBypassControlFactory;
import org.apache.knox.gateway.services.ldap.interceptor.InterceptorFactory;
import org.apache.knox.gateway.services.ldap.interceptor.LDAPRolesLookupInterceptor;
import org.apache.knox.gateway.services.ldap.interceptor.UserSearchInterceptor;
import org.apache.knox.gateway.services.security.AliasService;
import org.apache.knox.gateway.services.security.AliasServiceException;

import java.io.File;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;

/**
 * Manages the ApacheDS LDAP server instance with pluggable backends
 */
public class KnoxLDAPServerManager {
    private static final LdapMessages LOG = MessagesFactory.get(LdapMessages.class);
    private static final String LDAP_BIND_PASSWORD_ALIAS = "gateway_ldap_bind_password";
    private static final List<String> BACKEND_PASSWORD_KEYS = List.of("bindPassword", "systemPassword", "trustStorePassword");
    private final AliasService aliasService;
    private final GatewayServices gatewayServices;

    @VisibleForTesting
    DirectoryService directoryService;
    @VisibleForTesting
    LdapServer ldapServer;
    private GatewayConfig gatewayConfig;
    private List<Interceptor> interceptors;
    private boolean hasRolesLookupInterceptor;
    private File workDir;
    private int port;
    private String baseDn;
    private String bindUser;
    private boolean dnMappingEnabled;
    // Secure (LDAPS) transport configuration
    private boolean sslEnabled;
    private String sslKeystorePath;
    private String sslKeystorePasswordAlias;
    private List<String> sslEnabledCipherSuites;
    // Collection of DNs for the proxied backend LDAP servers
    private Set<String> baseDns;
    private int maxSizeLimit;
    private int maxTimeLimit;
    private int passwordAliasRetryAttempts;
    private int passwordAliasRetryIntervalMs;
    private boolean passwordAliasRetryEnabled = true;

    KnoxLDAPServerManager(AliasService aliasService) {
        this(aliasService, null);
    }

    KnoxLDAPServerManager(AliasService aliasService, GatewayServices gatewayServices) {
        this.aliasService = aliasService;
        this.gatewayServices = gatewayServices;
    }

    /**
     * Enables or disables the backend password alias retry configured in gateway-site.xml. When disabled,
     * a missing alias is reported right away regardless of the configured retry attempts.
     *
     * @param passwordAliasRetryEnabled whether missing backend password aliases are retried
     */
    void setPasswordAliasRetryEnabled(boolean passwordAliasRetryEnabled) {
        this.passwordAliasRetryEnabled = passwordAliasRetryEnabled;
    }

    /**
     * Initialize the LDAP server with the given configuration
     *
     * @param config Gateway configuration
     */
    public void initialize(GatewayConfig config) throws Exception {
        this.gatewayConfig = config;

        // Prepare work directory for LDAP data
        File gatewayDataDir = new File(config.getGatewayDataDir());
        this.workDir = new File(gatewayDataDir, "ldap-server");

        // Get configuration
        this.port = config.getLDAPPort();
        this.baseDn = config.getLDAPBaseDN();
        this.bindUser = config.getLDAPBindUser();
        validateBindUser();
        this.dnMappingEnabled = config.getLDAPDnMappingEnabled();

        maxSizeLimit = config.getLDAPMaxSizeLimit();
        maxTimeLimit = config.getLDAPMaxTimeLimit();
        passwordAliasRetryAttempts = passwordAliasRetryEnabled ? Math.max(0, config.getLDAPBackendPasswordAliasRetryAttempts()) : 0;
        passwordAliasRetryIntervalMs = Math.max(0, config.getLDAPBackendPasswordAliasRetryIntervalMs());

        // Secure (LDAPS) transport configuration. When enabled but no dedicated keystore is
        // configured, fall back to the gateway identity keystore so the embedded server can
        // reuse the gateway's own TLS material out of the box.
        this.sslEnabled = config.isLDAPSSLEnabled();
        if (sslEnabled) {
            final String configuredKeystore = config.getLDAPSSLKeystorePath();
            this.sslKeystorePath = StringUtils.isNotBlank(configuredKeystore) ? configuredKeystore : config.getIdentityKeystorePath();
            this.sslKeystorePasswordAlias = config.getLDAPSSLKeystorePasswordAlias();
            this.sslEnabledCipherSuites = config.getLDAPSSLEnabledCipherSuites();
        }

        createInterceptors(config);

        hasRolesLookupInterceptor = interceptors.stream().anyMatch(interceptor -> interceptor instanceof LDAPRolesLookupInterceptor);

        // Clean up previous run if it didn't shut down cleanly
        File lockFile = new File(workDir, "run/instance.lock");
        if (lockFile.exists()) {
            LOG.ldapCleaningLockFile(lockFile.getAbsolutePath());
            lockFile.delete();
        }

        workDir.mkdirs();
    }

    /**
     * Validates that the bind dn, if configured, matches the base dn for the embedded
     * LDAP service (e.g. {@code ou=system} or {@code ou=people,<baseDn>}).
     */
    private void validateBindUser() throws Exception {
        if (!StringUtils.isBlank(bindUser)) {
            Dn bindUserDn = new Dn(bindUser);
            if (!(bindUserDn.isDescendantOf("ou=system") || bindUserDn.isDescendantOf("ou=people," + this.baseDn))) {
                throw new IllegalArgumentException("Bind user must be a descendant of ou=system or ou=people," + this.baseDn);
            }
        }
    }

    private void createInterceptors(GatewayConfig config) throws Exception {
        List<String> interceptorNames = config.getLDAPInterceptorNames();
        if (interceptorNames == null) {
            this.interceptors = new ArrayList<>();
            return;
        }

        List<Map.Entry<String, Map<String, String>>> interceptorConfigs = new ArrayList<>(interceptorNames.size());
        for (String interceptorName : interceptorNames) {
            // Get backend-specific configuration using prefixed properties
            final Map<String, String> interceptorConfig = config.getLDAPInterceptorConfig(interceptorName);

            // Add common configuration
            interceptorConfig.put("baseDn", baseDn);
            interceptorConfig.put("dnMappingEnabled", String.valueOf(dnMappingEnabled));
            if (!interceptorConfig.containsKey("maxResultSetSize")) {
                // Set the backend to return more results than the proxy's size limit.
                // This will ensure that the proxy will return "Size limit exceeded"
                if (maxSizeLimit != 0) {
                    interceptorConfig.put("maxResultSetSize", Integer.toString(maxSizeLimit + 1));
                }
            }

            // Add common LDAP Proxy configurations to backends
            if ("backend".equalsIgnoreCase(interceptorConfig.get("interceptorType"))) {
                interceptorConfig.put("recursiveGroupResolution", String.valueOf(config.isLDAPRecursiveGroupResolutionEnabled()));
                interceptorConfig.put("recursiveGroupResolutionMaxDepth", String.valueOf(config.getLDAPRecursiveGroupResolutionMaxDepth()));
                if ("file".equalsIgnoreCase(interceptorConfig.get("backendType")) && !interceptorConfig.containsKey("dataFile")) {
                    // Add legacy dataFile property for backwards compatibility with file backend
                    interceptorConfig.put("dataFile", config.getLDAPBackendDataFile());
                }
            }

            interceptorConfigs.add(Map.entry(interceptorName, interceptorConfig));
        }

        resolveBackendPasswordAliases(interceptorConfigs);

        List<Interceptor> interceptors = new ArrayList<>(interceptorConfigs.size());
        for (Map.Entry<String, Map<String, String>> interceptorConfig : interceptorConfigs) {
            interceptors.add(InterceptorFactory.createInterceptor(config, gatewayServices, interceptorConfig.getKey(), interceptorConfig.getValue()));
        }
        this.interceptors = interceptors;
    }

    /**
     * Resolves gateway credential-store alias references (e.g. {@code ${ALIAS=my-ad-password}}) held in the
     * backend password properties, replacing each with the secret fetched from the gateway credential store.
     * Literal (non-alias) values are left untouched for backward compatibility.
     * <p>
     * An alias not (yet) present in the credential store is looked up again up to
     * {@link GatewayConfig#LDAP_BACKEND_PASSWORD_ALIAS_RETRY_ATTEMPTS} times, so a secret persisted shortly after the
     * configuration was loaded is still picked up. All pending aliases are retried together, so the total wait is
     * bounded by attempts x interval regardless of how many aliases are missing. An alias still unresolved after
     * the last attempt is left as-is and logged at ERROR, so the backend bind fails rather than silently using a
     * different credential.
     */
    private void resolveBackendPasswordAliases(List<Map.Entry<String, Map<String, String>>> interceptorConfigs) {
        List<PendingAlias> pendingAliases = new ArrayList<>();
        for (Map.Entry<String, Map<String, String>> interceptorConfig : interceptorConfigs) {
            for (String key : BACKEND_PASSWORD_KEYS) {
                final String value = interceptorConfig.getValue().get(key);
                if (StringUtils.isNotBlank(value) && aliasService.isAlias(value)) {
                    pendingAliases.add(new PendingAlias(interceptorConfig.getKey(), interceptorConfig.getValue(), key, aliasService.extractAlias(value)));
                }
            }
        }

        for (int retry = 1; ; retry++) {
            pendingAliases.removeIf(this::resolveBackendPasswordAlias);
            if (pendingAliases.isEmpty() || retry > passwordAliasRetryAttempts) {
                break;
            }
            for (PendingAlias pending : pendingAliases) {
                LOG.ldapBackendPasswordAliasRetrying(pending.alias(), pending.key(), pending.interceptorName(),
                        passwordAliasRetryIntervalMs, retry, passwordAliasRetryAttempts);
            }
            try {
                Thread.sleep(passwordAliasRetryIntervalMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }

        for (PendingAlias pending : pendingAliases) {
            LOG.ldapBackendPasswordAliasNotFound(pending.alias(), pending.key(), pending.interceptorName());
        }
    }

    /**
     * @return true if the alias needs no further lookups (it was resolved, or the lookup failed with an error);
     * false if it was not found in the credential store
     */
    private boolean resolveBackendPasswordAlias(PendingAlias pending) {
        try {
            final char[] password = aliasService.getPasswordFromAliasForGateway(pending.alias());
            if (password == null) {
                return false;
            }
            pending.interceptorConfig().put(pending.key(), new String(password));
            LOG.ldapBackendPasswordAliasResolved(pending.key(), pending.interceptorName());
        } catch (AliasServiceException e) {
            LOG.ldapBackendPasswordAliasResolutionFailed(pending.alias(), pending.key(), pending.interceptorName(), e);
        }
        return true;
    }

    private record PendingAlias(String interceptorName, Map<String, String> interceptorConfig, String key, String alias) {
    }

    /**
     * Start the LDAP server
     */
    public void start() throws Exception {
        LOG.ldapServiceStarting(port, baseDn);

        // Initialize DirectoryService
        directoryService = new DefaultDirectoryService();
        directoryService.setInstanceLayout(new InstanceLayout(workDir));

        // Add RolesLookupBypassControlFactory
        LdapApiService apiService = directoryService.getLdapCodecService();
        if (apiService == null) {
            apiService = LdapApiServiceFactory.getSingleton();
        }
        RolesLookupBypassControlFactory rolesLookupBypassControlFactory = new RolesLookupBypassControlFactory(apiService);
        apiService.registerRequestControl(rolesLookupBypassControlFactory);

        // Create SchemaManager
        SchemaManager schemaManager = SchemaManagerFactory.createSchemaManager();
        // Enrich the schema with attribute types defined on the remote backends (e.g. operational
        // attributes) so the proxy can recognise and request them. Done before the schema partition
        // is built so the merged attribute types are in place for the lifetime of the service.
        loadRemoteBackendSchemas(schemaManager);
        directoryService.setSchemaManager(schemaManager);

        // Initialize schema partition
        LdifPartition schemaPartition = new LdifPartition(schemaManager, directoryService.getDnFactory());
        schemaPartition.setPartitionPath(new File(workDir, "schema").toURI());
        SchemaPartition schemaLdifPartition = new SchemaPartition(schemaManager);
        schemaLdifPartition.setWrappedPartition(schemaPartition);
        directoryService.setSchemaPartition(schemaLdifPartition);

        // Create system partition (required)
        JdbmPartition systemPartition = new JdbmPartition(schemaManager, directoryService.getDnFactory());
        systemPartition.setId("system");
        systemPartition.setSuffixDn(new Dn(schemaManager, "ou=system"));
        systemPartition.setPartitionPath(new File(workDir, "system").toURI());
        directoryService.setSystemPartition(systemPartition);

        // Create our custom partition for proxy base DN
        JdbmPartition partition = new JdbmPartition(schemaManager, directoryService.getDnFactory());
        partition.setId("proxy");
        partition.setSuffixDn(new Dn(schemaManager, baseDn));
        partition.setPartitionPath(new File(workDir, "proxy").toURI());
        directoryService.addPartition(partition);

        baseDns = new HashSet<>();
        baseDns.add(baseDn);
        addRemotePartitions();

        addInterceptors();

        // Require clients to bind with the configured credentials when both a bind user and
        // a bind password (resolved from the gateway credential store) are set; otherwise
        // keep the historical behavior of allowing anonymous access.
        final char[] bindPasswordChars = aliasService.getPasswordFromAliasForGateway(LDAP_BIND_PASSWORD_ALIAS);
        final String bindPassword = bindPasswordChars == null ? null : new String(bindPasswordChars);
        final boolean requireBind = StringUtils.isNotBlank(bindUser) && StringUtils.isNotBlank(bindPassword);
        directoryService.setAllowAnonymousAccess(!requireBind);
        if (requireBind) {
            configureInMemoryBindUser(bindPassword);
            LOG.ldapBindUserConfigured(bindUser);
        }

        // Start the service
        directoryService.startup();

        // Add base entries to the partitions
        createBaseEntries(baseDns, schemaManager);

        // Create LDAP server on configured port
        ldapServer = new LdapServer();
        final TcpTransport transport = new TcpTransport(port);
        if (sslEnabled) {
            configureSsl(transport);
        }
        ldapServer.setTransports(transport);
        ldapServer.setDirectoryService(directoryService);

        ldapServer.setMaxSizeLimit(maxSizeLimit);
        ldapServer.setMaxTimeLimit(maxTimeLimit);

        ldapServer.start();

        LOG.ldapServiceStarted(port);
    }

    private void addRemotePartitions() throws LdapException {
        SchemaManager schemaManager = directoryService.getSchemaManager();
        DnFactory dnFactory = directoryService.getDnFactory();
        List<String> interceptorNames = gatewayConfig.getLDAPInterceptorNames();
        if  (interceptorNames != null) {
            Map<String, Integer> idCountMap = new HashMap<>();
            for (String interceptorName : interceptorNames) {
                // Get backend-specific configuration using prefixed properties
                Map<String, String> interceptorConfig = gatewayConfig.getLDAPInterceptorConfig(interceptorName);

                String remoteBaseDn = interceptorConfig.get("remoteBaseDn");
                if (StringUtils.isNotBlank(remoteBaseDn)) {
                    if (!baseDns.contains(remoteBaseDn)) {
                        //create partition
                        String id = interceptorName.replaceAll("\\s+", "");
                        if (idCountMap.containsKey(id)) {
                            int count = idCountMap.get(id);
                            idCountMap.put(id, count + 1);
                            // add suffix to ensure unique id
                            id = id + count;
                        } else {
                            idCountMap.put(id, 0);
                        }
                        JdbmPartition remotePartition = new JdbmPartition(schemaManager, dnFactory);
                        remotePartition.setId(id);
                        remotePartition.setSuffixDn(new Dn(schemaManager, remoteBaseDn));
                        remotePartition.setPartitionPath(new File(workDir, id).toURI());
                        directoryService.addPartition(remotePartition);
                        baseDns.add(remoteBaseDn);
                    }
                }
            }
        }
    }

    /**
     * Asks every backend-backed interceptor to merge the attribute types defined on its remote
     * server into the shared schema manager. Each backend degrades gracefully on failure, so an
     * unreachable backend never prevents the service from starting.
     */
    private void loadRemoteBackendSchemas(SchemaManager schemaManager) {
        for (Interceptor interceptor : interceptors) {
            if (interceptor instanceof UserSearchInterceptor) {
                ((UserSearchInterceptor) interceptor).getBackend().loadRemoteSchema(schemaManager);
            }
        }
    }

    private void addInterceptors() throws LdapException {
        // Find location of AuthenticationInterceptor.
        // We need to insert interceptors before AuthenticationInterceptor to intercept bind requests
        final List<Interceptor> dsInterceptors = new ArrayList<>(directoryService.getInterceptors());
        final int authIdx = fetchAuthenticationInterceptorIndex(dsInterceptors);

        // Add our configured interceptors for group lookups and bind proxying
        for (Interceptor interceptor : interceptors) {
            if (authIdx != -1) {
                dsInterceptors.add(authIdx, interceptor);
            } else {
                dsInterceptors.add(interceptor);
            }
        }
        directoryService.setInterceptors(dsInterceptors);
    }

    private int fetchAuthenticationInterceptorIndex(final List<Interceptor> dsInterceptors) {
        return IntStream.range(0, dsInterceptors.size())
                .filter(i -> "authenticationInterceptor".equalsIgnoreCase(dsInterceptors.get(i).getName()))
                .findFirst()
                .orElse(-1);
    }

    /**
     * Enable the secure (LDAPS) transport on the embedded server. The keystore holding the
     * server certificate and its password are resolved from the gateway configuration and
     * credential store; the password defaults to the gateway identity keystore password when
     * no dedicated alias is configured. The keystore must be in the JVM default format
     * (see {@code java.security.KeyStore#getDefaultType()}), which is what ApacheDS uses to
     * load it.
     */
    private void configureSsl(final TcpTransport transport) throws Exception {
        if (StringUtils.isBlank(sslKeystorePath)) {
            final String reason = "no keystore configured; set " + GatewayConfig.LDAP_SSL_KEYSTORE_PATH
                    + " or configure the gateway identity keystore";
            LOG.ldapSslConfigInvalid(reason);
            throw new IllegalStateException("Cannot enable LDAPS: " + reason);
        }

        final File keystore = new File(sslKeystorePath);
        if (!keystore.exists()) {
            final String reason = "keystore file not found: " + keystore.getAbsolutePath();
            LOG.ldapSslConfigInvalid(reason);
            throw new IllegalStateException("Cannot enable LDAPS: " + reason);
        }

        transport.setEnableSSL(true);
        ldapServer.setKeystoreFile(keystore.getAbsolutePath());

        final char[] passwordChars = resolveSslKeystorePassword();
        if (passwordChars != null) {
            ldapServer.setCertificatePassword(new String(passwordChars));
        }

        if (sslEnabledCipherSuites != null && !sslEnabledCipherSuites.isEmpty()) {
            ldapServer.setEnabledCipherSuites(new ArrayList<>(sslEnabledCipherSuites));
        }

        LOG.ldapSslEnabled(keystore.getAbsolutePath());
    }

    /**
     * Resolve the password protecting the LDAPS keystore from the gateway credential store.
     * Uses the configured alias when set, otherwise falls back to the gateway identity
     * keystore password (matching the keystore-path fallback in {@link #initialize(GatewayConfig)}).
     */
    private char[] resolveSslKeystorePassword() throws Exception {
        if (StringUtils.isNotBlank(sslKeystorePasswordAlias)) {
            return aliasService.getPasswordFromAliasForGateway(sslKeystorePasswordAlias);
        }
        return aliasService.getGatewayIdentityKeystorePassword();
    }

    /**
     * Stop the LDAP server
     */
    public void stop() throws Exception {
        LOG.ldapServiceStopping(port);

        if (ldapServer != null) {
            try {
                ldapServer.stop();
                ldapServer = null;
            } catch (Exception e) {
                LOG.ldapServiceStopFailed(e);
            }
        }

        if (directoryService != null) {
            try {
                directoryService.shutdown();
                directoryService = null;
            } catch (Exception e) {
                LOG.ldapServiceStopFailed(e);
            }
        }

        LOG.ldapServiceStopped();
    }

    private void createBaseEntries(Collection<String> baseDns, SchemaManager schemaManager) throws Exception {
        // Create base entries for proxy base DN and remote base DNs
        for (String baseDn : baseDns) {
            createBaseEntriesForDn(schemaManager, baseDn);
        }
    }

    private void createBaseEntriesForDn(SchemaManager schemaManager, String dn) throws Exception {
        Dn baseDnName = new Dn(schemaManager, dn);
        if (!directoryService.getAdminSession().exists(baseDnName)) {
            Entry baseDnEntry = new DefaultEntry(schemaManager);
            baseDnEntry.setDn(baseDnName);
            String type = baseDnName.getRdn().getType();
            String objectClass = getConventionalObjectClassFromType(type);
            baseDnEntry.add("objectClass", "top", objectClass, "extensibleObject");
            directoryService.getAdminSession().add(baseDnEntry);
        }

        Dn usersOuDn = new Dn(schemaManager, "ou=people," + dn);
        if (!directoryService.getAdminSession().exists(usersOuDn)) {
            Entry usersOu = new DefaultEntry(schemaManager);
            usersOu.setDn(usersOuDn);
            usersOu.add("objectClass", "top", "organizationalUnit");
            usersOu.add("ou", "people");
            directoryService.getAdminSession().add(usersOu);
        }

        Dn groupsOuDn = new Dn(schemaManager, "ou=groups," + dn);
        if (!directoryService.getAdminSession().exists(groupsOuDn)) {
            Entry groupsOu = new DefaultEntry(schemaManager);
            groupsOu.setDn(groupsOuDn);
            groupsOu.add("objectClass", "top", "organizationalUnit");
            groupsOu.add("ou", "groups");
            directoryService.getAdminSession().add(groupsOu);
        }
    }

    private String getConventionalObjectClassFromType(String type) {
        switch (type.toLowerCase(Locale.ROOT)) {
            case "dc":
                return "domain";
            case "o":
                return "organization";
            case "ou":
                return "organizationalUnit";
            case "c":
                return "country";
            case "cn":
            case "l":
            default:
                // An entry must have at least one STRUCTURAL class, which 'top'/'extensibleObject' alone are not.
                // 'locality' is a STRUCTURAL objectClass with no MUST attributes; 'extensibleObject'
                // (AUXILIARY) then permits whatever attribute the base DN's RDN uses (dc, cn, ou, o, ...).
                return "locality";
        }
    }

    /**
     * Configure the Authenticator used by external clients to bind against the embedded LDAP server.
     */
    private void configureInMemoryBindUser(String bindPassword) throws Exception {
        Dn bindDn = new Dn(directoryService.getSchemaManager(), bindUser);

        Interceptor interceptor = directoryService.getInterceptor(InterceptorEnum.AUTHENTICATION_INTERCEPTOR.getName());
        if (interceptor instanceof AuthenticationInterceptor authInterceptor) {
            InMemoryBindAuthenticator inMemoryBindAuthenticator = new InMemoryBindAuthenticator(bindDn,  bindPassword);

            // Create an ordered set so that in-memory authenticator will have priority over
            // the default SIMPLE authenticator.
            Set<Authenticator> authenticators = new LinkedHashSet<>();
            authenticators.add(inMemoryBindAuthenticator);
            authenticators.addAll(authInterceptor.getAuthenticators());
            authInterceptor.setAuthenticators(authenticators);
        } else {
            throw new IllegalStateException("Unable to configure AuthenticationInterceptor for bind user");
        }

        // The bind user may live in the same namespace as the proxied users (ou=people,<baseDn>), so
        // tell the backend interceptors to leave its bind to the in-memory authenticator.
        for (Interceptor knoxInterceptor : interceptors) {
            if (knoxInterceptor instanceof UserSearchInterceptor userSearchInterceptor) {
                userSearchInterceptor.setLocalBindDn(bindDn);
            }
        }
    }

    public int getPort() {
        return port;
    }

    public String getBaseDn() {
        return baseDn;
    }

    /**
     * Get groups for a user from the configured backend
     * @param username The username
     * @return List of group names
     */
    public List<String> getUserGroups(String username) throws Exception {
        return lookupUserGroups(username).groups();
    }

    /**
     * Get groups for a user from the configured backend, along with whether the roles lookup
     * interceptor ran the roles lookup for that user
     * @param username The username
     * @return the group names and whether the roles lookup was applied
     */
    public UserGroupsLookupResult lookupUserGroups(String username) throws Exception {
        final UserLookupResult result = lookupUser(username);
        return new UserGroupsLookupResult(result.groups(), result.rolesLookupApplied());
    }

    /**
     * Get a user's entry from the configured backend: the requested attributes, the groups and whether
     * the roles lookup interceptor ran the roles lookup for that user
     * @param username The username
     * @param attributeNames The attributes to return, if the user entry has them
     * @return the user's attributes (the first value of each, keyed by the requested name), groups and
     *         whether the roles lookup was applied
     */
    public UserLookupResult lookupUser(String username, String... attributeNames) throws Exception {
        SearchRequest searchRequest = new SearchRequestImpl();
        searchRequest.setBase(new Dn(directoryService.getSchemaManager(), baseDn));
        searchRequest.setScope(SearchScope.SUBTREE);
        // Escape the username: a value such as "*" would otherwise match any user
        searchRequest.setFilter("(uid=" + FilterEncoder.encodeFilterValue(username) + ")");
        searchRequest.addAttributes("*");

        try (Cursor<Entry> cursor = directoryService.getAdminSession().search(searchRequest)) {
            if (cursor.next()) {
                Entry entry = cursor.get();
                // The roles lookup interceptor looks up roles for each user entry the search returns
                return new UserLookupResult(true, getAttributes(entry, attributeNames), getGroups(entry), hasRolesLookupInterceptor);
            }
        }
        // No entry, no roles lookup
        return UserLookupResult.notFound();
    }

    private static Map<String, String> getAttributes(Entry entry, String... attributeNames) throws LdapException {
        final Map<String, String> attributes = new LinkedHashMap<>();
        for (String attributeName : attributeNames) {
            final Attribute attribute = entry.get(attributeName);
            final String value = attribute != null && attribute.size() > 0 && attribute.isHumanReadable() ? attribute.getString() : null;
            if (value != null) {
                attributes.put(attributeName, value);
            }
        }
        return attributes;
    }

    private List<String> getGroups(Entry entry) {
        List<String> groups = new ArrayList<>();
        Attribute memberOf = entry.get("memberOf");
        if (memberOf != null) {
            for (Value value : memberOf) {
                try {
                    Dn groupDn = new Dn(value.getString());
                    String groupName = LdapUtils.extractGroupName(groupDn);
                    // A full group DN (cn=role,ou=groups,...) is always resolved. A bare
                    // RDN (cn=role) is only produced by the roles lookup interceptor when
                    // no template group DN was available (see LDAPRolesLookupInterceptor#addRoleAttribute),
                    // so only accept it when that interceptor is active.
                    if (groupName != null && (groupDn.size() > 1 || hasRolesLookupInterceptor)) {
                        groups.add(groupName);
                    }
                } catch (LdapInvalidDnException e) {
                    // Skip memberOf values that are not valid DNs
                }
            }
        }
        return groups;
    }

    /**
     * Check if the LDAP server is currently running.
     *
     * @return true if the server is running, false otherwise
     */
    public boolean isRunning() {
        return ldapServer != null && ldapServer.isStarted();
    }

}
