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

import org.apache.directory.api.ldap.codec.api.ControlFactory;
import org.apache.directory.api.ldap.model.cursor.EntryCursor;
import org.apache.directory.api.ldap.model.exception.LdapAuthenticationException;
import org.apache.directory.api.ldap.model.exception.LdapException;
import org.apache.directory.api.ldap.model.exception.LdapProtocolErrorException;
import org.apache.directory.api.ldap.model.cursor.SearchCursor;
import org.apache.directory.api.ldap.model.message.Control;
import org.apache.directory.api.ldap.model.message.Response;
import org.apache.directory.api.ldap.model.message.ResultCodeEnum;
import org.apache.directory.api.ldap.model.message.SearchRequest;
import org.apache.directory.api.ldap.model.message.SearchRequestImpl;
import org.apache.directory.api.ldap.model.message.SearchResultEntry;
import org.apache.directory.api.ldap.model.message.SearchScope;
import org.apache.directory.ldap.client.api.LdapConnection;
import org.apache.directory.ldap.client.api.LdapNetworkConnection;
import org.apache.directory.server.core.api.interceptor.Interceptor;
import org.apache.knox.gateway.util.X509CertificateUtil;
import org.apache.knox.gateway.config.GatewayConfig;
import org.apache.knox.gateway.config.impl.GatewayConfigImpl;
import org.apache.knox.gateway.services.security.AliasService;
import org.apache.knox.gateway.services.security.MasterService;
import org.apache.knox.gateway.services.security.impl.DefaultAliasService;
import org.apache.knox.gateway.services.security.impl.DefaultKeystoreService;
import org.apache.knox.gateway.services.ldap.control.RolesLookupBypassControlFactory;
import org.apache.knox.gateway.services.ldap.model.constants.SchemaConstants;
import org.easymock.EasyMock;
import org.apache.directory.api.ldap.model.entry.DefaultEntry;
import org.apache.directory.api.ldap.model.entry.Entry;
import org.apache.directory.api.ldap.model.name.Dn;
import org.apache.directory.api.ldap.model.schema.SchemaManager;
import org.apache.knox.gateway.services.ldap.interceptor.UserSearchInterceptor;
import org.junit.Test;
import org.junit.Before;
import org.junit.After;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

import java.io.File;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.attribute.FileTime;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import static org.easymock.EasyMock.expect;
import static org.easymock.EasyMock.replay;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.fail;

/**
 * Unit tests for KnoxLDAPServerManager.
 */
public class KnoxLDAPServerManagerTest {

    private static final String BIND_DN = "uid=knox,ou=system";
    private static final String BIND_PASSWORD = "knox-password";
    private static final String KEYSTORE_PASSWORD = "keystore-password";
    private static final String SSL_KEYSTORE_ALIAS = "gateway_ldap_ssl_keystore_password";
    public static final String BASE_DN = "dc=test,dc=com";
    private static final String ALICE_DN = "uid=alice,ou=people," + BASE_DN;

    private KnoxLDAPServerManager serverManager;
    private File tempWorkDir;
    private File tempLdapFile;
    private File tempKeystore;
    private int port;

    @Before
    public void setUp() throws Exception {
        // By default no bind password is stored in the credential store, so the server
        // runs with anonymous access (the historical behavior). Bind-enforcing tests
        // rebuild the manager via useBindPassword(...).
        serverManager = new KnoxLDAPServerManager(aliasServiceReturning(null));

        // Create temporary work directory
        tempWorkDir = File.createTempFile("knox-ldap-work", "");
        tempWorkDir.delete();
        tempWorkDir.mkdirs();
        tempWorkDir.deleteOnExit();

        // Create temporary LDAP data file
        tempLdapFile = File.createTempFile("ldap-test", ".json");
        tempLdapFile.deleteOnExit();

        try (java.io.BufferedWriter writer = java.nio.file.Files.newBufferedWriter(tempLdapFile.toPath(), java.nio.charset.StandardCharsets.UTF_8)) {
            writer.write("{\"users\":[{\"dn\":\"uid=admin,ou=people,dc=test,dc=com\",\"uid\":\"admin\",\"cn\":\"Administrator\",\"userPassword\":\"admin-password\"}],\"groups\":[]}");
        }

        // pick an unused port
        try (ServerSocket socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }
    }

    @After
    public void tearDown() throws Exception {
        if (serverManager != null) {
            try {
                serverManager.stop();
            } catch (Exception e) {
                // Ignore cleanup errors
            }
        }
        cleanupTempFiles();
    }

    @Test
    public void testInitializeWithNoInterceptors() throws Exception {
        GatewayConfig mockConfig = EasyMock.createNiceMock(GatewayConfig.class);
        expect(mockConfig.getGatewayDataDir()).andReturn(tempWorkDir.getParent()).anyTimes();
        expect(mockConfig.getLDAPPort()).andReturn(port).anyTimes();
        expect(mockConfig.getLDAPBaseDN()).andReturn(BASE_DN).anyTimes();
        expect(mockConfig.getLDAPInterceptorNames()).andReturn(null).anyTimes();
        replay(mockConfig);

        serverManager.initialize(mockConfig);

        assertEquals("Port should be set correctly", port, serverManager.getPort());
        assertEquals("Base DN should be set correctly", BASE_DN, serverManager.getBaseDn());
        assertFalse("Should not be running after initialize", serverManager.isRunning());
    }

    @Test
    public void testInitializeWithFileBackend() throws Exception {
        GatewayConfig mockConfig = EasyMock.createNiceMock(GatewayConfig.class);
        expect(mockConfig.getGatewayDataDir()).andReturn(tempWorkDir.getParent()).anyTimes();
        expect(mockConfig.getLDAPPort()).andReturn(port).anyTimes();
        expect(mockConfig.getLDAPBaseDN()).andReturn(BASE_DN).anyTimes();
        expect(mockConfig.getLDAPInterceptorNames()).andReturn(List.of("filebackend")).anyTimes();
        expect(mockConfig.getLDAPBackendDataFile()).andReturn(tempLdapFile.getAbsolutePath()).anyTimes();
        Map<String, String> backendConfig = createFileBackendInterceptorConfig();
        expect(mockConfig.getLDAPInterceptorConfig("filebackend")).andReturn(backendConfig).anyTimes();
        replay(mockConfig);

        serverManager.initialize(mockConfig);

        assertEquals("Port should be set correctly", port, serverManager.getPort());
        assertEquals("Base DN should be set correctly", BASE_DN, serverManager.getBaseDn());
        assertFalse("Should not be running after initialize", serverManager.isRunning());
    }

    @Test
    public void testInitializeWithLdapBackend() throws Exception {
        GatewayConfig mockConfig = EasyMock.createNiceMock(GatewayConfig.class);
        expect(mockConfig.getGatewayDataDir()).andReturn(tempWorkDir.getParent()).anyTimes();
        expect(mockConfig.getLDAPPort()).andReturn(port).anyTimes();
        expect(mockConfig.getLDAPBaseDN()).andReturn(BASE_DN).anyTimes();
        expect(mockConfig.getLDAPInterceptorNames()).andReturn(List.of("ldapbackend")).anyTimes();
        Map<String, String> backendConfig = createLdapBackendInterceptorConfig();
        expect(mockConfig.getLDAPInterceptorConfig("ldapbackend")).andReturn(backendConfig).anyTimes();
        replay(mockConfig);

        serverManager.initialize(mockConfig);

        assertEquals("Port should be set correctly", port, serverManager.getPort());
        assertEquals("Base DN should be set correctly", BASE_DN, serverManager.getBaseDn());
        assertFalse("Should not be running after initialize", serverManager.isRunning());
    }

    @Test(expected = Exception.class)
    public void testInitializeWithInvalidInterceptorType() throws Exception {
        GatewayConfig mockConfig = EasyMock.createNiceMock(GatewayConfig.class);
        expect(mockConfig.getGatewayDataDir()).andReturn(tempWorkDir.getParent()).anyTimes();
        expect(mockConfig.getLDAPInterceptorNames()).andReturn(List.of("invalid")).anyTimes();
        Map<String, String> backendConfig = new HashMap<>();
        backendConfig.put("interceptorType", "badinterceptor");
        expect(mockConfig.getLDAPInterceptorConfig("invalid")).andReturn(new HashMap<>()).anyTimes();
        replay(mockConfig);

        serverManager.initialize(mockConfig);
    }

