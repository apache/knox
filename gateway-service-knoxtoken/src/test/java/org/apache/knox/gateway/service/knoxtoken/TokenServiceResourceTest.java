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
package org.apache.knox.gateway.service.knoxtoken;

import static org.apache.knox.gateway.config.impl.GatewayConfigImpl.KNOX_TOKEN_USER_LIMIT;
import static org.apache.knox.gateway.config.impl.GatewayConfigImpl.KNOX_TOKEN_USER_LIMIT_DEFAULT;
import static org.apache.knox.gateway.service.knoxtoken.TokenResource.KNOX_TOKEN_ISSUER;
import static org.apache.knox.gateway.service.knoxtoken.TokenResource.KNOX_TOKEN_USER_LIMIT_EXCEEDED_ACTION;
import static org.apache.knox.gateway.service.knoxtoken.TokenResource.KNOX_TOKEN_USER_LIMIT_PER_USER;
import static org.apache.knox.gateway.service.knoxtoken.TokenResource.KNOX_TOKEN_USER_LIMIT_PER_USER_BY_TYPE_ENABLED;
import static org.apache.knox.gateway.service.knoxtoken.TokenResource.TOKEN_INCLUDE_GROUPS_IN_JWT_ALLOWED;
import static org.apache.knox.gateway.services.security.token.JWTokenAttributes.DEFAULT_ISSUER;
import static org.apache.knox.gateway.services.security.token.impl.JWTToken.KNOX_GROUPS_CLAIM;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.IOException;
import java.net.URI;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Principal;
import java.security.PrivilegedAction;
import java.security.cert.X509Certificate;
import javax.security.auth.x500.X500Principal;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Predicate;
import javax.security.auth.Subject;
import jakarta.servlet.ServletContext;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.core.MultivaluedHashMap;
import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.UriInfo;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSSigner;
import com.nimbusds.jose.JWSVerifier;
import com.nimbusds.jose.KeyLengthException;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jose.proc.JOSEObjectTypeVerifier;
import com.nimbusds.jose.proc.SecurityContext;
import de.thetaphi.forbiddenapis.SuppressForbidden;
import org.apache.commons.codec.digest.HmacAlgorithms;
import org.apache.commons.lang3.StringUtils;
import org.apache.knox.gateway.audit.api.Action;
import org.apache.knox.gateway.audit.api.ActionOutcome;
import org.apache.knox.gateway.audit.api.Auditor;
import org.apache.knox.gateway.audit.api.ResourceType;
import org.apache.knox.gateway.config.GatewayConfig;
import org.apache.knox.gateway.context.ContextAttributes;
import org.apache.knox.gateway.security.ActorChainPrincipalImpl;
import org.apache.knox.gateway.security.CommonTokenConstants;
import org.apache.knox.gateway.security.GroupPrincipal;
import org.apache.knox.gateway.security.ImpersonatedPrincipal;
import org.apache.knox.gateway.security.PrimaryPrincipal;
import org.apache.knox.gateway.security.TokenProvenancePrincipal;
import org.apache.knox.gateway.services.GatewayServices;
import org.apache.knox.gateway.services.ServiceLifecycleException;
import org.apache.knox.gateway.services.ServiceType;
import org.apache.knox.gateway.services.security.AliasService;
import org.apache.knox.gateway.services.security.AliasServiceException;
import org.apache.knox.gateway.services.security.token.JWTokenAttributes;
import org.apache.knox.gateway.services.security.token.JWTokenAuthority;
import org.apache.knox.gateway.services.security.token.KnoxToken;
import org.apache.knox.gateway.services.security.token.PersistentTokenStateService;
import org.apache.knox.gateway.services.security.token.TokenAlreadyExistsException;
import org.apache.knox.gateway.services.security.token.TokenMetadata;
import org.apache.knox.gateway.services.security.token.TokenMetadataType;
import org.apache.knox.gateway.services.security.token.TokenServiceException;
import org.apache.knox.gateway.services.security.token.TokenStateService;
import org.apache.knox.gateway.services.security.token.TokenUtils;
import org.apache.knox.gateway.services.security.token.UnknownTokenException;
import org.apache.knox.gateway.services.security.token.impl.JWT;
import org.apache.knox.gateway.services.security.token.impl.JWTToken;
import org.apache.knox.gateway.services.security.token.impl.TokenMAC;
import org.apache.knox.gateway.services.token.impl.JDBCTokenStateService;
import org.apache.knox.gateway.util.AuthFilterUtils;
import org.apache.knox.gateway.util.JsonUtils;
import org.apache.knox.gateway.util.Tokens;
import org.easymock.Capture;
import org.easymock.EasyMock;
import org.junit.After;
import org.junit.Assert;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * Some tests for the token service
 */
public class TokenServiceResourceTest {

  private static RSAPublicKey publicKey;
  private static RSAPrivateKey privateKey;

  private static final String TOKEN_API_PATH = "https://gateway-host:8443/gateway/sandbox/knoxtoken/api/v1";
  private static final String TOKEN_PATH = "/token";
  private static final String JKWS_PATH = "/jwks.json";
  private static final String USER_NAME = "alice";

  private ServletContext context;
  private HttpServletRequest request;
  private String clientIdParamValue;
  private String[] resourceParamValues;
  private List<String> exchangeRequestedAudiences;
  private Integer exchangeRequestedTtlSec;
  private Boolean tokenExchangeRequestOriginated;
  private String exchangeProvenanceIssuer;
  private static final Auditor ORIGINAL_AUDITOR = TokenResource.auditor;
  private JWTokenAuthority authority;
  private TestTokenStateService tss = new TestTokenStateService();
  private char[] hmacSecret;
  private final Set<String> usersCanSeeAllTokens = new HashSet<>();

  private enum TokenLifecycleOperation {
    Renew,
    Revoke,
    Enable,
    Disable
  }

  @BeforeClass
  public static void setUpBeforeClass() throws Exception {
    KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
    kpg.initialize(2048);
    KeyPair KPair = kpg.generateKeyPair();

    publicKey = (RSAPublicKey) KPair.getPublic();
    privateKey = (RSAPrivateKey) KPair.getPrivate();
  }

  @After
  public void cleanUp() {
    this.usersCanSeeAllTokens.clear();
    this.clientIdParamValue = null;
    TokenResource.auditor = ORIGINAL_AUDITOR;
  }

  private void configureCommonExpectations(Map<String, String> contextExpectations) throws Exception {
    configureCommonExpectations(contextExpectations, null, null);
  }

  private void configureCommonExpectations(Map<String, String> contextExpectations, String expectedSubjectDN) throws Exception {
    configureCommonExpectations(contextExpectations, expectedSubjectDN, null);
  }

  private void configureCommonExpectations(Map<String, String> contextExpectations, Boolean serverManagedTssEnabled) throws Exception {
    configureCommonExpectations(contextExpectations, null, serverManagedTssEnabled);
  }

  @SuppressForbidden
  private void configureCommonExpectations(Map<String, String> contextExpectations, String expectedSubjectDN, Boolean serverManagedTssEnabled) throws Exception {
    context = EasyMock.createNiceMock(ServletContext.class);
    contextExpectations.forEach((key, value) -> EasyMock.expect(context.getInitParameter(key)).andReturn(value).anyTimes());
    EasyMock.expect(context.getInitParameterNames()).andReturn(Collections.enumeration(contextExpectations.keySet())).anyTimes();
    EasyMock.expect(context.getAttribute("org.apache.knox.gateway.gateway.cluster")).andReturn("topology1").anyTimes();
    if (contextExpectations.containsKey(ContextAttributes.IMPERSONATION_ENABLED_ATTRIBUTE)) {
       EasyMock.expect(context.getAttribute(ContextAttributes.IMPERSONATION_ENABLED_ATTRIBUTE)).andReturn(Boolean.parseBoolean(contextExpectations.get(ContextAttributes.IMPERSONATION_ENABLED_ATTRIBUTE))).anyTimes();
     }

    request = EasyMock.createNiceMock(HttpServletRequest.class);
    EasyMock.expect(request.getServletContext()).andReturn(context).anyTimes();
    Principal principal = EasyMock.createNiceMock(Principal.class);
    EasyMock.expect(principal.getName()).andReturn(USER_NAME).anyTimes();
    EasyMock.expect(request.getUserPrincipal()).andReturn(principal).anyTimes();
    EasyMock.expect(request.getRequestURL()).andReturn(new StringBuffer(TOKEN_API_PATH+TOKEN_PATH)).anyTimes();
    if (contextExpectations.containsKey(TokenResource.LIFESPAN)) {
      EasyMock.expect(request.getParameter(TokenResource.LIFESPAN)).andReturn(contextExpectations.get(TokenResource.LIFESPAN)).anyTimes();
    }
    if (contextExpectations.containsKey(TokenResource.KNOX_TOKEN_INCLUDE_GROUPS)) {
      EasyMock.expect(request.getParameter(TokenResource.KNOX_TOKEN_INCLUDE_GROUPS)).andReturn(contextExpectations.get(TokenResource.KNOX_TOKEN_INCLUDE_GROUPS)).anyTimes();
    }
    if (contextExpectations.containsKey(TokenResource.QUERY_PARAMETER_DOAS)) {
      EasyMock.expect(request.getParameter(TokenResource.QUERY_PARAMETER_DOAS)).andReturn(contextExpectations.get(TokenResource.QUERY_PARAMETER_DOAS)).anyTimes();
    }
    // The client-credentials clientId query param (null unless a test opts a value in).
    EasyMock.expect(request.getParameter("clientId")).andReturn(clientIdParamValue).anyTimes();
    EasyMock.expect(request.getParameterNames()).andReturn(Collections.emptyEnumeration()).anyTimes();
    final Map<String, String[]> parameterMap = new HashMap<>();
    if (resourceParamValues != null) {
      parameterMap.put(TokenResource.RESOURCE_QUERY_PARAM, resourceParamValues);
    }
    EasyMock.expect(request.getParameterMap()).andReturn(parameterMap).anyTimes();
    if (exchangeRequestedAudiences != null) {
      EasyMock.expect(request.getAttribute(CommonTokenConstants.REQUESTED_AUDIENCES_REQUEST_ATTR))
          .andReturn(exchangeRequestedAudiences).anyTimes();
    }
    if (exchangeRequestedTtlSec != null) {
      EasyMock.expect(request.getAttribute(CommonTokenConstants.REQUESTED_TTL_REQUEST_ATTR))
          .andReturn(exchangeRequestedTtlSec).anyTimes();
    }
    if (Boolean.TRUE.equals(tokenExchangeRequestOriginated)) {
      EasyMock.expect(request.getAttribute(CommonTokenConstants.TOKEN_EXCHANGE_REQUEST_ATTR))
          .andReturn(Boolean.TRUE).anyTimes();
    }
    if (exchangeProvenanceIssuer != null) {
      EasyMock.expect(request.getAttribute(CommonTokenConstants.TOKEN_EXCHANGE_PROVENANCE_REQUEST_ATTR))
          .andReturn(exchangeProvenanceIssuer).anyTimes();
    }

    GatewayServices services = EasyMock.createNiceMock(GatewayServices.class);
    EasyMock.expect(context.getAttribute(GatewayServices.GATEWAY_SERVICES_ATTRIBUTE)).andReturn(services).anyTimes();

    GatewayConfig config = EasyMock.createNiceMock(GatewayConfig.class);
    EasyMock.expect(context.getAttribute(GatewayConfig.GATEWAY_CONFIG_ATTRIBUTE)).andReturn(config).anyTimes();
    EasyMock.expect(config.getSigningKeystoreName()).andReturn(null).anyTimes();
    if (serverManagedTssEnabled != null) {
      if (serverManagedTssEnabled) {
        EasyMock.expect(config.isServerManagedTokenStateEnabled()).andReturn(true).anyTimes();
      }
    }
    final String tokenStateServiceType = ServiceType.TOKEN_STATE_SERVICE.getShortName();
    if (contextExpectations.containsKey(tokenStateServiceType)) {
      EasyMock.expect(config.getServiceParameter(tokenStateServiceType, "impl")).andReturn(contextExpectations.get(tokenStateServiceType)).anyTimes();
    }
    EasyMock.expect(config.getKnoxTokenHashAlgorithm()).andReturn(HmacAlgorithms.HMAC_SHA_256.getName()).anyTimes();
    EasyMock.expect(config.canSeeAllTokens(EasyMock.anyObject(String.class)))
        .andAnswer(() -> usersCanSeeAllTokens.contains((String) EasyMock.getCurrentArguments()[0])).anyTimes();
    EasyMock.expect(config.getMaximumNumberOfTokensPerUser())
        .andReturn(contextExpectations.containsKey(KNOX_TOKEN_USER_LIMIT) ? Integer.parseInt(contextExpectations.get(KNOX_TOKEN_USER_LIMIT)) : -1).anyTimes();
    EasyMock.expect(services.getService(ServiceType.TOKEN_STATE_SERVICE)).andReturn(tss).anyTimes();

    AliasService aliasService = EasyMock.createNiceMock(AliasService.class);
    EasyMock.expect(services.getService(ServiceType.ALIAS_SERVICE)).andReturn(aliasService).anyTimes();
    EasyMock.expect(aliasService.getPasswordFromAliasForGateway(TokenUtils.SIGNING_HMAC_SECRET_ALIAS)).andReturn(hmacSecret).anyTimes();
    EasyMock.expect(aliasService.getPasswordFromAliasForGateway(TokenMAC.KNOX_TOKEN_HASH_KEY_ALIAS_NAME)).andReturn("sPj8FCgQhCEi6G18kBfpswxYSki33plbelGLs0hMSbk".toCharArray()).anyTimes();

    authority = new TestJWTokenAuthority(publicKey, privateKey);
    EasyMock.expect(services.getService(ServiceType.TOKEN_SERVICE)).andReturn(authority).anyTimes();

    if (StringUtils.isNotBlank(expectedSubjectDN)) {
      X509Certificate trustedCertMock = EasyMock.createMock(X509Certificate.class);
      EasyMock.expect(trustedCertMock.getSubjectDN()).andReturn(new PrimaryPrincipal(expectedSubjectDN)).anyTimes();
      EasyMock.expect(trustedCertMock.getSubjectX500Principal()).andReturn(new X500Principal(expectedSubjectDN)).anyTimes();
      ArrayList<X509Certificate> certArrayList = new ArrayList<>();
      certArrayList.add(trustedCertMock);
      X509Certificate[] certs = {};
      EasyMock.expect(request.getAttribute("jakarta.servlet.request.X509Certificate")).andReturn(certArrayList.toArray(certs)).anyTimes();
      EasyMock.replay(trustedCertMock);
    }
    else {
      EasyMock.expect(request.getAttribute("jakarta.servlet.request.X509Certificate")).andReturn(null).anyTimes();
    }

    EasyMock.replay(principal, services, context, request, aliasService, config);
  }

  @Test(expected = KeyLengthException.class)
  public void testInvalidHmacSecretThrowsException() throws Exception {
    final Map<String, String> contextExpectations = new HashMap<>();
    hmacSecret = "1234".toCharArray();
    contextExpectations.put("knox.token.sigalg", JWSAlgorithm.HS256.getName());
    configureCommonExpectations(contextExpectations);
    TokenResource tr = new TokenResource();
    tr.request = request;
    tr.context = context;
    tr.init();
  }

  @Test
  public void testValidHmacSecretNoException() throws Exception {
    final Map<String, String> contextExpectations = new HashMap<>();
    hmacSecret = "12345678123456781234567812345678".toCharArray();
    contextExpectations.put("knox.token.sigalg", JWSAlgorithm.HS256.getName());
    configureCommonExpectations(contextExpectations);
    TokenResource tr = new TokenResource();
    tr.request = request;
    tr.context = context;
    tr.init();
  }

  @Test
  public void testClientData() {
    TokenResource tr = new TokenResource();

    Map<String,Object> clientDataMap = new HashMap<>();
    tr.addClientDataToMap("cookie.name=hadoop-jwt,test=value".split(","), clientDataMap);
    Assert.assertEquals(2, clientDataMap.size());

    clientDataMap = new HashMap<>();
    tr.addClientDataToMap("cookie.name=hadoop-jwt".split(","), clientDataMap);
    Assert.assertEquals(1, clientDataMap.size());

    clientDataMap = new HashMap<>();
    tr.addClientDataToMap("".split(","), clientDataMap);
    Assert.assertEquals(0, clientDataMap.size());
  }

  @Test
  public void testGetToken() throws Exception {
    final Map<String, String> contextExpectations = new HashMap<>();
    contextExpectations.put("org.apache.knox.gateway.gateway.cluster", "test");
    contextExpectations.put(TokenResource.TOKEN_CLIENT_DATA, "sampleClientData=param1=value1&param2=value2");
    configureCommonExpectations(contextExpectations, Boolean.TRUE);

    TokenResource tr = new TokenResource();
    tr.context = context;
    tr.request = request;
    tr.init();

    // Issue a token
    Response retResponse = tr.doGet();

    assertEquals(200, retResponse.getStatus());

    // Parse the response
    String retString = retResponse.getEntity().toString();
    String accessToken = getTagValue(retString, "access_token");
    assertNotNull(accessToken);
    String expiry = getTagValue(retString, "expires_in");
    assertNotNull(expiry);

    assertNotNull(getTagValue(retString, "token_id"));
    assertTrue(Boolean.parseBoolean(getTagValue(retString, "managed")));
    assertEquals(getTagValue(retString, "sampleClientData"), "param1=value1&param2=value2");

    // Verify the token
    JWT parsedToken = new JWTToken(accessToken);
    assertEquals("alice", parsedToken.getSubject());
    assertTrue(parsedToken.getHeader().contains("\"typ\":\"JWT\""));
    assertTrue(authority.verifyToken(parsedToken));
  }

