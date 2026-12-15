/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements. See the NOTICE file distributed with this
 * work for additional information regarding copyright ownership. The ASF
 * licenses this file to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations under
 * the License.
 */
package org.apache.knox.gateway.config.impl;

import static org.apache.knox.gateway.services.security.impl.RemoteAliasService.REMOTE_ALIAS_SERVICE_TYPE;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.not;
import static org.hamcrest.CoreMatchers.notNullValue;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.hasItems;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Paths;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import org.apache.knox.gateway.config.GatewayConfig;
import org.apache.knox.gateway.services.security.impl.ZookeeperRemoteAliasService;
import org.apache.knox.test.TestUtils;
import org.hamcrest.CoreMatchers;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class GatewayConfigImplTest {

  @Rule
  public TemporaryFolder folder = new TemporaryFolder();

  @Test( timeout = TestUtils.SHORT_TIMEOUT )
  public void testHttpServerSettings() {
    GatewayConfigImpl config = new GatewayConfigImpl();

    // Check the defaults.
    assertThat( config.getHttpServerRequestBuffer(), is( 16*1024 ) );
    assertThat( config.getHttpServerRequestHeaderBuffer(), is( 8*1024 ) );
    assertThat( config.getHttpServerResponseBuffer(), is( 32*1024 ) );
    assertThat( config.getHttpServerResponseHeaderBuffer(), is( 8*1024 ) );

    assertThat( GatewayConfigImpl.HTTP_SERVER_REQUEST_BUFFER, is( "gateway.httpserver.requestBuffer" ) );
    assertThat( GatewayConfigImpl.HTTP_SERVER_REQUEST_HEADER_BUFFER, is( "gateway.httpserver.requestHeaderBuffer" ) );
    assertThat( GatewayConfigImpl.HTTP_SERVER_RESPONSE_BUFFER, is( "gateway.httpserver.responseBuffer" ) );
    assertThat( GatewayConfigImpl.HTTP_SERVER_RESPONSE_HEADER_BUFFER, is( "gateway.httpserver.responseHeaderBuffer" ) );

    config.setInt( GatewayConfigImpl.HTTP_SERVER_REQUEST_BUFFER, 32*1024 );
    assertThat( config.getHttpServerRequestBuffer(), is( 32*1024 ) );

    config.setInt( GatewayConfigImpl.HTTP_SERVER_REQUEST_HEADER_BUFFER, 4*1024 );
    assertThat( config.getHttpServerRequestHeaderBuffer(), is( 4*1024 ) );

    config.setInt( GatewayConfigImpl.HTTP_SERVER_RESPONSE_BUFFER, 16*1024 );
    assertThat( config.getHttpServerResponseBuffer(), is( 16*1024 ) );

    config.setInt( GatewayConfigImpl.HTTP_SERVER_RESPONSE_HEADER_BUFFER, 6*1024 );
    assertThat( config.getHttpServerResponseHeaderBuffer(), is( 6*1024 ) );

    // Restore the defaults.
    config.setInt( GatewayConfigImpl.HTTP_SERVER_REQUEST_BUFFER, 16*1024 );
    config.setInt( GatewayConfigImpl.HTTP_SERVER_REQUEST_HEADER_BUFFER, 8*1024 );
    config.setInt( GatewayConfigImpl.HTTP_SERVER_RESPONSE_BUFFER, 32*1024 );
    config.setInt( GatewayConfigImpl.HTTP_SERVER_RESPONSE_HEADER_BUFFER, 8*1024 );
  }

  @Test( timeout = TestUtils.SHORT_TIMEOUT )
  public void testGetGatewayDeploymentsBackupVersionLimit() {
    GatewayConfigImpl config = new GatewayConfigImpl();
    assertThat( config.getGatewayDeploymentsBackupVersionLimit(), is(5) );

    config.setInt( config.DEPLOYMENTS_BACKUP_VERSION_LIMIT, 3 );
    assertThat( config.getGatewayDeploymentsBackupVersionLimit(), is(3) );

    config.setInt( config.DEPLOYMENTS_BACKUP_VERSION_LIMIT, -3 );
    assertThat( config.getGatewayDeploymentsBackupVersionLimit(), is(-1) );

    config.setInt( config.DEPLOYMENTS_BACKUP_VERSION_LIMIT, 0 );
    assertThat( config.getGatewayDeploymentsBackupVersionLimit(), is(0) );
  }

  @Test( timeout = TestUtils.SHORT_TIMEOUT )
  public void testGetGatewayDeploymentsBackupAgeLimit() {
    GatewayConfigImpl config = new GatewayConfigImpl();
    assertThat( config.getGatewayDeploymentsBackupAgeLimit(), is(-1L) );

    config.set( config.DEPLOYMENTS_BACKUP_AGE_LIMIT, "1" );
    assertThat( config.getGatewayDeploymentsBackupAgeLimit(), is(86400000L) );

    config.set( config.DEPLOYMENTS_BACKUP_AGE_LIMIT, "2" );
    assertThat( config.getGatewayDeploymentsBackupAgeLimit(), is(86400000L*2L) );

    config.set( config.DEPLOYMENTS_BACKUP_AGE_LIMIT, "0" );
    assertThat( config.getGatewayDeploymentsBackupAgeLimit(), is(0L) );

    config.set( config.DEPLOYMENTS_BACKUP_AGE_LIMIT, "X" );
    assertThat( config.getGatewayDeploymentsBackupAgeLimit(), is(-1L) );
  }


  @Test
  public void testSSLCiphers() {
    GatewayConfigImpl config = new GatewayConfigImpl();
    List<String> list;

    list = config.getIncludedSSLCiphers();
    assertThat( list, is(nullValue()) );

    config.set( "ssl.include.ciphers", "none" );
    assertThat( config.getIncludedSSLCiphers(), is(nullValue()) );

    config.set( "ssl.include.ciphers", "" );
    assertThat( config.getIncludedSSLCiphers(), is(nullValue()) );

    config.set( "ssl.include.ciphers", "ONE" );
    assertThat( config.getIncludedSSLCiphers(), is(hasItems("ONE")) );

    config.set( "ssl.include.ciphers", " ONE " );
    assertThat( config.getIncludedSSLCiphers(), is(hasItems("ONE")) );

    config.set( "ssl.include.ciphers", "ONE,TWO" );
    assertThat( config.getIncludedSSLCiphers(), is(hasItems("ONE","TWO")) );

    config.set( "ssl.include.ciphers", "ONE,TWO,THREE" );
    assertThat( config.getIncludedSSLCiphers(), is(hasItems("ONE","TWO","THREE")) );

    config.set( "ssl.include.ciphers", " ONE , TWO , THREE " );
    assertThat( config.getIncludedSSLCiphers(), is(hasItems("ONE","TWO","THREE")) );

    config.set( "ssl.include.ciphers", " ONE:TWO:THREE " );
    assertThat( config.getIncludedSSLCiphers(), is(hasItems("ONE","TWO","THREE")) );

    config.set( "ssl.include.ciphers", " ONE:TWO,THREE " );
    assertThat( config.getIncludedSSLCiphers(), is(hasItems("ONE","TWO","THREE")) );

    config.set( "ssl.include.ciphers", " ONE : TWO,THREE " );
    assertThat( config.getIncludedSSLCiphers(), is(hasItems("ONE","TWO","THREE")) );

    config.set( "ssl.include.ciphers", " ONE : TWO\nTHREE " );
    assertThat( config.getIncludedSSLCiphers(), is(hasItems("ONE","TWO","THREE")) );

    config.set( "ssl.include.ciphers", " ONE,TWO \n THREE " );
    assertThat( config.getIncludedSSLCiphers(), is(hasItems("ONE","TWO","THREE")) );

    config.set( "ssl.include.ciphers", " ONE,TWO \n THREE :FOUR" );
    assertThat( config.getIncludedSSLCiphers(), is(hasItems("ONE","TWO","THREE", "FOUR")) );

    config.set( "ssl.include.ciphers", " ONE,TWO,,THREE" );
    assertThat( config.getIncludedSSLCiphers(), is(hasItems("ONE","TWO","THREE")) );

    config.set( "ssl.include.ciphers", " ONE,TWO,,THREE" );
    assertThat( config.getIncludedSSLCiphers(), not(hasItems("")) );

    list = config.getExcludedSSLCiphers();
    assertThat( list, is(nullValue()) );

    config.set( "ssl.exclude.ciphers", "none" );
    assertThat( config.getExcludedSSLCiphers(), is(nullValue()) );

    config.set( "ssl.exclude.ciphers", "" );
    assertThat( config.getExcludedSSLCiphers(), is(nullValue()) );

    config.set( "ssl.exclude.ciphers", "ONE" );
    assertThat( config.getExcludedSSLCiphers(), is(hasItems("ONE")) );

    config.set( "ssl.exclude.ciphers", " ONE " );
    assertThat( config.getExcludedSSLCiphers(), is(hasItems("ONE")) );

    config.set( "ssl.exclude.ciphers", "ONE,TWO" );
    assertThat( config.getExcludedSSLCiphers(), is(hasItems("ONE","TWO")) );

    config.set( "ssl.exclude.ciphers", "ONE,TWO,THREE" );
    assertThat( config.getExcludedSSLCiphers(), is(hasItems("ONE","TWO","THREE")) );

    config.set( "ssl.exclude.ciphers", " ONE , TWO , THREE " );
    assertThat( config.getExcludedSSLCiphers(), is(hasItems("ONE","TWO","THREE")) );

    config.set( "ssl.exclude.ciphers", " ONE:TWO:THREE " );
    assertThat( config.getExcludedSSLCiphers(), is(hasItems("ONE","TWO","THREE")) );

    config.set( "ssl.exclude.ciphers", " ONE:TWO,THREE " );
    assertThat( config.getExcludedSSLCiphers(), is(hasItems("ONE","TWO","THREE")) );

    config.set( "ssl.exclude.ciphers", " ONE : TWO,THREE " );
    assertThat( config.getExcludedSSLCiphers(), is(hasItems("ONE","TWO","THREE")) );

    config.set( "ssl.exclude.ciphers", " ONE : TWO\nTHREE " );
    assertThat( config.getExcludedSSLCiphers(), is(hasItems("ONE","TWO","THREE")) );

    config.set( "ssl.exclude.ciphers", " ONE,TWO \n THREE " );
    assertThat( config.getExcludedSSLCiphers(), is(hasItems("ONE","TWO","THREE")) );

    config.set( "ssl.exclude.ciphers", " ONE,TWO \n THREE :FOUR" );
    assertThat( config.getExcludedSSLCiphers(), is(hasItems("ONE","TWO","THREE", "FOUR")) );


    config.set( "ssl.exclude.ciphers", " ONE,TWO,,THREE" );
    assertThat( config.getExcludedSSLCiphers(), is(hasItems("ONE","TWO","THREE")) );

    config.set( "ssl.exclude.ciphers", " ONE,TWO,,THREE" );
    assertThat( config.getExcludedSSLCiphers(), not(hasItems("")) );
  }

  @Test
  public void testSSLProtocols() {
    GatewayConfigImpl config = new GatewayConfigImpl();
    Set<String> list;

    list = config.getIncludedSSLProtocols();
    assertThat( list, is(empty()) );

    config.set( "ssl.include.protocols", "none" );
    assertThat( config.getIncludedSSLProtocols(), is(empty()) );

    config.set( "ssl.include.protocols", "" );
    assertThat( config.getIncludedSSLProtocols(), is(empty()) );

    config.set( "ssl.include.protocols", "ONE" );
    assertThat( config.getIncludedSSLProtocols(), is(hasItems("ONE")) );

    config.set( "ssl.include.protocols", " ONE " );
    assertThat( config.getIncludedSSLProtocols(), is(hasItems("ONE")) );

    config.set( "ssl.include.protocols", "ONE,TWO" );
    assertThat( config.getIncludedSSLProtocols(), is(hasItems("ONE","TWO")) );

    config.set( "ssl.include.protocols", "ONE,TWO,THREE" );
    assertThat( config.getIncludedSSLProtocols(), is(hasItems("ONE","TWO","THREE")) );

    config.set( "ssl.include.protocols", " ONE , TWO , THREE " );
    assertThat( config.getIncludedSSLProtocols(), is(hasItems("ONE","TWO","THREE")) );

    config.set( "ssl.include.protocols", " ONE:TWO:THREE " );
    assertThat( config.getIncludedSSLProtocols(), is(hasItems("ONE","TWO","THREE")) );

    config.set( "ssl.include.protocols", " ONE:TWO,THREE " );
    assertThat( config.getIncludedSSLProtocols(), is(hasItems("ONE","TWO","THREE")) );

    config.set( "ssl.include.protocols", " ONE : TWO,THREE " );
    assertThat( config.getIncludedSSLProtocols(), is(hasItems("ONE","TWO","THREE")) );

    config.set( "ssl.include.protocols", " ONE : TWO\nTHREE " );
    assertThat( config.getIncludedSSLProtocols(), is(hasItems("ONE","TWO","THREE")) );

    config.set( "ssl.include.protocols", " ONE,TWO \n THREE " );
    assertThat( config.getIncludedSSLProtocols(), is(hasItems("ONE","TWO","THREE")) );

    config.set( "ssl.include.protocols", " ONE,TWO \n THREE :FOUR" );
    assertThat( config.getIncludedSSLProtocols(), is(hasItems("ONE","TWO","THREE", "FOUR")) );

    config.set( "ssl.include.protocols", " ONE,TWO,,THREE" );
    assertThat( config.getIncludedSSLProtocols(), is(hasItems("ONE","TWO","THREE")) );

    config.set( "ssl.include.protocols", " ONE,TWO,,THREE" );
    assertThat( config.getIncludedSSLProtocols(), not(hasItems("")) );

    config.set( "ssl.exclude.protocols", "none" );
    assertThat( config.getExcludedSSLProtocols(), is(nullValue()) );

    config.set( "ssl.exclude.protocols", "" );
    assertThat( config.getExcludedSSLProtocols(), is(nullValue()) );

    config.set( "ssl.exclude.protocols", "ONE" );
    assertThat( config.getExcludedSSLProtocols(), is(hasItems("ONE")) );

    config.set( "ssl.exclude.protocols", " ONE " );
    assertThat( config.getExcludedSSLProtocols(), is(hasItems("ONE")) );

    config.set( "ssl.exclude.protocols", "ONE,TWO" );
    assertThat( config.getExcludedSSLProtocols(), is(hasItems("ONE","TWO")) );

    config.set( "ssl.exclude.protocols", "ONE,TWO,THREE" );
    assertThat( config.getExcludedSSLProtocols(), is(hasItems("ONE","TWO","THREE")) );

    config.set( "ssl.exclude.protocols", " ONE , TWO , THREE " );
    assertThat( config.getExcludedSSLProtocols(), is(hasItems("ONE","TWO","THREE")) );

    config.set( "ssl.exclude.protocols", " ONE:TWO:THREE " );
    assertThat( config.getExcludedSSLProtocols(), is(hasItems("ONE","TWO","THREE")) );

    config.set( "ssl.exclude.protocols", " ONE:TWO,THREE " );
    assertThat( config.getExcludedSSLProtocols(), is(hasItems("ONE","TWO","THREE")) );

    config.set( "ssl.exclude.protocols", " ONE : TWO,THREE " );
    assertThat( config.getExcludedSSLProtocols(), is(hasItems("ONE","TWO","THREE")) );

    config.set( "ssl.exclude.protocols", " ONE : TWO\nTHREE " );
    assertThat( config.getExcludedSSLProtocols(), is(hasItems("ONE","TWO","THREE")) );

    config.set( "ssl.exclude.protocols", " ONE,TWO \n THREE " );
    assertThat( config.getExcludedSSLProtocols(), is(hasItems("ONE","TWO","THREE")) );

    config.set( "ssl.exclude.protocols", " ONE,TWO \n THREE :FOUR" );
    assertThat( config.getExcludedSSLProtocols(), is(hasItems("ONE","TWO","THREE", "FOUR")) );

    config.set( "ssl.exclude.protocols", " ONE,TWO,,THREE" );
    assertThat( config.getExcludedSSLProtocols(), is(hasItems("ONE","TWO","THREE")) );

    config.set( "ssl.exclude.protocols", " ONE,TWO,,THREE" );
    assertThat( config.getExcludedSSLProtocols(), not(hasItems("")) );
  }

  // KNOX-2772
  @Test
  public void testisSSLRenegotiationAllowed() {
    GatewayConfigImpl config = new GatewayConfigImpl();
    boolean isSSLRenegotiationAllowed = config.isSSLRenegotiationAllowed();
    assertThat( isSSLRenegotiationAllowed, is(true));

    config.set("ssl.renegotiation", "false");
    isSSLRenegotiationAllowed = config.isSSLRenegotiationAllowed();
    assertThat( isSSLRenegotiationAllowed, is(false));
  }

  @Test( timeout = TestUtils.SHORT_TIMEOUT )
  public void testGlobalRulesServices() {
    GatewayConfigImpl config = new GatewayConfigImpl();
    List<String> list;

    list = config.getGlobalRulesServices();
    assertThat( list, is(notNullValue()) );

    assertThat( list, is( CoreMatchers.hasItems("NAMENODE","JOBTRACKER", "WEBHDFS", "WEBHCAT", "OOZIE", "WEBHBASE", "HIVE", "RESOURCEMANAGER", "RESOURCEMANAGERAPI")));


    config.set( GatewayConfigImpl.GLOBAL_RULES_SERVICES, "none" );
    assertThat( config.getGlobalRulesServices(), is( CoreMatchers.hasItems("NAMENODE","JOBTRACKER", "WEBHDFS", "WEBHCAT", "OOZIE", "WEBHBASE", "HIVE", "RESOURCEMANAGER", "RESOURCEMANAGERAPI")) );

    config.set( GatewayConfigImpl.GLOBAL_RULES_SERVICES, "" );
    assertThat( config.getGlobalRulesServices(), is( CoreMatchers.hasItems("NAMENODE","JOBTRACKER", "WEBHDFS", "WEBHCAT", "OOZIE", "WEBHBASE", "HIVE", "RESOURCEMANAGER", "RESOURCEMANAGERAPI")) );

    config.set( GatewayConfigImpl.GLOBAL_RULES_SERVICES, "ONE" );
    assertThat( config.getGlobalRulesServices(), is(hasItems("ONE")) );

    config.set( GatewayConfigImpl.GLOBAL_RULES_SERVICES, "ONE,TWO,THREE" );
    assertThat( config.getGlobalRulesServices(), is(hasItems("ONE","TWO","THREE")) );

    config.set( GatewayConfigImpl.GLOBAL_RULES_SERVICES, " ONE , TWO , THREE " );
    assertThat( config.getGlobalRulesServices(), is(hasItems("ONE","TWO","THREE")) );
  }

  @Test( timeout = TestUtils.SHORT_TIMEOUT )
  public void testMetricsSettings() {
    GatewayConfigImpl config = new GatewayConfigImpl();
    //test defaults
    assertThat(config.isMetricsEnabled(), is(false));
    assertThat(config.isJmxMetricsReportingEnabled(), is(false));
    assertThat(config.isGraphiteMetricsReportingEnabled(), is(false));
    assertThat(config.getGraphiteHost(), is("localhost"));
    assertThat(config.getGraphitePort(), is(32772));
  }

  @Test( timeout = TestUtils.SHORT_TIMEOUT )
  public void testGatewayIdleTimeout() {
    GatewayConfigImpl config = new GatewayConfigImpl();
    long idleTimeout;

    idleTimeout = config.getGatewayIdleTimeout();
    assertThat( idleTimeout, is(300000L));

    config.set( GatewayConfigImpl.GATEWAY_IDLE_TIMEOUT, "15000" );
    idleTimeout = config.getGatewayIdleTimeout();
    assertThat( idleTimeout, is(15000L));
  }

  @Test( timeout = TestUtils.SHORT_TIMEOUT )
  public void testGatewayServerHeaderEnabled() {
    GatewayConfigImpl config = new GatewayConfigImpl();
    boolean serverHeaderEnabled;

    serverHeaderEnabled = config.isGatewayServerHeaderEnabled();
    assertThat( serverHeaderEnabled, is(false));

    config.set( GatewayConfigImpl.SERVER_HEADER_ENABLED, "true");
    serverHeaderEnabled = config.isGatewayServerHeaderEnabled();
    assertThat( serverHeaderEnabled, is(true));
  }


  @Test
  public void testGetRemoteConfigurationRegistryNames() {
    GatewayConfigImpl config = new GatewayConfigImpl();

    List<String> registryNames = config.getRemoteRegistryConfigurationNames();
    assertNotNull(registryNames);
    assertTrue(registryNames.isEmpty());

    config.set(GatewayConfigImpl.CONFIG_REGISTRY_PREFIX + ".test1",
               "type=ZooKeeper;address=host1:2181;authType=digest;principal=itsme;credentialAlias=testAlias");
    registryNames = config.getRemoteRegistryConfigurationNames();
    assertNotNull(registryNames);
    assertFalse(registryNames.isEmpty());
    assertEquals(1, registryNames.size());

    config.set(GatewayConfigImpl.CONFIG_REGISTRY_PREFIX + ".test2",
               "type=ZooKeeper;address=host2:2181,host3:2181,host4:2181");
    registryNames = config.getRemoteRegistryConfigurationNames();
    assertNotNull(registryNames);
    assertFalse(registryNames.isEmpty());
    assertEquals(registryNames.size(), 2);
  }


  @Test
  public void testHTTPDefaultTimeouts() {
    final GatewayConfigImpl config = new GatewayConfigImpl();

    assertNotEquals(config.getHttpClientConnectionTimeout(), -1);
    assertNotEquals(config.getHttpClientSocketTimeout(), -1);

    assertEquals(TimeUnit.SECONDS.toMillis(20), config.getHttpClientConnectionTimeout());
    assertEquals(TimeUnit.SECONDS.toMillis(20), config.getHttpClientSocketTimeout());
  }


  // KNOX-1322
  @Test
  public void testGetReadOnlyOverrideTopologyNames() {
    GatewayConfigImpl config = new GatewayConfigImpl();

    List<String> names = config.getReadOnlyOverrideTopologyNames();
    assertNotNull(names);
    assertTrue(names.isEmpty());

    config.set(GatewayConfigImpl.READ_ONLY_OVERRIDE_TOPOLOGIES, "");
    names = config.getReadOnlyOverrideTopologyNames();
    assertNotNull(names);
    assertTrue(names.isEmpty());

    config.set(GatewayConfigImpl.READ_ONLY_OVERRIDE_TOPOLOGIES, "admin");
    names = config.getReadOnlyOverrideTopologyNames();
    assertNotNull(names);
    assertFalse(names.isEmpty());
    assertEquals(1, names.size());
    assertEquals("admin", names.get(0));

    config.set(GatewayConfigImpl.READ_ONLY_OVERRIDE_TOPOLOGIES, "admin, sandbox, test ,default");
    names = config.getReadOnlyOverrideTopologyNames();
    assertNotNull(names);
    assertFalse(names.isEmpty());
    assertEquals(4, names.size());
    assertTrue(names.contains("admin"));
    assertTrue(names.contains("sandbox"));
    assertTrue(names.contains("test"));
    assertTrue(names.contains("default"));
  }

  // KNOX-1756
  @Test
  public void testCustomIdentityKeystoreOptions() {
    GatewayConfigImpl config = new GatewayConfigImpl();

    // Validate default options (backwards compatibility)
    assertEquals("gateway-identity", config.getIdentityKeyAlias());
    assertEquals("gateway-identity-passphrase", config.getIdentityKeyPassphraseAlias());
    assertEquals("gateway-identity", config.getSigningKeyAlias());
    assertEquals("gateway-identity-passphrase", config.getSigningKeyPassphraseAlias());
    assertNull(config.getSigningKeystoreName());

    // Validate default options (new)
    assertEquals(GatewayConfig.DEFAULT_IDENTITY_KEYSTORE_PASSWORD_ALIAS, config.getIdentityKeystorePasswordAlias());
    assertEquals(GatewayConfig.DEFAULT_IDENTITY_KEYSTORE_TYPE, config.getIdentityKeystoreType());
    assertEquals(Paths.get(config.getGatewayKeystoreDir(), "gateway.jks").toAbsolutePath().toString(),
        config.getIdentityKeystorePath());

    // By default the signing keystore name will not be set, so the values will be taken from the identity's configs
    assertEquals(config.getIdentityKeystorePath(), config.getSigningKeystorePath());
    assertEquals(config.getIdentityKeystorePasswordAlias(), config.getSigningKeystorePasswordAlias());
    assertEquals(config.getIdentityKeystoreType(), config.getSigningKeystoreType());
    assertEquals(config.getIdentityKeyAlias(), config.getSigningKeyAlias());
    assertEquals(config.getIdentityKeyPassphraseAlias(), config.getSigningKeyPassphraseAlias());

    String tlsKeystorePath = Paths.get("custom", "keystore", "path", "keystore.p12").toString();

    // Validate changed options
    config.set("gateway.tls.key.alias", "custom_key_alias");
    config.set("gateway.tls.key.passphrase.alias", "custom_key_passphrase_alias");
    config.set("gateway.tls.keystore.path", tlsKeystorePath);
    config.set("gateway.tls.keystore.type", "PKCS12");
    config.set("gateway.tls.keystore.password.alias", "custom_keystore_password_alias");

    config.set("gateway.signing.key.alias", "custom_key_alias");
    config.set("gateway.signing.key.passphrase.alias", "custom_key_passphrase_alias");
    config.set("gateway.signing.keystore.name", "custom_keystore_name");
    config.set("gateway.signing.keystore.type", "PKCS12");
    config.set("gateway.signing.keystore.password.alias", "custom_keystore_password_alias");

    assertEquals("custom_key_alias", config.getIdentityKeyAlias());
    assertEquals("custom_key_passphrase_alias", config.getIdentityKeyPassphraseAlias());
    assertEquals(tlsKeystorePath, config.getIdentityKeystorePath());
    assertEquals("PKCS12", config.getIdentityKeystoreType());
    assertEquals("custom_keystore_password_alias", config.getIdentityKeystorePasswordAlias());

    assertEquals("custom_key_alias", config.getSigningKeyAlias());
    assertEquals("custom_key_passphrase_alias", config.getSigningKeyPassphraseAlias());
    assertEquals("custom_keystore_name", config.getSigningKeystoreName());
    assertEquals("PKCS12", config.getSigningKeystoreType());
    assertEquals("custom_keystore_password_alias", config.getSigningKeystorePasswordAlias());
  }

  @Test
  public void testHttpClientTruststoreOptions() {
    GatewayConfigImpl config = new GatewayConfigImpl();

    // Validate default options (backwards compatibility)
    assertEquals("gateway-httpclient-truststore-password", config.getHttpClientTruststorePasswordAlias());
    assertEquals(KeyStore.getDefaultType(), config.getHttpClientTruststoreType());
    assertNull(config.getHttpClientTruststorePath());

    // Validate changed options
    config.set("gateway.httpclient.truststore.password.alias", "custom_password_alias");
    config.set("gateway.httpclient.truststore.path", "custom_path");
    config.set("gateway.httpclient.truststore.type", "custom_type");

    assertEquals("custom_password_alias", config.getHttpClientTruststorePasswordAlias());
    assertEquals("custom_path", config.getHttpClientTruststorePath());
    assertEquals("custom_type", config.getHttpClientTruststoreType());
  }

  @Test
  public void testHttpClientKeystoreOptions() {
    GatewayConfigImpl config = new GatewayConfigImpl();

    // Validate default options
    assertNull(config.getHttpClientKeystorePath());
    assertEquals(KeyStore.getDefaultType(), config.getHttpClientKeystoreType());
    assertEquals("gateway-httpclient-keystore-password", config.getHttpClientKeystorePasswordAlias());
    assertEquals("gateway-httpclient-key", config.getHttpClientKeyAlias());
    assertEquals("gateway-httpclient-key-passphrase", config.getHttpClientKeyPassphraseAlias());

    // Validate changed options
    config.set("gateway.httpclient.keystore.path", "custom_path");
    config.set("gateway.httpclient.keystore.type", "custom_type");
    config.set("gateway.httpclient.keystore.password.alias", "custom_keystore_password_alias");
    config.set("gateway.httpclient.key.alias", "custom_key_alias");
    config.set("gateway.httpclient.key.passphrase.alias", "custom_key_passphrase_alias");

    assertEquals("custom_path", config.getHttpClientKeystorePath());
    assertEquals("custom_type", config.getHttpClientKeystoreType());
    assertEquals("custom_keystore_password_alias", config.getHttpClientKeystorePasswordAlias());
    assertEquals("custom_key_alias", config.getHttpClientKeyAlias());
    assertEquals("custom_key_passphrase_alias", config.getHttpClientKeyPassphraseAlias());
  }

  @Test
  public void testSingleEkuEnabledOption() {
    GatewayConfigImpl config = new GatewayConfigImpl();

    // Default is multi-purpose (single-EKU disabled)
    assertFalse(config.isSingleEkuEnabled());

    config.set("gateway.tls.single.eku.enabled", "true");
    assertTrue(config.isSingleEkuEnabled());
  }

  @Test
  public void testHttpClientTwoWaySslEnabledOption() {
    GatewayConfigImpl config = new GatewayConfigImpl();

    // Default: off, independent of single-EKU.
    assertFalse(config.isHttpClientTwoWaySslEnabled());

    // Enabling single-EKU must NOT turn on two-way SSL.
    config.set("gateway.tls.single.eku.enabled", "true");
    assertFalse(config.isHttpClientTwoWaySslEnabled());

    // Explicit true works regardless of single-EKU state.
    config.set("gateway.httpclient.twoWaySsl.enabled", "true");
    assertTrue(config.isHttpClientTwoWaySslEnabled());

    // Explicit false works with single-EKU off too.
    config.set("gateway.tls.single.eku.enabled", "false");
    config.set("gateway.httpclient.twoWaySsl.enabled", "false");
    assertFalse(config.isHttpClientTwoWaySslEnabled());
  }

  @Test
  public void testGatewayTruststoreOptions() {
    GatewayConfigImpl config = new GatewayConfigImpl();

    // Validate default options (backwards compatibility)
    assertEquals("gateway-truststore-password", config.getTruststorePasswordAlias());
    assertEquals(KeyStore.getDefaultType(), config.getTruststoreType());
    assertNull(config.getTruststorePath());

    // Validate changed options
    config.set("gateway.truststore.password.alias", "custom_password_alias");
    config.set("gateway.truststore.path", "custom_path");
    config.set("gateway.truststore.type", "custom_type");

    assertEquals("custom_password_alias", config.getTruststorePasswordAlias());
    assertEquals("custom_path", config.getTruststorePath());
    assertEquals("custom_type", config.getTruststoreType());
  }

  @Test
  public void shouldReturnUserConfiguredRemoteAliasConfigType() throws Exception {
    final String remoteAliasServiceType = "testServiceType";
    GatewayConfigImpl config = new GatewayConfigImpl();
    config.set(config.getRemoteAliasServiceConfigurationPrefix() + REMOTE_ALIAS_SERVICE_TYPE, "testServiceType");
    final Map<String, String> remoteAliasServiceConfiguration = config.getRemoteAliasServiceConfiguration();
    assertTrue(remoteAliasServiceConfiguration.containsKey(REMOTE_ALIAS_SERVICE_TYPE));
    assertEquals(remoteAliasServiceType, remoteAliasServiceConfiguration.get(REMOTE_ALIAS_SERVICE_TYPE));
  }

  @Test
  public void shouldReturnZookeeperAsRemoteAliasConfigTypeIfItIsUnset() throws Exception {
    final Map<String, String> remoteAliasServiceConfiguration = new GatewayConfigImpl().getRemoteAliasServiceConfiguration();
    assertTrue(remoteAliasServiceConfiguration.containsKey(REMOTE_ALIAS_SERVICE_TYPE));
    assertEquals(ZookeeperRemoteAliasService.TYPE, remoteAliasServiceConfiguration.get(REMOTE_ALIAS_SERVICE_TYPE));
  }

  @Test
  public void testGetServiceParameter() throws Exception {
    final GatewayConfigImpl gatewayConfig = new GatewayConfigImpl();

    // should return an empty string if 'gateway.service.alias.impl' is not set
    assertEquals("", gatewayConfig.getServiceParameter("alias", "impl"));

    gatewayConfig.set("gateway.service.alias.impl", "myAliasService");
    gatewayConfig.set("gateway.service.tokenstate.impl", "myTokenStateService");

    // should return an empty string if the given service is not defined
    assertEquals("", gatewayConfig.getServiceParameter("notListedService", "impl"));

    //should return the declared implementations
    assertEquals("myAliasService", gatewayConfig.getServiceParameter("alias", "impl"));
    assertEquals("myTokenStateService", gatewayConfig.getServiceParameter("tokenstate", "impl"));
  }

  @Test
  public void testDefaultConcurrentSessionLimitParameters() {
    GatewayConfigImpl config = new GatewayConfigImpl();

    assertThat(config.getPrivilegedUsersConcurrentSessionLimit(), is(3));
    assertThat(config.getNonPrivilegedUsersConcurrentSessionLimit(), is(2));
    assertThat(config.getSessionVerificationPrivilegedUsers(), is(new HashSet<>()));
    assertThat(config.getSessionVerificationUnlimitedUsers(), is(new HashSet<>()));
  }

  @Test
  public void testNormalConcurrentSessionLimitParameters() {
    GatewayConfigImpl config = new GatewayConfigImpl();

    config.set("gateway.session.verification.privileged.user.limit", "5");
    assertThat(config.getPrivilegedUsersConcurrentSessionLimit(), is(5));
    config.set("gateway.session.verification.non.privileged.user.limit", "6");
    assertThat(config.getNonPrivilegedUsersConcurrentSessionLimit(), is(6));
    config.set("gateway.session.verification.privileged.users", "admin,jeff");
    assertThat(config.getSessionVerificationPrivilegedUsers(), is(new HashSet<>(Arrays.asList("admin", "jeff"))));
    config.set("gateway.session.verification.unlimited.users", "tom,sam");
    assertThat(config.getSessionVerificationUnlimitedUsers(), is(new HashSet<>(Arrays.asList("tom", "sam"))));
  }

  @Test
  public void testAbnormalConcurrentSessionLimitParameters() {
    GatewayConfigImpl config = new GatewayConfigImpl();

    config.set("gateway.session.verification.privileged.users", "");
    assertThat(config.getSessionVerificationPrivilegedUsers(), is(new HashSet<>()));
    config.set("gateway.session.verification.unlimited.users", "");
    assertThat(config.getSessionVerificationUnlimitedUsers(), is(new HashSet<>()));
    config.set("gateway.session.verification.privileged.users", "   ");
    assertThat(config.getSessionVerificationPrivilegedUsers(), is(new HashSet<>()));
    config.set("gateway.session.verification.unlimited.users", "   ");
    assertThat(config.getSessionVerificationUnlimitedUsers(), is(new HashSet<>()));
    config.set("gateway.session.verification.privileged.users", " admin , jeff ");
    assertThat(config.getSessionVerificationPrivilegedUsers(), is(new HashSet<>(Arrays.asList("admin", "jeff"))));
    config.set("gateway.session.verification.unlimited.users", " tom , sam ");
    assertThat(config.getSessionVerificationUnlimitedUsers(), is(new HashSet<>(Arrays.asList("tom", "sam"))));
    config.set("gateway.session.verification.privileged.users", "  guest  ");
    assertThat(config.getSessionVerificationPrivilegedUsers(), is(new HashSet<>(Arrays.asList("guest"))));
    config.set("gateway.session.verification.unlimited.users", "  guest  ");
    assertThat(config.getSessionVerificationUnlimitedUsers(), is(new HashSet<>(Arrays.asList("guest"))));
  }

  // KNOX-2779
  @Test
  public void testGatewayHost() throws Exception {
    GatewayConfigImpl config = new GatewayConfigImpl();

    List<String> hosts = new ArrayList<>();
    hosts.add("0.0.0.0");
    assertThat(config.getGatewayHost(), is(hosts));

    config.set("gateway.host", "0.0.0.0,127.0.0.1");
    hosts.add("127.0.0.1");
    assertThat(config.getGatewayHost(), is(hosts));
  }

  @Test
  public void testDefaultConcurrentSessionVerifierExpiredTokensCleaningPeriodParameter() {
    GatewayConfigImpl config = new GatewayConfigImpl();

    assertThat(config.getConcurrentSessionVerifierExpiredTokensCleaningPeriod(), is(TimeUnit.MINUTES.toSeconds(30)));
  }

  @Test
  public void testConcurrentSessionVerifierExpiredTokensCleaningPeriodParameter() {
    GatewayConfigImpl config = new GatewayConfigImpl();

    config.set("gateway.session.verification.expired.tokens.cleaning.period", "1000");
    assertThat(config.getConcurrentSessionVerifierExpiredTokensCleaningPeriod(), is(1000L));
  }

    @Test
    public void testIsTopologyAsyncSupported() {
      GatewayConfigImpl config = new GatewayConfigImpl();

      config.set("gateway.servlet.async.supported.topologies", "");
      assertThat(config.isTopologyAsyncSupported("sandbox"), is(false));
      config.set("gateway.servlet.async.supported.topologies", "sandbox");
      assertThat(config.isTopologyAsyncSupported("sandbox"), is(true));
      config.set("gateway.servlet.async.supported.topologies", " sandbox ");
      assertThat(config.isTopologyAsyncSupported("sandbox"), is(true));
      config.set("gateway.servlet.async.supported.topologies", "sandbox2");
      assertThat(config.isTopologyAsyncSupported("sandbox"), is(false));
      config.set("gateway.servlet.async.supported.topologies", "sandbox,health");
      assertThat(config.isTopologyAsyncSupported("sandbox"), is(true));
      assertThat(config.isTopologyAsyncSupported("health"), is(true));
      config.set("gateway.servlet.async.supported.topologies", "sandbox2,health");
      assertThat(config.isTopologyAsyncSupported("sandbox"), is(false));
      assertThat(config.isTopologyAsyncSupported("sandbox2"), is(true));
      assertThat(config.isTopologyAsyncSupported("health"), is(true));
    }

  @Test
  public void testCmSslProtocolsConfigured() {
    final GatewayConfigImpl conf = new GatewayConfigImpl();
    conf.set(GatewayConfigImpl.CLOUDERA_MANAGER_SERVICE_DISCOVERY_SSL_PROTOCOLS, "TLSv1.2,TLSv1.3");
    final Set<String> result = conf.getClouderaManagerClientSSLProtocols();
    assertEquals(Set.of("TLSv1.2", "TLSv1.3"), result);
  }

  @Test
  public void testCmSslProtocolsFallbackToGatewayIncludedProtocols() {
    final GatewayConfigImpl conf = new GatewayConfigImpl();
    conf.set(GatewayConfigImpl.SSL_INCLUDE_PROTOCOLS, "TLSv1.2");
    final Set<String> result = conf.getClouderaManagerClientSSLProtocols();
    assertEquals(Set.of("TLSv1.2"), result);
  }

  @Test
  public void testCmSslProtocolsWithoutDefaults() {
    final Set<String> result = new GatewayConfigImpl().getClouderaManagerClientSSLProtocols();
    assertTrue(result.isEmpty());
  }

  @Test
  public void testCmSslCiphersConfigured() {
    final GatewayConfigImpl conf = new GatewayConfigImpl();
    conf.set(GatewayConfigImpl.CLOUDERA_MANAGER_SERVICE_DISCOVERY_SSL_CIPHERS, "TLS_AES_128_GCM_SHA256,TLS_AES_256_GCM_SHA384");
    final List<String> result = conf.getClouderaManagerClientSSLCiphers();
    assertEquals(List.of("TLS_AES_128_GCM_SHA256", "TLS_AES_256_GCM_SHA384"), result);
  }

  @Test
  public void testCmSslCiphersFallbackToGatewayIncludedCiphers() {
    final GatewayConfigImpl conf = new GatewayConfigImpl();
    conf.set(GatewayConfigImpl.SSL_INCLUDE_CIPHERS, "TLS_AES_128_GCM_SHA256");
    final List<String> result = conf.getClouderaManagerClientSSLCiphers();
    assertEquals(List.of("TLS_AES_128_GCM_SHA256"), result);
  }

  @Test
  public void testCmSslCiphersWithoutDefaults() {
    final List<String> result = new GatewayConfigImpl().getClouderaManagerClientSSLCiphers();
    assertNull(result);
  }

  @Test
  public void testGetConfigRefreshInterval() {
    GatewayConfigImpl config = new GatewayConfigImpl();
    assertThat(config.getConfigRefreshInterval(), is(10000));

    config.setInt("gateway.config.refresh.interval", 5000);
    assertThat(config.getConfigRefreshInterval(), is(5000));
  }

  @Test
  public void testReloadableConfigLoading() throws Exception {
    File dir = folder.newFolder("conf");
    File reloadableFile = new File(dir, "gateway-reloadable.xml");
    try (PrintWriter writer = new PrintWriter(reloadableFile, StandardCharsets.UTF_8)) {
      writer.println("<configuration>");
      writer.println("  <property>");
      writer.println("    <name>test.reloadable.prop</name>");
      writer.println("    <value>test.reloadable.val</value>");
      writer.println("  </property>");
      writer.println("</configuration>");
    }

    try {
      System.setProperty("KNOX_GATEWAY_CONF_DIR", dir.getAbsolutePath());
      GatewayConfigImpl config = new GatewayConfigImpl();
      assertThat(config.get("test.reloadable.prop"), is("test.reloadable.val"));

      config.addConfigFileIfAbsent(reloadableFile);
      config.reloadConfiguration();
      assertThat(config.get("test.reloadable.prop"), is("test.reloadable.val"));
    } finally {
      System.clearProperty("KNOX_GATEWAY_CONF_DIR");
    }
  }

  @Test
  public void testReloadableConfigCreatedAfterStartupIsLoaded() throws Exception {
    File dir = folder.newFolder("conf");
    File reloadableFile = new File(dir, "gateway-reloadable.xml");

    try {
      System.setProperty("KNOX_GATEWAY_CONF_DIR", dir.getAbsolutePath());
      GatewayConfigImpl config = new GatewayConfigImpl();
      assertThat(config.get("test.reloadable.prop"), nullValue());

      writeReloadableConfig(reloadableFile, "test.reloadable.val");
      config.addConfigFileIfAbsent(reloadableFile);
      config.reloadConfiguration();
      assertThat(config.get("test.reloadable.prop"), is("test.reloadable.val"));

      writeReloadableConfig(reloadableFile, "test.reloadable.val2");
      config.addConfigFileIfAbsent(reloadableFile);
      config.reloadConfiguration();
      assertThat(config.get("test.reloadable.prop"), is("test.reloadable.val2"));
    } finally {
      System.clearProperty("KNOX_GATEWAY_CONF_DIR");
    }
  }

  private static void writeReloadableConfig(File file, String value) throws Exception {
    try (PrintWriter writer = new PrintWriter(file, StandardCharsets.UTF_8)) {
      writer.println("<configuration>");
      writer.println("  <property>");
      writer.println("    <name>test.reloadable.prop</name>");
      writer.println("    <value>" + value + "</value>");
      writer.println("  </property>");
      writer.println("</configuration>");
    }
  }

  @Test
  public void testSigningKeyAliases() {
    GatewayConfigImpl config = new GatewayConfigImpl();

    // Default: only the current signing key, so a single-key deployment is unchanged.
    assertEquals(Collections.singletonList(config.getSigningKeyAlias()), config.getSigningKeyAliases());

    // Additional aliases follow the current key, in order.
    config.set(GatewayConfig.SIGNING_KEY_ALIASES_ADDITIONAL, "old-key-1, old-key-2");
    List<String> aliases = config.getSigningKeyAliases();
    assertEquals(3, aliases.size());
    assertEquals(config.getSigningKeyAlias(), aliases.get(0));
    assertTrue(aliases.contains("old-key-1"));
    assertTrue(aliases.contains("old-key-2"));

    // "none" disables additional aliases.
    config.set(GatewayConfig.SIGNING_KEY_ALIASES_ADDITIONAL, "none");
    assertEquals(Collections.singletonList(config.getSigningKeyAlias()), config.getSigningKeyAliases());

    // The current alias is never published/checked twice, even if listed as additional.
    config.set(GatewayConfig.SIGNING_KEY_ALIASES_ADDITIONAL, config.getSigningKeyAlias() + ", old-key-1");
    aliases = config.getSigningKeyAliases();
    assertEquals(2, aliases.size());
    assertEquals(config.getSigningKeyAlias(), aliases.get(0));
    assertTrue(aliases.contains("old-key-1"));
  }

  @Test( timeout = TestUtils.SHORT_TIMEOUT )
  public void testLdapRolesLookupSettings() {
    GatewayConfigImpl config = new GatewayConfigImpl();

    assertNull( config.getLdapRolesLookupStrategy() );
    assertNull( config.getLdapRolesLookupFilePath() );
    assertNull( config.getLdapRolesLookupRestApiEndpoint() );
    assertNull( config.getLdapRolesListRestApiEndpoint() );
    assertNull( config.getLdapRolesGetRestApiEndpoint() );

    config.set( GatewayConfigImpl.LDAP_ROLES_LOOKUP_STRATEGY, "rest" );
    config.set( GatewayConfigImpl.LDAP_ROLES_LOOKUP_FILE_PATH, "/tmp/roles.json" );
    config.set( GatewayConfigImpl.LDAP_ROLES_LOOKUP_REST_API_ENDPOINT, "http://roles/lookup" );
    config.set( GatewayConfigImpl.LDAP_ROLES_LIST_REST_API_ENDPOINT, "http://roles/list" );
    config.set( GatewayConfigImpl.LDAP_ROLES_GET_REST_API_ENDPOINT, "http://roles/get" );

    assertEquals( "rest", config.getLdapRolesLookupStrategy() );
    assertEquals( "/tmp/roles.json", config.getLdapRolesLookupFilePath() );
    assertEquals( "http://roles/lookup", config.getLdapRolesLookupRestApiEndpoint() );
    assertEquals( "http://roles/list", config.getLdapRolesListRestApiEndpoint() );
    assertEquals( "http://roles/get", config.getLdapRolesGetRestApiEndpoint() );

    assertEquals( "gateway.ldap.roles.list.rest.api.endpoint", GatewayConfigImpl.LDAP_ROLES_LIST_REST_API_ENDPOINT );
    assertEquals( "gateway.ldap.roles.get.rest.api.endpoint", GatewayConfigImpl.LDAP_ROLES_GET_REST_API_ENDPOINT );
  }

  @Test
  public void testGetLDAPInterceptorNames() {
    GatewayConfigImpl config = new GatewayConfigImpl();

    // unconfigured returns empty list
    config.unset(GatewayConfigImpl.LDAP_INTERCEPTOR_NAMES);
    assertEquals(Collections.emptyList(), config.getLDAPInterceptorNames());

    // empty string returns empty list
    config.set(GatewayConfigImpl.LDAP_INTERCEPTOR_NAMES, "");
    assertEquals(Collections.emptyList(), config.getLDAPInterceptorNames());

    config.set(GatewayConfigImpl.LDAP_INTERCEPTOR_NAMES, "interceptor1, interceptor2");
    assertEquals(Arrays.asList("interceptor1", "interceptor2"), config.getLDAPInterceptorNames());
  }

  @Test
  public void testDatabaseConnectionPoolDefaults() {
    final GatewayConfigImpl config = new GatewayConfigImpl();
    assertTrue(config.isDatabaseConnectionPoolEnabled());
    assertEquals(10, config.getDatabaseConnectionPoolMaxSize());
    assertEquals(-1, config.getDatabaseConnectionPoolMinIdle());
    assertEquals(30000L, config.getDatabaseConnectionPoolConnectionTimeout());
    assertEquals(600000L, config.getDatabaseConnectionPoolIdleTimeout());
    assertEquals(1800000L, config.getDatabaseConnectionPoolMaxLifetime());
  }

  @Test
  public void testDatabaseConnectionPoolSettings() {
    final GatewayConfigImpl config = new GatewayConfigImpl();
    config.set("gateway.database.pool.enabled", "false");
    config.set("gateway.database.pool.max.size", "25");
    config.set("gateway.database.pool.min.idle", "5");
    config.set("gateway.database.pool.connection.timeout.ms", "1000");
    config.set("gateway.database.pool.idle.timeout.ms", "120000");
    config.set("gateway.database.pool.max.lifetime.ms", "900000");
    assertFalse(config.isDatabaseConnectionPoolEnabled());
    assertEquals(25, config.getDatabaseConnectionPoolMaxSize());
    assertEquals(5, config.getDatabaseConnectionPoolMinIdle());
    assertEquals(1000L, config.getDatabaseConnectionPoolConnectionTimeout());
    assertEquals(120000L, config.getDatabaseConnectionPoolIdleTimeout());
    assertEquals(900000L, config.getDatabaseConnectionPoolMaxLifetime());
  }

  @Test
  public void testJwksHttpTimeouts() {
    final GatewayConfigImpl config = new GatewayConfigImpl();
    assertEquals(GatewayConfig.JWKS_HTTP_CONNECT_TIMEOUT_MS_DEFAULT, config.getJwksHttpConnectTimeoutMs());
    assertEquals(GatewayConfig.JWKS_HTTP_READ_TIMEOUT_MS_DEFAULT, config.getJwksHttpReadTimeoutMs());

    config.set(GatewayConfig.JWKS_HTTP_CONNECT_TIMEOUT_MS, "1500");
    config.set(GatewayConfig.JWKS_HTTP_READ_TIMEOUT_MS, "7500");
    assertEquals(1500, config.getJwksHttpConnectTimeoutMs());
    assertEquals(7500, config.getJwksHttpReadTimeoutMs());
  }

  @Test
  public void testQueryableConfigsDefault() {
    GatewayConfigImpl config = new GatewayConfigImpl();
    config.set("gateway.ldap.port", "10389");
    config.set("gateway.ldap.interceptor.x.url", "ldaps://ldap:636");
    config.set("gateway.ldap.interceptor.x.systemPassword", "pw");
    config.set("gateway.group.config.hadoop.security.group.mapping.ldap.url", "ldaps://ldap:636");

    Map<String, String> all = config.getQueryableConfigs(Collections.emptyList());
    assertEquals("10389", all.get("gateway.ldap.port"));
    assertEquals("ldaps://ldap:636", all.get("gateway.ldap.interceptor.x.url"));
    assertEquals("ldaps://ldap:636", all.get("gateway.group.config.hadoop.security.group.mapping.ldap.url"));
    assertFalse(all.containsKey("gateway.ldap.interceptor.x.systemPassword"));
    assertFalse(all.containsKey("gateway.port"));
    assertTrue(all.keySet().stream().allMatch(k -> k.startsWith("gateway.ldap.") || k.startsWith("gateway.group.config.")));

    Map<String, String> subset = config.getQueryableConfigs(
        Arrays.asList("gateway.ldap.port", "gateway.port", "gateway.ldap.interceptor.x.systemPassword"));
    assertEquals(Collections.singletonMap("gateway.ldap.port", "10389"), subset);
  }

  @Test
  public void testQueryableConfigsOverride() {
    GatewayConfigImpl config = new GatewayConfigImpl();
    config.set("gateway.ldap.port", "10389");
    config.set(GatewayConfig.ADMIN_QUERYABLE_CONFIGS, "gateway.port");
    config.set("gateway.port", "8443");

    assertEquals(Collections.singletonMap("gateway.port", "8443"), config.getQueryableConfigs(Collections.emptyList()));
    assertTrue(config.getQueryableConfigs(Collections.singletonList("gateway.ldap.port")).isEmpty());

    config.set(GatewayConfig.ADMIN_QUERYABLE_CONFIGS, "");
    assertTrue(config.getQueryableConfigs(Collections.emptyList()).isEmpty());
  }

  @Test
  public void testQueryableConfigsDoNotExpandVariables() {
    GatewayConfigImpl config = new GatewayConfigImpl();
    config.set("gateway.ldap.interceptor.x.systemPassword", "SECRET-VALUE");
    config.set("gateway.ldap.interceptor.x.leak", "${gateway.ldap.interceptor.x.systemPassword}");

    assertEquals("${gateway.ldap.interceptor.x.systemPassword}",
        config.getQueryableConfigs(Collections.singletonList("gateway.ldap.interceptor.x.leak")).get("gateway.ldap.interceptor.x.leak"));
    assertFalse(config.getQueryableConfigs(Collections.emptyList()).containsValue("SECRET-VALUE"));
  }

  @Test
  public void testQueryableConfigPatternsDoNotExpandVariables() {
    GatewayConfigImpl config = new GatewayConfigImpl();
    config.set("gateway.port", "8443");
    config.set("gateway.qtest.patterns", "gateway.port");
    config.set(GatewayConfig.ADMIN_QUERYABLE_CONFIGS, "${gateway.qtest.patterns}");

    assertTrue(config.getQueryableConfigs(Collections.singletonList("gateway.port")).isEmpty());
  }

  @Test
  public void testMetadataPublicCertAllowedHostsDefaultsToEmpty() {
    assertTrue(new GatewayConfigImpl().getMetadataPublicCertAllowedHosts().isEmpty());
  }

  @Test
  public void testMetadataPublicCertAllowedHostsAreNormalized() {
    GatewayConfigImpl config = new GatewayConfigImpl();
    config.set(GatewayConfigImpl.METADATA_PUBLIC_CERT_ALLOWED_HOSTS, " LB.example.com , lb2.example.com:8443,, [::1]:9443, [::1] ");

    assertEquals(new HashSet<>(Arrays.asList("lb.example.com:443", "lb2.example.com:8443", "[::1]:9443", "[::1]:443")),
        config.getMetadataPublicCertAllowedHosts());
  }
}