    @Test
    public void testInitializeWithMultipleBackends() throws Exception {
        GatewayConfig mockConfig = EasyMock.createNiceMock(GatewayConfig.class);
        expect(mockConfig.getGatewayDataDir()).andReturn(tempWorkDir.getParent()).anyTimes();
        expect(mockConfig.getLDAPPort()).andReturn(port).anyTimes();
        expect(mockConfig.getLDAPBaseDN()).andReturn(BASE_DN).anyTimes();
        expect(mockConfig.getLDAPInterceptorNames()).andReturn(List.of("filebackend", "ldapbackend")).anyTimes();
        expect(mockConfig.getLDAPBackendDataFile()).andReturn(tempLdapFile.getAbsolutePath()).anyTimes();
        Map<String, String> fileBackendConfig = createFileBackendInterceptorConfig();
        expect(mockConfig.getLDAPInterceptorConfig("filebackend")).andReturn(fileBackendConfig).anyTimes();
        Map<String, String> ldapBackendConfig = createLdapBackendInterceptorConfig();
        expect(mockConfig.getLDAPInterceptorConfig("ldapbackend")).andReturn(ldapBackendConfig).anyTimes();
        replay(mockConfig);

        serverManager.initialize(mockConfig);

        assertEquals("Port should be set correctly", port, serverManager.getPort());
        assertEquals("Base DN should be set correctly", BASE_DN, serverManager.getBaseDn());
        assertFalse("Should not be running after initialize", serverManager.isRunning());
    }

    @Test
    public void testInitializeWithBindConfig() throws Exception {
        useBindPassword(BIND_PASSWORD);
        GatewayConfig mockConfig = EasyMock.createNiceMock(GatewayConfig.class);
        expect(mockConfig.getGatewayDataDir()).andReturn(tempWorkDir.getParent()).anyTimes();
        expect(mockConfig.getLDAPPort()).andReturn(port).anyTimes();
        expect(mockConfig.getLDAPBaseDN()).andReturn(BASE_DN).anyTimes();
        expect(mockConfig.getLDAPBindUser()).andReturn(BIND_DN).anyTimes();
        expect(mockConfig.getLDAPInterceptorNames()).andReturn(List.of("filebackend")).anyTimes();
        expect(mockConfig.getLDAPBackendDataFile()).andReturn(tempLdapFile.getAbsolutePath()).anyTimes();
        expect(mockConfig.getLDAPInterceptorConfig("filebackend")).andReturn(createFileBackendInterceptorConfig()).anyTimes();
        replay(mockConfig);

        serverManager.initialize(mockConfig);
    }

    @Test(expected = IllegalArgumentException.class)
    public void testInitializeWithBadBindDn() throws Exception {
        useBindPassword(BIND_PASSWORD);
        GatewayConfig mockConfig = EasyMock.createNiceMock(GatewayConfig.class);
        expect(mockConfig.getGatewayDataDir()).andReturn(tempWorkDir.getParent()).anyTimes();
        expect(mockConfig.getLDAPPort()).andReturn(port).anyTimes();
        expect(mockConfig.getLDAPBaseDN()).andReturn(BASE_DN).anyTimes();
        expect(mockConfig.getLDAPBindUser()).andReturn("uid=bad,dc=unknown,dc=com").anyTimes();
        expect(mockConfig.getLDAPInterceptorNames()).andReturn(List.of("filebackend")).anyTimes();
        expect(mockConfig.getLDAPBackendDataFile()).andReturn(tempLdapFile.getAbsolutePath()).anyTimes();
        expect(mockConfig.getLDAPInterceptorConfig("filebackend")).andReturn(createFileBackendInterceptorConfig()).anyTimes();
        replay(mockConfig);

        serverManager.initialize(mockConfig);
    }

    @Test
    public void testLockFileCleanup() throws Exception {
        GatewayConfig mockConfig = EasyMock.createNiceMock(GatewayConfig.class);
        expect(mockConfig.getGatewayDataDir()).andReturn(tempWorkDir.getParent()).anyTimes();
        expect(mockConfig.getLDAPInterceptorNames()).andReturn(List.of("filebackend")).anyTimes();
        expect(mockConfig.getLDAPBackendDataFile()).andReturn(tempLdapFile.getAbsolutePath()).anyTimes();
        Map<String, String> backendConfig = createFileBackendInterceptorConfig();
        expect(mockConfig.getLDAPInterceptorConfig("filebackend")).andReturn(backendConfig).anyTimes();
        replay(mockConfig);

        // The manager will use tempWorkDir.getParent()/ldap-server as workDir
        File actualWorkDir = new File(tempWorkDir.getParent(), "ldap-server");
        actualWorkDir.mkdirs();

        // Create a lock file to simulate previous unclean shutdown
        File runDir = new File(actualWorkDir, "run");
        runDir.mkdirs();
        File lockFile = new File(runDir, "instance.lock");
        lockFile.createNewFile();
        assertTrue("Lock file should exist before initialization", lockFile.exists());

        serverManager.initialize(mockConfig);

        assertFalse("Lock file should be cleaned up during initialization", lockFile.exists());
    }

    @Test
    public void testGettersBeforeInitialization() {
        assertEquals("Port should be 0 before initialization", 0, serverManager.getPort());
        assertEquals("Base DN should be null before initialization", null, serverManager.getBaseDn());
        assertFalse("Should not be running before initialization", serverManager.isRunning());
    }

    @Test
    public void testStopBeforeStart() throws Exception {
        GatewayConfig mockConfig = EasyMock.createNiceMock(GatewayConfig.class);
        expect(mockConfig.getGatewayDataDir()).andReturn(tempWorkDir.getParent()).anyTimes();
        expect(mockConfig.getLDAPInterceptorNames()).andReturn(List.of("filebackend")).anyTimes();
        expect(mockConfig.getLDAPBackendDataFile()).andReturn(tempLdapFile.getAbsolutePath()).anyTimes();
        Map<String, String> backendConfig = createFileBackendInterceptorConfig();
        expect(mockConfig.getLDAPInterceptorConfig("filebackend")).andReturn(backendConfig).anyTimes();

        replay(mockConfig);

        serverManager.initialize(mockConfig);

        // Should not throw exception when stopping before starting
        serverManager.stop();
    }

    @Test
    public void testMultipleStopCalls() throws Exception {
        GatewayConfig mockConfig = EasyMock.createNiceMock(GatewayConfig.class);
        expect(mockConfig.getGatewayDataDir()).andReturn(tempWorkDir.getParent()).anyTimes();
        expect(mockConfig.getLDAPInterceptorNames()).andReturn(List.of("filebackend")).anyTimes();
        expect(mockConfig.getLDAPBackendDataFile()).andReturn(tempLdapFile.getAbsolutePath()).anyTimes();
        Map<String, String> backendConfig = createFileBackendInterceptorConfig();
        expect(mockConfig.getLDAPInterceptorConfig("filebackend")).andReturn(backendConfig).anyTimes();
        replay(mockConfig);

        serverManager.initialize(mockConfig);

        // Multiple stop calls should not throw exceptions
        serverManager.stop();
        serverManager.stop();
        serverManager.stop();
    }

    @Test(expected = Exception.class)
    public void testStartWithoutInitialize() throws Exception {
        // Should throw exception when starting without initialization
        serverManager.start();
    }

    @Test
    public void testStartWithNoInterceptors() throws Exception {
        GatewayConfig mockConfig = EasyMock.createNiceMock(GatewayConfig.class);
        expect(mockConfig.getGatewayDataDir()).andReturn(tempWorkDir.getParent()).anyTimes();
        expect(mockConfig.getLDAPPort()).andReturn(port).anyTimes();
        expect(mockConfig.getLDAPBaseDN()).andReturn(BASE_DN).anyTimes();
        expect(mockConfig.getLDAPInterceptorNames()).andReturn(null).anyTimes();
        replay(mockConfig);

        serverManager.initialize(mockConfig);

        serverManager.start();

        List<Interceptor> interceptors = serverManager.directoryService.getInterceptors();
        assertFalse(interceptors.stream().anyMatch(interceptor -> interceptor instanceof UserSearchInterceptor));
    }

    @Test
    public void testStartWithFileBackend() throws Exception {
        GatewayConfig mockConfig = EasyMock.createNiceMock(GatewayConfig.class);
        expect(mockConfig.getGatewayDataDir()).andReturn(tempWorkDir.getParent()).anyTimes();
        expect(mockConfig.getLDAPPort()).andReturn(port).anyTimes();
        expect(mockConfig.getLDAPBaseDN()).andReturn(BASE_DN).anyTimes();
        expect(mockConfig.getLDAPInterceptorNames()).andReturn(List.of("filebackend")).anyTimes();
        expect(mockConfig.getLDAPBackendDataFile()).andReturn(tempLdapFile.getAbsolutePath()).anyTimes();
        Map<String, String> backendConfig = createFileBackendInterceptorConfig();
        expect(mockConfig.getLDAPInterceptorConfig("filebackend")).andReturn(backendConfig).anyTimes();
        replay(mockConfig);

        serverManager.initialize(mockConfig);

        serverManager.start();

        UserSearchInterceptor interceptor = (UserSearchInterceptor) serverManager.directoryService.getInterceptor("filebackend");
        assertNotNull("Interceptor should not be null", interceptor);
        assertEquals("File backend dn should match configuration",
                backendConfig.get("baseDn"), interceptor.getBackend().getBaseDn());
        // LdapNoSuchObjectException will be thrown if expected partition does not exist
        serverManager.directoryService.getPartitionNexus().getPartition(
                new Dn(serverManager.directoryService.getSchemaManager(), interceptor.getBackend().getBaseDn()));
    }