  /*
   * KNOX-2266
   */
  @Test
  public void testConcurrentGetToken() throws Exception {

    configureCommonExpectations(Collections.singletonMap("org.apache.knox.gateway.gateway.cluster", "test"));

    final TokenResource tr = new TokenResource();
    tr.context = context;
    tr.request = request;
    tr.init();

    // Request two tokens concurrently
    Callable<Response> task = tr::doGet;
    List<Callable<Response>> tasks = Collections.nCopies(2, task);
    ExecutorService executorService = Executors.newFixedThreadPool(2);
    List<Future<Response>> futures = executorService.invokeAll(tasks);
    List<Response> responses = new ArrayList<>(futures.size());
    for (Future<Response> f : futures) {
      responses.add(f.get());
    }

    // Parse the responses
    String accessToken1 = getTagValue(responses.get(0).getEntity().toString(), "access_token");
    assertNotNull(accessToken1);
    JWT jwt1 = new JWTToken(accessToken1);

    String accessToken2 = getTagValue(responses.get(1).getEntity().toString(), "access_token");
    assertNotNull(accessToken1);
    JWT jwt2 = new JWTToken(accessToken2);

    // Verify the tokens
    assertNotEquals("Access tokens should be different.", accessToken1, accessToken2);
    assertEquals("The token expirations should be the same.", jwt1.getExpires(), jwt2.getExpires());
    assertNotEquals("Tokens should have unique IDs.", TokenUtils.getTokenId(jwt1), TokenUtils.getTokenId(jwt2));
  }

  @Test
  public void testAudiences() throws Exception {
    final Map<String, String> contextExpectations = new HashMap<>();
    contextExpectations.put("knox.token.audiences", "recipient1,recipient2");
    configureCommonExpectations(contextExpectations);

    TokenResource tr = new TokenResource();
    tr.request = request;
    tr.context = context;
    tr.init();

    // Issue a token
    Response retResponse = tr.doGet();

    assertEquals(200, retResponse.getStatus());

    // Parse the response
    String retString = retResponse.getEntity().toString();
    String accessToken = getTagValue(retString, "access_token");
    assertNotNull(accessToken);
    String expiry = getTagValue(retString, "expires_in");
    assertNotNull(expiry);

    // Verify the token
    JWT parsedToken = new JWTToken(accessToken);
    assertEquals("alice", parsedToken.getSubject());
    assertTrue(authority.verifyToken(parsedToken));

    // Verify the audiences
    List<String> audiences = Arrays.asList(parsedToken.getAudienceClaims());
    assertEquals(2, audiences.size());
    assertTrue(audiences.contains("recipient1"));
    assertTrue(audiences.contains("recipient2"));
  }

  @Test
  public void testAudiencesWhitespace() throws Exception {
    final Map<String, String> contextExpectations = new HashMap<>();
    contextExpectations.put("knox.token.audiences", " recipient1,recipient2 ");
    configureCommonExpectations(contextExpectations);

    TokenResource tr = new TokenResource();
    tr.request = request;
    tr.context = context;
    tr.init();

    // Issue a token
    Response retResponse = tr.doGet();

    assertEquals(200, retResponse.getStatus());

    // Parse the response
    String retString = retResponse.getEntity().toString();
    String accessToken = getTagValue(retString, "access_token");
    assertNotNull(accessToken);
    String expiry = getTagValue(retString, "expires_in");
    assertNotNull(expiry);

    // Verify the token
    JWT parsedToken = new JWTToken(accessToken);
    assertEquals("alice", parsedToken.getSubject());
    assertTrue(authority.verifyToken(parsedToken));

    // Verify the audiences
    List<String> audiences = Arrays.asList(parsedToken.getAudienceClaims());
    assertEquals(2, audiences.size());
    assertTrue(audiences.contains("recipient1"));
    assertTrue(audiences.contains("recipient2"));
  }

  @Test
  public void testDynamicResourceNoParamUsesConfigured() throws Exception {
    final Map<String, String> contextExpectations = new HashMap<>();
    contextExpectations.put("knox.token.audience.validator", "whitelist");
    contextExpectations.put("knox.token.audiences", "recipient1,recipient2");
    configureCommonExpectations(contextExpectations);

    TokenResource tr = new TokenResource();
    tr.request = request;
    tr.context = context;
    tr.init();

    Response retResponse = tr.doGet();
    assertEquals(200, retResponse.getStatus());

    JWT parsedToken = new JWTToken(getTagValue(retResponse.getEntity().toString(), "access_token"));
    List<String> audiences = Arrays.asList(parsedToken.getAudienceClaims());
    assertEquals(2, audiences.size());
    assertTrue(audiences.contains("recipient1"));
    assertTrue(audiences.contains("recipient2"));
  }

  @Test
  public void testDynamicResourceIgnoredWithDefaultStaticValidator() throws Exception {
    // With no validator configured the default 'static' validator is used: a requested resource must
    // be ignored and the configured audiences used unchanged (historical behavior).
    resourceParamValues = new String[] { "https://recipient1" };
    final Map<String, String> contextExpectations = new HashMap<>();
    contextExpectations.put("knox.token.audiences", "recipient1,recipient2");
    configureCommonExpectations(contextExpectations);

    TokenResource tr = new TokenResource();
    tr.request = request;
    tr.context = context;
    tr.init();

    Response retResponse = tr.doGet();
    assertEquals(200, retResponse.getStatus());

    JWT parsedToken = new JWTToken(getTagValue(retResponse.getEntity().toString(), "access_token"));
    List<String> audiences = Arrays.asList(parsedToken.getAudienceClaims());
    assertEquals(2, audiences.size());
    assertTrue(audiences.contains("recipient1"));
    assertTrue(audiences.contains("recipient2"));
  }

  @Test(expected = ServiceLifecycleException.class)
  public void testDeploymentFailsWhenWhitelistValidatorWithoutWhitelist() throws Exception {
    // Selecting the whitelist validator with no configured audiences must fail the deployment rather
    // than start up unable to honor any request.
    final Map<String, String> contextExpectations = new HashMap<>();
    contextExpectations.put("knox.token.audience.validator", "whitelist");
    configureCommonExpectations(contextExpectations);

    TokenResource tr = new TokenResource();
    tr.request = request;
    tr.context = context;
    tr.init();
  }

  @Test(expected = ServiceLifecycleException.class)
  public void testDeploymentFailsWhenUnknownAudienceValidatorConfigured() throws Exception {
    final Map<String, String> contextExpectations = new HashMap<>();
    contextExpectations.put("knox.token.audiences", "recipient1");
    contextExpectations.put("knox.token.audience.validator", "does-not-exist");
    configureCommonExpectations(contextExpectations);

    TokenResource tr = new TokenResource();
    tr.request = request;
    tr.context = context;
    tr.init();
  }

  @Test
  public void testDynamicResourceAllowedWhenWhitelisted() throws Exception {
    resourceParamValues = new String[] { "https://recipient1" };
    final Map<String, String> contextExpectations = new HashMap<>();
    contextExpectations.put("knox.token.audience.validator", "whitelist");
    contextExpectations.put("knox.token.audiences", "https://recipient1,https://recipient2");
    configureCommonExpectations(contextExpectations);

    TokenResource tr = new TokenResource();
    tr.request = request;
    tr.context = context;
    tr.init();

    Response retResponse = tr.doGet();
    assertEquals(200, retResponse.getStatus());

    JWT parsedToken = new JWTToken(getTagValue(retResponse.getEntity().toString(), "access_token"));
    List<String> audiences = Arrays.asList(parsedToken.getAudienceClaims());
    assertEquals(1, audiences.size());
    assertTrue(audiences.contains("https://recipient1"));
    assertFalse(audiences.contains("https://recipient2"));
  }

  @Test
  public void testExchangeRequestedAudiencesFromRequestAttributeAreHonored() throws Exception {
    // An RFC 8693 token-exchange request conveys its already-validated resource/audience via a
    // request attribute (set by the JWTProvider's TokenExchangeHandler). The audience value is a
    // logical name and reaches the aud claim through the passthrough validator.
    exchangeRequestedAudiences = Arrays.asList("https://recipient1", "service-a");
    final Map<String, String> contextExpectations = new HashMap<>();
    contextExpectations.put("knox.token.audience.validator", "passthrough");
    configureCommonExpectations(contextExpectations);

    TokenResource tr = new TokenResource();
    tr.request = request;
    tr.context = context;
    tr.init();

    Response retResponse = tr.doGet();
    assertEquals(200, retResponse.getStatus());

    JWT parsedToken = new JWTToken(getTagValue(retResponse.getEntity().toString(), "access_token"));
    List<String> audiences = Arrays.asList(parsedToken.getAudienceClaims());
    assertEquals(2, audiences.size());
    assertTrue(audiences.contains("https://recipient1"));
    assertTrue(audiences.contains("service-a"));
  }

  @Test
  public void testExchangeProvenanceAttributeBecomesClaim() throws Exception {
    // KNOX-3623: when the token-exchange handler stamps a provenance request attribute (the subject's
    // origin issuer), the minted token must carry it verbatim as the knox_token_provenance claim so a
    // downstream sink can refuse a laundered login token.
    final String originIssuer = "https://knox/gateway/knox-knoxidf-auth-sso/knoxidf";
    tokenExchangeRequestOriginated = true;
    exchangeProvenanceIssuer = originIssuer;
    final Map<String, String> contextExpectations = new HashMap<>();
    configureCommonExpectations(contextExpectations);

    TokenResource tr = new TokenResource();
    tr.request = request;
    tr.context = context;
    tr.init();

    Response retResponse = tr.doGet();
    assertEquals(200, retResponse.getStatus());

    JWT parsedToken = new JWTToken(getTagValue(retResponse.getEntity().toString(), "access_token"));
    assertEquals(originIssuer, parsedToken.getClaim(CommonTokenConstants.TOKEN_EXCHANGE_PROVENANCE_CLAIM));
  }

  @Test
  public void testNoProvenanceAttributeYieldsNoProvenanceClaim() throws Exception {
    // Default: without a provenance request attribute the minted token carries no provenance claim.
    final Map<String, String> contextExpectations = new HashMap<>();
    configureCommonExpectations(contextExpectations);

    TokenResource tr = new TokenResource();
    tr.request = request;
    tr.context = context;
    tr.init();

    Response retResponse = tr.doGet();
    assertEquals(200, retResponse.getStatus());

    JWT parsedToken = new JWTToken(getTagValue(retResponse.getEntity().toString(), "access_token"));
    assertNull(parsedToken.getClaim(CommonTokenConstants.TOKEN_EXCHANGE_PROVENANCE_CLAIM));
  }

  @Test
  public void testPlainMintCarriesCallerTokenProvenance() throws Exception {
    // KNOX-3623: a mint outside an exchange, by a caller authenticated with a provenanced token, must
    // carry that provenance forward; otherwise re-minting a laundered token at KNOXTOKEN would drop it.
    final Map<String, String> contextExpectations = new HashMap<>();
    configureCommonExpectations(contextExpectations);

    TokenResource tr = new TokenResource();
    tr.request = request;
    tr.context = context;
    tr.init();

    final Response retResponse = doGetAs(tr, createTestSubjectWithProvenance(USER_NAME, "KNOXSSO"));
    assertEquals(200, retResponse.getStatus());

    JWT parsedToken = new JWTToken(getTagValue(retResponse.getEntity().toString(), "access_token"));
    assertEquals("KNOXSSO", parsedToken.getClaim(CommonTokenConstants.TOKEN_EXCHANGE_PROVENANCE_CLAIM));
  }

  @Test
  public void testExchangeMintIgnoresCallerSubjectProvenance() throws Exception {
    // KNOX-3623: on an exchange mint the exchange path alone decides the provenance (from the subject
    // token). The authenticated Subject may be a delegation actor, whose provenance must not leak onto
    // the subject's token; with no resolved provenance the minted token carries none.
    tokenExchangeRequestOriginated = true;
    final Map<String, String> contextExpectations = new HashMap<>();
    configureCommonExpectations(contextExpectations);

    TokenResource tr = new TokenResource();
    tr.request = request;
    tr.context = context;
    tr.init();

    final Response retResponse = doGetAs(tr, createTestSubjectWithProvenance(USER_NAME, "actor-origin"));
    assertEquals(200, retResponse.getStatus());

    JWT parsedToken = new JWTToken(getTagValue(retResponse.getEntity().toString(), "access_token"));
    assertNull(parsedToken.getClaim(CommonTokenConstants.TOKEN_EXCHANGE_PROVENANCE_CLAIM));
  }

  @Test
  public void testProvenanceAttributeIgnoredOutsideExchange() throws Exception {
    // KNOX-3623: the provenance request attribute is honored only on a request the exchange path marked
    // as exchange-originated.
    exchangeProvenanceIssuer = "KNOXSSO";
    final Map<String, String> contextExpectations = new HashMap<>();
    configureCommonExpectations(contextExpectations);

    TokenResource tr = new TokenResource();
    tr.request = request;
    tr.context = context;
    tr.init();

    Response retResponse = tr.doGet();
    assertEquals(200, retResponse.getStatus());

    JWT parsedToken = new JWTToken(getTagValue(retResponse.getEntity().toString(), "access_token"));
    assertNull(parsedToken.getClaim(CommonTokenConstants.TOKEN_EXCHANGE_PROVENANCE_CLAIM));
  }

  @Test
  public void testHardcodedClaimMappingCannotSetProvenance() throws Exception {
    // KNOX-3623: knox_token_provenance is reserved; a configured claim mapping must not plant a value
    // (it would be carried forward by a later exchange in place of the real origin issuer).
    final Map<String, String> contextExpectations = new HashMap<>();
    contextExpectations.put("knox.token.hardcoded.claim.mappings",
        CommonTokenConstants.TOKEN_EXCHANGE_PROVENANCE_CLAIM + "=forged;team=data");
    configureCommonExpectations(contextExpectations);

    TokenResource tr = new TokenResource();
    tr.request = request;
    tr.context = context;
    tr.init();

    Response retResponse = tr.doGet();
    assertEquals(200, retResponse.getStatus());

    JWT parsedToken = new JWTToken(getTagValue(retResponse.getEntity().toString(), "access_token"));
    assertNull(parsedToken.getClaim(CommonTokenConstants.TOKEN_EXCHANGE_PROVENANCE_CLAIM));
    assertEquals("data", parsedToken.getClaim("team"));
  }

  @Test
  public void testExchangeOriginatedMintEmitsTokenExchangeAudit() throws Exception {
    // KNOX-3460: a mint that the token-exchange path marked as exchange-originated must emit a
    // mint-time TOKEN_EXCHANGE audit carrying the fields only known post-mint: jti, expiry, and
    // issued subject. This record correlates with the pre-mint decision the exchange handler audited.
    tokenExchangeRequestOriginated = true;
    final Map<String, String> contextExpectations = new HashMap<>();
    configureCommonExpectations(contextExpectations);

    final Auditor auditor = EasyMock.createMock(Auditor.class);
    final Capture<String> message = EasyMock.newCapture();
    auditor.audit(EasyMock.eq(Action.TOKEN_EXCHANGE), EasyMock.eq(USER_NAME),
        EasyMock.eq(ResourceType.PRINCIPAL), EasyMock.eq(ActionOutcome.SUCCESS),
        EasyMock.capture(message));
    EasyMock.expectLastCall().once();
    EasyMock.replay(auditor);
    TokenResource.auditor = auditor;

    TokenResource tr = new TokenResource();
    tr.request = request;
    tr.context = context;
    tr.init();

    Response retResponse = tr.doGet();
    assertEquals(200, retResponse.getStatus());

    JWT parsedToken = new JWTToken(getTagValue(retResponse.getEntity().toString(), "access_token"));
    EasyMock.verify(auditor);
    assertTrue(message.getValue().contains("event_type=token_exchange_minted"));
    assertTrue(message.getValue().contains("issued_token_jti=" +
            Tokens.getTokenIDDisplayText(TokenUtils.getTokenId(parsedToken))));
    assertTrue(message.getValue().contains("issued_token_expiry="));
    assertTrue(message.getValue().contains("issued_subject=" + USER_NAME));
  }

  @Test
  public void testOrdinaryIssuanceEmitsNoTokenExchangeAudit() throws Exception {
    // Ordinary (non-exchange) token issuance carries no exchange marker and must NOT emit any
    // TOKEN_EXCHANGE mint audit -- explicitly out of scope for KNOX-3460. The strict mock has no
    // expectations, so any audit() call fails the test.
    final Map<String, String> contextExpectations = new HashMap<>();
    configureCommonExpectations(contextExpectations);

    final Auditor auditor = EasyMock.createMock(Auditor.class);
    EasyMock.replay(auditor);
    TokenResource.auditor = auditor;

    TokenResource tr = new TokenResource();
    tr.request = request;
    tr.context = context;
    tr.init();

    Response retResponse = tr.doGet();
    assertEquals(200, retResponse.getStatus());
    EasyMock.verify(auditor);
  }

  @Test
  public void testExchangeRequestedAudiencesTakePrecedenceOverQueryParam() throws Exception {
    // When the token-exchange body value is present it takes precedence over the resource query
    // parameter, which must be ignored entirely.
    exchangeRequestedAudiences = Arrays.asList("https://from-body");
    resourceParamValues = new String[] { "https://from-query" };
    final Map<String, String> contextExpectations = new HashMap<>();
    contextExpectations.put("knox.token.audience.validator", "passthrough");
    configureCommonExpectations(contextExpectations);

    TokenResource tr = new TokenResource();
    tr.request = request;
    tr.context = context;
    tr.init();

    Response retResponse = tr.doGet();
    assertEquals(200, retResponse.getStatus());

    JWT parsedToken = new JWTToken(getTagValue(retResponse.getEntity().toString(), "access_token"));
    List<String> audiences = Arrays.asList(parsedToken.getAudienceClaims());
    assertEquals(1, audiences.size());
    assertTrue(audiences.contains("https://from-body"));
    assertFalse(audiences.contains("https://from-query"));
  }

  @Test
  public void testDynamicResourceRejectedWhenNotWhitelisted() throws Exception {
    resourceParamValues = new String[] { "https://recipient1", "https://intruder" };
    final Map<String, String> contextExpectations = new HashMap<>();
    contextExpectations.put("knox.token.audience.validator", "whitelist");
    contextExpectations.put("knox.token.audiences", "https://recipient1,https://recipient2");
    configureCommonExpectations(contextExpectations);

    TokenResource tr = new TokenResource();
    tr.request = request;
    tr.context = context;
    tr.init();

    Response retResponse = tr.doGet();
    assertEquals(400, retResponse.getStatus());
  }

