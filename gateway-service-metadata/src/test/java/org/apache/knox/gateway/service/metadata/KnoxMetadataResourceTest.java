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
package org.apache.knox.gateway.service.metadata;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.Collection;
import java.util.Collections;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;

import jakarta.servlet.ServletContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.core.Response;

import org.apache.knox.gateway.config.GatewayConfig;
import org.apache.knox.gateway.services.GatewayServices;
import org.apache.knox.gateway.services.ServiceType;
import org.apache.knox.gateway.services.security.AliasService;
import org.apache.knox.gateway.services.security.KeystoreService;
import org.apache.knox.gateway.services.security.KeystoreServiceException;
import org.apache.knox.gateway.util.TruststorePasswordSetter;
import org.apache.knox.gateway.util.X509CertificateUtil;
import org.easymock.EasyMock;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class KnoxMetadataResourceTest {
  private static final String IDENTITY_ALIAS = "gateway-identity";
  private static final char[] KEY_PASSWORD = "password".toCharArray();

  @Rule
  public TemporaryFolder temporaryFolder = new TemporaryFolder();

  private File securityDir;
  private KeyPair identityKeyPair;
  private X509Certificate identityCert;
  private X509Certificate caCert;
  private KeyStore identityKeystore;

  @Before
  public void setUp() throws Exception {
    securityDir = temporaryFolder.newFolder("security");
    identityKeyPair = generateKeyPair();
    identityCert = X509CertificateUtil.generateCertificate("CN=gateway", identityKeyPair, 30, "SHA256withRSA");
    caCert = X509CertificateUtil.generateCertificate("CN=gateway-ca", generateKeyPair(), 30, "SHA256withRSA");
    identityKeystore = KeyStore.getInstance("JKS");
    identityKeystore.load(null, null);
    identityKeystore.setKeyEntry(IDENTITY_ALIAS, identityKeyPair.getPrivate(), KEY_PASSWORD, new Certificate[] { identityCert, caCert });
  }

  @Test
  public void testInvalidTypeIsRejected() throws Exception {
    final HttpServletRequest request = EasyMock.createMock(HttpServletRequest.class);
    EasyMock.replay(request);

    final Response response = newResource(request).getPublicCertification("pkcs12");

    assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), response.getStatus());
    EasyMock.verify(request);
  }

  @Test
  public void testLocalChainIsReturnedForUnlistedHost() throws Exception {
    final KeystoreService keystoreService = EasyMock.createMock(KeystoreService.class);
    EasyMock.expect(keystoreService.getKeystoreForGateway()).andReturn(identityKeystore).once();
    EasyMock.replay(keystoreService);
    final HttpServletRequest request = createRequest(createConfig(true, Collections.emptySet()), createServices(keystoreService, null), "internal.example.com", 9999);

    final Response response = newResource(request).getPublicCertification("pem");

    assertEquals(Response.Status.OK.getStatusCode(), response.getStatus());
    assertEquals("attachment;filename=gateway-client-trust.pem", response.getHeaderString("Content-Disposition"));
    assertArrayEquals(new Certificate[] { identityCert, caCert }, readPem((File) response.getEntity()));
    assertTrue(new File(securityDir, "gateway-client-trust.pem").exists());
    EasyMock.verify(request, keystoreService);
  }

  @Test
  public void testLocalChainIsCached() throws Exception {
    final KeystoreService keystoreService = EasyMock.createMock(KeystoreService.class);
    EasyMock.expect(keystoreService.getKeystoreForGateway()).andReturn(identityKeystore).once();
    EasyMock.replay(keystoreService);
    final HttpServletRequest request = createRequest(createConfig(true, Collections.emptySet()), createServices(keystoreService, null), "localhost", 8443);
    final KnoxMetadataResource resource = newResource(request);

    final Response first = resource.getPublicCertification("jks");
    final Response second = resource.getPublicCertification("jks");

    assertEquals(Response.Status.OK.getStatusCode(), first.getStatus());
    assertEquals(Response.Status.OK.getStatusCode(), second.getStatus());
    assertEquals(first.getEntity(), second.getEntity());
    final KeyStore downloaded = KeyStore.getInstance("JKS");
    try (InputStream in = Files.newInputStream(((File) second.getEntity()).toPath())) {
      downloaded.load(in, "changeit".toCharArray());
    }
    assertEquals(2, downloaded.size());
    EasyMock.verify(keystoreService);
  }

  @Test
  public void testExistingTrustFileIsReplacedWithLocalChain() throws Exception {
    final File staleFile = new File(securityDir, "gateway-client-trust.pem");
    X509CertificateUtil.writeCertificateToFile(X509CertificateUtil.generateCertificate("CN=stale", generateKeyPair(), 30, "SHA256withRSA"), staleFile);
    final KeystoreService keystoreService = EasyMock.createMock(KeystoreService.class);
    EasyMock.expect(keystoreService.getKeystoreForGateway()).andReturn(identityKeystore).once();
    EasyMock.replay(keystoreService);
    final HttpServletRequest request = createRequest(createConfig(true, Collections.emptySet()), createServices(keystoreService, null), "localhost", 8443);

    final Response response = newResource(request).getPublicCertification("pem");

    assertArrayEquals(new Certificate[] { identityCert, caCert }, readPem((File) response.getEntity()));
  }

  @Test
  public void testKeystoreFailureReturnsServiceUnavailable() throws Exception {
    final KeystoreService keystoreService = EasyMock.createMock(KeystoreService.class);
    EasyMock.expect(keystoreService.getKeystoreForGateway()).andThrow(new KeystoreServiceException("boom"));
    EasyMock.replay(keystoreService);
    final HttpServletRequest request = createRequest(createConfig(true, Collections.emptySet()), createServices(keystoreService, null), "localhost", 8443);

    final Response response = newResource(request).getPublicCertification("pem");

    assertEquals(Response.Status.SERVICE_UNAVAILABLE.getStatusCode(), response.getStatus());
  }

  @Test
  public void testSigningKeystoreIsUsedWithoutSsl() throws Exception {
    final KeyStore signingKeystore = KeyStore.getInstance("JKS");
    signingKeystore.load(null, null);
    signingKeystore.setKeyEntry("signing", identityKeyPair.getPrivate(), KEY_PASSWORD, new Certificate[] { identityCert });
    final KeystoreService keystoreService = EasyMock.createMock(KeystoreService.class);
    EasyMock.expect(keystoreService.getSigningKeystore()).andReturn(signingKeystore).once();
    EasyMock.replay(keystoreService);
    final GatewayConfig config = createConfig(false, Collections.emptySet());
    EasyMock.reset(config);
    EasyMock.expect(config.isSSLEnabled()).andReturn(false).anyTimes();
    EasyMock.expect(config.getGatewaySecurityDir()).andReturn(securityDir.getAbsolutePath()).anyTimes();
    EasyMock.expect(config.getSigningKeyAlias()).andReturn("signing").anyTimes();
    EasyMock.replay(config);
    final HttpServletRequest request = createRequest(config, createServices(keystoreService, null), "localhost", 8443);

    final Response response = newResource(request).getPublicCertification("pem");

    assertArrayEquals(new Certificate[] { identityCert }, readPem((File) response.getEntity()));
    EasyMock.verify(keystoreService);
  }

  @Test
  public void testChainIsFetchedForAllowlistedHost() throws Exception {
    final KeyPair remoteKeyPair = generateKeyPair();
    final X509Certificate remoteCert = X509CertificateUtil.generateCertificate("CN=localhost", remoteKeyPair, 30, "SHA256withRSA");
    final KeyStore remoteKeystore = KeyStore.getInstance("JKS");
    remoteKeystore.load(null, null);
    remoteKeystore.setKeyEntry("remote", remoteKeyPair.getPrivate(), KEY_PASSWORD, new Certificate[] { remoteCert });
    final KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
    kmf.init(remoteKeystore, KEY_PASSWORD);
    final SSLContext serverSslContext = SSLContext.getInstance("TLS");
    serverSslContext.init(kmf.getKeyManagers(), null, new SecureRandom());

    final ExecutorService executor = Executors.newSingleThreadExecutor();
    try (SSLServerSocket serverSocket = (SSLServerSocket) serverSslContext.getServerSocketFactory().createServerSocket(0)) {
      final int port = serverSocket.getLocalPort();
      final Future<?> server = executor.submit(() -> {
        try (SSLSocket socket = (SSLSocket) serverSocket.accept()) {
          socket.startHandshake();
        } catch (IOException e) {
          return null;
        }
        return null;
      });
      final KeystoreService keystoreService = EasyMock.createMock(KeystoreService.class);
      EasyMock.replay(keystoreService);
      final AliasService aliasService = EasyMock.createNiceMock(AliasService.class);
      EasyMock.expect(aliasService.getPasswordFromAliasForGateway(TruststorePasswordSetter.TRUSTSTORE_PASSWORD_ALIAS)).andReturn(null).anyTimes();
      EasyMock.replay(aliasService);
      final String allowed = "localhost:" + port;
      final HttpServletRequest request = createRequest(createConfig(true, Collections.singleton(allowed)), createServices(keystoreService, aliasService), "LocalHost", port);

      final Response response = newResource(request).getPublicCertification("pem");

      server.get(10, TimeUnit.SECONDS);
      assertEquals(Response.Status.OK.getStatusCode(), response.getStatus());
      assertEquals("attachment;filename=gateway-client-trust.pem", response.getHeaderString("Content-Disposition"));
      final Certificate[] downloaded = readPem((File) response.getEntity());
      assertEquals(1, downloaded.length);
      assertEquals(remoteCert, downloaded[0]);
      assertTrue(new File(securityDir, "gateway-client-trust-localhost_" + port + ".pem").exists());
      assertFalse(new File(securityDir, "gateway-client-trust.pem").exists());
      EasyMock.verify(keystoreService);
    } finally {
      executor.shutdownNow();
    }
  }

  @Test
  public void testAllowlistedHostOnDifferentPortUsesLocalChain() throws Exception {
    final KeystoreService keystoreService = EasyMock.createMock(KeystoreService.class);
    EasyMock.expect(keystoreService.getKeystoreForGateway()).andReturn(identityKeystore).once();
    EasyMock.replay(keystoreService);
    final HttpServletRequest request = createRequest(createConfig(true, Collections.singleton("lb.example.com:443")), createServices(keystoreService, null), "lb.example.com", 22);

    final Response response = newResource(request).getPublicCertification("pem");

    assertArrayEquals(new Certificate[] { identityCert, caCert }, readPem((File) response.getEntity()));
    EasyMock.verify(keystoreService);
  }

  private KnoxMetadataResource newResource(HttpServletRequest request) throws Exception {
    final KnoxMetadataResource resource = new KnoxMetadataResource();
    final Field requestField = KnoxMetadataResource.class.getDeclaredField("request");
    requestField.setAccessible(true);
    requestField.set(resource, request);
    return resource;
  }

  private GatewayConfig createConfig(boolean sslEnabled, Set<String> allowedHosts) {
    final GatewayConfig config = EasyMock.createNiceMock(GatewayConfig.class);
    EasyMock.expect(config.isSSLEnabled()).andReturn(sslEnabled).anyTimes();
    EasyMock.expect(config.getGatewaySecurityDir()).andReturn(securityDir.getAbsolutePath()).anyTimes();
    EasyMock.expect(config.getIdentityKeyAlias()).andReturn(IDENTITY_ALIAS).anyTimes();
    EasyMock.expect(config.getMetadataPublicCertAllowedHosts()).andReturn(allowedHosts).anyTimes();
    EasyMock.replay(config);
    return config;
  }

  private GatewayServices createServices(KeystoreService keystoreService, AliasService aliasService) {
    final GatewayServices services = EasyMock.createNiceMock(GatewayServices.class);
    EasyMock.expect(services.getService(ServiceType.KEYSTORE_SERVICE)).andReturn(keystoreService).anyTimes();
    EasyMock.expect(services.getService(ServiceType.ALIAS_SERVICE)).andReturn(aliasService).anyTimes();
    EasyMock.replay(services);
    return services;
  }

  private HttpServletRequest createRequest(GatewayConfig config, GatewayServices services, String serverName, int serverPort) {
    final ServletContext context = EasyMock.createNiceMock(ServletContext.class);
    EasyMock.expect(context.getAttribute(GatewayConfig.GATEWAY_CONFIG_ATTRIBUTE)).andReturn(config).anyTimes();
    EasyMock.expect(context.getAttribute(GatewayServices.GATEWAY_SERVICES_ATTRIBUTE)).andReturn(services).anyTimes();
    EasyMock.replay(context);
    final HttpServletRequest request = EasyMock.createMock(HttpServletRequest.class);
    EasyMock.expect(request.getServletContext()).andReturn(context).anyTimes();
    EasyMock.expect(request.getServerName()).andReturn(serverName).anyTimes();
    EasyMock.expect(request.getServerPort()).andReturn(serverPort).anyTimes();
    EasyMock.replay(request);
    return request;
  }

  private static KeyPair generateKeyPair() throws Exception {
    final KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
    generator.initialize(2048);
    return generator.generateKeyPair();
  }

  private static Certificate[] readPem(File file) throws Exception {
    try (InputStream in = Files.newInputStream(file.toPath())) {
      final Collection<? extends Certificate> certificates = CertificateFactory.getInstance("X.509").generateCertificates(in);
      return certificates.toArray(new Certificate[0]);
    }
  }
}