    @Test
    public void testStartWithLdapProxyBackend() throws Exception {
        GatewayConfig mockConfig = EasyMock.createNiceMock(GatewayConfig.class);
        expect(mockConfig.getGatewayDataDir()).andReturn(tempWorkDir.getParent()).anyTimes();
        expect(mockConfig.getLDAPPort()).andReturn(port).anyTimes();
        expect(mockConfig.getLDAPBaseDN()).andReturn("dc=proxy,dc=com").anyTimes();
        expect(mockConfig.getLDAPInterceptorNames()).andReturn(List.of("ldapbackend")).anyTimes();
        Map<String, String> backendConfig = createLdapBackendInterceptorConfig();
        expect(mockConfig.getLDAPInterceptorConfig("ldapbackend")).andReturn(backendConfig).anyTimes();
        replay(mockConfig);

        serverManager.initialize(mockConfig);

        serverManager.start();

        // Ensure that the partitions are created and backends registered with the UserSearchInterceptor
        UserSearchInterceptor interceptor = (UserSearchInterceptor) serverManager.directoryService.getInterceptor("ldapbackend");
        assertNotNull("Interceptor should not be null", interceptor);
        assertEquals("LDAP backend dn should match configuration",
                backendConfig.get("remoteBaseDn"), interceptor.getBackend().getBaseDn());
        // LdapNoSuchObjectException will be thrown if expected partition does not exist
        serverManager.directoryService.getPartitionNexus().getPartition(
                new Dn(serverManager.directoryService.getSchemaManager(), interceptor.getBackend().getBaseDn()));
    }

    @Test
    public void testStartWithLdapProxyBackendWithOtherObjectClasses() throws Exception {
        // test against conventional
        Map<String, String> dnObjectClasses = new HashMap<>();
        dnObjectClasses.put("dc=company,dc=test,dc=case,dc=org", "domain");
        dnObjectClasses.put("o=company,dc=test,dc=case,dc=org", "organization");
        dnObjectClasses.put("ou=engineering,dc=test,dc=case,dc=org", "organizationalUnit");
        dnObjectClasses.put("c=us,dc=test,dc=case,dc=org", "country");
        dnObjectClasses.put("cn=other,dc=test,dc=case,dc=org", "locality");
        dnObjectClasses.put("l=austin,dc=test,dc=case,dc=org", "locality");
        // unexpected DNs for backend base dn
        dnObjectClasses.put("uid=accounts,dc=test,dc=case,dc=org", "locality");

        for (Map.Entry<String, String> testcase : dnObjectClasses.entrySet()) {
            // reset the server manager for the next test
            tearDown();
            setUp();

            verifyRemoteBaseDnHandling(testcase.getKey(), testcase.getValue());
        }
    }

    private void verifyRemoteBaseDnHandling(String baseDn, String expectedObjectClass) throws Exception {
        GatewayConfig mockConfig = EasyMock.createNiceMock(GatewayConfig.class);
        expect(mockConfig.getGatewayDataDir()).andReturn(tempWorkDir.getParent()).anyTimes();
        expect(mockConfig.getLDAPPort()).andReturn(port).anyTimes();
        expect(mockConfig.getLDAPBaseDN()).andReturn("dc=proxy,dc=com").anyTimes();
        expect(mockConfig.getLDAPInterceptorNames()).andReturn(List.of("ldapbackend")).anyTimes();
        Map<String, String> backendConfig = createLdapBackendInterceptorConfig();
        backendConfig.put("remoteBaseDn", baseDn);
        expect(mockConfig.getLDAPInterceptorConfig("ldapbackend")).andReturn(backendConfig).anyTimes();
        replay(mockConfig);

        serverManager.initialize(mockConfig);

        serverManager.start();

        // Ensure that the partitions are created and backends registered with the UserSearchInterceptor
        UserSearchInterceptor interceptor = (UserSearchInterceptor) serverManager.directoryService.getInterceptor("ldapbackend");
        assertNotNull("Interceptor should not be null", interceptor);
        assertEquals("LDAP backend dn should match configuration",
                backendConfig.get("remoteBaseDn"), interceptor.getBackend().getBaseDn());
        // LdapNoSuchObjectException will be thrown if expected partition does not exist
        serverManager.directoryService.getPartitionNexus().getPartition(
                new Dn(serverManager.directoryService.getSchemaManager(), interceptor.getBackend().getBaseDn()));
        Entry entry = serverManager.directoryService.getAdminSession().lookup(new Dn(baseDn));
        assertTrue("Entry objectclass for " + baseDn + " should match " + expectedObjectClass,
                entry.hasObjectClass(expectedObjectClass));
    }

    @Test
    public void testLdapBackendPasswordAliasIsResolved() throws Exception {
        final String alias = "my-ad-password";
        final String secret = "s3cr3t-ad-pass";
        final String aliasRef = AliasService.ALIAS_PREFIX + alias + "}";

        AliasService aliasService = EasyMock.createNiceMock(AliasService.class);
        expect(aliasService.isAlias(aliasRef)).andReturn(true).anyTimes();
        expect(aliasService.extractAlias(aliasRef)).andReturn(alias).anyTimes();
        expect(aliasService.getPasswordFromAliasForGateway(alias)).andReturn(secret.toCharArray()).anyTimes();
        replay(aliasService);
        serverManager = new KnoxLDAPServerManager(aliasService);

        Map<String, String> backendConfig = createLdapBackendInterceptorConfig();
        backendConfig.put("systemPassword", aliasRef);

        initializeWithLdapBackendConfig(backendConfig);

        // createInterceptors mutates the interceptor config map in place before it reaches the backend.
        assertEquals("Alias reference should be resolved to the credential-store secret",
                secret, backendConfig.get("systemPassword"));
    }

    @Test
    public void testReloadResolvesPasswordAliasChangedByAnotherProcess() throws Exception {
        final String alias = "my-ad-password";
        final String aliasRef = AliasService.ALIAS_PREFIX + alias + "}";

        MasterService masterService = EasyMock.createNiceMock(MasterService.class);
        expect(masterService.getMasterSecret()).andReturn("master-secret".toCharArray()).anyTimes();
        replay(masterService);

        GatewayConfigImpl gatewayConfig = new GatewayConfigImpl();
        gatewayConfig.set(GatewayConfigImpl.SECURITY_DIR, new File(tempWorkDir, "security").getAbsolutePath());

        DefaultKeystoreService keystoreService = new DefaultKeystoreService();
        keystoreService.setMasterService(masterService);
        keystoreService.init(gatewayConfig, Collections.emptyMap());
        DefaultAliasService aliasService = new DefaultAliasService();
        aliasService.setKeystoreService(keystoreService);
        aliasService.setMasterService(masterService);
        aliasService.init(gatewayConfig, Collections.emptyMap());

        aliasService.addAliasForCluster(AliasService.NO_CLUSTER_NAME, alias, "old-ad-pass");
        Path credentialStore = Paths.get(gatewayConfig.getGatewayKeystoreDir(), AliasService.NO_CLUSTER_NAME
                + DefaultKeystoreService.CREDENTIALS_SUFFIX + gatewayConfig.getCredentialStoreType().toLowerCase(Locale.ROOT));
        FileTime lastModifiedTime = FileTime.fromMillis(System.currentTimeMillis() - TimeUnit.HOURS.toMillis(1));
        Files.setLastModifiedTime(credentialStore, lastModifiedTime);
        serverManager = new KnoxLDAPServerManager(aliasService);

        Map<String, String> backendConfig = createLdapBackendInterceptorConfig();
        backendConfig.put("systemPassword", aliasRef);
        initializeWithLdapBackendConfig(backendConfig);
        assertEquals("old-ad-pass", backendConfig.get("systemPassword"));

        DefaultKeystoreService knoxCli = new DefaultKeystoreService();
        knoxCli.setMasterService(masterService);
        knoxCli.init(gatewayConfig, Collections.emptyMap());
        knoxCli.addCredentialForCluster(AliasService.NO_CLUSTER_NAME, alias, "new-ad-pass");
        Files.setLastModifiedTime(credentialStore, FileTime.fromMillis(lastModifiedTime.toMillis() + 1000L));

        serverManager.stop();
        Map<String, String> reloadedBackendConfig = createLdapBackendInterceptorConfig();
        reloadedBackendConfig.put("systemPassword", aliasRef);
        initializeWithLdapBackendConfig(reloadedBackendConfig);
        assertEquals("new-ad-pass", reloadedBackendConfig.get("systemPassword"));
    }