  @Test
  public void testDynamicResourceRejectedWhenNotAValidUri() throws Exception {
    // A resource that is present but not an absolute URI (RFC 8707 section 2) must be rejected,
    // regardless of the selected validator.
    resourceParamValues = new String[] { "not-a-uri" };
    final Map<String, String> contextExpectations = new HashMap<>();
    contextExpectations.put("knox.token.audience.validator", "passthrough");
    configureCommonExpectations(contextExpectations);

    TokenResource tr = new TokenResource();
    tr.request = request;
    tr.context = context;
    tr.init();

    Response retResponse = tr.doGet();
    assertEquals(400, retResponse.getStatus());
    final Map<String, Object> json = parseJSONResponse((String) retResponse.getEntity());
    assertEquals(TokenResource.ErrorCode.INVALID_RESOURCE.toInt(), json.get("code"));
  }

  @Test
  public void testDynamicResourceRejectedWhenUriHasFragment() throws Exception {
    // RFC 8707 section 2: the resource URI MUST NOT include a fragment component.
    resourceParamValues = new String[] { "https://recipient1#fragment" };
    final Map<String, String> contextExpectations = new HashMap<>();
    contextExpectations.put("knox.token.audience.validator", "passthrough");
    configureCommonExpectations(contextExpectations);

    TokenResource tr = new TokenResource();
    tr.request = request;
    tr.context = context;
    tr.init();

    Response retResponse = tr.doGet();
    assertEquals(400, retResponse.getStatus());
    final Map<String, Object> json = parseJSONResponse((String) retResponse.getEntity());
    assertEquals(TokenResource.ErrorCode.INVALID_RESOURCE.toInt(), json.get("code"));
  }

  @Test
  public void testDynamicResourceRejectionEscapesCallerSuppliedValueInErrorBody() throws Exception {
    // The rejected resource value is echoed back in the error message; a value containing a double
    // quote must be JSON-escaped so it cannot break out of the error body's JSON string.
    resourceParamValues = new String[] { "not\"a\"uri" };
    final Map<String, String> contextExpectations = new HashMap<>();
    contextExpectations.put("knox.token.audience.validator", "passthrough");
    configureCommonExpectations(contextExpectations);

    TokenResource tr = new TokenResource();
    tr.request = request;
    tr.context = context;
    tr.init();

    Response retResponse = tr.doGet();
    assertEquals(400, retResponse.getStatus());
    // The body must still be parseable JSON (i.e. the quotes did not break out of the string) ...
    final Map<String, Object> json = parseJSONResponse((String) retResponse.getEntity());
    assertEquals(TokenResource.ErrorCode.INVALID_RESOURCE.toInt(), json.get("code"));
    // ... and the caller-supplied value must round-trip intact inside the error message.
    assertTrue(((String) json.get("error")).contains("not\"a\"uri"));
  }

  @Test
  public void testDynamicResourceMultipleValuesAndCommaSeparated() throws Exception {
    resourceParamValues = new String[] { "https://recipient1", " https://recipient2 , https://recipient3" };
    final Map<String, String> contextExpectations = new HashMap<>();
    contextExpectations.put("knox.token.audience.validator", "whitelist");
    contextExpectations.put("knox.token.audiences", "https://recipient1,https://recipient2,https://recipient3");
    configureCommonExpectations(contextExpectations);

    TokenResource tr = new TokenResource();
    tr.request = request;
    tr.context = context;
    tr.init();

    Response retResponse = tr.doGet();
    assertEquals(200, retResponse.getStatus());

    JWT parsedToken = new JWTToken(getTagValue(retResponse.getEntity().toString(), "access_token"));
    List<String> audiences = Arrays.asList(parsedToken.getAudienceClaims());
    assertEquals(3, audiences.size());
    assertTrue(audiences.contains("https://recipient1"));
    assertTrue(audiences.contains("https://recipient2"));
    assertTrue(audiences.contains("https://recipient3"));
  }

  @Test
  public void testValidClientCert() throws Exception {
    final Map<String, String> contextExpectations = new HashMap<>();
    contextExpectations.put("knox.token.client.cert.required", "true");
    contextExpectations.put("knox.token.allowed.principals", "CN=localhost, OU=Test, O=Hadoop, L=Test, ST=Test, C=US");
    configureCommonExpectations(contextExpectations, "CN=localhost,OU=Test, O=Hadoop, L=Test, ST=Test, C=US");

    TokenResource tr = new TokenResource();
    tr.request = request;
    tr.context = context;
    tr.init();

    // Issue a token
    Response retResponse = tr.doGet();

    assertEquals(200, retResponse.getStatus());

    // Parse the response
    String retString = retResponse.getEntity().toString();
    String accessToken = getTagValue(retString, "access_token");
    assertNotNull(accessToken);
    String expiry = getTagValue(retString, "expires_in");
    assertNotNull(expiry);

    // Verify the token
    JWT parsedToken = new JWTToken(accessToken);
    assertEquals("alice", parsedToken.getSubject());
    assertTrue(authority.verifyToken(parsedToken));
  }

  @Test
  public void testValidClientCertWrongUser() throws Exception {
    final Map<String, String> contextExpectations = new HashMap<>();
    contextExpectations.put("knox.token.client.cert.required", "true");
    contextExpectations.put("knox.token.allowed.principals", "CN=remotehost, OU=Test, O=Hadoop, L=Test, ST=Test, C=US");
    configureCommonExpectations(contextExpectations, "CN=localhost,OU=Test, O=Hadoop, L=Test, ST=Test, C=US");

    TokenResource tr = new TokenResource();
    tr.request = request;
    tr.context = context;
    tr.init();

    // Issue a token
    Response retResponse = tr.doGet();

    assertEquals(403, retResponse.getStatus());
  }

  @Test
  public void testMissingClientCert() throws Exception {
    final Map<String, String> contextExpectations = new HashMap<>();
    contextExpectations.put("knox.token.client.cert.required", "true");
    contextExpectations.put("knox.token.allowed.principals", "CN=remotehost, OU=Test, O=Hadoop, L=Test, ST=Test, C=US");
    configureCommonExpectations(contextExpectations, (String) null);

    TokenResource tr = new TokenResource();
    tr.request = request;
    tr.context = context;
    tr.init();

    // Issue a token
    Response retResponse = tr.doGet();

    assertEquals(403, retResponse.getStatus());
  }

  @Test
  public void testSignatureAlgorithm() throws Exception {
    final Map<String, String> contextExpectations = new HashMap<>();
    contextExpectations.put("knox.token.sigalg", "RS512");
    configureCommonExpectations(contextExpectations);

    TokenResource tr = new TokenResource();
    tr.request = request;
    tr.context = context;
    tr.init();

    // Issue a token
    Response retResponse = tr.doGet();

    assertEquals(200, retResponse.getStatus());

    // Parse the response
    String retString = retResponse.getEntity().toString();
    String accessToken = getTagValue(retString, "access_token");
    assertNotNull(accessToken);
    String expiry = getTagValue(retString, "expires_in");
    assertNotNull(expiry);

    // Verify the token
    JWT parsedToken = new JWTToken(accessToken);
    assertEquals("alice", parsedToken.getSubject());
    assertTrue(authority.verifyToken(parsedToken));
    assertTrue(parsedToken.getHeader().contains("RS512"));
  }

  @Test
  public void testCustomTokenType() throws Exception {
    final Map<String, String> contextExpectations = new HashMap<>();
    contextExpectations.put(TokenResource.TOKEN_TYPE_PARAM, "custom-type");
    configureCommonExpectations(contextExpectations);

    TokenResource tr = new TokenResource();
    tr.request = request;
    tr.context = context;
    tr.init();

    // Issue a token
    Response retResponse = tr.doGet();

    assertEquals(200, retResponse.getStatus());

    // Parse the response
    String retString = retResponse.getEntity().toString();
    String accessToken = getTagValue(retString, "access_token");
    assertNotNull(accessToken);

    // Verify the token
    JWT parsedToken = new JWTToken(accessToken);
    assertTrue(parsedToken.getHeader().contains("\"typ\":\"custom-type\""));
  }

  @Test
  public void testDefaultTTL() throws Exception {
    final Map<String, String> contextExpectations = new HashMap<>();
    contextExpectations.put("knox.token.ttl", null);
    configureCommonExpectations(contextExpectations);

    TokenResource tr = new TokenResource();
    tr.request = request;
    tr.context = context;
    tr.init();

    // Issue a token
    Response retResponse = tr.doGet();

    assertEquals(200, retResponse.getStatus());

    // Parse the response
    String retString = retResponse.getEntity().toString();
    String accessToken = getTagValue(retString, "access_token");
    assertNotNull(accessToken);
    String expiry = getTagValue(retString, "expires_in");
    assertNotNull(expiry);

    // Verify the token
    JWT parsedToken = new JWTToken(accessToken);
    assertEquals("alice", parsedToken.getSubject());
    assertTrue(authority.verifyToken(parsedToken));

    Date expiresDate = parsedToken.getExpiresDate();
    Date now = new Date();
    assertTrue(expiresDate.after(now));
    assertTrue((expiresDate.getTime() - now.getTime()) < 30000L);
  }

  @Test
  public void testCustomTTL() throws Exception {
    final Map<String, String> contextExpectations = new HashMap<>();
    contextExpectations.put("knox.token.ttl", "60000");
    configureCommonExpectations(contextExpectations);

    TokenResource tr = new TokenResource();
    tr.request = request;
    tr.context = context;
    tr.init();

    // Issue a token
    Response retResponse = tr.doGet();

    assertEquals(200, retResponse.getStatus());

    // Parse the response
    String retString = retResponse.getEntity().toString();
    String accessToken = getTagValue(retString, "access_token");
    assertNotNull(accessToken);
    String expiry = getTagValue(retString, "expires_in");
    assertNotNull(expiry);

    // Verify the token
    JWT parsedToken = new JWTToken(accessToken);
    assertEquals("alice", parsedToken.getSubject());
    assertTrue(authority.verifyToken(parsedToken));

    Date expiresDate = parsedToken.getExpiresDate();
    Date now = new Date();
    assertTrue(expiresDate.after(now));
    long diff = expiresDate.getTime() - now.getTime();
    assertTrue(diff < 60000L && diff > 30000L);
  }

  /**
   * KNOX-3459: When an upstream token exchange conveys an authoritative delegation-policy TTL, the
   * minted token honors it directly and it takes precedence over - is not capped by - the topology
   * knox.token.ttl upper bound. Here the policy TTL (3600s) is far larger than the topology cap (60s),
   * so a token whose lifetime exceeds the cap proves the policy value bypassed it rather than being
   * clamped down.
   */
  @Test
  @SuppressForbidden
  public void testDelegationPolicyTtlIsHonoredAndBypassesTopologyCap() throws Exception {
    final Map<String, String> contextExpectations = new HashMap<>();
    contextExpectations.put("knox.token.ttl", "60000"); // 60s topology cap
    exchangeRequestedTtlSec = 3600; // 1h authoritative policy TTL
    configureCommonExpectations(contextExpectations);

    TokenResource tr = new TokenResource();
    tr.request = request;
    tr.context = context;
    tr.init();

    Response retResponse = tr.doGet();
    assertEquals(200, retResponse.getStatus());

    JWT parsedToken = new JWTToken(getTagValue(retResponse.getEntity().toString(), "access_token"));
    assertTrue(authority.verifyToken(parsedToken));

    final long diff = parsedToken.getExpiresDate().getTime() - System.currentTimeMillis();
    assertTrue("Policy TTL must not be capped by the smaller topology knox.token.ttl", diff > 60000L);
    assertTrue("Token lifetime should reflect the 3600s policy TTL", diff <= 3600000L);
  }

  /**
   * KNOX-3459: The authoritative delegation-policy TTL also bypasses the client-supplied lifespan
   * shorten-only clamp. A lifespan of 30s would normally win over a 60s topology cap, but the policy
   * TTL (3600s) is authoritative, so the minted token's lifetime reflects the policy value, not the
   * much smaller lifespan.
   */
  @Test
  @SuppressForbidden
  public void testDelegationPolicyTtlBypassesLifespanClamp() throws Exception {
    final Map<String, String> contextExpectations = new HashMap<>();
    contextExpectations.put("knox.token.ttl", "60000"); // 60s topology cap
    contextExpectations.put(TokenResource.LIFESPAN, "PT30S"); // client-supplied 30s lifespan
    exchangeRequestedTtlSec = 3600; // 1h authoritative policy TTL
    configureCommonExpectations(contextExpectations);

    TokenResource tr = new TokenResource();
    tr.request = request;
    tr.context = context;
    tr.init();

    Response retResponse = tr.doGet();
    assertEquals(200, retResponse.getStatus());

    JWT parsedToken = new JWTToken(getTagValue(retResponse.getEntity().toString(), "access_token"));
    assertTrue(authority.verifyToken(parsedToken));

    final long diff = parsedToken.getExpiresDate().getTime() - System.currentTimeMillis();
    assertTrue("Policy TTL must override the shorter client lifespan", diff > 60000L);
    assertTrue("Token lifetime should reflect the 3600s policy TTL", diff <= 3600000L);
  }

  @Test
  public void testNegativeTTL() throws Exception {
    final Map<String, String> contextExpectations = new HashMap<>();
    contextExpectations.put("knox.token.ttl", "-60000");
    configureCommonExpectations(contextExpectations);

    TokenResource tr = new TokenResource();
    tr.request = request;
    tr.context = context;
    tr.init();

    // Issue a token
    Response retResponse = tr.doGet();

    assertEquals(200, retResponse.getStatus());

    // Parse the response
    String retString = retResponse.getEntity().toString();
    String accessToken = getTagValue(retString, "access_token");
    assertNotNull(accessToken);
    String expiry = getTagValue(retString, "expires_in");
    assertNotNull(expiry);

    // Verify the token
    JWT parsedToken = new JWTToken(accessToken);
    assertEquals("alice", parsedToken.getSubject());
    assertTrue(authority.verifyToken(parsedToken));

    Date expiresDate = parsedToken.getExpiresDate();
    Date now = new Date();
    assertTrue(expiresDate.after(now));
    assertTrue((expiresDate.getTime() - now.getTime()) < 30000L);
  }

  @Test
  public void testOverflowTTL() throws Exception {
    final Map<String, String> contextExpectations = new HashMap<>();
    contextExpectations.put("knox.token.ttl", String.valueOf(Long.MAX_VALUE));
    configureCommonExpectations(contextExpectations);

    TokenResource tr = new TokenResource();
    tr.request = request;
    tr.context = context;
    tr.init();

    // Issue a token
    Response retResponse = tr.doGet();

    assertEquals(200, retResponse.getStatus());

    // Parse the response
    String retString = retResponse.getEntity().toString();
    String accessToken = getTagValue(retString, "access_token");
    assertNotNull(accessToken);
    String expiry = getTagValue(retString, "expires_in");
    assertNotNull(expiry);

    // Verify the token
    JWT parsedToken = new JWTToken(accessToken);
    assertEquals("alice", parsedToken.getSubject());
    assertTrue(authority.verifyToken(parsedToken));

    Date expiresDate = parsedToken.getExpiresDate();
    Date now = new Date();
    assertTrue(expiresDate.after(now));
    assertTrue((expiresDate.getTime() - now.getTime()) < 30000L);
  }


  @Test
  public void testTokenRenewal_ServerManagedStateConfiguredAtGatewayOnly() throws Exception {
    final String caller = "yarn";
    final TokenRenewalTestConfigs configs = TokenRenewalTestConfigs.builder()
            .gatewayLevelConfig(true)
            .renewers(caller)
            .caller(createTestSubject(caller))
            .build();
    final Response renewalResponse = doTestTokenRenewal(configs).getValue();
    validateSuccessfulRenewalResponse(renewalResponse);
  }

  @Test
  public void testTokenRenewal_ServerManagedStateDisabledAtGatewayWithServiceOverride() throws Exception {
    final String caller = "yarn";
    final TokenRenewalTestConfigs configs = TokenRenewalTestConfigs.builder()
            .serviceLevelConfig(true)
            .renewers(caller)
            .caller(createTestSubject(caller))
            .build();
    final Response renewalResponse = doTestTokenRenewal(configs).getValue();
    validateSuccessfulRenewalResponse(renewalResponse);
  }

  @Test
  public void testTokenRenewal_ServerManagedStateEnabledAtGatewayWithServiceOverride() throws Exception {
    final String caller = "yarn";
    final TokenRenewalTestConfigs configs = TokenRenewalTestConfigs.builder()
            .gatewayLevelConfig(true)
            .serviceLevelConfig(false)
            .renewers(caller)
            .caller(createTestSubject(caller))
            .build();
    final Map.Entry<TestTokenStateService, Response> result = doTestTokenRenewal(configs);

    // Make sure the expiration was not recorded by the TokenStateService, since it is disabled for this test
    TestTokenStateService tss = result.getKey();
    assertEquals("TokenStateService should be disabled for this test.", 0, tss.expirationData.size());

    Response renewalResponse = result.getValue();
    validateSuccessfulRenewalResponse(renewalResponse);
    String responseContent = (String) renewalResponse.getEntity();
    assertNotNull(responseContent);
    Map<String, Object> json = parseJSONResponse(responseContent);
    assertTrue(Boolean.parseBoolean((String)json.get("renewed")));
    assertNotNull(json.get("expires")); // Should get back the original expiration from the token itself
  }

  @Test
  public void testTokenRenewal_ServerManagedStateNotConfiguredAtAll() throws Exception {
    final TokenRenewalTestConfigs configs = TokenRenewalTestConfigs.builder().build();
    Map.Entry<TestTokenStateService, Response> result = doTestTokenRenewal(configs);

    // Make sure the expiration was not recorded by the TokenStateService, since it is disabled for this test
    TestTokenStateService tss = result.getKey();
    assertEquals("TokenStateService should be disabled for this test.", 0, tss.expirationData.size());

    Response renewalResponse = result.getValue();
    validateSuccessfulRenewalResponse(renewalResponse);
    String responseContent = (String) renewalResponse.getEntity();
    assertNotNull(responseContent);
    Map<String, Object> json = parseJSONResponse(responseContent);
    assertTrue(Boolean.parseBoolean((String)json.get("renewed")));
    assertNotNull(json.get("expires")); // Should get back the original expiration from the token itself
  }

