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
package org.apache.knox.gateway.services.token.impl;

import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.proc.DefaultJOSEObjectTypeVerifier;
import com.nimbusds.jose.proc.JOSEObjectTypeVerifier;
import com.nimbusds.jose.proc.SecurityContext;
import org.apache.knox.gateway.config.GatewayConfig;
import org.apache.knox.gateway.services.knoxidf.trustedoidcissuer.TestJwksHttpsServer;
import org.apache.knox.gateway.services.security.AliasService;
import org.apache.knox.gateway.services.security.KeystoreService;
import org.apache.knox.gateway.services.security.token.TokenServiceException;
import org.apache.knox.gateway.services.security.token.impl.JWTToken;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;
import org.easymock.EasyMock;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.function.ThrowingRunnable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * The connect and read timeouts of JWK set retrievals come from the gateway configuration
 * (KNOX-3627), so a JWKS endpoint slower than the 500 ms Nimbus default, such as a Knox instance
 * that just restarted, no longer fails the verification of a valid token.
 */
public class JwksHttpTimeoutTest {

  private static final String ISSUER = "https://knox.example.com";
  /* The logger TokenAuthorityServiceMessages is bound to */
  private static final String TOKEN_AUTHORITY_LOGGER = "org.apache.knox.gateway.services.token.state";
  private static final long RESPONSE_DELAY_MILLIS = 1000;
  private static final JOSEObjectTypeVerifier<SecurityContext> TYPE_VERIFIER =
      new DefaultJOSEObjectTypeVerifier<>(JOSEObjectType.JWT, null);

  private TestJwksHttpsServer server;
  private DefaultTokenAuthorityService authority;

  @Before
  public void setUp() throws Exception {
    server = TestJwksHttpsServer.startPlainHttp();
    server.setResponseDelayMillis(RESPONSE_DELAY_MILLIS);
  }

  @After
  public void tearDown() throws Exception {
    if (authority != null) {
      authority.stop();
    }
    server.close();
  }

  @Test
  public void testSlowJwksEndpointWithinTheReadTimeoutVerifies() throws Exception {
    authority = authority(3000);
    assertTrue(verify());
    assertEquals(1, server.getRequestCount());
  }

  /* Zero or a negative value would disable the timeout in HttpClient; the default applies instead, with a warning */
  @Test
  public void testZeroReadTimeoutFallsBackToTheDefaultWithAWarning() throws Exception {
    assertNonPositiveReadTimeoutFallsBackToTheDefault(0);
  }

  @Test
  public void testNegativeReadTimeoutFallsBackToTheDefaultWithAWarning() throws Exception {
    assertNonPositiveReadTimeoutFallsBackToTheDefault(-1);
  }

  @Test
  public void testNegativeConnectTimeoutFallsBackToTheDefaultWithAWarning() {
    final List<String> warnings = captureWarnings(() -> assertEquals(GatewayConfig.JWKS_HTTP_CONNECT_TIMEOUT_MS_DEFAULT,
        DefaultTokenAuthorityService.jwksTimeoutMs(GatewayConfig.JWKS_HTTP_CONNECT_TIMEOUT_MS, -1,
            GatewayConfig.JWKS_HTTP_CONNECT_TIMEOUT_MS_DEFAULT)));
    assertEquals(1, warnings.size());
    assertTrue(warnings.get(0), warnings.get(0).contains(GatewayConfig.JWKS_HTTP_CONNECT_TIMEOUT_MS + "=-1"));
  }

  @Test
  public void testPositiveTimeoutIsUsedWithoutAWarning() {
    final List<String> warnings = captureWarnings(() -> assertEquals(1500,
        DefaultTokenAuthorityService.jwksTimeoutMs(GatewayConfig.JWKS_HTTP_READ_TIMEOUT_MS, 1500,
            GatewayConfig.JWKS_HTTP_READ_TIMEOUT_MS_DEFAULT)));
    assertTrue(warnings.toString(), warnings.isEmpty());
  }

  @Test
  public void testSlowJwksEndpointBeyondTheReadTimeoutFailsAfterOneRetry() throws Exception {
    authority = authority(300);
    final TokenServiceException e = assertThrows(TokenServiceException.class, this::verify);
    assertTrue(String.valueOf(e.getCause()), String.valueOf(e.getCause()).contains("Read timed out"));
    /* the JWK source retries once, and nothing else retries underneath it */
    assertEquals(2, server.getRequestCount());
  }

  private void assertNonPositiveReadTimeoutFallsBackToTheDefault(int readTimeoutMs) throws Exception {
    final List<String> warnings = captureWarnings(() -> authority = authority(readTimeoutMs));
    assertEquals(warnings.toString(), 1, warnings.size());
    assertTrue(warnings.get(0), warnings.get(0).contains(GatewayConfig.JWKS_HTTP_READ_TIMEOUT_MS + "=" + readTimeoutMs));
    /* the 5 s default outlasts the 1 s response delay, where an unbounded read would also have passed */
    assertTrue(verify());
  }

  private static List<String> captureWarnings(ThrowingRunnable action) {
    final List<String> warnings = Collections.synchronizedList(new ArrayList<>());
    final AbstractAppender appender = new AbstractAppender("jwks-timeout-capture", null, null, true, Property.EMPTY_ARRAY) {
      @Override
      public void append(LogEvent event) {
        if (event.getLevel() == Level.WARN) {
          warnings.add(event.getMessage().getFormattedMessage());
        }
      }
    };
    appender.start();
    final Logger logger = (Logger) LogManager.getLogger(TOKEN_AUTHORITY_LOGGER);
    final Level originalLevel = logger.getLevel();
    logger.addAppender(appender);
    logger.setLevel(Level.WARN);
    try {
      action.run();
    } catch (Throwable t) {
      throw new AssertionError(t);
    } finally {
      logger.removeAppender(appender);
      logger.setLevel(originalLevel);
      appender.stop();
    }
    return warnings;
  }

  private boolean verify() throws Exception {
    return authority.verifyToken(new JWTToken(server.signToken(ISSUER)), server.getJwksUrl(), "RS256", TYPE_VERIFIER);
  }

  private static DefaultTokenAuthorityService authority(int readTimeoutMs) throws Exception {
    final GatewayConfig config = EasyMock.createNiceMock(GatewayConfig.class);
    EasyMock.expect(config.getJwksCacheTimeToLive()).andReturn(TimeUnit.MINUTES.toMillis(20)).anyTimes();
    EasyMock.expect(config.getJwksCacheRefreshTimeout()).andReturn(TimeUnit.SECONDS.toMillis(15)).anyTimes();
    EasyMock.expect(config.getJwksOutageCacheTTL()).andReturn(TimeUnit.HOURS.toMillis(2)).anyTimes();
    EasyMock.expect(config.getJwksHttpConnectTimeoutMs()).andReturn(GatewayConfig.JWKS_HTTP_CONNECT_TIMEOUT_MS_DEFAULT).anyTimes();
    EasyMock.expect(config.getJwksHttpReadTimeoutMs()).andReturn(readTimeoutMs).anyTimes();
    EasyMock.expect(config.getIssuersWithIgnoredTypeHeader()).andReturn(Collections.emptySet()).anyTimes();
    EasyMock.replay(config);

    final DefaultTokenAuthorityService authority = new DefaultTokenAuthorityService();
    authority.setAliasService(EasyMock.createNiceMock(AliasService.class));
    authority.setKeystoreService(EasyMock.createNiceMock(KeystoreService.class));
    authority.init(config, Collections.emptyMap());
    return authority;
  }
}