    @Test
    public void testLdapBackendLiteralPasswordIsUnchanged() throws Exception {
        // Default alias service (setUp) resolves nothing; a literal password is not an alias.
        Map<String, String> backendConfig = createLdapBackendInterceptorConfig();
        assertEquals("admin-password", backendConfig.get("systemPassword"));

        initializeWithLdapBackendConfig(backendConfig);

        assertEquals("A literal password must be passed through untouched",
                "admin-password", backendConfig.get("systemPassword"));
    }

    @Test
    public void testLdapBackendUnresolvablePasswordAliasIsLeftUnchanged() throws Exception {
        final String aliasRef = AliasService.ALIAS_PREFIX + "missing}";

        AliasService aliasService = EasyMock.createNiceMock(AliasService.class);
        expect(aliasService.isAlias(aliasRef)).andReturn(true).anyTimes();
        expect(aliasService.extractAlias(aliasRef)).andReturn("missing").anyTimes();
        expect(aliasService.getPasswordFromAliasForGateway("missing")).andReturn(null).anyTimes();
        replay(aliasService);
        serverManager = new KnoxLDAPServerManager(aliasService);

        Map<String, String> backendConfig = createLdapBackendInterceptorConfig();
        backendConfig.put("systemPassword", aliasRef);

        initializeWithLdapBackendConfig(backendConfig);

        // An unresolvable alias is left untouched (and logged at ERROR); the backend bind then fails
        // naturally rather than the alias silently resolving to a different credential.
        assertEquals("An unresolvable alias should be left as-is",
                aliasRef, backendConfig.get("systemPassword"));
    }

    @Test
    public void testLdapBackendPasswordAliasIsNotRetriedByDefault() throws Exception {
        final String aliasRef = AliasService.ALIAS_PREFIX + "missing}";

        AliasService aliasService = EasyMock.createNiceMock(AliasService.class);
        expect(aliasService.isAlias(aliasRef)).andReturn(true).anyTimes();
        expect(aliasService.extractAlias(aliasRef)).andReturn("missing").anyTimes();
        final AtomicInteger lookups = countNullLookups(aliasService, "missing");
        replay(aliasService);
        serverManager = new KnoxLDAPServerManager(aliasService);

        Map<String, String> backendConfig = createLdapBackendInterceptorConfig();
        backendConfig.put("systemPassword", aliasRef);

        initializeWithLdapBackendConfig(backendConfig);

        assertEquals(aliasRef, backendConfig.get("systemPassword"));
        assertEquals("With retries disabled (the default) the alias should be looked up exactly once", 1, lookups.get());
    }

    @Test
    public void testLdapBackendPasswordAliasIsResolvedOnRetry() throws Exception {
        final String alias = "my-ad-password";
        final String secret = "s3cr3t-ad-pass";
        final String aliasRef = AliasService.ALIAS_PREFIX + alias + "}";

        AliasService aliasService = EasyMock.createNiceMock(AliasService.class);
        expect(aliasService.isAlias(aliasRef)).andReturn(true).anyTimes();
        expect(aliasService.extractAlias(aliasRef)).andReturn(alias).anyTimes();
        // Not persisted yet on the first two lookups, then available
        final AtomicInteger lookups = new AtomicInteger();
        expect(aliasService.getPasswordFromAliasForGateway(alias)).andAnswer(() ->
                lookups.incrementAndGet() > 2 ? secret.toCharArray() : null).anyTimes();
        replay(aliasService);
        serverManager = new KnoxLDAPServerManager(aliasService);

        Map<String, String> backendConfig = createLdapBackendInterceptorConfig();
        backendConfig.put("systemPassword", aliasRef);

        initializeWithLdapBackendConfig(backendConfig, 5, 1);

        assertEquals("Alias reference should be resolved once it appears in the credential store",
                secret, backendConfig.get("systemPassword"));
        assertEquals("Retries should stop as soon as the alias resolves", 3, lookups.get());
    }

    @Test
    public void testLdapBackendPasswordAliasIsLeftUnchangedAfterRetriesAreExhausted() throws Exception {
        final String aliasRef = AliasService.ALIAS_PREFIX + "missing}";
        final String trustStoreAliasRef = AliasService.ALIAS_PREFIX + "missing-truststore}";

        AliasService aliasService = EasyMock.createNiceMock(AliasService.class);
        expect(aliasService.isAlias(aliasRef)).andReturn(true).anyTimes();
        expect(aliasService.extractAlias(aliasRef)).andReturn("missing").anyTimes();
        expect(aliasService.isAlias(trustStoreAliasRef)).andReturn(true).anyTimes();
        expect(aliasService.extractAlias(trustStoreAliasRef)).andReturn("missing-truststore").anyTimes();
        final AtomicInteger lookups = countNullLookups(aliasService, "missing");
        final AtomicInteger trustStoreLookups = countNullLookups(aliasService, "missing-truststore");
        replay(aliasService);
        serverManager = new KnoxLDAPServerManager(aliasService);

        Map<String, String> backendConfig = createLdapBackendInterceptorConfig();
        backendConfig.put("systemPassword", aliasRef);
        backendConfig.put("trustStorePassword", trustStoreAliasRef);

        initializeWithLdapBackendConfig(backendConfig, 2, 1);

        assertEquals(aliasRef, backendConfig.get("systemPassword"));
        assertEquals(trustStoreAliasRef, backendConfig.get("trustStorePassword"));
        // One initial lookup plus two retries, for each pending alias
        assertEquals(3, lookups.get());
        assertEquals(3, trustStoreLookups.get());
    }

    @Test
    public void testStartWithMultipleBackends() throws Exception {
        GatewayConfig mockConfig = EasyMock.createNiceMock(GatewayConfig.class);
        expect(mockConfig.getGatewayDataDir()).andReturn(tempWorkDir.getParent()).anyTimes();
        expect(mockConfig.getLDAPPort()).andReturn(port).anyTimes();
        expect(mockConfig.getLDAPBaseDN()).andReturn(BASE_DN).anyTimes();
        expect(mockConfig.getLDAPInterceptorNames()).andReturn(List.of("filebackend", "ldapbackend")).anyTimes();
        expect(mockConfig.getLDAPBackendDataFile()).andReturn(tempLdapFile.getAbsolutePath()).anyTimes();
        Map<String, String> fileBackendConfig = createFileBackendInterceptorConfig();
        expect(mockConfig.getLDAPInterceptorConfig("filebackend")).andReturn(fileBackendConfig).anyTimes();
        Map<String, String> ldapBackendConfig = createLdapBackendInterceptorConfig();
        expect(mockConfig.getLDAPInterceptorConfig("ldapbackend")).andReturn(ldapBackendConfig).anyTimes();
        replay(mockConfig);

        serverManager.initialize(mockConfig);

        serverManager.start();

        // assert that interceptors are found in reverse order
        List<String> expectedInterceptorOrder = new ArrayList<>();
        expectedInterceptorOrder.addAll(mockConfig.getLDAPInterceptorNames());
        Collections.reverse(expectedInterceptorOrder);
        List<String> interceptorNames = serverManager.directoryService.getInterceptors().stream()
                .map(Interceptor::getName)
                .filter(name -> expectedInterceptorOrder.contains(name))
                .collect(Collectors.toList());
        assertEquals("Interceptors should be added to directory service in the order specified by the config",
                expectedInterceptorOrder, interceptorNames);

        // Ensure that the partitions are created and backends registered with the file backend interceptor
        UserSearchInterceptor fileInterceptor = (UserSearchInterceptor) serverManager.directoryService.getInterceptor("filebackend");
        assertNotNull("Interceptor should not be null", fileInterceptor);
        assertEquals("File backend dn should match configuration",
                fileBackendConfig.get("baseDn"), fileInterceptor.getBackend().getBaseDn());
        // LdapNoSuchObjectException will be thrown if expected partition does not exist
        serverManager.directoryService.getPartitionNexus().getPartition(
                new Dn(serverManager.directoryService.getSchemaManager(), fileInterceptor.getBackend().getBaseDn()));

        // Ensure that the partitions are created and backends registered with the ldap backend interceptor
        UserSearchInterceptor ldapInterceptor = (UserSearchInterceptor) serverManager.directoryService.getInterceptor("ldapbackend");
        assertNotNull("Interceptor should not be null", ldapInterceptor);
        assertEquals("LDAP backend dn should match configuration",
                ldapBackendConfig.get("remoteBaseDn"), ldapInterceptor.getBackend().getBaseDn());
        // LdapNoSuchObjectException will be thrown if expected partition does not exist
        serverManager.directoryService.getPartitionNexus().getPartition(
                new Dn(serverManager.directoryService.getSchemaManager(), ldapInterceptor.getBackend().getBaseDn()));
    }