  @Test
  public void testTokenRenewal_Disabled() throws Exception {
    final TokenRenewalTestConfigs configs = TokenRenewalTestConfigs.builder()
            .serviceLevelConfig(false)
            .build();
    final Map.Entry<TestTokenStateService, Response> result = doTestTokenRenewal(configs);

    // Make sure the expiration was not recorded by the TokenStateService, since it is disabled for this test
    TestTokenStateService tss = result.getKey();
    assertEquals("TokenStateService should be disabled for this test.", 0, tss.expirationData.size());

    Response renewalResponse = result.getValue();
    validateSuccessfulRenewalResponse(renewalResponse);
    String responseContent = (String) renewalResponse.getEntity();
    assertNotNull(responseContent);
    Map<String, Object> json = parseJSONResponse(responseContent);
    assertTrue(Boolean.parseBoolean((String)json.get("renewed")));
    assertNotNull(json.get("expires")); // Should get back the original expiration from the token itself
  }

  @Test
  public void testTokenRenewal_Enabled_NoRenewersNoSubject() throws Exception {
    final TokenRenewalTestConfigs configs = TokenRenewalTestConfigs.builder().gatewayLevelConfig(true).build();
    final Response renewalResponse = doTestTokenRenewal(configs).getValue();
    validateRenewalResponse(renewalResponse, 403, false, "Caller (null) not authorized to renew tokens.", TokenResource.ErrorCode.UNAUTHORIZED);
  }

  @Test
  public void testTokenRenewal_Enabled_NoRenewersWithSubject() throws Exception {
    final String caller = "yarn";
    final TokenRenewalTestConfigs configs = TokenRenewalTestConfigs.builder()
            .serviceLevelConfig(true)
            .caller(createTestSubject(caller))
            .build();
    final Response renewalResponse = doTestTokenRenewal(configs).getValue();
    validateRenewalResponse(renewalResponse,
                            403,
                            false,
                            "Caller (" + caller + ") not authorized to renew tokens.", TokenResource.ErrorCode.UNAUTHORIZED);
  }

  @Test
  public void testTokenRenewal_Enabled_WithRenewersNoSubject() throws Exception {
    final TokenRenewalTestConfigs configs = TokenRenewalTestConfigs.builder()
            .serviceLevelConfig(true)
            .renewers("larry, moe,  curly ")
            .build();
    final Response renewalResponse = doTestTokenRenewal(configs).getValue();
    validateRenewalResponse(renewalResponse,
                            403,
                            false,
                            "Caller (null) not authorized to renew tokens.", TokenResource.ErrorCode.UNAUTHORIZED);
  }

  @Test
  public void testTokenRenewal_Enabled_WithRenewersWithInvalidSubject() throws Exception {
    final String caller = "shemp";
    final TokenRenewalTestConfigs configs = TokenRenewalTestConfigs.builder()
            .serviceLevelConfig(true)
            .renewers("larry, moe,  curly ")
            .caller(createTestSubject(caller))
            .build();
    final Response renewalResponse = doTestTokenRenewal(configs).getValue();
    validateRenewalResponse(renewalResponse,
                            403,
                            false,
                            "Caller (" + caller + ") not authorized to renew tokens.", TokenResource.ErrorCode.UNAUTHORIZED);
  }

  @Test
  public void testTokenRenewal_Enabled_WithRenewersWithValidSubject() throws Exception {
    final String caller = "shemp";
    final TokenRenewalTestConfigs configs = TokenRenewalTestConfigs.builder()
            .serviceLevelConfig(true)
            .renewers("larry, moe,  curly, " + caller)
            .caller(createTestSubject(caller))
            .build();
    final Response renewalResponse = doTestTokenRenewal(configs).getValue();
    validateSuccessfulRenewalResponse(renewalResponse);
  }

  @Test
  public void testTokenRenewal_Enabled_WithoutUserRenewerAndWithCorrectGroup() throws Exception {
    final String caller = "bob";
    final String group = "devOps";
    final TokenRenewalTestConfigs configs = TokenRenewalTestConfigs.builder()
            .serviceLevelConfig(true)
            .groupRenewers(group)
            .caller(createTestSubject(caller, group))
            .build();
    final Response renewalResponse = doTestTokenRenewal(configs).getValue();
    validateSuccessfulRenewalResponse(renewalResponse);
  }

  @Test
  public void testTokenRenewal_Enabled_WithoutUserRenewerOrCorrectGroup() throws Exception {
    final String caller = "bob";
    final TokenRenewalTestConfigs configs = TokenRenewalTestConfigs.builder()
            .serviceLevelConfig(true)
            .groupRenewers("devOps")
            .caller(createTestSubject(caller, "anotherGroup"))
            .build();
    final Response renewalResponse = doTestTokenRenewal(configs).getValue();
    validateRenewalResponse(renewalResponse,
            403,
            false,
            "Caller (" + caller + ") not authorized to renew tokens.", TokenResource.ErrorCode.UNAUTHORIZED);
  }

  @Test
  public void testTokenRenewal_Enabled_WithDefaultMaxTokenLifetime() throws Exception {
    final String caller = "yarn";
    final TokenRenewalTestConfigs configs = TokenRenewalTestConfigs.builder()
            .serviceLevelConfig(true)
            .renewers(caller)
            .caller(createTestSubject(caller))
            .build();

    final Map.Entry<TestTokenStateService, Response> testResult = doTestTokenRenewal(configs);

    TestTokenStateService tss = testResult.getKey();
    assertEquals(1, tss.issueTimes.size());
    String token = tss.issueTimes.keySet().iterator().next();

    // Verify that the default max lifetime was honored
    assertEquals(tss.getDefaultMaxLifetimeDuration(), tss.getMaxLifetime(token) - tss.getIssueTime(token));
  }


  @Test
  public void testTokenRenewal_Enabled_WithConfigurableMaxTokenLifetime() throws Exception {
    final String caller = "yarn";
    final TokenRenewalTestConfigs configs = TokenRenewalTestConfigs.builder()
            .serviceLevelConfig(true)
            .renewers(caller)
            .caller(createTestSubject(caller))
            .maxTokenLifetime(10L) // Max lifetime duration is 10ms
            .build();

    final Map.Entry<TestTokenStateService, Response> testResult = doTestTokenRenewal(configs);

    TestTokenStateService tss = testResult.getKey();
    assertEquals(1, tss.issueTimes.size());
    String token = tss.issueTimes.keySet().iterator().next();

    // Verify that the configured max lifetime was honored
    assertEquals(10L, tss.getMaxLifetime(token) - tss.getIssueTime(token));
  }

  @Test
  public void testTokenRenewalShouldFailOnExpiredTokens() throws Exception {
    final long tokenTTL = 1;
    final String renewer = "yarn";
    final Map<String, String> contextExpectations = new HashMap<>();
    contextExpectations.put(TokenStateService.CONFIG_SERVER_MANAGED, "true");
    contextExpectations.put("knox.token.ttl", String.valueOf(tokenTTL));
    contextExpectations.put("knox.token.renewer.whitelist", renewer);
    Thread.sleep(tokenTTL + 10); // so that the token is expired
    configureCommonExpectations(contextExpectations);
    final TokenResource tokenResource = new TokenResource();
    final String accessToken = getAccessToken(tokenResource);

    final Response renewalResponse = requestTokenRenewal(tokenResource, accessToken, createTestSubject(renewer));
    assertEquals(Response.Status.BAD_REQUEST, renewalResponse.getStatusInfo());
    assertTrue(renewalResponse.getEntity().toString().contains("Expired tokens must not be renewed."));
    assertTrue(renewalResponse.getEntity().toString().contains("\"code\": " + TokenResource.ErrorCode.TOKEN_EXPIRED.toInt()));
  }

  @Test
  public void testTokenRevocation_ServerManagedStateNotConfigured() throws Exception {
    final TokenRenewalTestConfigs configs = TokenRenewalTestConfigs.builder().build();
    final Response revocationResponse = doTestTokenRevocation(configs);
    validateRevocationResponse(revocationResponse,
                               400,
                               false,
                               "Token revocation support is not configured", TokenResource.ErrorCode.CONFIGURATION_ERROR);
  }

  @Test
  public void testTokenRevocation_Disabled() throws Exception {
    final TokenRenewalTestConfigs configs = TokenRenewalTestConfigs.builder().gatewayLevelConfig(false).build();
    final Response revocationResponse = doTestTokenRevocation(configs);
    validateRevocationResponse(revocationResponse,
                               400,
                               false,
                               "Token revocation support is not configured", TokenResource.ErrorCode.CONFIGURATION_ERROR);
  }

  @Test
  public void testTokenRevocation_Enabled_NoRenewersNoSubject() throws Exception {
    final TokenRenewalTestConfigs configs = TokenRenewalTestConfigs.builder().serviceLevelConfig(true).build();
    final Response revocationResponse = doTestTokenRevocation(configs);
    validateRevocationResponse(revocationResponse,
                               403,
                               false,
                               "Caller (null) not authorized to revoke tokens.", TokenResource.ErrorCode.UNAUTHORIZED);
  }

  @Test
  public void testTokenRevocation_Enabled_NoRenewersWithSubject() throws Exception {
    final String caller = "yarn";
    final TokenRenewalTestConfigs configs = TokenRenewalTestConfigs.builder()
            .serviceLevelConfig(true)
            .caller(createTestSubject(caller))
            .build();
    final Response revocationResponse = doTestTokenRevocation(configs);
    validateRevocationResponse(revocationResponse,
                               403,
                               false,
                               "Caller (" + caller + ") not authorized to revoke tokens.", TokenResource.ErrorCode.UNAUTHORIZED);
  }

  @Test
  public void testTokenRevocation_Enabled_WithRenewersNoSubject() throws Exception {
    final TokenRenewalTestConfigs configs = TokenRenewalTestConfigs.builder()
            .serviceLevelConfig(true)
            .renewers("larry, moe,  curly ")
            .build();
    final Response revocationResponse = doTestTokenRevocation(configs);
    validateRevocationResponse(revocationResponse,
                               403,
                               false,
                               "Caller (null) not authorized to revoke tokens.", TokenResource.ErrorCode.UNAUTHORIZED);
  }

  @Test
  public void testTokenRevocation_Enabled_WithRenewersWithInvalidSubject() throws Exception {
    final String caller = "shemp";
    final TokenRenewalTestConfigs configs = TokenRenewalTestConfigs.builder()
            .serviceLevelConfig(true)
            .renewers("larry, moe,  curly ")
            .caller(createTestSubject(caller))
            .build();
    final Response revocationResponse = doTestTokenRevocation(configs);
    validateRevocationResponse(revocationResponse,
                               403,
                               false,
                               "Caller (" + caller + ") not authorized to revoke tokens.", TokenResource.ErrorCode.UNAUTHORIZED);
  }

  @Test
  public void testTokenRevocation_Enabled_WithRenewersWithValidSubject() throws Exception {
    final String caller = "shemp";
    final TokenRenewalTestConfigs configs = TokenRenewalTestConfigs.builder()
            .serviceLevelConfig(true)
            .renewers("larry, moe,  curly ," + caller)
            .caller(createTestSubject(caller))
            .build();
    final Response revocationResponse = doTestTokenRevocation(configs);
    validateSuccessfulRevocationResponse(revocationResponse);
  }

  @Test
  public void testTokenRevocation_Enabled_RevokeOwnToken() throws Exception {
    final TokenRenewalTestConfigs configs = TokenRenewalTestConfigs.builder()
            .serviceLevelConfig(true)
            .caller(createTestSubject(USER_NAME))
            .build();
    final Response revocationResponse = doTestTokenRevocation(configs);
    validateSuccessfulRevocationResponse(revocationResponse);
  }

  @Test
  public void testTokenRevocation_Enabled_RevokeImpersonatedToken() throws Exception {
    final TokenRenewalTestConfigs configs = TokenRenewalTestConfigs.builder()
            .serviceLevelConfig(true)
            .caller(createTestSubject(USER_NAME))
            .build();
    final Response revocationResponse = doTestTokenRevocation(configs, "impersonatedUserName");
    validateSuccessfulRevocationResponse(revocationResponse);
  }

  @Test
  public void testTokenRevocation_Enabled_WithoutUserRenewerAndWithCorrectGroup() throws Exception {
    final String caller = "bob";
    final String group = "devOps";
    final TokenRenewalTestConfigs configs = TokenRenewalTestConfigs.builder()
            .serviceLevelConfig(true)
            .groupRenewers(group)
            .caller(createTestSubject(caller, group))
            .build();
    final Response revocationResponse = doTestTokenRevocation(configs);
    validateSuccessfulRevocationResponse(revocationResponse);
  }

  @Test
  public void testTokenRevocation_Enabled_WithoutUserRenewerOrCorrectGroup() throws Exception {
    final String caller = "bob";
    final TokenRenewalTestConfigs configs = TokenRenewalTestConfigs.builder()
            .serviceLevelConfig(true)
            .groupRenewers("devOps")
            .caller(createTestSubject(caller, "anotherGroup"))
            .build();
    final Response revocationResponse = doTestTokenRevocation(configs);
    validateRevocationResponse(revocationResponse,
            403,
            false,
            "Caller (" + caller + ") not authorized to revoke tokens.", TokenResource.ErrorCode.UNAUTHORIZED);
  }

  @Test
  public void testTokenDisable_Enabled_NoSubject() throws Exception {
    final TokenRenewalTestConfigs configs = TokenRenewalTestConfigs.builder().serviceLevelConfig(true).build();
    final Response response = doTestSetTokenEnabledFlag(configs, false);
    validateSetEnabledFlagResponse(response, 403, false,
            "Caller (null) not authorized to disable tokens.", TokenResource.ErrorCode.UNAUTHORIZED);
  }

  @Test
  public void testTokenDisable_Enabled_UnauthorizedCaller() throws Exception {
    final String caller = "scott";
    final TokenRenewalTestConfigs configs = TokenRenewalTestConfigs.builder()
            .serviceLevelConfig(true)
            .caller(createTestSubject(caller))
            .build();
    final Response response = doTestSetTokenEnabledFlag(configs, false);
    validateSetEnabledFlagResponse(response, 403, false,
            "Caller (" + caller + ") not authorized to disable tokens.", TokenResource.ErrorCode.UNAUTHORIZED);
  }

  @Test
  public void testTokenDisable_Enabled_OwnToken() throws Exception {
    final TokenRenewalTestConfigs configs = TokenRenewalTestConfigs.builder()
            .serviceLevelConfig(true)
            .caller(createTestSubject(USER_NAME))
            .build();
    final Response response = doTestSetTokenEnabledFlag(configs, false);
    validateSuccessfulSetEnabledFlagResponse(response, false);
  }

  @Test
  public void testTokenDisable_Enabled_WithRenewerWhitelist() throws Exception {
    final String caller = "scott";
    final TokenRenewalTestConfigs configs = TokenRenewalTestConfigs.builder()
            .serviceLevelConfig(true)
            .renewers("tony, dany,  steve ," + caller)
            .caller(createTestSubject(caller))
            .build();
    final Response response = doTestSetTokenEnabledFlag(configs, false);
    validateSuccessfulSetEnabledFlagResponse(response, false);
  }

  @Test
  public void testTokenDisable_Enabled_WithGroupRenewerWhitelist() throws Exception {
    final String caller = "scott";
    final String group = "devOps";
    final TokenRenewalTestConfigs configs = TokenRenewalTestConfigs.builder()
            .serviceLevelConfig(true)
            .groupRenewers(group)
            .caller(createTestSubject(caller, group))
            .build();
    final Response response = doTestSetTokenEnabledFlag(configs, false);
    validateSuccessfulSetEnabledFlagResponse(response, false);
  }

  @Test
  public void testTokenEnable_UnauthorizedCallerRejectedBeforeStateCheck() throws Exception {
    final String caller = "scott";
    final TokenRenewalTestConfigs configs = TokenRenewalTestConfigs.builder()
            .serviceLevelConfig(true)
            .caller(createTestSubject(caller))
            .build();
    final Response response = doTestSetTokenEnabledFlag(configs, true);
    validateSetEnabledFlagResponse(response, 403, false,
            "Caller (" + caller + ") not authorized to enable tokens.", TokenResource.ErrorCode.UNAUTHORIZED);
  }

  @Test
  public void testTokenEnable_AlreadyEnabled_OwnerGetsStateCheck() throws Exception {
    final TokenRenewalTestConfigs configs = TokenRenewalTestConfigs.builder()
            .serviceLevelConfig(true)
            .caller(createTestSubject(USER_NAME))
            .build();
    final Response response = doTestSetTokenEnabledFlag(configs, true);
    validateSetEnabledFlagResponse(response, 400, false,
            "Token is already enabled", TokenResource.ErrorCode.ALREADY_ENABLED);
  }

  @Test
  public void testTokenDisable_Enabled_ImpersonatorCanDisableCreatedToken() throws Exception {
    final Response response = doTestImpersonatedTokenSetEnabledFlag(createTestSubject(USER_NAME), false);
    validateSuccessfulSetEnabledFlagResponse(response, false);
  }

  @Test
  public void testTokenDisable_Enabled_ImpersonatedUserCanDisableOwnToken() throws Exception {
    final Response response = doTestImpersonatedTokenSetEnabledFlag(createTestSubject("impersonatedUserName"), false);
    validateSuccessfulSetEnabledFlagResponse(response, false);
  }

  @Test
  public void testTokenDisable_Enabled_UnauthorizedCallerCannotDisableImpersonatedToken() throws Exception {
    final String caller = "scott";
    final Response response = doTestImpersonatedTokenSetEnabledFlag(createTestSubject(caller), false);
    validateSetEnabledFlagResponse(response, 403, false,
            "Caller (" + caller + ") not authorized to disable tokens.", TokenResource.ErrorCode.UNAUTHORIZED);
  }

  @Test
  public void testKidJkuClaims() throws Exception {
    final Map<String, String> contextExpectations = new HashMap<>();
    contextExpectations.put("knox.token.ttl", "60000");
    configureCommonExpectations(contextExpectations);

    TokenResource tr = new TokenResource();
    tr.request = request;
    tr.context = context;
    tr.init();

    // Issue a token
    Response retResponse = tr.doGet();

    assertEquals(200, retResponse.getStatus());

    // Parse the response
    final String retString = retResponse.getEntity().toString();
    final String accessToken = getTagValue(retString, "access_token");
    assertNotNull(accessToken);

    // Verify the token
    final JWT parsedToken = new JWTToken(accessToken);
    assertEquals("alice", parsedToken.getSubject());
    assertTrue(authority.verifyToken(parsedToken));

    assertNotNull(parsedToken.getClaim("kid"));
    assertEquals(TOKEN_API_PATH+JKWS_PATH, parsedToken.getClaim("jku"));
  }

  @Test
  public void testGetTokenStateStatusTokenStateServiceNotEnabled() throws Exception {
    testGetTokenStateStatus(Collections.singletonMap(TokenStateService.CONFIG_SERVER_MANAGED, "false"), "false", null, null, null);
  }

  @Test
  public void testGetTokenStateStatusTokenStateServiceConfiguredProperly() throws Exception {
    final Map<String, String> expectations = new HashMap<>();
    expectations.put(TokenStateService.CONFIG_SERVER_MANAGED, "true");
    expectations.put(ServiceType.TOKEN_STATE_SERVICE.getShortName(), TestTokenStateService.class.getCanonicalName());
    testGetTokenStateStatus(expectations, "true", "TestTokenStateService", "TestTokenStateService", "false");
  }

  @Test
  public void testGetTokenStateStatusTokenStateServiceIsMisconfigured() throws Exception {
    final Map<String, String> expectations = new HashMap<>();
    expectations.put(TokenStateService.CONFIG_SERVER_MANAGED, "true");
    expectations.put(ServiceType.TOKEN_STATE_SERVICE.getShortName(), JDBCTokenStateService.class.getCanonicalName());
    testGetTokenStateStatus(expectations, "true", "JDBCTokenStateService", "TestTokenStateService", "false");
  }

  private void testGetTokenStateStatus(Map<String, String> expectations, String expectedTokenManagementFlag, String expectedConfiguredTssBackend, String expectedActualTssBackend,
      String expectedAllowedTssFlag) throws Exception {
    configureCommonExpectations(expectations);

    final TokenResource tr = new TokenResource();
    tr.request = request;
    tr.context = context;
    tr.init();

    final Response response = tr.getTokenStateServiceStatus();
    assertEquals(200, response.getStatus());
    final String statusJson = response.getEntity().toString();
    final Map<String, String> statusMap = JsonUtils.getMapFromJsonString(statusJson);
    if (expectedTokenManagementFlag != null) {
      assertEquals(statusMap.get("tokenManagementEnabled"), expectedTokenManagementFlag);
    }
    if (expectedConfiguredTssBackend != null) {
      assertEquals(statusMap.get("configuredTssBackend"), expectedConfiguredTssBackend);
    }
    if (expectedActualTssBackend != null) {
      assertEquals(statusMap.get("actualTssBackend"), expectedActualTssBackend);
    }
    if (expectedAllowedTssFlag != null) {
      assertEquals(statusMap.get("allowedTssForTokengen"), expectedAllowedTssFlag);
    }
    assertTrue(Boolean.parseBoolean(statusMap.get("lifespanInputEnabled")));
  }

  @Test
  public void testGettingTokenWithLifespanLessThanConfiguredTTL() throws Exception {
    final Map<String, String> contextExpectations = new HashMap<>();
    contextExpectations.put("knox.token.ttl", "172800000"); // 2 days
    contextExpectations.put(TokenResource.LIFESPAN, "P1DT0H0M"); // 1 day 0 hour 0 minute
    configureCommonExpectations(contextExpectations);

    TokenResource tr = new TokenResource();
    tr.request = request;
    tr.context = context;
    tr.init();

    // Issue a token
    final Response retResponse = tr.doGet();
    final String retString = retResponse.getEntity().toString();
    String accessToken = getTagValue(retString, "access_token");
    assertNotNull(accessToken);

    // Verify the token
    final JWT parsedToken = new JWTToken(accessToken);
    assertTrue(authority.verifyToken(parsedToken));

    final Date expiresDate = parsedToken.getExpiresDate();

    final Calendar nowPlus23Hours = Calendar.getInstance(TimeZone.getDefault(), Locale.getDefault());
    nowPlus23Hours.add(Calendar.HOUR_OF_DAY, 23);

    final Calendar tomorrowPlus23Hours = Calendar.getInstance(TimeZone.getDefault(), Locale.getDefault());
    tomorrowPlus23Hours.add(Calendar.HOUR_OF_DAY, 47);

    final long oneHourInMills = 3600000L;
    assertTrue(expiresDate.after(nowPlus23Hours.getTime()));
    assertTrue(expiresDate.before(tomorrowPlus23Hours.getTime())); // make sure the supplied lifespan was used and not the configured TTL
    assertTrue((expiresDate.getTime() - nowPlus23Hours.getTime().getTime()) < oneHourInMills);
  }

  @Test
  public void testGettingTokenWithLifespanGreaterThanConfiguredTTL() throws Exception {
    testGettingTokenWithConfiguredTTL("P1D");
  }

  @Test
  public void testGettingTokenWithConfiguredTTLIfLifespanIsInvalid() throws Exception {
    testGettingTokenWithConfiguredTTL("InvalidLifespanPattern");
  }

  private void testGettingTokenWithConfiguredTTL(String lifespan) throws Exception {
    final Map<String, String> contextExpectations = new HashMap<>();
    final long oneMinute = 60000L;
    contextExpectations.put("knox.token.ttl", String.valueOf(oneMinute));
    contextExpectations.put(TokenResource.LIFESPAN, lifespan); // 1 day
    configureCommonExpectations(contextExpectations);

    final TokenResource tr = new TokenResource();
    tr.request = request;
    tr.context = context;
    tr.init();

    // Issue a token
    final Response retResponse = tr.doGet();
    final String retString = retResponse.getEntity().toString();
    String accessToken = getTagValue(retString, "access_token");
    assertNotNull(accessToken);

    // Verify the token
    final JWT parsedToken = new JWTToken(accessToken);
    assertTrue(authority.verifyToken(parsedToken));

    final Date expiresDate = parsedToken.getExpiresDate();
    final Date now = new Date();

    assertTrue(expiresDate.after(now));
    assertTrue((expiresDate.getTime() - now.getTime()) < oneMinute); // the configured TTL was used even if lifespan was supplied
  }

  @Test
  public void testConfiguredTokenLimitPerUser() throws Exception {
    testLimitingTokensPerUser(KNOX_TOKEN_USER_LIMIT_DEFAULT, KNOX_TOKEN_USER_LIMIT_DEFAULT);
  }

  @Test
  public void testUnlimitedTokensPerUser() throws Exception {
    testLimitingTokensPerUser(-1, 100);
  }

  @Test
  public void testTokenLimitChangeAfterAlreadyHavingTokens() throws Exception {
    Map<String, String> contextExpectations = new HashMap<>();
    contextExpectations.put(KNOX_TOKEN_USER_LIMIT, "-1");
    configureCommonExpectations(contextExpectations, Boolean.TRUE);
    TokenResource tr = new TokenResource();
    tr.request = request;
    tr.context = context;
    tr.init();
    // already have N tokens
    int numberOfPreExistingTokens = 5;
    for (int i = 0; i < numberOfPreExistingTokens; i++) {
      tr.doGet();
    }
    Response getKnoxTokensResponse = getUserTokensResponse(tr);
    Collection<String> tokens = ((Map<String, Collection<String>>) JsonUtils.getObjectFromJsonString(getKnoxTokensResponse.getEntity().toString()))
            .get("tokens");
    assertEquals(tokens.size(), numberOfPreExistingTokens);
    // change the limit and try generate one more
    contextExpectations.put(KNOX_TOKEN_USER_LIMIT, Integer.toString(numberOfPreExistingTokens -1));
    configureCommonExpectations(contextExpectations, Boolean.TRUE);
    tr.request = request;
    tr.context = context;
    tr.init();
    Response response = tr.doGet();
    assertTrue(response.getEntity().toString().contains("Unable to get token - token limit exceeded."));
  }

  private Response getUserTokensResponse(TokenResource tokenResource) {
    return getUserTokensResponse(tokenResource, false);
  }

  private Response getUserTokensResponse(TokenResource tokenResource, boolean createdBy) {
    return getUserTokensResponse(tokenResource, createTestSubject(USER_NAME),
        Collections.singletonMap(createdBy ? "createdBy" : "userName", USER_NAME));
  }

  private Response getUserTokensResponse(TokenResource tokenResource, Subject caller, Map<String, String> queryParams) {
    final MultivaluedMap<String, String> queryParameters = new MultivaluedHashMap<>();
    queryParams.forEach((key, value) -> queryParameters.put(key, Arrays.asList(value)));
    final UriInfo uriInfo = EasyMock.createNiceMock(UriInfo.class);
    EasyMock.expect(uriInfo.getQueryParameters()).andReturn(queryParameters).anyTimes();
    EasyMock.replay(uriInfo);
    return Subject.doAs(caller, (PrivilegedAction<Response>) () -> tokenResource.getUserTokens(uriInfo));
  }

  private TokenResource createTokenResourceWithTokensFor(String... users) throws Exception {
    configureCommonExpectations(new HashMap<>(), Boolean.TRUE);
    final TokenResource tr = new TokenResource();
    tr.request = request;
    tr.context = context;
    tr.init();
    for (String user : users) {
      Subject.doAs(createTestSubject(user), (PrivilegedAction<Response>) () -> tr.doGet());
    }
    return tr;
  }

  @SuppressWarnings("unchecked")
  private int tokenCount(Response response) {
    final Collection<Object> tokens = ((Map<String, Collection<Object>>) JsonUtils.getObjectFromJsonString(response.getEntity().toString()))
        .get("tokens");
    return tokens.size();
  }

  @Test
  public void testGetUserTokensOwnerCanSeeOwnTokens() throws Exception {
    final TokenResource tr = createTokenResourceWithTokensFor(USER_NAME);
    final Response response = getUserTokensResponse(tr, createTestSubject(USER_NAME), Collections.singletonMap("userName", USER_NAME));
    assertEquals(Response.Status.OK.getStatusCode(), response.getStatus());
    assertEquals(1, tokenCount(response));
  }

  @Test
  public void testGetUserTokensUnauthorizedForOtherUser() throws Exception {
    final TokenResource tr = createTokenResourceWithTokensFor(USER_NAME);
    final Response response = getUserTokensResponse(tr, createTestSubject("bob"), Collections.singletonMap("userName", USER_NAME));
    assertEquals(Response.Status.FORBIDDEN.getStatusCode(), response.getStatus());
    assertTrue(response.getEntity().toString().contains("not authorized"));
  }

  @Test
  public void testGetUserTokensUnauthorizedForUserNameOrCreatedByOfOtherUser() throws Exception {
    final TokenResource tr = createTokenResourceWithTokensFor(USER_NAME);
    final Response response = getUserTokensResponse(tr, createTestSubject("bob"), Collections.singletonMap("userNameOrCreatedBy", USER_NAME));
    assertEquals(Response.Status.FORBIDDEN.getStatusCode(), response.getStatus());
    assertTrue(response.getEntity().toString().contains("not authorized"));
  }

  @Test
  public void testGetUserTokensAllTokensDeniedForOrdinaryUser() throws Exception {
    final TokenResource tr = createTokenResourceWithTokensFor(USER_NAME);
    final Response response = getUserTokensResponse(tr, createTestSubject("bob"), Collections.singletonMap("allTokens", "true"));
    assertEquals(Response.Status.FORBIDDEN.getStatusCode(), response.getStatus());
    assertTrue(response.getEntity().toString().contains("not authorized"));
  }

  @Test
  public void testGetUserTokensAdminCanSeeAllTokens() throws Exception {
    final TokenResource tr = createTokenResourceWithTokensFor(USER_NAME, "bob");
    usersCanSeeAllTokens.add("admin");
    final Response response = getUserTokensResponse(tr, createTestSubject("admin"), Collections.singletonMap("allTokens", "true"));
    assertEquals(Response.Status.OK.getStatusCode(), response.getStatus());
    assertEquals(2, tokenCount(response));
  }

  @Test
  public void testGetUserTokensAdminCanSeeOtherUsersTokens() throws Exception {
    final TokenResource tr = createTokenResourceWithTokensFor(USER_NAME);
    usersCanSeeAllTokens.add("admin");
    final Response response = getUserTokensResponse(tr, createTestSubject("admin"), Collections.singletonMap("userName", USER_NAME));
    assertEquals(Response.Status.OK.getStatusCode(), response.getStatus());
    assertEquals(1, tokenCount(response));
  }

  @Test
  public void testTokenLimitPerUserExceeded() throws Exception {
    try {
      testLimitingTokensPerUser(10, 11);
      fail("Exception should have been thrown");
    } catch (Exception e) {
      assertTrue(e.getMessage().contains("Unable to get token - token limit exceeded."));
    }
  }

  @Test
  public void testTokenLimitPerUserExceededShouldRevokeOldestToken() throws Exception {
    try {
      testLimitingTokensPerUser(10, 11, true);
    } catch (Exception e) {
      fail("Exception should NOT have been thrown");
    }
  }

  @Test
  public void testTokenLimitPerUserByTypeIgnoresClientCredentialsAndApiKeysByDefault() throws Exception {
    // knox.token.limit.per.user.by.type.enabled is not set -> tokens are counted per type
    final TokenResource tr = initTokenResourceForTokenLimitByTypeTest(3, null, false);
    retypeToken(getTokenId(acquireToken(tr)), TokenMetadataType.CLIENT_ID);
    retypeToken(getTokenId(acquireToken(tr)), TokenMetadataType.API_KEY);

    // the client credential and the API key are not counted -> 3 JWTs can still be acquired
    for (int i = 0; i < 3; i++) {
      acquireToken(tr);
    }
    assertTokenLimitExceeded(tr);
  }

  @Test
  public void testTokenLimitPerUserByTypeCountsAuthCodesAndRefreshTokens() throws Exception {
    final TokenResource tr = initTokenResourceForTokenLimitByTypeTest(3, true, false);
    retypeToken(getTokenId(acquireToken(tr)), TokenMetadataType.AUTH_CODE);
    retypeToken(getTokenId(acquireToken(tr)), TokenMetadataType.REFRESH_TOKEN);
    acquireToken(tr);
    assertTokenLimitExceeded(tr);
  }

  @Test
  public void testTokenLimitPerUserNotByTypeCountsClientCredentialsAndApiKeys() throws Exception {
    // the legacy behavior: all tokens but KnoxSSO cookies are counted
    final TokenResource tr = initTokenResourceForTokenLimitByTypeTest(3, false, false);
    retypeToken(getTokenId(acquireToken(tr)), TokenMetadataType.CLIENT_ID);
    retypeToken(getTokenId(acquireToken(tr)), TokenMetadataType.API_KEY);
    acquireToken(tr);
    assertTokenLimitExceeded(tr);
  }

  @Test
  public void testTokenLimitPerUserByTypeShouldRevokeOldestTokenOfTheSameType() throws Exception {
    final TokenResource tr = initTokenResourceForTokenLimitByTypeTest(2, true, true);
    final String clientId = getTokenId(acquireToken(tr));
    retypeToken(clientId, TokenMetadataType.CLIENT_ID);
    Thread.sleep(5);
    final String oldestJwtId = getTokenId(acquireToken(tr));
    Thread.sleep(5);
    final String secondJwtId = getTokenId(acquireToken(tr));
    Thread.sleep(5);
    final String newestJwtId = getTokenId(acquireToken(tr));

    // the oldest JWT is revoked, the even older client credential is kept
    assertNotNull(tss.getTokenMetadata(clientId));
    assertNull(tss.getTokenMetadata(oldestJwtId));
    assertNotNull(tss.getTokenMetadata(secondJwtId));
    assertNotNull(tss.getTokenMetadata(newestJwtId));
  }

  @Test
  public void testClientCredentialsTokenLimitPerUserByTypeIgnoresJWTsByDefault() throws Exception {
    assertEquals(2, countAcquirableClientCredentialsWithPreExistingJWTs(null));
  }

  @Test
  public void testClientCredentialsTokenLimitPerUserByTypeIgnoresJWTs() throws Exception {
    assertEquals(2, countAcquirableClientCredentialsWithPreExistingJWTs(true));
  }

  @Test
  public void testClientCredentialsTokenLimitPerUserNotByTypeCountsJWTs() throws Exception {
    assertEquals(0, countAcquirableClientCredentialsWithPreExistingJWTs(false));
  }

  /**
   * Acquires 3 JWTs (unlimited KNOXTOKEN limit) and then as many client credentials as the
   * {@code clientid.knox.token.limit.per.user=2} limit allows (up to 5).
   */
  private int countAcquirableClientCredentialsWithPreExistingJWTs(Boolean limitByType) throws Exception {
    try {
      tss = new PersistentTestTokenStateService();
      final Map<String, String> contextExpectations = new HashMap<>();
      contextExpectations.put("clientid." + KNOX_TOKEN_USER_LIMIT_PER_USER, "2");
      if (limitByType != null) {
        contextExpectations.put("clientid." + KNOX_TOKEN_USER_LIMIT_PER_USER_BY_TYPE_ENABLED, String.valueOf(limitByType));
      }
      configureCommonExpectations(contextExpectations, Boolean.TRUE);

      final TokenResource tr = new TokenResource();
      tr.request = request;
      tr.context = context;
      tr.init();
      for (int i = 0; i < 3; i++) {
        acquireToken(tr);
      }

      final ClientCredentialsResource ccr = new ClientCredentialsResource();
      ccr.request = request;
      ccr.context = context;
      ccr.init();
      int acquiredClientCredentials = 0;
      for (int i = 0; i < 5; i++) {
        final Response response = Subject.doAs(createTestSubject(USER_NAME), (PrivilegedAction<Response>) ccr::doPost);
        if (response.getStatus() != Response.Status.OK.getStatusCode()) {
          assertEquals(Response.Status.FORBIDDEN.getStatusCode(), response.getStatus());
          assertTrue(response.getEntity().toString().contains("Unable to get token - token limit exceeded."));
          break;
        }
        acquiredClientCredentials++;
      }
      return acquiredClientCredentials;
    } finally {
      tss = new TestTokenStateService();
    }
  }