    @Test
    public void testStartWithMultipleBackendsIdCollision() throws Exception {
        // Partitions are created using the interceptor name as an id. Whitespace is removed from the
        // id, but this could result in id collisions and failure to create the partitions. This test
        // checks that partitions will still be created for the DNs even if the interceptor names
        // collide.
        GatewayConfig mockConfig = EasyMock.createNiceMock(GatewayConfig.class);
        expect(mockConfig.getGatewayDataDir()).andReturn(tempWorkDir.getParent()).anyTimes();
        expect(mockConfig.getLDAPPort()).andReturn(port).anyTimes();
        expect(mockConfig.getLDAPBaseDN()).andReturn(BASE_DN).anyTimes();
        expect(mockConfig.getLDAPInterceptorNames()).andReturn(List.of("ldapbackend", "ldap backend")).anyTimes();
        expect(mockConfig.getLDAPBackendDataFile()).andReturn(tempLdapFile.getAbsolutePath()).anyTimes();
        Map<String, String> ldapBackendConfig = createLdapBackendInterceptorConfig();
        expect(mockConfig.getLDAPInterceptorConfig("ldapbackend")).andReturn(ldapBackendConfig).anyTimes();
        Map<String, String> ldapBackendConfig2 = createLdapBackendInterceptorConfig();
        ldapBackendConfig2.put("remoteBaseDn", "dc=ldapbackend,dc=example,dc=org");
        expect(mockConfig.getLDAPInterceptorConfig("ldap backend")).andReturn(ldapBackendConfig2).anyTimes();
        replay(mockConfig);

        serverManager.initialize(mockConfig);

        serverManager.start();

        // Ensure that the partitions are created and backends registered with the ldap backend interceptor
        UserSearchInterceptor ldapInterceptor = (UserSearchInterceptor) serverManager.directoryService.getInterceptor("ldapbackend");
        assertNotNull("Interceptor should not be null", ldapInterceptor);
        assertEquals("LDAP backend dn should match configuration",
                ldapBackendConfig.get("remoteBaseDn"), ldapInterceptor.getBackend().getBaseDn());
        // LdapNoSuchObjectException will be thrown if expected partition does not exist
        serverManager.directoryService.getPartitionNexus().getPartition(
                new Dn(serverManager.directoryService.getSchemaManager(), ldapInterceptor.getBackend().getBaseDn()));

        // Ensure that the partitions are created and backends registered with the ldap backend interceptor
        UserSearchInterceptor ldapInterceptor2 = (UserSearchInterceptor) serverManager.directoryService.getInterceptor("ldap backend");
        assertNotNull("Interceptor should not be null", ldapInterceptor2);
        assertEquals("LDAP backend dn should match configuration",
                ldapBackendConfig2.get("remoteBaseDn"), ldapInterceptor2.getBackend().getBaseDn());
        // LdapNoSuchObjectException will be thrown if expected partition does not exist
        serverManager.directoryService.getPartitionNexus().getPartition(
                new Dn(serverManager.directoryService.getSchemaManager(), ldapInterceptor2.getBackend().getBaseDn()));
    }

    @Test
    public void testStartRegistersRolesLookupBypassControl() throws Exception {
        GatewayConfig mockConfig = EasyMock.createNiceMock(GatewayConfig.class);
        expect(mockConfig.getGatewayDataDir()).andReturn(tempWorkDir.getParent()).anyTimes();
        expect(mockConfig.getLDAPPort()).andReturn(port).anyTimes();
        expect(mockConfig.getLDAPBaseDN()).andReturn(BASE_DN).anyTimes();
        expect(mockConfig.getLDAPInterceptorNames()).andReturn(List.of()).anyTimes();
        replay(mockConfig);

        serverManager.initialize(mockConfig);

        serverManager.start();

        Map<String, ControlFactory<? extends Control>> controlFactoryMap = serverManager.directoryService.getLdapCodecService().getRequestControlFactories();
        assertTrue(controlFactoryMap.containsKey(SchemaConstants.ROLES_LOOKUP_BYPASS_CONTROL_OID));
        assertTrue(controlFactoryMap.get(SchemaConstants.ROLES_LOOKUP_BYPASS_CONTROL_OID) instanceof RolesLookupBypassControlFactory);
    }

    @Test
    public void testGetUserGroupsResolvesBareRdnRolesWhenRolesLookupActive() throws Exception {
        serverManager.initialize(createNoInterceptorConfig());
        serverManager.start();

        // The roles lookup interceptor stores roles that have no template group DN as a bare
        // RDN (cn=role) with no trailing DN components - exactly the "no groups at all" case.
        addUserWithMemberOf("sam", "cn=platform:admin-sam", "cn=ml-workspace-abc:viewer-sam");
        setRolesLookupInterceptorFlag(true);

        List<String> groups = serverManager.getUserGroups("sam");

        assertEquals("Both bare-RDN roles should be resolved as groups", 2, groups.size());
        assertTrue("Expected platform:admin-sam among " + groups, groups.contains("platform:admin-sam"));
        assertTrue("Expected ml-workspace-abc:viewer-sam among " + groups, groups.contains("ml-workspace-abc:viewer-sam"));
    }

    @Test
    public void testGetUserGroupsIgnoresBareRdnWhenRolesLookupInactive() throws Exception {
        serverManager.initialize(createNoInterceptorConfig());
        serverManager.start();

        // A real group DN (with a comma) alongside a bare cn= RDN. Without the roles lookup
        // interceptor a bare RDN is unexpected data and must be skipped, while the full DN
        // group is still resolved.
        addUserWithMemberOf("sam", "cn=analysts,ou=groups,dc=test,dc=com", "cn=platform:admin-sam");
        setRolesLookupInterceptorFlag(false);

        List<String> groups = serverManager.getUserGroups("sam");

        assertEquals("Only the full-DN group should be resolved when roles lookup is inactive",
                List.of("analysts"), groups);
    }

    @Test
    public void testLookupUserGroupsRolesLookupNotAppliedWhenUserNotFound() throws Exception {
        serverManager.initialize(createNoInterceptorConfig());
        serverManager.start();

        // The roles lookup interceptor looks up roles per returned user entry: with no entry, no lookup
        // happened even though the interceptor is configured.
        setRolesLookupInterceptorFlag(true);

        UserGroupsLookupResult result = serverManager.lookupUserGroups("not-in-ldap");

        assertTrue(result.groups().isEmpty());
        assertFalse("Roles lookup must not be reported as applied for a user not found", result.rolesLookupApplied());
    }

    @Test
    public void testLookupUserGroupsRolesLookupAppliedWhenUserFound() throws Exception {
        serverManager.initialize(createNoInterceptorConfig());
        serverManager.start();

        addUserWithMemberOf("sam", "cn=platform:admin-sam");
        setRolesLookupInterceptorFlag(true);

        UserGroupsLookupResult result = serverManager.lookupUserGroups("sam");

        assertEquals(List.of("platform:admin-sam"), result.groups());
        assertTrue(result.rolesLookupApplied());
    }

    @Test
    public void testLookupUserGroupsRolesLookupNotAppliedWithoutInterceptor() throws Exception {
        serverManager.initialize(createNoInterceptorConfig());
        serverManager.start();

        addUserWithMemberOf("sam", "cn=analysts,ou=groups,dc=test,dc=com");
        setRolesLookupInterceptorFlag(false);

        UserGroupsLookupResult result = serverManager.lookupUserGroups("sam");

        assertEquals(List.of("analysts"), result.groups());
        assertFalse(result.rolesLookupApplied());
    }

    @Test
    public void testLookupUserReturnsRequestedAttributesAndGroups() throws Exception {
        serverManager.initialize(createNoInterceptorConfig());
        serverManager.start();

        addUserWithMemberOf("sam", "cn=analysts,ou=groups,dc=test,dc=com");
        setRolesLookupInterceptorFlag(false);

        UserLookupResult result = serverManager.lookupUser("sam", "cn", "sn", "givenName", "mail");

        assertTrue(result.found());
        // Only the requested attributes the entry has, keyed by the requested name
        assertEquals(Map.of("cn", "sam", "sn", "sam", "givenName", "sam", "mail", "sam@test.com"), result.attributes());
        assertEquals(List.of("analysts"), result.groups());
        assertFalse(result.rolesLookupApplied());
    }