  private TokenResource initTokenResourceForTokenLimitByTypeTest(int limit, Boolean limitByType, boolean revokeOldestToken) throws Exception {
    final Map<String, String> contextExpectations = new HashMap<>();
    contextExpectations.put(KNOX_TOKEN_USER_LIMIT_PER_USER, String.valueOf(limit));
    if (limitByType != null) {
      contextExpectations.put(KNOX_TOKEN_USER_LIMIT_PER_USER_BY_TYPE_ENABLED, String.valueOf(limitByType));
    }
    if (revokeOldestToken) {
      contextExpectations.put(KNOX_TOKEN_USER_LIMIT_EXCEEDED_ACTION, TokenResource.UserLimitExceededAction.REMOVE_OLDEST.name());
    }
    configureCommonExpectations(contextExpectations, Boolean.TRUE);
    final TokenResource tr = new TokenResource();
    tr.request = request;
    tr.context = context;
    tr.init();
    return tr;
  }

  private String getTokenId(Response tokenResponse) {
    final String tokenId = getTagValue(tokenResponse.getEntity().toString(), "token_id");
    assertNotNull(tokenId);
    return tokenId;
  }

  private void retypeToken(String tokenId, TokenMetadataType type) throws Exception {
    final TokenMetadata tokenMetadata = tss.getTokenMetadata(tokenId);
    tokenMetadata.setType(type);
    tss.addMetadata(tokenId, tokenMetadata);
  }

  private void assertTokenLimitExceeded(TokenResource tr) {
    try {
      acquireToken(tr);
      fail("Exception should have been thrown");
    } catch (Exception e) {
      assertTrue(e.getMessage().contains("Unable to get token - token limit exceeded."));
    }
  }

  private void testLimitingTokensPerUser(int configuredLimit, int numberOfTokens) throws Exception {
    testLimitingTokensPerUser(configuredLimit, numberOfTokens, false);
  }

  private void testLimitingTokensPerUser(int configuredLimit, int numberOfTokens, boolean revokeOldestToken) throws Exception {
    final Map<String, String> contextExpectations = new HashMap<>();
    //Setting token limit on gateway/topology level
    if (configuredLimit > 0) {
      contextExpectations.put(KNOX_TOKEN_USER_LIMIT_PER_USER, String.valueOf(configuredLimit));
    } else {
      contextExpectations.put(KNOX_TOKEN_USER_LIMIT, String.valueOf(configuredLimit));
    }

    if (revokeOldestToken) {
      contextExpectations.put(KNOX_TOKEN_USER_LIMIT_EXCEEDED_ACTION, TokenResource.UserLimitExceededAction.REMOVE_OLDEST.name());
    }
    configureCommonExpectations(contextExpectations, Boolean.TRUE);

    final TokenResource tr = new TokenResource();
    tr.request = request;
    tr.context = context;
    tr.init();

    // add some KnoxSSO Cookie, they should not be considered during token limit
    // calculation
    final int numberOfKnoxSsoCookies = 5;
    for (int i = 0; i < numberOfKnoxSsoCookies; i++) {
      final Response tokenResponse = acquireToken(tr);

      final String tokenId = getTagValue(tokenResponse.getEntity().toString(), "token_id");
      assertNotNull(tokenId);
      final TokenMetadata tokenMetadata = new TokenMetadata(USER_NAME);
      tokenMetadata.markKnoxSsoCookie();
      tss.addMetadata(tokenId, tokenMetadata);
    }

    ArrayList<String> tokenIDs = new ArrayList<>();
    for (int i = 0; i < numberOfTokens; i++) {
      final Response tokenResponse = acquireToken(tr);
      final String tokenId = getTagValue(tokenResponse.getEntity().toString(), "token_id");
      assertNotNull("TokenID should not be null", tokenId);
      assertFalse("TokenID must be unique", tokenIDs.contains(tokenId));
      tokenIDs.add(tokenId);

      Thread.sleep(5);
    }
    final Response getKnoxTokensResponse = getUserTokensResponse(tr);
    final Collection<String> tokens = ((Map<String, Collection<String>>) JsonUtils.getObjectFromJsonString(getKnoxTokensResponse.getEntity().toString()))
        .get("tokens");
    assertEquals(tokens.size(), revokeOldestToken ? configuredLimit + numberOfKnoxSsoCookies : numberOfTokens + numberOfKnoxSsoCookies);
  }

  private Response acquireToken(TokenResource tokenResource) throws Exception {
    final Response getTokenResponse = Subject.doAs(createTestSubject(USER_NAME), (PrivilegedAction<Response>) () -> tokenResource.doGet());
    if (getTokenResponse.getStatus() != Response.Status.OK.getStatusCode()) {
      throw new Exception(getTokenResponse.getEntity().toString());
    }
    return getTokenResponse;
  }

  @Test
  public void testCreateImpersonatedToken() throws Exception {
    testCreateImpersonatedToken(true);
  }

  @Test
  public void testImpersonationDisabled() throws Exception {
    testCreateImpersonatedToken(false);
  }

  private void testCreateImpersonatedToken(boolean enableImpersonation) throws Exception {
    final String impersonatedUser = "testUser";
    final Map<String, String> contextExpectations = new HashMap<>();
    contextExpectations.put(TokenResource.QUERY_PARAMETER_DOAS, impersonatedUser);
    contextExpectations.put(AuthFilterUtils.PROXYUSER_PREFIX + "." + USER_NAME + ".users", impersonatedUser);
    contextExpectations.put(AuthFilterUtils.PROXYUSER_PREFIX + "." + USER_NAME + ".hosts", "*");
    contextExpectations.put(ContextAttributes.IMPERSONATION_ENABLED_ATTRIBUTE, Boolean.toString(enableImpersonation));
    configureCommonExpectations(contextExpectations, Boolean.TRUE);

    final TokenResource tr = new TokenResource();
    tr.request = request;
    tr.context = context;
    tr.init();

    final Subject subject = createTestSubject(USER_NAME);
    if (enableImpersonation) {
      subject.getPrincipals().add(new ImpersonatedPrincipal(impersonatedUser));
    }
    Subject.doAs(subject,  (PrivilegedAction<Response>) () -> tr.doGet());

    final Response getKnoxTokensResponse = getUserTokensResponse(tr, enableImpersonation);
    final Collection<LinkedHashMap<String, Object>> tokens = ((Map<String, Collection<LinkedHashMap<String, Object>>>) JsonUtils
        .getObjectFromJsonString(getKnoxTokensResponse.getEntity().toString())).get("tokens");
    final LinkedHashMap<String, Object> knoxToken = tokens.iterator().next();
    final Map<String, String> metadata = (Map<String, String>) knoxToken.get("metadata");
    if (enableImpersonation) {
      assertEquals(metadata.get("createdBy"), USER_NAME);
      assertEquals(metadata.get("userName"), impersonatedUser);
    } else {
      assertNull(metadata.get("createdBy"));
      assertEquals(USER_NAME, metadata.get("userName"));
    }
  }

  @Test
  public void testDefaultIssuer() throws Exception {
    Map<String, String> contextExpectations = new HashMap<>();
    configureCommonExpectations(contextExpectations, Boolean.TRUE);

    TokenResource tr = new TokenResource();
    tr.request = request;
    tr.context = context;
    tr.init();

    Response response = tr.doGet();
    assertEquals(200, response.getStatus());

    String accessToken = getTagValue(response.getEntity().toString(), "access_token");
    Map<String, Object> payload = parseJSONResponse(JWTToken.parseToken(accessToken).getPayload());
    assertEquals(DEFAULT_ISSUER, payload.get("iss"));
  }

  @Test
  public void testConfiguredIssuer() throws Exception {
    Map<String, String> contextExpectations = new HashMap<>();
    contextExpectations.put(KNOX_TOKEN_ISSUER, "test issuer");
    configureCommonExpectations(contextExpectations, Boolean.TRUE);

    TokenResource tr = new TokenResource();
    tr.request = request;
    tr.context = context;
    tr.init();

    Response response = tr.doGet();
    assertEquals(200, response.getStatus());

    String accessToken = getTagValue(response.getEntity().toString(), "access_token");
    Map<String, Object> payload = parseJSONResponse(JWTToken.parseToken(accessToken).getPayload());
    assertEquals("test issuer", payload.get("iss"));
  }

  @Test
  public void testGroupsAddedToToken() throws Exception {
    Set<String> groups = new HashSet<>(Arrays.asList("group1", "group2"));
    Map<String, String> contextExpectations = new HashMap<>();
    contextExpectations.put(TOKEN_INCLUDE_GROUPS_IN_JWT_ALLOWED, "true");
    contextExpectations.put(TokenResource.KNOX_TOKEN_INCLUDE_GROUPS, "true");
    configureCommonExpectations(contextExpectations, Boolean.TRUE);

    TokenResource tr = new TokenResource() {
      @Override
      protected Set<String> groups() {
        return groups;
      }
    };
    tr.request = request;
    tr.context = context;
    tr.init();

    Response response = tr.doGet();
    assertEquals(200, response.getStatus());

    String accessToken = getTagValue(response.getEntity().toString(), "access_token");
    Map<String, Object> payload = parseJSONResponse(JWTToken.parseToken(accessToken).getPayload());
    assertEquals(new ArrayList<>(groups), payload.get(KNOX_GROUPS_CLAIM));
  }

  @Test
  public void testNoGroupsAddedToTokenByDefault() throws Exception {
    Map<String, String> contextExpectations = new HashMap<>();
    contextExpectations.put(TOKEN_INCLUDE_GROUPS_IN_JWT_ALLOWED, "true");
    configureCommonExpectations(contextExpectations, Boolean.TRUE);

    TokenResource tr = new TokenResource() {
      @Override
      protected Set<String> groups() {
        return new HashSet<>(Arrays.asList("group1", "group2"));
      }
    };
    tr.request = request;
    tr.context = context;
    tr.init();

    Response response = tr.doGet();
    assertEquals(200, response.getStatus());

    String accessToken = getTagValue(response.getEntity().toString(), "access_token");
    Map<String, Object> payload = parseJSONResponse(JWTToken.parseToken(accessToken).getPayload());
    assertFalse(payload.containsKey(KNOX_GROUPS_CLAIM));
  }

  @Test
  public void testBadRequestWhenGroupsAreRequestedToBeIncludedInTokenButItIsDisabledByServer() throws Exception {
    Set<String> groups = new HashSet<>(Arrays.asList("group1", "group2"));
    Map<String, String> contextExpectations = new HashMap<>();
    contextExpectations.put(TOKEN_INCLUDE_GROUPS_IN_JWT_ALLOWED, "false");
    contextExpectations.put(TokenResource.KNOX_TOKEN_INCLUDE_GROUPS, "true");
    configureCommonExpectations(contextExpectations, Boolean.TRUE);

    TokenResource tr = new TokenResource() {
      @Override
      protected Set<String> groups() {
        return groups;
      }
    };
    tr.request = request;
    tr.context = context;
    tr.init();

    Response response = tr.doGet();
    assertEquals(400, response.getStatus());
  }

  @Test
  public void passcodeShouldNotBeInResponseIfTokenStateServiceIsDisabled() throws Exception {
    testPasscodeToken(false, false, false);
  }

  @Test
  public void testClientCredentialsThirdPartyAppConfig() throws Exception {
    tryClientCredentialsThirdPartyAppConfig(null, true);
    tryClientCredentialsThirdPartyAppConfig("true", true);
    tryClientCredentialsThirdPartyAppConfig("false", false);
  }

  private void tryClientCredentialsThirdPartyAppConfig(String configValue, boolean expectedValue) throws Exception {
    try {
      tss = new PersistentTestTokenStateService();
      final Map<String, String> contextExpectations = new HashMap<>();
      if (configValue != null) {
        contextExpectations.put("clientid.thirdPartyApp", configValue);
      }
      configureCommonExpectations(contextExpectations, Boolean.TRUE);
      final ClientCredentialsResource ccr = new ClientCredentialsResource();
      ccr.request = request;
      ccr.context = context;
      ccr.init();

      final Response response = ccr.doPost();
      assertEquals(200, response.getStatus());

      final String clientId = getTagValue(response.getEntity().toString(), ClientCredentialsResource.CLIENT_ID);
      final TokenMetadata metadata = tss.getTokenMetadata(clientId);
      assertEquals(expectedValue, metadata.isThirdPartyApp());
    } finally {
      tss = new TestTokenStateService();
    }
  }

  @Test
  public void testUserSuppliedClientIdUsedWhenEnabled() throws Exception {
    final String supplied = "my-app.dev_1";
    // The returned client_id is the token's token_id, so equality proves it became the identifier.
    final String clientId = registerClientCredentials("true", supplied, 200);
    assertEquals(supplied, clientId);
  }

  @Test
  public void testUserSuppliedClientIdIgnoredWhenDisabledByDefault() throws Exception {
    final String supplied = "my-app.dev_1";
    final String clientId = registerClientCredentials(null, supplied, 200);
    assertNotEquals(supplied, clientId);
    assertGeneratedUuid(clientId);
  }

  @Test
  public void testUserSuppliedClientIdIgnoredWhenExplicitlyDisabled() throws Exception {
    final String supplied = "my-app.dev_1";
    final String clientId = registerClientCredentials("false", supplied, 200);
    assertNotEquals(supplied, clientId);
    assertGeneratedUuid(clientId);
  }

  @Test
  public void testOmittedClientIdReturnsGeneratedIdWhenEnabled() throws Exception {
    final String clientId = registerClientCredentials("true", null, 200);
    assertGeneratedUuid(clientId);
  }

  @Test
  public void testInvalidUserSuppliedClientIdRejected() throws Exception {
    tryInvalidUserSuppliedClientId("bad id/with*chars");
    tryInvalidUserSuppliedClientId(StringUtils.repeat('a', 129));
  }

  private void tryInvalidUserSuppliedClientId(String supplied) throws Exception {
    try {
      tss = new PersistentTestTokenStateService();
      clientIdParamValue = supplied;
      final Map<String, String> contextExpectations = new HashMap<>();
      contextExpectations.put("clientid.allowUserSuppliedClientId", "true");
      configureCommonExpectations(contextExpectations, Boolean.TRUE);
      final ClientCredentialsResource ccr = new ClientCredentialsResource();
      ccr.request = request;
      ccr.context = context;
      ccr.init();

      final Response response = ccr.doPost();
      assertEquals(400, response.getStatus());
      assertEquals("invalid_request", getTagValue(response.getEntity().toString(), "error"));
    } finally {
      tss = new TestTokenStateService();
    }
  }

  @Test
  public void testDuplicateUserSuppliedClientIdConflict() throws Exception {
    final String supplied = "dup-app_1";
    try {
      tss = new DuplicateRejectingTokenStateService();
      clientIdParamValue = supplied;
      final Map<String, String> contextExpectations = new HashMap<>();
      contextExpectations.put("clientid.allowUserSuppliedClientId", "true");
      configureCommonExpectations(contextExpectations, Boolean.TRUE);
      final ClientCredentialsResource ccr = new ClientCredentialsResource();
      ccr.request = request;
      ccr.context = context;
      ccr.init();

      final Response first = ccr.doPost();
      assertEquals(200, first.getStatus());
      assertEquals(supplied, getTagValue(first.getEntity().toString(), ClientCredentialsResource.CLIENT_ID));

      final Response second = ccr.doPost();
      assertEquals(409, second.getStatus());
      assertEquals("invalid_client", getTagValue(second.getEntity().toString(), "error"));
    } finally {
      tss = new TestTokenStateService();
    }
  }

  private String registerClientCredentials(String allowUserSuppliedClientId, String suppliedClientId, int expectedStatus) throws Exception {
    try {
      tss = new PersistentTestTokenStateService();
      clientIdParamValue = suppliedClientId;
      final Map<String, String> contextExpectations = new HashMap<>();
      if (allowUserSuppliedClientId != null) {
        contextExpectations.put("clientid.allowUserSuppliedClientId", allowUserSuppliedClientId);
      }
      configureCommonExpectations(contextExpectations, Boolean.TRUE);
      final ClientCredentialsResource ccr = new ClientCredentialsResource();
      ccr.request = request;
      ccr.context = context;
      ccr.init();

      final Response response = ccr.doPost();
      assertEquals(expectedStatus, response.getStatus());
      return getTagValue(response.getEntity().toString(), ClientCredentialsResource.CLIENT_ID);
    } finally {
      tss = new TestTokenStateService();
    }
  }

  private static void assertGeneratedUuid(String clientId) {
    assertNotNull(clientId);
    // A generated id is a random UUID; UUID.fromString throws if it is not.
    UUID.fromString(clientId);
  }

  @Test
  public void testClientCredentialsResponse() throws Exception {
    tryClientCredentialsResource(null);
    tryClientCredentialsResource("30000");
  }

  public void tryClientCredentialsResource(String expiryInMs) throws Exception {
    Map<String, String> contextExpectations = new HashMap<>();
    try {
      tss = new PersistentTestTokenStateService();
      if (expiryInMs != null) {
        contextExpectations.put("clientid.knox.token.ttl", expiryInMs);
      }
      configureCommonExpectations(contextExpectations, Boolean.TRUE);
      ClientCredentialsResource ccr = new ClientCredentialsResource();
      ccr.request = request;
      ccr.context = context;
      ccr.init();

      Response response = ccr.doPost();
      assertEquals(200, response.getStatus());

      String clientId = getTagValue(response.getEntity().toString(), ClientCredentialsResource.CLIENT_ID);
      assertNotNull(clientId);
      String clientSecret = getTagValue(response.getEntity().toString(), ClientCredentialsResource.CLIENT_SECRET);
      assertNotNull(clientSecret);
      String expiresIn = getTagValue(response.getEntity().toString(), APIKeyResource.EXPIRES_IN);
      if (expiryInMs == null) {
        assertNull(expiresIn);
      } else {
        assertNotNull(expiresIn);
        assertEquals(30, Integer.parseInt(expiresIn));
      }
    } finally {
      tss = new TestTokenStateService();
    }
  }

  @Test
  public void passcodeShouldNotBeInResponseIfTokenStateServiceIsNotPersistent() throws Exception {
    testPasscodeToken(true, false, false);
  }

  @Test
  public void passcodeShouldBeInResponseIfTokenStateServiceIsEnabledAndPersistent() throws Exception {
    testPasscodeToken(true, true, true);
  }

  private void testPasscodeToken(boolean serverManagedTssEnabled, boolean usePersistentTokenStore, boolean expectPasscodeInResponse) throws Exception {
    try {
      if (usePersistentTokenStore) {
        tss = new PersistentTestTokenStateService();
      }
      configureCommonExpectations(new HashMap<>(), serverManagedTssEnabled);

      final TokenResource tr = new TokenResource();
      tr.context = context;
      tr.request = request;
      tr.init();

      // Issue a token
      final Response response = tr.doGet();
      assertEquals(200, response.getStatus());
      final String retString = response.getEntity().toString();
      final String passcode = getTagValue(retString, TokenResource.PASSCODE);
      if (expectPasscodeInResponse) {
        assertNotNull(passcode);
      } else {
        assertNull(passcode);
      }
    } finally {
      tss = new TestTokenStateService();
    }
  }

  @Test
  public void testOAuthTokenResponse() throws Exception {
    Map<String, String> contextExpectations = new HashMap<>();
    configureCommonExpectations(contextExpectations, Boolean.TRUE);

    OAuthResource or = new OAuthResource();
    or.request = request;
    or.context = context;
    or.init();

    Response response = or.doPost();
    assertEquals(200, response.getStatus());

    String accessToken = getTagValue(response.getEntity().toString(), TokenResource.ACCESS_TOKEN);
    assertNotNull(accessToken);
    String expiresIn = getTagValue(response.getEntity().toString(), TokenResource.EXPIRES_IN);
    // default value for TTL for KNOXTOKEN is 30 secs - OAuth response has this in secs
    assertEquals("30", expiresIn);
    // there is no passcode or token_id in OAuth responses
    String passcode = getTagValue(response.getEntity().toString(), TokenResource.PASSCODE);
    assertNull(passcode);
    String tokenId = getTagValue(response.getEntity().toString(), TokenResource.TOKEN_ID);
    assertNull(tokenId);
    String tokenType = getTagValue(response.getEntity().toString(), TokenResource.TOKEN_TYPE);
    assertEquals(TokenResource.BEARER, tokenType);
    // oauth requires issued token type so we are hardcoding this
    String issuedTokenType = getTagValue(response.getEntity().toString(), OAuthResource.ISSUED_TOKEN_TYPE);
    assertEquals(OAuthResource.ISSUED_TOKEN_TYPE_ACCESS_TOKEN_VALUE, issuedTokenType);
    // oauth credentials flow sometimes requires a refresh token even though they can just get a
    // new access_token with the client_id and client_secret. Since this token service can't actually
    // assume the credentials flow is being used even though it is most likely, we will include the
    // passcode as the refresh token
    String refreshToken = getTagValue(response.getEntity().toString(), OAuthResource.REFRESH_TOKEN);
    assertNotNull(refreshToken);

    Map<String, Object> payload = parseJSONResponse(JWTToken.parseToken(accessToken).getPayload());
    assertFalse(payload.containsKey(KNOX_GROUPS_CLAIM));
  }

  @Test
  public void testAPIKeyResponse() throws Exception {
    tryAPIKeyResponse(null);
    tryAPIKeyResponse("30000");
  }

  public void tryAPIKeyResponse(String expiryInMs) throws Exception {
    Map<String, String> contextExpectations = new HashMap<>();
    try {
      tss = new PersistentTestTokenStateService();
      // let the default built into
      if (expiryInMs != null) {
        contextExpectations.put("apikey.knox.token.ttl", expiryInMs);
      }
      configureCommonExpectations(contextExpectations, Boolean.TRUE);

      APIKeyResource ccr = new APIKeyResource();
      ccr.request = request;
      ccr.context = context;
      ccr.init();

      Response response = ccr.doPost();
      assertEquals(200, response.getStatus());

      String keyId = getTagValue(response.getEntity().toString(), APIKeyResource.KEY_ID);
      assertNotNull(keyId);
      String apikey = getTagValue(response.getEntity().toString(), APIKeyResource.API_KEY);
      assertNotNull(apikey);
      String expiresIn = getTagValue(response.getEntity().toString(), APIKeyResource.EXPIRES_IN);
      if (expiryInMs == null) {
        assertNull(expiresIn);
      } else {
        assertNotNull(expiresIn);
        assertEquals(30, Integer.parseInt(expiresIn));
      }
    } finally {
      tss = new TestTokenStateService();
    }
  }


  /**
   * @return The Response from the token renewal request
   */
  private Map.Entry<TestTokenStateService, Response> doTestTokenRenewal(final TokenRenewalTestConfigs configs) throws Exception {
    return doTestTokenLifecyle(TokenLifecycleOperation.Renew,
            configs.getServiceLevelConfig(),
            configs.getGatewayLevelConfig(),
            configs.getRenewers(),
            configs.getGroupRenewers(),
            configs.getMaxTokenLifetime(),
            configs.getCaller(),
            null);
  }


  /**
   * @return The Response from the token revocation request
   */
  private Response doTestTokenRevocation(final TokenRenewalTestConfigs configs) throws Exception {
    return doTestTokenRevocation(configs, null);
  }

  private Response doTestTokenRevocation(final TokenRenewalTestConfigs configs, String impersonatedUser)
      throws Exception {
    return doTestTokenLifecyle(TokenLifecycleOperation.Revoke, configs.isTokenStateServerManaged(), null, configs.getRenewers(), configs.getGroupRenewers(), null, configs.getCaller(), impersonatedUser).getValue();
  }

  private Response doTestSetTokenEnabledFlag(final TokenRenewalTestConfigs configs, final boolean enable) throws Exception {
    final TokenLifecycleOperation operation = enable ? TokenLifecycleOperation.Enable : TokenLifecycleOperation.Disable;
    return doTestTokenLifecyle(operation, configs.isTokenStateServerManaged(), null, configs.getRenewers(), configs.getGroupRenewers(), null, configs.getCaller(), null).getValue();
  }

  /**
   * Issues a token under an impersonating subject (so the persisted metadata has
   * userName=impersonated user and createdBy=impersonator) and then attempts to flip its
   * enabled flag as {@code caller}. Mirrors the impersonated-token creation flow in
   * {@link #testCreateImpersonatedToken(boolean)}.
   */
  private Response doTestImpersonatedTokenSetEnabledFlag(final Subject caller, final boolean enable) throws Exception {
    final String impersonatedUser = "impersonatedUserName";
    final Map<String, String> contextExpectations = new HashMap<>();
    contextExpectations.put("knox.token.exp.server-managed", Boolean.TRUE.toString());
    contextExpectations.put(TokenResource.QUERY_PARAMETER_DOAS, impersonatedUser);
    contextExpectations.put(AuthFilterUtils.PROXYUSER_PREFIX + "." + USER_NAME + ".users", impersonatedUser);
    contextExpectations.put(AuthFilterUtils.PROXYUSER_PREFIX + "." + USER_NAME + ".hosts", "*");
    contextExpectations.put(ContextAttributes.IMPERSONATION_ENABLED_ATTRIBUTE, Boolean.TRUE.toString());
    configureCommonExpectations(contextExpectations, Boolean.TRUE);

    final TokenResource tr = new TokenResource();
    tr.request = request;
    tr.context = context;
    tr.init();

    final Subject issuer = createTestSubject(USER_NAME);
    issuer.getPrincipals().add(new ImpersonatedPrincipal(impersonatedUser));
    final Response issueResponse = Subject.doAs(issuer, (PrivilegedAction<Response>) () -> tr.doGet());
    assertEquals(200, issueResponse.getStatus());
    final String accessToken = getTagValue(issueResponse.getEntity().toString(), "access_token");
    final String tokenId = TokenUtils.getTokenId(new JWTToken(accessToken));

    return requestSetTokenEnabledFlag(tr, tokenId, enable, caller);
  }

  /**
   * @param operation          A TokenLifecycleOperation
   * @param serviceLevelConfig true, if server-side token state management should be enabled at the service level;
   *                           Otherwise, false or null.
   * @param gatewayLevelConfig true, if server-side token state management should be enabled at the gateway level;
   *                           Otherwise, false or null.
   * @param renewers           A comma-delimited list of permitted renewer user names
   * @param maxTokenLifetime   The maximum lifetime duration for a token.
   * @param caller             The user name making the request
   *
   * @return The Response from the token revocation request
   *
   * @throws Exception
   */
  private Map.Entry<TestTokenStateService, Response> doTestTokenLifecyle(final TokenLifecycleOperation operation,
                                                                         final Boolean                 serviceLevelConfig,
                                                                         final Boolean                 gatewayLevelConfig,
                                                                         final String                  renewers,
                                                                         final String                  groupRenewers,
                                                                         final Long                    maxTokenLifetime,
                                                                         final Subject                 caller,
                                                                         final String impersonatedUser) throws Exception {

    final Map<String, String> contextExpectations = new HashMap<>();
    contextExpectations.put("knox.token.audiences", "recipient1,recipient2");
    contextExpectations.put("knox.token.ttl", String.valueOf(Long.MAX_VALUE));
    if (serviceLevelConfig != null) {
      contextExpectations.put("knox.token.exp.server-managed", String.valueOf(serviceLevelConfig));
      if (maxTokenLifetime != null) {
        contextExpectations.put("knox.token.exp.renew-interval", String.valueOf(maxTokenLifetime / 2));
        contextExpectations.put("knox.token.exp.max-lifetime", maxTokenLifetime.toString());
      }
    }
    contextExpectations.put("knox.token.renewer.whitelist", renewers);
    contextExpectations.put("knox.token.renewer.group.whitelist", groupRenewers);

    if (StringUtils.isNotBlank(impersonatedUser)) {
      contextExpectations.put(ContextAttributes.IMPERSONATION_ENABLED_ATTRIBUTE, "true");
      contextExpectations.put(TokenResource.QUERY_PARAMETER_DOAS, impersonatedUser);
      contextExpectations.put(AuthFilterUtils.PROXYUSER_PREFIX + "." + USER_NAME + ".users", impersonatedUser);
      contextExpectations.put(AuthFilterUtils.PROXYUSER_PREFIX + "." + USER_NAME + ".hosts", "*");
    }

    configureCommonExpectations(contextExpectations, gatewayLevelConfig);

    final TokenResource tr = new TokenResource();
    final String accessToken = getAccessToken(tr);

    Response response = switch (operation) {
        case Renew -> requestTokenRenewal(tr, accessToken, caller);
        case Revoke -> requestTokenRevocation(tr, accessToken, caller);
        case Enable -> requestSetTokenEnabledFlag(tr, TokenUtils.getTokenId(new JWTToken(accessToken)), true, caller);
        case Disable -> requestSetTokenEnabledFlag(tr, TokenUtils.getTokenId(new JWTToken(accessToken)), false, caller);
    };

      return new AbstractMap.SimpleEntry<>(tss, response);
  }

  private String getAccessToken(TokenResource tokenResource) throws KeyLengthException, AliasServiceException, ServiceLifecycleException, ServletException {
    tokenResource.request = request;
    tokenResource.context = context;
    tokenResource.init();

    // Request a token
    final Response retResponse = tokenResource.doGet();
    assertEquals(200, retResponse.getStatus());

    // Parse the response
    final String retString = retResponse.getEntity().toString();
    final String accessToken = getTagValue(retString, "access_token");
    assertNotNull(accessToken);
    return accessToken;
  }

  private static Response requestTokenRenewal(final TokenResource tr, final String tokenData, final Subject caller) {
    Response response;
    if (caller != null) {
      response = Subject.doAs(caller, (PrivilegedAction<Response>) () -> tr.renew(tokenData));
    } else {
      response = tr.renew(tokenData);
    }
    return response;
  }

  private static Response requestTokenRevocation(final TokenResource tr, final String tokenData, final Subject caller) {
    Response response;
    if (caller != null) {
      response = Subject.doAs(caller, (PrivilegedAction<Response>) () -> tr.revoke(tokenData));
    } else {
      response = tr.revoke(tokenData);
    }
    return response;
  }

  private static Response requestSetTokenEnabledFlag(final TokenResource tr, final String tokenId, final boolean enable, final Subject caller) {
    final PrivilegedAction<Response> action = () -> enable ? tr.enable(tokenId) : tr.disable(tokenId);
    return caller != null ? Subject.doAs(caller, action) : action.run();
  }

  private static void validateSuccessfulRenewalResponse(final Response response) throws IOException {
    validateRenewalResponse(response, 200, true, null, null);
  }

  private static void validateRenewalResponse(final Response response,
                                              final int      expectedStatusCode,
                                              final boolean  expectedResult,
                                              final String   expectedMessage,
                                              final TokenResource.ErrorCode expectedCode) throws IOException {
    validateLifecycleResponse(response, "renewed", expectedStatusCode, expectedResult, expectedMessage, expectedCode);
  }

  private static void validateLifecycleResponse(final Response response,
                                                final String   resultField,
                                                final int      expectedStatusCode,
                                                final boolean  expectedResult,
                                                final String   expectedMessage,
                                                final TokenResource.ErrorCode expectedCode) throws IOException {
    assertEquals(expectedStatusCode, response.getStatus());
    assertTrue(response.hasEntity());
    String responseContent = (String) response.getEntity();
    assertNotNull(responseContent);
    assertFalse(responseContent.isEmpty());
    Map<String, Object> json = parseJSONResponse(responseContent);
    boolean result = Boolean.parseBoolean((String) json.get(resultField));
    assertEquals(expectedResult, result);
    assertEquals(expectedMessage, json.get("error"));
    if (expectedCode != null) {
      assertEquals(expectedCode.toInt(), json.get("code"));
    }
  }

  private static void validateSuccessfulRevocationResponse(final Response response) throws IOException {
    validateRevocationResponse(response, 200, true, null, null);
  }

  private static void validateRevocationResponse(final Response response,
                                                 final int      expectedStatusCode,
                                                 final boolean  expectedResult,
                                                 final String   expectedMessage,
                                                 final TokenResource.ErrorCode expectedCode) throws IOException {
    validateLifecycleResponse(response, "revoked", expectedStatusCode, expectedResult, expectedMessage, expectedCode);
  }

  private static void validateSuccessfulSetEnabledFlagResponse(final Response response, final boolean enable) throws IOException {
    validateSetEnabledFlagResponse(response, 200, true, null, null);
    final Map<String, Object> json = parseJSONResponse((String) response.getEntity());
    assertEquals(String.valueOf(enable), json.get("isEnabled"));
  }

  private static void validateSetEnabledFlagResponse(final Response response,
                                                     final int      expectedStatusCode,
                                                     final boolean  expectedResult,
                                                     final String   expectedMessage,
                                                     final TokenResource.ErrorCode expectedCode) throws IOException {
    validateLifecycleResponse(response, "setEnabledFlag", expectedStatusCode, expectedResult, expectedMessage, expectedCode);
  }


  private String getTagValue(String token, String tagName) {
    final Map<String, String> tokenMap = JsonUtils.getMapFromJsonString(token);
    return tokenMap == null ? null : tokenMap.get(tagName);
  }

  /**
   * Create a Subject for testing.
   *
   * @param username The user identifier
   *
   * @return A Subject
   */
  private Subject createTestSubjectWithProvenance(final String username, final String provenance) {
    final Subject s = createTestSubject(username);
    s.getPrincipals().add(new TokenProvenancePrincipal(provenance));
    return s;
  }

  private static Response doGetAs(final TokenResource tr, final Subject caller) {
    return Subject.doAs(caller, (PrivilegedAction<Response>) tr::doGet);
  }

  private Subject createTestSubject(final String username, final String... groups) {
    Subject s = new Subject();

    Set<Principal> principals = s.getPrincipals();
    principals.add(new PrimaryPrincipal(username));
    if (groups != null) {
      for (String group : groups) {
        principals.add(new GroupPrincipal(group));
      }
    }

    return s;
  }

  private static Map<String, Object> parseJSONResponse(final String response) throws IOException {
    return (new ObjectMapper()).readValue(response, new TypeReference<Map<String, Object>>(){});
  }


  private static class TestTokenStateService implements TokenStateService {

    private Map<String, Long> expirationData = new HashMap<>();
    private Map<String, Long> issueTimes = new HashMap<>();
    private Map<String, Long> maxLifetimes = new HashMap<>();
    private final Map<String, TokenMetadata> tokenMetadata = new ConcurrentHashMap<>();

    long getIssueTime(final String token) {
      return issueTimes.get(token);
    }

    long getMaxLifetime(final String token) {
      return maxLifetimes.get(token);
    }

    @Override
    public long getTokenIssueTime(String tokenId) throws UnknownTokenException {
      return issueTimes.getOrDefault(tokenId, 0L);
    }

    @Override
    public void addToken(JWTToken token, long issueTime) {
      addToken(TokenUtils.getTokenId(token), issueTime, token.getExpiresDate().getTime());
    }

    @Override
    public long getDefaultRenewInterval() {
      return 250;
    }

    @Override
    public long getDefaultMaxLifetimeDuration() {
      return 500;
    }

    @Override
    public void addToken(String tokenId, long issueTime, long expiration) {
      addToken(tokenId, issueTime, expiration, getDefaultMaxLifetimeDuration());
    }

    @Override
    public void addToken(String tokenId, long issueTime, long expiration, long maxLifetimeDuration) {
      issueTimes.put(tokenId, issueTime);
      expirationData.put(tokenId, expiration);
      maxLifetimes.put(tokenId, issueTime + maxLifetimeDuration);
    }

    @Override
    public boolean isExpired(JWTToken token) {
      try {
        return getTokenExpiration(token) <= System.currentTimeMillis();
      } catch (UnknownTokenException e) {
      }
      return false;
    }

    @Override
    public void revokeToken(JWTToken token) {
      revokeToken(TokenUtils.getTokenId(token));
    }

    @Override
    public void revokeToken(String tokenId) {
      issueTimes.remove(tokenId);
      expirationData.remove(tokenId);
      maxLifetimes.remove(tokenId);
      tokenMetadata.remove(tokenId);
    }