    @Test
    public void testLookupUserDoesNotReturnUnrequestedAttributes() throws Exception {
        serverManager.initialize(createNoInterceptorConfig());
        serverManager.start();

        addUserWithMemberOf("sam");

        UserLookupResult result = serverManager.lookupUser("sam");

        assertTrue(result.found());
        assertTrue("No attribute (e.g. userPassword) should be returned unless requested", result.attributes().isEmpty());
    }

    @Test
    public void testLookupUserSkipsBinaryAttributes() throws Exception {
        serverManager.initialize(createNoInterceptorConfig());
        serverManager.start();

        addUserWithMemberOf("sam");

        UserLookupResult result = serverManager.lookupUser("sam", "cn", "userPassword");

        assertEquals(Map.of("cn", "sam"), result.attributes());
    }

    @Test
    public void testLookupUserNotFound() throws Exception {
        serverManager.initialize(createNoInterceptorConfig());
        serverManager.start();
        setRolesLookupInterceptorFlag(true);

        UserLookupResult result = serverManager.lookupUser("not-in-ldap", "cn");

        assertFalse(result.found());
        assertTrue(result.attributes().isEmpty());
        assertTrue(result.groups().isEmpty());
        assertFalse(result.rolesLookupApplied());
    }

    @Test
    public void testLookupUserRolesLookupApplied() throws Exception {
        serverManager.initialize(createNoInterceptorConfig());
        serverManager.start();

        addUserWithMemberOf("sam", "cn=platform:admin-sam");
        setRolesLookupInterceptorFlag(true);

        UserLookupResult result = serverManager.lookupUser("sam", "cn");

        assertEquals(List.of("platform:admin-sam"), result.groups());
        assertTrue(result.rolesLookupApplied());
    }

    @Test
    public void testLookupEscapesFilterSpecialCharacters() throws Exception {
        serverManager.initialize(createNoInterceptorConfig());
        serverManager.start();

        addUserWithMemberOf("sam", "cn=analysts,ou=groups,dc=test,dc=com");

        // Unescaped, these would match sam's entry (or any user entry)
        for (String username : List.of("*", "s*", "sam)(uid=*", "*)(objectClass=*")) {
            assertFalse(username, serverManager.lookupUser(username, "cn").found());
            assertTrue(username, serverManager.lookupUserGroups(username).groups().isEmpty());
        }
    }

    @Test
    public void testStartSetsMaxSizeAndTime() throws Exception {
        final int expectedMaxSize = 3158;
        final int expectedMaxTime = 245000;

        GatewayConfig mockConfig = EasyMock.createNiceMock(GatewayConfig.class);
        expect(mockConfig.getGatewayDataDir()).andReturn(tempWorkDir.getParent()).anyTimes();
        expect(mockConfig.getLDAPPort()).andReturn(port).anyTimes();
        expect(mockConfig.getLDAPBaseDN()).andReturn(BASE_DN).anyTimes();
        expect(mockConfig.getLDAPInterceptorNames()).andReturn(List.of()).anyTimes();
        expect(mockConfig.getLDAPMaxSizeLimit()).andReturn(expectedMaxSize).anyTimes();
        expect(mockConfig.getLDAPMaxTimeLimit()).andReturn(expectedMaxTime).anyTimes();
        replay(mockConfig);

        serverManager.initialize(mockConfig);
        serverManager.start();

        assertEquals(expectedMaxSize, serverManager.ldapServer.getMaxSizeLimit());
        assertEquals(expectedMaxTime, serverManager.ldapServer.getMaxTimeLimit());
    }

    @Test(expected = LdapException.class)
    public void testBindRequiredRejectsAnonymous() throws Exception {
        useBindPassword(BIND_PASSWORD);
        serverManager.initialize(createBindEnabledConfig());
        serverManager.start();

        // Anonymous access is disabled, so an anonymous bind must be rejected.
        try (LdapConnection connection = new LdapNetworkConnection("localhost", port)) {
            connection.bind();
        }
    }

    @Test
    public void testBindWithConfiguredCredentialsSucceeds() throws Exception {
        useBindPassword(BIND_PASSWORD);
        serverManager.initialize(createBindEnabledConfig());
        serverManager.start();

        try (LdapConnection connection = new LdapNetworkConnection("localhost", port)) {
            connection.bind(BIND_DN, BIND_PASSWORD);
            assertTrue("Connection should be authenticated", connection.isAuthenticated());
            // An authenticated client should be able to search.
            try (EntryCursor cursor = connection.search(BASE_DN, "(objectClass=*)", SearchScope.SUBTREE)) {
                assertTrue("Authenticated search should return at least one entry", cursor.next());
            }
        }
    }

    @Test(expected = LdapAuthenticationException.class)
    public void testWrongBindPasswordRejected() throws Exception {
        useBindPassword(BIND_PASSWORD);
        serverManager.initialize(createBindEnabledConfig());
        serverManager.start();

        try (LdapConnection connection = new LdapNetworkConnection("localhost", port)) {
            connection.bind(BIND_DN, "wrong-password");
        }
    }

    @Test
    public void testBindUserIsAuthenticatedLocallyByBackendInterceptors() throws Exception {
        final String bindDn = "uid=proxy-user,ou=people," + BASE_DN;
        useBindPassword(BIND_PASSWORD);
        serverManager.initialize(createBindEnabledConfig(bindDn));
        serverManager.start();

        UserSearchInterceptor interceptor = (UserSearchInterceptor) serverManager.directoryService.getInterceptor("filebackend");
        assertEquals(new Dn(serverManager.directoryService.getSchemaManager(), bindDn), interceptor.getLocalBindDn());
        try (LdapConnection connection = new LdapNetworkConnection("localhost", port)) {
            connection.bind(bindDn, BIND_PASSWORD);
            assertTrue("Connection should be authenticated", connection.isAuthenticated());
        }
    }

    @Test
    public void testNoLocalBindUserWhenUnconfigured() throws Exception {
        serverManager.initialize(createBindEnabledConfig());
        serverManager.start();

        UserSearchInterceptor interceptor = (UserSearchInterceptor) serverManager.directoryService.getInterceptor("filebackend");
        assertNull(interceptor.getLocalBindDn());
    }

    @Test
    public void testBaseObjectSearchOnBackendUserIsAnsweredByBackend() throws Exception {
        startWithBackendUsers();

        // The user only exists in the backend, so the local partition has no entry for the search base.
        try (LdapConnection connection = new LdapNetworkConnection("localhost", port)) {
            connection.bind();
            try (EntryCursor cursor = connection.search(ALICE_DN, "(uid=alice)", SearchScope.OBJECT)) {
                assertTrue("Base-object search should return the backend user", cursor.next());
                assertEquals("Alice", cursor.get().get("cn").getString());
                assertFalse("Base-object search should return a single entry", cursor.next());
            }
        }
    }

    @Test
    public void testBaseObjectSearchOnBackendUserMatchesAnyEntryFilter() throws Exception {
        startWithBackendUsers();

        try (LdapConnection connection = new LdapNetworkConnection("localhost", port)) {
            connection.bind();
            // The usual "read this entry" request, and filters that are not on the user id
            for (String filter : List.of("(objectClass=*)", "(objectClass=inetOrgPerson)", "(&(objectClass=person)(cn=Al*))")) {
                List<Entry> entries = new ArrayList<>();
                assertEquals(filter, ResultCodeEnum.SUCCESS, search(connection, ALICE_DN, filter, SearchScope.OBJECT, entries));
                assertEquals(filter, List.of(ALICE_DN), dns(entries));
                assertEquals(filter, "Alice", entries.get(0).get("cn").getString());
            }
        }
    }

    @Test
    public void testSearchOnBackendUserOnlyMatchesThatUser() throws Exception {
        startWithBackendUsers();

        try (LdapConnection connection = new LdapNetworkConnection("localhost", port)) {
            connection.bind();
            // bob exists in the backend but is not alice's entry nor below it
            for (SearchScope scope : List.of(SearchScope.OBJECT, SearchScope.SUBTREE)) {
                List<Entry> entries = new ArrayList<>();
                assertEquals(scope.name(), ResultCodeEnum.SUCCESS, search(connection, ALICE_DN, "(uid=bob)", scope, entries));
                assertEquals(scope.name(), List.of(), dns(entries));
            }
            // User entries have no children
            List<Entry> entries = new ArrayList<>();
            assertEquals(ResultCodeEnum.SUCCESS, search(connection, ALICE_DN, "(objectClass=*)", SearchScope.ONELEVEL, entries));
            assertEquals(List.of(), dns(entries));
        }
    }

    @Test
    public void testSearchOnUnknownBackendUserReturnsNoSuchObject() throws Exception {
        startWithBackendUsers();

        try (LdapConnection connection = new LdapNetworkConnection("localhost", port)) {
            connection.bind();
            for (SearchScope scope : List.of(SearchScope.OBJECT, SearchScope.ONELEVEL, SearchScope.SUBTREE)) {
                List<Entry> entries = new ArrayList<>();
                assertEquals(scope.name(), ResultCodeEnum.NO_SUCH_OBJECT,
                        search(connection, "uid=ghost,ou=people," + BASE_DN, "(objectClass=*)", scope, entries));
                assertEquals(scope.name(), List.of(), dns(entries));
            }
        }
    }

    /** Start the server with a file backend that serves alice and bob under the gateway base DN, like the LDAP proxy backend does. */
    private void startWithBackendUsers() throws Exception {
        Files.writeString(tempLdapFile.toPath(), "{\"users\":["
                + "{\"username\":\"alice\",\"password\":\"alice-password\",\"cn\":\"Alice\",\"sn\":\"Smith\"},"
                + "{\"username\":\"bob\",\"password\":\"bob-password\",\"cn\":\"Bob\",\"sn\":\"Jones\"}]}");
        GatewayConfig mockConfig = EasyMock.createNiceMock(GatewayConfig.class);
        expect(mockConfig.getGatewayDataDir()).andReturn(tempWorkDir.getParent()).anyTimes();
        expect(mockConfig.getLDAPPort()).andReturn(port).anyTimes();
        expect(mockConfig.getLDAPBaseDN()).andReturn(BASE_DN).anyTimes();
        expect(mockConfig.getLDAPInterceptorNames()).andReturn(List.of("filebackend")).anyTimes();
        expect(mockConfig.getLDAPBackendDataFile()).andReturn(tempLdapFile.getAbsolutePath()).anyTimes();
        Map<String, String> backendConfig = createFileBackendInterceptorConfig();
        backendConfig.put("baseDn", BASE_DN);
        expect(mockConfig.getLDAPInterceptorConfig("filebackend")).andReturn(backendConfig).anyTimes();
        replay(mockConfig);

        serverManager.initialize(mockConfig);
        serverManager.start();
    }

    /** Run a search, collect the returned entries and return the result code of the search. */
    private static ResultCodeEnum search(LdapConnection connection, String base, String filter, SearchScope scope,
                                         List<Entry> entries) throws Exception {
        SearchRequest request = new SearchRequestImpl();
        request.setBase(new Dn(base));
        request.setFilter(filter);
        request.setScope(scope);
        request.addAttributes("*");
        try (SearchCursor cursor = connection.search(request)) {
            while (cursor.next()) {
                Response response = cursor.get();
                if (response instanceof SearchResultEntry) {
                    entries.add(((SearchResultEntry) response).getEntry());
                }
            }
            return cursor.getSearchResultDone().getLdapResult().getResultCode();
        }
    }

    private static List<String> dns(List<Entry> entries) {
        return entries.stream().map(entry -> entry.getDn().getName()).collect(Collectors.toList());
    }

    @Test
    public void testAnonymousStillAllowedWhenUnconfigured() throws Exception {
        GatewayConfig mockConfig = EasyMock.createNiceMock(GatewayConfig.class);
        expect(mockConfig.getGatewayDataDir()).andReturn(tempWorkDir.getParent()).anyTimes();
        expect(mockConfig.getLDAPPort()).andReturn(port).anyTimes();
        expect(mockConfig.getLDAPBaseDN()).andReturn(BASE_DN).anyTimes();
        expect(mockConfig.getLDAPInterceptorNames()).andReturn(List.of("filebackend")).anyTimes();
        expect(mockConfig.getLDAPBackendDataFile()).andReturn(tempLdapFile.getAbsolutePath()).anyTimes();
        expect(mockConfig.getLDAPInterceptorConfig("filebackend")).andReturn(createFileBackendInterceptorConfig()).anyTimes();
        replay(mockConfig);

        serverManager.initialize(mockConfig);
        serverManager.start();

        // No bind credentials configured -> anonymous access remains allowed (backward compatible).
        try (LdapConnection connection = new LdapNetworkConnection("localhost", port)) {
            connection.bind();
            try (EntryCursor cursor = connection.search(BASE_DN, "(objectClass=*)", SearchScope.SUBTREE)) {
                assertTrue("Anonymous search should return at least one entry", cursor.next());
            }
        }
    }

    @Test
    public void testLdapsTransportPresentsConfiguredCertificate() throws Exception {
        useKeystorePassword(KEYSTORE_PASSWORD);
        serverManager.initialize(createSslEnabledConfig(createTempKeystore()));
        serverManager.start();

        assertTrue("Server should be running", serverManager.isRunning());

        // A TLS handshake must succeed on the configured port and present the certificate
        // loaded from our keystore, proving the transport is genuinely secured (LDAPS).
        SSLContext sslContext = SSLContext.getInstance("TLS");
        sslContext.init(null, new TrustManager[] { trustAllManager() }, new SecureRandom());
        try (SSLSocket socket = (SSLSocket) sslContext.getSocketFactory().createSocket("localhost", port)) {
            socket.setSoTimeout(5000);
            socket.startHandshake();
            Certificate[] serverCerts = socket.getSession().getPeerCertificates();
            assertTrue("Server should present a certificate", serverCerts.length > 0);
            X509Certificate serverCert = (X509Certificate) serverCerts[0];
            assertTrue("Server certificate should be the one from the configured keystore",
                    serverCert.getSubjectX500Principal().getName().contains("CN=localhost"));
        }
    }

    @Test(expected = LdapProtocolErrorException.class)
    public void testLdapsTransportRejectsPlaintextConnection() throws Exception {
        useKeystorePassword(KEYSTORE_PASSWORD);
        serverManager.initialize(createSslEnabledConfig(createTempKeystore()));
        serverManager.start();

        // A plaintext client talking to an SSL-only transport must not be able to bind/search.
        try (LdapNetworkConnection connection = new LdapNetworkConnection("localhost", port)) {
            connection.setTimeOut(5000);
            connection.bind();
            try (EntryCursor cursor = connection.search(BASE_DN, "(objectClass=*)", SearchScope.SUBTREE)) {
                cursor.next();
            }
            fail("Plaintext access against an LDAPS-only transport should fail");
        }
    }

    @Test(expected = IllegalStateException.class)
    public void testLdapsFailsWhenKeystoreMissing() throws Exception {
        useKeystorePassword(KEYSTORE_PASSWORD);
        File missing = new File(tempWorkDir, "does-not-exist.jks");
        serverManager.initialize(createSslEnabledConfig(missing));
        serverManager.start();
    }

    private GatewayConfig createSslEnabledConfig(File keystore) {
        GatewayConfig mockConfig = EasyMock.createNiceMock(GatewayConfig.class);
        expect(mockConfig.getGatewayDataDir()).andReturn(tempWorkDir.getParent()).anyTimes();
        expect(mockConfig.getLDAPPort()).andReturn(port).anyTimes();
        expect(mockConfig.getLDAPBaseDN()).andReturn(BASE_DN).anyTimes();
        expect(mockConfig.getLDAPInterceptorNames()).andReturn(List.of("filebackend")).anyTimes();
        expect(mockConfig.getLDAPBackendDataFile()).andReturn(tempLdapFile.getAbsolutePath()).anyTimes();
        expect(mockConfig.getLDAPInterceptorConfig("filebackend")).andReturn(createFileBackendInterceptorConfig()).anyTimes();
        expect(mockConfig.isLDAPSSLEnabled()).andReturn(true).anyTimes();
        expect(mockConfig.getLDAPSSLKeystorePath()).andReturn(keystore.getAbsolutePath()).anyTimes();
        expect(mockConfig.getLDAPSSLKeystorePasswordAlias()).andReturn(SSL_KEYSTORE_ALIAS).anyTimes();
        expect(mockConfig.getLDAPSSLEnabledCipherSuites()).andReturn(Collections.emptyList()).anyTimes();
        replay(mockConfig);
        return mockConfig;
    }

    /** A trust manager that accepts any certificate; the test cert is self-signed. */
    private X509TrustManager trustAllManager() {
        return new X509TrustManager() {
            @Override
            public void checkClientTrusted(X509Certificate[] chain, String authType) { }

            @Override
            public void checkServerTrusted(X509Certificate[] chain, String authType) { }

            @Override
            public X509Certificate[] getAcceptedIssuers() {
                return new X509Certificate[0];
            }
        };
    }