    @Override
    public long renewToken(JWTToken token) {
      return renewToken(TokenUtils.getTokenId(token));
    }

    @Override
    public long renewToken(String tokenId) {
      return renewToken(tokenId, 0L);
    }

    @Override
    public long renewToken(JWTToken token, long renewInterval) {
      return renewToken(TokenUtils.getTokenId(token), renewInterval);
    }

    @Override
    public long renewToken(String tokenId, long renewInterval) {
      return 0;
    }

    @Override
    public long getTokenExpiration(JWT token) throws UnknownTokenException {
      return getTokenExpiration(TokenUtils.getTokenId(token));
    }

    @Override
    public long getTokenExpiration(String tokenId) {
      return expirationData.getOrDefault(tokenId, 0L);
    }

    @Override
    public long getTokenExpiration(String tokenId, boolean validate) throws UnknownTokenException {
      return 0;
    }

    @Override
    public void addMetadata(String tokenId, TokenMetadata metadata) {
      tokenMetadata.put(tokenId, metadata);
    }

    @Override
    public TokenMetadata getTokenMetadata(String tokenId) throws UnknownTokenException {
      return tokenMetadata.get(tokenId);
    }

    @Override
    public Collection<KnoxToken> getAllTokens() {
      return fetchTokens(null, false);
    }

    @Override
    public Collection<KnoxToken> getTokens(String userName) {
      return fetchTokens(userName, false);
    }

    @Override
    public Collection<KnoxToken> getDoAsTokens(String createdBy) {
      return fetchTokens(createdBy, true);
    }

    private Collection<KnoxToken> fetchTokens(String userName, boolean createdBy) {
      final Collection<KnoxToken> tokens = new TreeSet<>();
      final Predicate<Map.Entry<String, TokenMetadata>> filterPredicate;
      if (userName == null) {
        filterPredicate = entry -> true;
      } else {
        if (createdBy) {
          filterPredicate = entry -> userName.equals(entry.getValue().getCreatedBy());
        } else {
          filterPredicate = entry -> userName.equals(entry.getValue().getUserName());
        }
      }
      tokenMetadata.entrySet().stream().filter(filterPredicate).forEach(metadata -> {
        String tokenId = metadata.getKey();
        try {
          tokens.add(new KnoxToken(tokenId, getTokenIssueTime(tokenId), getTokenExpiration(tokenId), getMaxLifetime(tokenId), metadata.getValue()));
        } catch (UnknownTokenException e) {
          // NOP
        }
      });
      return tokens;
    }

    @Override
    public void init(GatewayConfig config, Map<String, String> options) throws ServiceLifecycleException {
    }

    @Override
    public void start() throws ServiceLifecycleException {
    }

    @Override
    public void stop() throws ServiceLifecycleException {
    }
  }

  private static class PersistentTestTokenStateService extends TestTokenStateService implements PersistentTokenStateService {
  }

  /**
   * Persistent token state service that mirrors the KNOX_TOKENS.token_id primary-key guarantee:
   * a second {@code addToken} for an id already present throws {@link TokenAlreadyExistsException},
   * exactly as {@code JDBCTokenStateService} translates a unique-constraint violation.
   */
  private static class DuplicateRejectingTokenStateService extends PersistentTestTokenStateService {
    private final Set<String> knownTokenIds = ConcurrentHashMap.newKeySet();

    @Override
    public void addToken(String tokenId, long issueTime, long expiration, long maxLifetimeDuration) {
      if (!knownTokenIds.add(tokenId)) {
        throw new TokenAlreadyExistsException("A token with id " + tokenId + " already exists");
      }
      super.addToken(tokenId, issueTime, expiration, maxLifetimeDuration);
    }
  }

  private static class TestJWTokenAuthority implements JWTokenAuthority {

    private RSAPublicKey publicKey;
    private RSAPrivateKey privateKey;

    TestJWTokenAuthority(RSAPublicKey publicKey, RSAPrivateKey privateKey) {
      this.publicKey = publicKey;
      this.privateKey = privateKey;
    }

    @Override
    public boolean verifyToken(JWT token) {
      JWSVerifier verifier = new RSASSAVerifier(publicKey);
      return token.verify(verifier);
    }

    @Override
    public JWT issueToken(JWTokenAttributes jwtAttributes) {
      String[] claimArray = new String[6];
      claimArray[0] = "KNOXSSO";
      claimArray[1] = jwtAttributes.getUserName();
      claimArray[2] = null;
      if (jwtAttributes.getExpires() == -1) {
        claimArray[3] = null;
      } else {
        claimArray[3] = String.valueOf(jwtAttributes.getExpires());
      }
      claimArray[4] = "E0LDZulQ0XE_otJ5aoQtQu-RnXv8hU-M9U4dD7vDioA";
      claimArray[5] = jwtAttributes.getJku();

      jwtAttributes.setKid("E0LDZulQ0XE_otJ5aoQtQu-RnXv8hU-M9U4dD7vDioA");
      JWT token = new JWTToken(jwtAttributes);
      JWSSigner signer = new RSASSASigner(privateKey);
      token.sign(signer);

      return token;
    }


    @Override
    public boolean verifyToken(JWT token, RSAPublicKey publicKey) {
      JWSVerifier verifier = new RSASSAVerifier(publicKey);
      return token.verify(verifier);
    }

    @Override
    public boolean verifyToken(JWT token, String jwksurl, String algorithm, JOSEObjectTypeVerifier<SecurityContext> typeVerifier) {
     return false;
    }

    @Override
    public boolean verifyToken(JWT token, Set<URI> jwksurls, String algorithm, JOSEObjectTypeVerifier<SecurityContext> typeVerifier) throws TokenServiceException {
      return false;
    }
  }

  /**
   * Helper method to setup test configuration for delegated auth tests.
   */
  private Map<String, String> createDelegatedAuthContextExpectations(boolean enableDelegatedAuth, boolean enableImpersonation) {
    final Map<String, String> contextExpectations = new HashMap<>();
    contextExpectations.put("knox.token.audiences", "recipient1,recipient2");
    contextExpectations.put("knox.token.ttl", "60000");
    if (enableImpersonation) {
      contextExpectations.put(ContextAttributes.IMPERSONATION_ENABLED_ATTRIBUTE, "true");
    }
    if (enableDelegatedAuth) {
      contextExpectations.put("knox.token.enable.delegated.auth", "true");
    }
    return contextExpectations;
  }

  /**
   * Helper method to create a Subject with optional impersonation.
   */
  private Subject createSubjectWithOptionalImpersonation(String primaryUser, String impersonatedUser) {
    final Subject subject = new Subject();
    subject.getPrincipals().add(new PrimaryPrincipal(primaryUser));
    if (impersonatedUser != null && !primaryUser.equals(impersonatedUser)) {
      subject.getPrincipals().add(new ImpersonatedPrincipal(impersonatedUser));
    }
    return subject;
  }

  /**
   * Helper method to get a token with the given subject context.
   */
  @SuppressForbidden
  private JWTToken getTokenWithSubject(Subject subject) throws Exception {
    TokenResource tr = new TokenResource();
    tr.request = request;
    tr.context = context;
    tr.init();

    Response retResponse = Subject.doAs(
        subject,
        (PrivilegedAction<Response>) tr::doGet);

    assertEquals(200, retResponse.getStatus());

    String retString = retResponse.getEntity().toString();
    String accessToken = getTagValue(retString, "access_token");
    assertNotNull(accessToken);

    return new JWTToken(accessToken);
  }

  /**
   * Test RFC 8693 Token Exchange delegated authentication with 'act' claim.
   * When delegated auth is enabled and impersonation is occurring, the token should include
   * an 'act' claim with the actor (primary principal) identity.
   */
  @Test
  @SuppressForbidden
  public void testDelegatedAuthWithActClaim() throws Exception {
    final String primaryUser = "admin";
    final String impersonatedUser = "alice";

    configureCommonExpectations(createDelegatedAuthContextExpectations(true, true), true);
    Subject subject = createSubjectWithOptionalImpersonation(primaryUser, impersonatedUser);
    JWTToken parsedToken = getTokenWithSubject(subject);

    // Verify the subject is the impersonated user
    assertEquals(impersonatedUser, parsedToken.getSubject());

    // Verify the 'act' claim is present and contains the actor (primary user)
    Object actClaim = parsedToken.getClaimAsObject(JWTToken.ACT_CLAIM);
    assertNotNull("RFC 8693 'act' claim should be present when delegated auth is enabled", actClaim);

    // The 'act' claim should be a Map containing a "sub" field with the actor's identity
    assertTrue("'act' claim should be a Map", actClaim instanceof Map);
    @SuppressWarnings("unchecked")
    Map<String, Object> actClaimMap = (Map<String, Object>) actClaim;
    assertEquals("'act' claim should contain the actor's subject", primaryUser, actClaimMap.get("sub"));

    EasyMock.verify(request, context);
  }

  /**
   * Test that 'act' claim is NOT added when delegated auth is disabled.
   */
  @Test
  @SuppressForbidden
  public void testNoActClaimWhenDelegatedAuthDisabled() throws Exception {
    final String primaryUser = "admin";
    final String impersonatedUser = "alice";

    configureCommonExpectations(createDelegatedAuthContextExpectations(false, true), true);
    Subject subject = createSubjectWithOptionalImpersonation(primaryUser, impersonatedUser);
    JWTToken parsedToken = getTokenWithSubject(subject);

    // Verify the subject is the impersonated user
    assertEquals(impersonatedUser, parsedToken.getSubject());

    // Verify the 'act' claim is NOT present when delegated auth is disabled
    Object actClaim = parsedToken.getClaimAsObject(JWTToken.ACT_CLAIM);
    assertNull("'act' claim should NOT be present when delegated auth is disabled", actClaim);

    EasyMock.verify(request, context);
  }

  /**
   * Test that 'act' claim is NOT added when there is no impersonation.
   */
  @Test
  @SuppressForbidden
  public void testNoActClaimWithoutImpersonation() throws Exception {
    final String user = "alice";

    configureCommonExpectations(createDelegatedAuthContextExpectations(true, false), true);
    Subject subject = createSubjectWithOptionalImpersonation(user, null);
    JWTToken parsedToken = getTokenWithSubject(subject);

    // Verify the subject
    assertEquals(user, parsedToken.getSubject());

    // Verify the 'act' claim is NOT present when there's no impersonation
    Object actClaim = parsedToken.getClaimAsObject(JWTToken.ACT_CLAIM);
    assertNull("'act' claim should NOT be present when there is no impersonation", actClaim);

    EasyMock.verify(request, context);
  }

  /**
   * KNOX-3458: A delegation exchange whose resulting actor chain would stay within the (default)
   * maximum depth is minted normally. With the default bound of 3 an existing 2-actor chain plus the
   * new actor lands exactly on the limit.
   */
  @Test
  @SuppressForbidden
  public void testActClaimAtMaxChainDepthAllowed() throws Exception {
    configureCommonExpectations(createDelegatedAuthContextExpectations(true, true), true);
    final Subject subject = createSubjectWithChainAndImpersonation("admin", "alice", 2);
    final JWTToken parsedToken = getTokenWithSubject(subject);

    assertEquals("alice", parsedToken.getSubject());
    assertEquals("Resulting chain should sit exactly on the default maximum of 3",
        3, TokenUtils.extractActorChain(parsedToken).size());

    EasyMock.verify(request, context);
  }

  /**
   * KNOX-3458: A delegation exchange whose resulting actor chain would exceed the (default) maximum
   * depth is rejected before minting. With the default bound of 3 an existing 3-actor chain plus the
   * new actor would be 4.
   */
  @Test
  @SuppressForbidden
  public void testExchangeRejectedWhenChainDepthExceeded() throws Exception {
    configureCommonExpectations(createDelegatedAuthContextExpectations(true, true), true);
    final Subject subject = createSubjectWithChainAndImpersonation("admin", "alice", 3);
    final Response response = getRawTokenResponse(subject);

    assertEquals(400, response.getStatus());
    final String entity = response.getEntity().toString();
    assertTrue("Error body should explain the depth violation, but was: " + entity,
        entity.contains("would exceed the configured maximum"));
    // The rejection must conform to the RFC 8693 (§2.2.2 -> RFC 6749 §5.2) error format:
    // {"error": "invalid_request", "error_description": ...}.
    assertTrue("Error body should carry the RFC 8693 invalid_request error code, but was: " + entity,
        entity.contains("invalid_request"));
    assertTrue("Error body should carry an error_description, but was: " + entity,
        entity.contains("error_description"));

    EasyMock.verify(request, context);
  }

  /**
   * KNOX-3458: The maximum chain depth is configurable via delegation.max.actor.chain.depth. With the
   * bound set to 3, an existing 3-actor chain plus the new actor (resulting depth 4) is rejected.
   */
  @Test
  @SuppressForbidden
  public void testConfiguredMaxChainDepthIsEnforced() throws Exception {
    final Map<String, String> contextExpectations = createDelegatedAuthContextExpectations(true, true);
    contextExpectations.put(TokenResource.DELEGATION_MAX_ACTOR_CHAIN_DEPTH, "3");
    configureCommonExpectations(contextExpectations, true);

    final Subject subject = createSubjectWithChainAndImpersonation("admin", "alice", 3);
    final Response response = getRawTokenResponse(subject);

    assertEquals(400, response.getStatus());
    assertTrue(response.getEntity().toString().contains("would exceed the configured maximum"));

    EasyMock.verify(request, context);
  }

  /**
   * KNOX-3458: A configured value that is not a positive integer is ignored and the default maximum
   * (3) is enforced instead - proving the fallback is the default bound, not an unlimited chain: an
   * existing 10-actor chain (resulting depth 11) is still rejected.
   */
  @Test
  @SuppressForbidden
  public void testInvalidMaxChainDepthFallsBackToDefault() throws Exception {
    final Map<String, String> contextExpectations = createDelegatedAuthContextExpectations(true, true);
    contextExpectations.put(TokenResource.DELEGATION_MAX_ACTOR_CHAIN_DEPTH, "not-a-number");
    configureCommonExpectations(contextExpectations, true);

    final Subject subject = createSubjectWithChainAndImpersonation("admin", "alice", 10);
    final Response response = getRawTokenResponse(subject);

    assertEquals(400, response.getStatus());

    EasyMock.verify(request, context);
  }

  /**
   * Helper: build a Subject carrying an existing actor chain of the given size plus an impersonation,
   * so that minting adds one more actor on top of that chain.
   */
  private Subject createSubjectWithChainAndImpersonation(String primaryUser, String impersonatedUser, int existingChainSize) {
    final Subject subject = createSubjectWithOptionalImpersonation(primaryUser, impersonatedUser);
    if (existingChainSize > 0) {
      final List<Map<String, Object>> chain = new ArrayList<>();
      for (int i = 0; i < existingChainSize; i++) {
        final Map<String, Object> actor = new LinkedHashMap<>();
        actor.put("sub", "prior-actor-" + i);
        chain.add(actor);
      }
      subject.getPrincipals().add(new ActorChainPrincipalImpl(chain));
    }
    return subject;
  }

  /**
   * Helper: issue a token with the given subject context and return the raw Response without asserting
   * success, so error (rejection) paths can be inspected.
   */
  @SuppressForbidden
  private Response getRawTokenResponse(Subject subject) throws Exception {
    final TokenResource tr = new TokenResource();
    tr.request = request;
    tr.context = context;
    tr.init();
    return Subject.doAs(subject, (PrivilegedAction<Response>) tr::doGet);
  }

  /**
   * KNOX-3403: On a NON-server-managed topology, an impersonated request (traditional doAs or RFC 8693
   * token exchange, where the actor is the primary principal and the subject is the impersonated one)
   * must still issue a token whose {@code sub} is the impersonated subject. Previously buildUserContext
   * only applied the impersonated identity when {@code tokenStateService != null}, so on a non-managed
   * topology the {@code sub} incorrectly fell back to the primary principal (the actor).
   */
  @Test
  @SuppressForbidden
  public void testImpersonatedTokenSubjectOnNonServerManagedTopology() throws Exception {
    final String primaryUser = "admin";      // primary principal (authenticated caller / actor)
    final String impersonatedUser = "bob";  // impersonated subject (distinct from USER_NAME)

    // No serverManagedTssEnabled argument -> token state service is absent (non-server-managed).
    configureCommonExpectations(createDelegatedAuthContextExpectations(true, true));
    Subject subject = createSubjectWithOptionalImpersonation(primaryUser, impersonatedUser);
    JWTToken parsedToken = getTokenWithSubject(subject);

    // The token subject must be the impersonated user, not the primary.
    assertEquals("Non-server-managed impersonated token must use the impersonated subject as sub",
            impersonatedUser, parsedToken.getSubject());

    // The 'act' claim still records the primary user (delegated auth enabled).
    Object actClaim = parsedToken.getClaimAsObject(JWTToken.ACT_CLAIM);
    assertNotNull("RFC 8693 'act' claim should be present", actClaim);
    assertTrue("'act' claim should be a Map", actClaim instanceof Map);
    @SuppressWarnings("unchecked")
    Map<String, Object> actClaimMap = (Map<String, Object>) actClaim;
    assertEquals("'act' claim should contain the primary user's subject", primaryUser, actClaimMap.get("sub"));

    EasyMock.verify(request, context);
  }

  /**
   * KNOX-3403: sanity check that decoupling the impersonated-sub from server-managed does not change
   * the non-impersonating case - the token {@code sub} remains the authenticated (primary) user on a
   * non-server-managed topology.
   */
  @Test
  @SuppressForbidden
  public void testNonImpersonatedTokenSubjectOnNonServerManagedTopology() throws Exception {
    configureCommonExpectations(createDelegatedAuthContextExpectations(true, false));
    Subject subject = createSubjectWithOptionalImpersonation(USER_NAME, null);
    JWTToken parsedToken = getTokenWithSubject(subject);

    assertEquals(USER_NAME, parsedToken.getSubject());
    assertNull("'act' claim should NOT be present without impersonation", parsedToken.getClaimAsObject(JWTToken.ACT_CLAIM));

    EasyMock.verify(request, context);
  }
}