    /**
     * Build a keystore holding a self-signed certificate and its private key, in the JVM
     * default keystore format (which is what ApacheDS uses to load the server certificate).
     */
    private File createTempKeystore() throws Exception {
        KeyPairGenerator keyPairGenerator = KeyPairGenerator.getInstance("RSA");
        keyPairGenerator.initialize(2048);
        KeyPair keyPair = keyPairGenerator.generateKeyPair();
        X509Certificate cert = X509CertificateUtil.generateCertificate(
                "CN=localhost, OU=Test, O=Knox, L=Test, ST=Test, C=US", keyPair, 365, "SHA256withRSA");
        assertNotNull("Failed to generate a self-signed test certificate", cert);

        KeyStore keyStore = KeyStore.getInstance(KeyStore.getDefaultType());
        keyStore.load(null, null);
        keyStore.setKeyEntry("knox-ldaps", keyPair.getPrivate(), KEYSTORE_PASSWORD.toCharArray(),
                new Certificate[] { cert });

        tempKeystore = File.createTempFile("knox-ldaps-test", ".ks");
        tempKeystore.deleteOnExit();
        try (OutputStream os = Files.newOutputStream(tempKeystore.toPath())) {
            keyStore.store(os, KEYSTORE_PASSWORD.toCharArray());
        }
        return tempKeystore;
    }

    /** Rebuild the server manager so its credential store resolves any gateway alias to the given keystore password. */
    private void useKeystorePassword(String password) throws Exception {
        serverManager = new KnoxLDAPServerManager(aliasServiceReturning(password));
    }

    private GatewayConfig createBindEnabledConfig() {
        return createBindEnabledConfig(BIND_DN);
    }

    private GatewayConfig createBindEnabledConfig(String bindDn) {
        GatewayConfig mockConfig = EasyMock.createNiceMock(GatewayConfig.class);
        expect(mockConfig.getGatewayDataDir()).andReturn(tempWorkDir.getParent()).anyTimes();
        expect(mockConfig.getLDAPPort()).andReturn(port).anyTimes();
        expect(mockConfig.getLDAPBaseDN()).andReturn(BASE_DN).anyTimes();
        expect(mockConfig.getLDAPBindUser()).andReturn(bindDn).anyTimes();
        expect(mockConfig.getLDAPInterceptorNames()).andReturn(List.of("filebackend")).anyTimes();
        expect(mockConfig.getLDAPBackendDataFile()).andReturn(tempLdapFile.getAbsolutePath()).anyTimes();
        expect(mockConfig.getLDAPInterceptorConfig("filebackend")).andReturn(createFileBackendInterceptorConfig()).anyTimes();
        replay(mockConfig);
        return mockConfig;
    }

    /** Rebuild the server manager so its credential store resolves the bind password to the given value. */
    private void useBindPassword(String password) throws Exception {
        serverManager = new KnoxLDAPServerManager(aliasServiceReturning(password));
    }

    /** Create an AliasService whose gateway password lookups return the given value (null => alias not set). */
    private AliasService aliasServiceReturning(String password) throws Exception {
        AliasService aliasService = EasyMock.createNiceMock(AliasService.class);
        expect(aliasService.getPasswordFromAliasForGateway(EasyMock.anyString()))
                .andReturn(password == null ? null : password.toCharArray()).anyTimes();
        replay(aliasService);
        return aliasService;
    }

    /** A minimal config that starts the embedded server with base partitions and no interceptors. */
    private GatewayConfig createNoInterceptorConfig() {
        GatewayConfig mockConfig = EasyMock.createNiceMock(GatewayConfig.class);
        expect(mockConfig.getGatewayDataDir()).andReturn(tempWorkDir.getAbsolutePath()).anyTimes();
        expect(mockConfig.getLDAPPort()).andReturn(port).anyTimes();
        expect(mockConfig.getLDAPBaseDN()).andReturn(BASE_DN).anyTimes();
        expect(mockConfig.getLDAPInterceptorNames()).andReturn(List.of()).anyTimes();
        replay(mockConfig);
        return mockConfig;
    }

    /** Add a user under ou=people,dc=test,dc=com carrying the given memberOf values. */
    private void addUserWithMemberOf(String uid, String... memberOf) throws Exception {
        SchemaManager schemaManager = serverManager.directoryService.getSchemaManager();
        Entry entry = new DefaultEntry(schemaManager, new Dn(schemaManager, "uid=" + uid + ",ou=people,dc=test,dc=com"));
        entry.add("objectClass", "top", "person", "organizationalPerson", "inetOrgPerson");
        entry.add("cn", uid);
        entry.add("sn", uid);
        entry.add("uid", uid);
        entry.add("givenName", uid);
        entry.add("mail", uid + "@test.com");
        entry.add("userPassword", uid + "-password");
        for (String value : memberOf) {
            entry.add("memberOf", value);
        }
        serverManager.directoryService.getAdminSession().add(entry);
    }

    /** Toggle the private flag that gates lenient bare-RDN parsing in getUserGroups. */
    private void setRolesLookupInterceptorFlag(boolean value) throws Exception {
        Field field = KnoxLDAPServerManager.class.getDeclaredField("hasRolesLookupInterceptor");
        field.setAccessible(true);
        field.setBoolean(serverManager, value);
    }

    private Map<String, String> createFileBackendInterceptorConfig() {
        Map<String, String> config = new HashMap<>();
        config.put("interceptorType", "backend");
        config.put("backendType", "file");
        config.put("baseDn", "dc=file,dc=com");
        config.put("dataFile", tempLdapFile.getAbsolutePath());
        return config;
    }

    /**
     * Makes the given (not yet replayed) alias service mock find no value for the given alias and counts the lookups.
     * A nice mock does not fail on calls beyond {@code once()} / {@code times(n)}, so retries are verified by count.
     */
    private static AtomicInteger countNullLookups(AliasService aliasService, String alias) throws Exception {
        final AtomicInteger lookups = new AtomicInteger();
        expect(aliasService.getPasswordFromAliasForGateway(alias)).andAnswer(() -> {
            lookups.incrementAndGet();
            return null;
        }).anyTimes();
        return lookups;
    }

    /** Initialize the current server manager with a single "ldapbackend" interceptor using the given config. */
    private void initializeWithLdapBackendConfig(Map<String, String> backendConfig) throws Exception {
        initializeWithLdapBackendConfig(backendConfig, 0, 0);
    }

    /** Same as {@link #initializeWithLdapBackendConfig(Map)}, with the given backend password alias retry settings. */
    private void initializeWithLdapBackendConfig(Map<String, String> backendConfig, int aliasRetryAttempts, int aliasRetryIntervalMs) throws Exception {
        GatewayConfig mockConfig = EasyMock.createNiceMock(GatewayConfig.class);
        expect(mockConfig.getLDAPBackendPasswordAliasRetryAttempts()).andReturn(aliasRetryAttempts).anyTimes();
        expect(mockConfig.getLDAPBackendPasswordAliasRetryIntervalMs()).andReturn(aliasRetryIntervalMs).anyTimes();
        expect(mockConfig.getGatewayDataDir()).andReturn(tempWorkDir.getParent()).anyTimes();
        expect(mockConfig.getLDAPPort()).andReturn(port).anyTimes();
        expect(mockConfig.getLDAPBaseDN()).andReturn("dc=proxy,dc=com").anyTimes();
        expect(mockConfig.getLDAPInterceptorNames()).andReturn(List.of("ldapbackend")).anyTimes();
        expect(mockConfig.getLDAPInterceptorConfig("ldapbackend")).andReturn(backendConfig).anyTimes();
        replay(mockConfig);

        serverManager.initialize(mockConfig);
    }

    private Map<String, String> createLdapBackendInterceptorConfig() {
        Map<String, String> config = new HashMap<>();
        config.put("interceptorType", "backend");
        config.put("backendType", "ldap");
        config.put("baseDn", "dc=proxy,dc=com");
        config.put("url", "ldap://localhost:33389");
        config.put("remoteBaseDn", "dc=hadoop,dc=apache,dc=org");
        config.put("systemUsername", "cn=admin,dc=hadoop,dc=apache,dc=org");
        config.put("systemPassword", "admin-password");
        return config;
    }

    private void cleanupTempFiles() {
        if (tempLdapFile != null && tempLdapFile.exists()) {
            tempLdapFile.delete();
        }
        if (tempKeystore != null && tempKeystore.exists()) {
            tempKeystore.delete();
        }
        if (tempWorkDir != null && tempWorkDir.exists()) {
            // Clean up work directory recursively
            deleteRecursively(tempWorkDir);
        }
    }

    private void deleteRecursively(File file) {
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children) {
                    deleteRecursively(child);
                }
            }
        }
        file.delete();
    }
}
