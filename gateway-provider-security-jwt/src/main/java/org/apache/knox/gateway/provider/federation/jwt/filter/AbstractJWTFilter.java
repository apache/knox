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
package org.apache.knox.gateway.provider.federation.jwt.filter;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.security.Principal;
import java.security.PrivilegedActionException;
import java.security.PrivilegedExceptionAction;
import java.security.interfaces.RSAPublicKey;
import java.text.ParseException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import javax.security.auth.Subject;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.FilterConfig;
import jakarta.servlet.ServletContext;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import com.nimbusds.jose.proc.DefaultJOSEObjectTypeVerifier;
import com.nimbusds.jose.proc.JOSEObjectTypeVerifier;
import com.nimbusds.jose.proc.SecurityContext;
import org.apache.commons.codec.binary.Base64;
import org.apache.commons.lang3.StringUtils;
import org.apache.knox.gateway.audit.api.Action;
import org.apache.knox.gateway.audit.api.ActionOutcome;
import org.apache.knox.gateway.audit.api.AuditContext;
import org.apache.knox.gateway.audit.api.AuditService;
import org.apache.knox.gateway.audit.api.AuditServiceFactory;
import org.apache.knox.gateway.audit.api.Auditor;
import org.apache.knox.gateway.audit.api.ResourceType;
import org.apache.knox.gateway.audit.log4j.audit.AuditConstants;
import org.apache.knox.gateway.config.GatewayConfig;
import org.apache.knox.gateway.filter.AbstractGatewayFilter;
import org.apache.knox.gateway.i18n.messages.MessagesFactory;
import org.apache.knox.gateway.provider.federation.jwt.JWTMessages;
import org.apache.knox.gateway.security.ActorChainPrincipalImpl;
import org.apache.knox.gateway.security.AuthTokenCredential;
import org.apache.knox.gateway.security.CommonTokenConstants;
import org.apache.knox.gateway.security.PrimaryPrincipal;
import org.apache.knox.gateway.security.SubjectUtils;
import org.apache.knox.gateway.security.TokenIdPrincipal;
import org.apache.knox.gateway.security.TokenProvenancePrincipal;
import org.apache.knox.gateway.services.GatewayServices;
import org.apache.knox.gateway.services.ServiceLifecycleException;
import org.apache.knox.gateway.services.ServiceType;
import org.apache.knox.gateway.services.knoxidf.trustedoidcissuer.IssuerJwksTrust;
import org.apache.knox.gateway.services.security.AliasService;
import org.apache.knox.gateway.services.security.AliasServiceException;
import org.apache.knox.gateway.services.security.token.JWTokenAuthority;
import org.apache.knox.gateway.services.security.token.TokenMetadata;
import org.apache.knox.gateway.services.security.token.TokenServiceException;
import org.apache.knox.gateway.services.security.token.TokenStateService;
import org.apache.knox.gateway.services.security.token.TokenUtils;
import org.apache.knox.gateway.services.security.token.UnknownTokenException;
import org.apache.knox.gateway.services.security.token.impl.JWT;
import org.apache.knox.gateway.services.security.token.impl.JWTToken;
import org.apache.knox.gateway.services.security.token.impl.TokenMAC;

import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSHeader;
import org.apache.knox.gateway.util.Tokens;

public abstract class AbstractJWTFilter implements Filter {

  public static final String TOKEN_STATE_SERVICE_DISABLED_ERROR = "Error in token provider config: passcode use with knox.token.exp.server-managed set to false.";

  /**
   * If specified, this configuration property refers to a value which the issuer of a received
   * token must match. Otherwise, the default value "KNOXSSO" is used
   */
  public static final String JWT_EXPECTED_ISSUER = "jwt.expected.issuer";
  public static final String JWT_DEFAULT_ISSUER = "KNOXSSO";

  public static final String TOKEN_PREFIX = "Token ";
  public static final String DISABLED_POSTFIX = " is disabled";
  public static final String IDLE_TIMEOUT_POSTFIX = " exceeded idle timeout";
  public static final String UNTRUSTED_ISSUER_PREFIX = "Token issuer '";
  public static final String UNTRUSTED_ISSUER_POSTFIX = "' is not trusted";

  /**
   * Topology provider param (default false). When true, a JWT presented in a <em>cookie</em> whose
   * Knox token id has no server-managed state is validated against its own {@code exp} claim
   * instead of being rejected.
   */
  public static final String ALLOW_UNKNOWN_COOKIE_TOKEN_STATE = "knox.token.allow.unknown.cookie.state";

  /**
   * If specified, this configuration property refers to the signature algorithm which a received
   * token must match. Otherwise, the default value "RS256" is used
   */
  public static final String JWT_EXPECTED_SIGALG = "jwt.expected.sigalg";
  public static final String JWT_DEFAULT_SIGALG = "RS256";

  public static final String JWT_INSTANCE_KEY_FALLBACK = "jwt.instance.key.fallback";
  public static final boolean JWT_INSTANCE_KEY_FALLBACK_DEFAULT = false;

  static JWTMessages log = MessagesFactory.get( JWTMessages.class );

  private static AuditService auditService = AuditServiceFactory.getAuditService();
  private static Auditor auditor = auditService.getAuditor(
      AuditConstants.DEFAULT_AUDITOR_NAME, AuditConstants.KNOX_SERVICE_NAME,
      AuditConstants.KNOX_COMPONENT_NAME );

  protected List<String> audiences;
  protected JWTokenAuthority authority;
  protected RSAPublicKey publicKey;
  protected SignatureVerificationCache signatureVerificationCache;
  private List<String> expectedIssuers;
  private String expectedSigAlg;
  protected String expectedPrincipalClaim;
  protected Set<URI> jwksUrls = new LinkedHashSet<>();
  private JOSEObjectTypeVerifier<SecurityContext> typeVerifier;

  private TokenStateService tokenStateService;
  private TokenMAC tokenMAC;
  private boolean allowUnknownCookieTokenState;
  protected long idleTimeoutSeconds = -1;
  protected String topologyName;
  protected boolean isJwtInstanceKeyFallback = JWT_INSTANCE_KEY_FALLBACK_DEFAULT;

  @Override
  public abstract void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
      throws IOException, ServletException;

  /**
   *
   */
  public AbstractJWTFilter() {
    super();
  }

  @Override
  public void init( FilterConfig filterConfig ) throws ServletException {
    ServletContext context = filterConfig.getServletContext();
    if (context != null) {
      GatewayServices services = (GatewayServices) context.getAttribute(GatewayServices.GATEWAY_SERVICES_ATTRIBUTE);
      if (services != null) {
        authority = services.getService(ServiceType.TOKEN_SERVICE);
        if (TokenUtils.isServerManagedTokenStateEnabled(filterConfig)) {
          tokenStateService = services.getService(ServiceType.TOKEN_STATE_SERVICE);
          try {
            final GatewayConfig config = (GatewayConfig) context.getAttribute(GatewayConfig.GATEWAY_CONFIG_ATTRIBUTE);
            final AliasService aliasService =  services.getService(ServiceType.ALIAS_SERVICE);
            tokenMAC = new TokenMAC(config.getKnoxTokenHashAlgorithm(), aliasService.getPasswordFromAliasForGateway(TokenMAC.KNOX_TOKEN_HASH_KEY_ALIAS_NAME));
          } catch (ServiceLifecycleException | AliasServiceException e) {
            throw new ServletException("Error while initializing Knox token MAC generator", e);
          }
        }
      }
    }

    allowUnknownCookieTokenState =
        Boolean.parseBoolean(filterConfig.getInitParameter(ALLOW_UNKNOWN_COOKIE_TOKEN_STATE));

    // Setup the verified tokens cache
    topologyName = context != null ? (String) context.getAttribute(GatewayServices.GATEWAY_CLUSTER_ATTRIBUTE) : null;
    signatureVerificationCache = SignatureVerificationCache.getInstance(topologyName, filterConfig);

    String fallbackConfig = filterConfig.getInitParameter(JWT_INSTANCE_KEY_FALLBACK);
    isJwtInstanceKeyFallback = fallbackConfig != null ? Boolean.parseBoolean(fallbackConfig) : JWT_INSTANCE_KEY_FALLBACK_DEFAULT;
  }

  protected void configureExpectedParameters(FilterConfig filterConfig) {
    String expectedIssuersParam = filterConfig.getInitParameter(JWT_EXPECTED_ISSUER);
    if (expectedIssuersParam == null) {
      expectedIssuersParam = JWT_DEFAULT_ISSUER;
    }
    expectedIssuers = parseToListOfStrings(expectedIssuersParam);

    expectedSigAlg = filterConfig.getInitParameter(JWT_EXPECTED_SIGALG);
    if(StringUtils.isBlank(expectedSigAlg)) {
      expectedSigAlg = JWT_DEFAULT_SIGALG;
    }
  }

  /**
   * Helper function to extract a List<String> from a comma separated
   * String param.
   * @param commaSeparatedList string to parse into a List<String>
   */
  protected List<String> parseToListOfStrings(final String commaSeparatedList) {
    return Arrays.stream(
                    commaSeparatedList.split(","))
            .map(String::trim)
            .collect(Collectors.toList());
  }

  protected List<String> parseExpectedAudiences(String expectedAudiences) {
    List<String> audList = null;
    // setup the list of valid audiences for token validation
    if (expectedAudiences != null && !expectedAudiences.isEmpty()) {
      // parse into the list
      String[] audArray = expectedAudiences.split(",");
      audList = new ArrayList<>();
      for (String a : audArray) {
        audList.add(a.trim());
      }
    }
    return audList;
  }

  /**
   * @param configuredJwksUrls configured JWKS URLs in the form of http(s)://url:port/contxt/.wellknown, http(s)://url2:port/contxt/.wellknown
   */
  protected Set<URI> parseJwksUrlsFromConfig(final String configuredJwksUrls) {
    final Set<URI> jwksUrls = new HashSet<>();
    if (configuredJwksUrls != null) {
      Arrays.stream(configuredJwksUrls.split(","))
              .map(String::trim)
              .collect(Collectors.toSet())
              .forEach(jwksUrl -> {
                try {
                  jwksUrls.add(new URI(jwksUrl));
                } catch (URISyntaxException e) {
                  /* Not valid JWKS url, log and move on */
                  log.invalidJwksUrl(jwksUrl);
                }
              });
    }
    return jwksUrls;
  }

  protected void setJwsTypeVerifier(final FilterConfig filterConfig, final String configName) {
    final Set<JOSEObjectType> allowedJwsTypes = new HashSet<>();
    final String allowedTypes = filterConfig.getInitParameter(configName);
    if (allowedTypes != null) {
      Stream.of(allowedTypes.trim().split(",")).forEach(allowedType -> allowedJwsTypes.add(new JOSEObjectType(allowedType.trim())));
    } else {
      allowedJwsTypes.add(JOSEObjectType.JWT);
    }
    typeVerifier = new DefaultJOSEObjectTypeVerifier<>(allowedJwsTypes);
  }

  protected boolean tokenIsStillValid(final JWT jwtToken) throws UnknownTokenException {
    /* Called via non-cookie paths (subclasses) making it strict so we fail validation if server state is not found */
    return isWithinExpiry(jwtToken, getServerManagedStateExpiration(TokenUtils.getTokenId(jwtToken)), false);
  }

  protected boolean tokenIsStillValid(final String tokenId) throws UnknownTokenException {
    final Date expires = getServerManagedStateExpiration(tokenId);
    return expires == null || new Date().before(expires);
  }

  /**
   * Decide whether a token is still within its lifetime, given the server-managed expiration already
   * looked up for it (may be null) and the token's own {@code exp} claim as the fallback.
   *
   * @param stateExpiration the server-managed expiration, or null when the state service has no
   *     expiry for this token (no state service, no knox.id, no expiry recorded, or -- when
   *     {@code stateAbsentTolerated} is true -- no state record at all).
   * @param stateAbsentTolerated true only when the caller observed that no server-managed state
   *     record exists for this token and the {@link #ALLOW_UNKNOWN_COOKIE_TOKEN_STATE} opt-in
   *     excused it. In that case the token's own {@code exp} claim is the <em>only</em> bound on its
   *     lifetime, so it must have one, as a cookie with neither a state record nor an exp claim would
   *     never expire and (state being absent) could never be revoked, so it is rejected.
   */
  private boolean isWithinExpiry(final JWT jwtToken, Date stateExpiration, final boolean stateAbsentTolerated) {
    Date expires = stateExpiration;
    if (expires == null) {
      // No server-managed expiry, the lifecycle is tied to the token's own exp claim.
      expires = jwtToken.getExpiresDate();
      if (expires == null && stateAbsentTolerated) {
        log.toleratedCookieTokenHasNoExpiry(Tokens.getTokenIDDisplayText(TokenUtils.getTokenId(jwtToken)),
            ALLOW_UNKNOWN_COOKIE_TOKEN_STATE);
        return false;
      }
    }
    return expires == null || new Date().before(expires);
  }

  /**
   * The server-managed expiration for a token, or null when no token state found,
   * a token with no knox.id (an externally issued token on the token-exchange path), or a state record that
   * records no expiry. A token the state service has never heard of raises
   * {@link UnknownTokenException}; the caller decides whether to tolerate that.
   */
  private Date getServerManagedStateExpiration(final String tokenId) throws UnknownTokenException {
    if (tokenStateService != null && tokenId != null && !tokenId.isEmpty()) {
      final long value = tokenStateService.getTokenExpiration(tokenId);
      if (value > 0) {
        return new Date(value);
      }
    }
    return null;
  }

  /**
   * Look up server-managed metadata for a token, without tolerating the absence of token state.
   *
   * <p>Returns {@code null} when there is no token state service, or when {@code tokenId} is
   * null/empty. Server-managed metadata is keyed by the Knox token id (the {@code knox.id}
   * claim); an externally-issued token accepted on the token-exchange path (e.g. a Kubernetes
   * ServiceAccount projected token from a registered OIDC issuer) has none. Passing its null id
   * to the state service would raise {@link IllegalArgumentException} (surfacing as a 500) or
   * {@link UnknownTokenException} (a spurious 401), rather than simply resolving to no metadata.
   */
  private TokenMetadata getTokenMetadata(final String tokenId) throws UnknownTokenException {
    return getTokenMetadata(tokenId, false);
  }

  /**
   * @return true when the server-managed metadata of the given token marks it as OAuth client
   *     credentials issued by the CLIENTID service; false when it is any other token (e.g. an API key)
   *     or there is no server-managed state for it
   */
  protected boolean isClientIdToken(final String tokenId) throws UnknownTokenException {
    final TokenMetadata metadata = getTokenMetadata(tokenId);
    return metadata != null && metadata.isClientId();
  }

  /**
   * @param stateAbsentTolerated true only when the expiration lookup for this same token already
   *     established that <em>no</em> server-managed record exists and the opt-in excused it. The
   *     metadata record lives in its own
   *     table, written by a separate call, so the expiration lookup can succeed while this one
   *     raises; such a token demonstrably HAS server-managed state and must keep its
   *     enabled/disabled gate, which is why the opt-in alone is not sufficient here.
   *
   *     <p>Null metadata is the "no server-managed state" case throughout validation:
   *     {@link #isTokenEnabled} and {@link #isIdleTimeoutLimitNotExceeded} both pass and
   *     {@link #markLastUsedAt} is a no-op. So a tolerated cookie is <em>not</em> subject to
   *     idle-timeout enforcement, and cannot be disabled through server-managed metadata. It also
   *     cannot be revoked: revocation deletes the state record, which is indistinguishable from
   *     never having had one. For a cookie minted by a remote Knox instance -- the case this
   *     opt-in exists for -- the verifying gateway never held revocable state for it anyway.
   */
  private TokenMetadata getTokenMetadata(final String tokenId, final boolean stateAbsentTolerated)
      throws UnknownTokenException {
    if (tokenStateService == null || tokenId == null || tokenId.isEmpty()) {
      return null;
    }
    try {
      return tokenStateService.getTokenMetadata(tokenId);
    } catch (UnknownTokenException e) {
      if (!stateAbsentTolerated) {
        throw e;
      }
      // The expiration lookup already logged the tolerated absence for this token.
      return null;
    }
  }

  /**
   * Validate whether any of the accepted audience claims is present in the
   * issued token claims list for audience. This method is here for backwards compatibility
   * with external code. To customize audience validation logic, use a RequestAudienceValidator.
   *
   * @param jwtToken
   *          the JWT token where the allowed audiences will be found
   * @return true if an expected audience is present, otherwise false
   */
  @Deprecated
  protected boolean validateAudiences(final JWT jwtToken) {
    return matchesConfiguredAudiences(jwtToken, audiences);
  }

  /**
   * Validate whether any of the accepted audience claims is present in the
   * issued token claims list for audience.
   *
   * @param jwtToken
   *          the JWT token where the audiences to verify will be found
   * @param configuredAudiences
   *          the configured list of acceptable audiences, or null if any
   *          audience is acceptable
   * @return true if an expected audience is present, otherwise false
   */
  public static boolean matchesConfiguredAudiences(final JWT jwtToken, final List<String> configuredAudiences) {
    boolean valid = false;

    String[] tokenAudienceList = jwtToken.getAudienceClaims();
    // if there were no expected audiences configured then just
    // consider any audience acceptable
    if (configuredAudiences == null) {
      valid = true;
    } else {
      // if any of the configured audiences is found then consider it
      // acceptable
      if (tokenAudienceList != null) {
        for (String aud : tokenAudienceList) {
          if (configuredAudiences.contains(aud)) {
            log.jwtAudienceValidated();
            valid = true;
            break;
          }
        }
      } else if (configuredAudiences.contains("NONE")) {
        log.jwtAudienceValidated();
        valid = true;
      }
    }
    return valid;
  }

  /**
   * Determine whether a given string of characters, presumably a token from the
   * wire in a request is a JWT token. This will allow us to distibguish between a
   * JWT and a passcode token when provided as an Authorization Bearer token.
   * @param token - string to determine whether it is a token
   * @return - boolean indicating whether it is a JWT or not
   */
  public boolean isJWT(String token) {
    // Check basic structure
    String[] parts = token.split("\\.");
    if (parts.length != 3) {
      return false;
    }

    try {
      // Attempt to decode the header
      String header = new String(Base64.decodeBase64(parts[0]), UTF_8);

      // Check for JWT-specific fields in the header - algorithm should be sufficient
      return header.contains("\"alg\"");
    } catch (IllegalArgumentException e) {
      // Not Base64Url encoded
      return false;
    }
  }

  protected void continueWithEstablishedSecurityContext(final Subject subject,
                                                        final HttpServletRequest request,
                                                        final HttpServletResponse response,
                                                        final FilterChain chain) throws IOException, ServletException {
    AuditContext context = auditService.getContext();
    if (context != null) {
      context.setUsername( SubjectUtils.getPrimaryPrincipalName(subject) );
      auditService.attachContext(context);
      String sourceUri = (String)request.getAttribute( AbstractGatewayFilter.SOURCE_REQUEST_CONTEXT_URL_ATTRIBUTE_NAME );
      if (sourceUri != null) {
        final String actorChain = SubjectUtils.renderActorChain(SubjectUtils.getActorChainPrincipal(subject));
        if (actorChain.isEmpty()) {
          auditor.audit( Action.AUTHENTICATION , sourceUri, ResourceType.URI, ActionOutcome.SUCCESS );
        } else {
          auditor.audit( Action.AUTHENTICATION , sourceUri, ResourceType.URI, ActionOutcome.SUCCESS,
              DelegatedRequestAuditing.field("act_chain", actorChain) + DelegatedRequestAuditing.destinationFields(request) );
        }
      }
    }

    try {
      Subject.doAs(
        subject,
        new PrivilegedExceptionAction<Object>() {
          @Override
          public Object run() throws Exception {
            chain.doFilter(request, response);
            return null;
          }
        }
        );
    }
    catch (PrivilegedActionException e) {
      Throwable t = e.getCause();
      if (t instanceof IOException) {
        throw (IOException) t;
      }
      else if (t instanceof ServletException) {
        throw (ServletException) t;
      }
      else {
        throw new ServletException(t);
      }
    }
  }

  public Subject createSubjectFromToken(final String token) throws ParseException, UnknownTokenException {
    return createSubjectFromToken(new JWTToken(token));
  }

  /**
   * Builds a Subject for a validated JWT <em>without</em> capturing the token for downstream
   * forwarding. This is the safe default, and it is what grant-flow artifacts must use: a
   * {@code refresh_token}, a {@code client_assertion} or an RFC 8693 {@code subject_token} is
   * presented in order to mint a new token, not as the credential the caller authenticated this
   * request with, so KNOX-AUTH-SERVICE must never echo it downstream.
   *
   * @see #createSubjectFromCallerToken(JWT)
   */
  protected Subject createSubjectFromToken(final JWT token) throws UnknownTokenException {
    return createSubjectFromToken(token, null);
  }

  /**
   * Builds a Subject for a validated JWT that the caller presented as this request's own
   * credential, an {@code Authorization: Bearer}/{@code Basic} JWT, the configured token query
   * parameter, or a KnoxSSO cookie. The serialized token is carried on the Subject as an
   * {@link org.apache.knox.gateway.security.AuthTokenCredential} so that KNOX-AUTH-SERVICE can
   * forward it downstream when the operator opts in via
   * {@code preauth.auth.header.auth.token.name}.
   *
   * @see #createSubjectFromToken(JWT)
   */
  protected Subject createSubjectFromCallerToken(final JWT token) throws UnknownTokenException {
    return createSubjectFromToken(token, token.toString());
  }

  /**
   * The single point at which a validated JWT becomes a Subject, and therefore the method to
   * override to decorate that Subject: both {@link #createSubjectFromToken(JWT)} and
   * {@link #createSubjectFromCallerToken(JWT)} delegate here, so an override sees the caller's own
   * credential and a grant-flow artifact alike, told apart by {@code serializedToken}.
   *
   * @param token the validated JWT
   * @param serializedToken the token's serialized form when it is the credential the caller
   *        authenticated this request with and may therefore be forwarded downstream, or
   *        {@code null} when it must not be captured
   * @return the Subject for the authenticated request
   * @throws UnknownTokenException if the token's state cannot be resolved
   */
  protected Subject createSubjectFromToken(final JWT token, final String serializedToken) throws UnknownTokenException {
    String principal = token.getSubject();
    String claimvalue = null;
    if (expectedPrincipalClaim != null) {
      claimvalue = token.getClaim(expectedPrincipalClaim);
    }
    // Extract actor chain from the JWT token if present (RFC 8693)
    List<Map<String, Object>> actorChain = TokenUtils.extractActorChain(token);
    // Extract the token provenance (origin issuer) stamped by an RFC 8693 exchange, if present
    final String provenance = token.getClaim(CommonTokenConstants.TOKEN_EXCHANGE_PROVENANCE_CLAIM);
    // The newly constructed Sets check whether this Subject has been set read-only
    // before permitting subsequent modifications. The newly created Sets also prevent
    // illegal modifications by ensuring that callers have sufficient permissions.
    //
    // To modify the Principals Set, the caller must have AuthPermission("modifyPrincipals").
    // To modify the public credential Set, the caller must have AuthPermission("modifyPublicCredentials").
    // To modify the private credential Set, the caller must have AuthPermission("modifyPrivateCredentials").
    return createSubjectFromTokenData(principal, claimvalue, null, actorChain, serializedToken, provenance);
  }

  public Subject createSubjectFromTokenIdentifier(final String tokenId) throws UnknownTokenException {
    TokenMetadata metadata = getTokenMetadata(tokenId);
    if (metadata != null) {
      // using tokenID and passcode as CLIENT_ID and CLIENT_SECRET will
      // result in a metadata item called "type". If the value is set
      // to CLIENT_ID then it will be assumed to be a CLIENT_ID and we
      // will use the token id as the username. Since we don't know the
      // token id until it is created, the username is always the same
      // in the record. Using the token id makes it a unique username for
      // audit and the like.
      // However, in case of service-to-service communications, it might
      // be useful to return the actual userName during the token exchange
      // step in the client credentials flow (this is controlled by the thirdPartyApp)
      // flag that was (or wasn't) submitted while the client credentials were created
      final String userName = (metadata.isClientId() && metadata.isThirdPartyApp()) ? tokenId : metadata.getUserName();
      final String clientId = (metadata.isClientId() && !metadata.isThirdPartyApp()) ? tokenId : null;
      return createSubjectFromTokenData(userName, null, clientId);
    }
    return null;
  }

  @SuppressWarnings("rawtypes")
  protected Subject createSubjectFromTokenData(final String principal, final String expectedPrincipalClaimValue) {
    return createSubjectFromTokenData(principal, expectedPrincipalClaimValue, null, null);
  }

  @SuppressWarnings("rawtypes")
  protected Subject createSubjectFromTokenData(final String principal, final String expectedPrincipalClaimValue, final String tokenId) {
    return createSubjectFromTokenData(principal, expectedPrincipalClaimValue, tokenId, null);
  }

  @SuppressWarnings("rawtypes")
  protected Subject createSubjectFromTokenData(final String principal,
                                               final String expectedPrincipalClaimValue,
                                               final String tokenId,
                                               final List<Map<String, Object>> actorChain) {
    return createSubjectFromTokenData(principal, expectedPrincipalClaimValue, tokenId, actorChain, null, null);
  }

  /**
   * Create a Subject from the data of a validated token.
   *
   * @param principal                    the token's subject
   * @param expectedPrincipalClaimValue  the value of the configured principal claim, if any
   * @param tokenId                      the token's id, if any
   * @param actorChain                   the RFC 8693 delegation actor chain, if any
   * @param serializedToken              the serialized JWT to carry in the subject's private
   *                                     credentials so that it can be forwarded downstream,
   *                                     or null when there is no JWT behind this identity
   *                                     (for example a passcode token)
   * @param provenance                   the origin issuer stamped by an RFC 8693 exchange
   *                                     ({@code knox_token_provenance}), or null when absent
   * @return a read-only Subject representing the authenticated caller
   */
  @SuppressWarnings("rawtypes")
  protected Subject createSubjectFromTokenData(final String principal,
                                               final String expectedPrincipalClaimValue,
                                               final String tokenId,
                                               final List<Map<String, Object>> actorChain,
                                               final String serializedToken,
                                               final String provenance) {
    String claimValue =
              (expectedPrincipalClaimValue != null) ? expectedPrincipalClaimValue.toLowerCase(Locale.ROOT) : null;

    HashSet emptySet = new HashSet();
    Set<Principal> principals = new HashSet<>();
    Principal p = new PrimaryPrincipal(claimValue != null ? claimValue : principal);
    principals.add(p);
    if (tokenId != null) {
      principals.add(new TokenIdPrincipal(tokenId));
    }

    // Add ActorChainPrincipal if an actor chain is present (RFC 8693 token exchange)
    if (actorChain != null && !actorChain.isEmpty()) {
      principals.add(new ActorChainPrincipalImpl(actorChain));
    }

    // Add TokenProvenancePrincipal when the token carries an exchange origin issuer (RFC 8693)
    if (provenance != null && !provenance.isEmpty()) {
      principals.add(new TokenProvenancePrincipal(provenance));
    }

    // The newly constructed Sets check whether this Subject has been set read-only
    // before permitting subsequent modifications. The newly created Sets also prevent
    // illegal modifications by ensuring that callers have sufficient permissions.
    //
    // To modify the Principals Set, the caller must have AuthPermission("modifyPrincipals").
    // To modify the public credential Set, the caller must have AuthPermission("modifyPublicCredentials").
    // To modify the private credential Set, the caller must have AuthPermission("modifyPrivateCredentials").
    // The caller's token is carried as a private credential rather than a principal: it is a
    // credential, not an identity, and must never be picked up as a user name by
    // SubjectUtils.getPrimaryPrincipalName. The Subject is read-only, so this has to be handed
    // to the constructor, it cannot be added afterwards. Note this must be a set of its own:
    // emptySet is shared with the public credentials argument and must stay empty.
    Set<Object> privateCredentials = new HashSet<>();
    if (serializedToken != null) {
      privateCredentials.add(new AuthTokenCredential(serializedToken));
    }

    return new Subject(true, principals, emptySet, privateCredentials);
  }


  protected boolean validateToken(final HttpServletRequest request, final HttpServletResponse response,
      final FilterChain chain, final JWT token)
      throws IOException, ServletException {
    return validateToken(request, response, chain, token, false);
  }

  /**
   * @param cookieAuth true when {@code token} was presented in a cookie rather than in the
   *     {@code Authorization} header. Only a cookie may be exempted from a missing server-managed
   *     token state record, and only when {@link #ALLOW_UNKNOWN_COOKIE_TOKEN_STATE} is enabled.
   */
  protected boolean validateToken(final HttpServletRequest request, final HttpServletResponse response,
      final FilterChain chain, final JWT token, final boolean cookieAuth)
      throws IOException, ServletException {
    return validateToken(request, response, chain, token,
        (req, tok, configuredAudiences) -> AudienceValidationResult.of(matchesConfiguredAudiences(tok, configuredAudiences)),
        cookieAuth);
  }

  protected boolean validateToken(final HttpServletRequest request, final HttpServletResponse response,
      final FilterChain chain, final JWT token, final RequestAudienceValidator requestAudienceValidator)
      throws IOException, ServletException {
    return validateToken(request, response, chain, token, requestAudienceValidator, false);
  }

  /**
   * @param cookieAuth true when {@code token} was presented in a cookie rather than in the
   *     {@code Authorization} header. Only a cookie may be exempted from a missing server-managed
   *     token state record, and only when {@link #ALLOW_UNKNOWN_COOKIE_TOKEN_STATE} is enabled.
   */
  protected boolean validateToken(final HttpServletRequest request, final HttpServletResponse response,
      final FilterChain chain, final JWT token, final RequestAudienceValidator requestAudienceValidator,
      final boolean cookieAuth)
      throws IOException, ServletException {
    final String tokenId = TokenUtils.getTokenId(token);
    final String displayableTokenId = Tokens.getTokenIDDisplayText(tokenId);
    final String displayableToken = Tokens.getTokenDisplayText(token.toString());
    if (expectedIssuers.contains(token.getIssuer())) {
      // Issuer in the static trusted list: full validation using the provider-configured
      // PEM/JWKS/instance-key chain. An empty set signals "use verifyTokenSignature()".
      return doFullTokenValidation(request, response, token, tokenId,
          displayableToken, displayableTokenId, RegisteredIssuerJwks.EMPTY, requestAudienceValidator, cookieAuth);
    }
    // For issuers not in the static list, subclasses may resolve JWKS for a runtime-registered issuer.
    // An empty result means "not applicable for this request" and the token is rejected.
    // All other validation checks (expiry, audiences, nbf, token state) run identically to the static path.
    final RegisteredIssuerJwks registeredIssuerJwks = resolveRegisteredIssuerJwks(token.getIssuer(), request);
    if (!registeredIssuerJwks.uris().isEmpty()) {
      return doFullTokenValidation(request, response, token, tokenId,
          displayableToken, displayableTokenId, registeredIssuerJwks, requestAudienceValidator, cookieAuth);
    }
    // The issuer is read before the signature is verified, so it is attacker-controlled.
    final String displayableIssuer = TokenUtils.getIssuerDisplayText(token.getIssuer());
    log.rejectedTokenWithUnexpectedIssuer(displayableToken, displayableTokenId, displayableIssuer);
    rejectToken(request, response, token, HttpServletResponse.SC_UNAUTHORIZED,
        UNTRUSTED_ISSUER_PREFIX + displayableIssuer + UNTRUSTED_ISSUER_POSTFIX, "untrusted_issuer", token.getIssuer());
    return false;
  }

  /**
   * Extension point for subclasses to resolve JWKS for an issuer that is registered at runtime
   * (e.g., in {@code TrustedOidcIssuerService}) but is not in the static
   * {@code jwt.expected.issuer} topology parameter.
   *
   * <p>Return semantics:
   * <ul>
   *   <li>Non-empty URI set — caller runs full token validation using only these JWKS for signature
   *       verification; the provider-configured PEM/JWKS/instance-key chain is not consulted. The
   *       JWKS are fetched trusting only the issuer's CA bundle if one is given, or the default
   *       truststore otherwise.</li>
   *   <li>Empty URI set ({@link RegisteredIssuerJwks#EMPTY}) — not applicable for this request;
   *       caller rejects with 401.</li>
   * </ul>
   *
   * <p>The default implementation always returns {@link RegisteredIssuerJwks#EMPTY}. Subclasses that
   * support a runtime issuer registry should override this method, applying any request-context
   * checks themselves, and return a non-empty URI set only when the issuer is found in the registry
   * and its JWKS URI has been successfully resolved.
   */
  protected RegisteredIssuerJwks resolveRegisteredIssuerJwks(String issuer, HttpServletRequest request) {
    return RegisteredIssuerJwks.EMPTY;
  }

  /**
   * The JWKS URIs resolved for a runtime-registered issuer, and the TLS trust to fetch them with.
   *
   * @param uris the issuer's JWKS URIs
   * @param jwksTrust the trust of the issuer's CA bundle, or null if the default truststore applies
   */
  protected record RegisteredIssuerJwks(Set<URI> uris, IssuerJwksTrust jwksTrust) {
    public static final RegisteredIssuerJwks EMPTY = new RegisteredIssuerJwks(Set.of(), null);

    public RegisteredIssuerJwks {
      uris = Set.copyOf(uris);
    }
  }

  /**
   * Runs the full token validation sequence (expiry, audiences, nbf, token state, signature)
   * used by both the static-issuer path and the registered-issuer path.
   *
   * @param registeredIssuerJwks if its URI set is non-empty, the signature is verified exclusively
   *     against these JWKS URIs (resolved for the issuer from the runtime registry); if empty,
   *     {@link #verifyTokenSignature(JWT)} is used instead (provider-configured PEM / JWKS /
   *     instance-key chain).
   * @param cookieAuth true when the token was presented in a cookie; see
   *     {@link #ALLOW_UNKNOWN_COOKIE_TOKEN_STATE}.
   */
  private boolean doFullTokenValidation(final HttpServletRequest request, final HttpServletResponse response,
      final JWT token, final String tokenId, final String displayableToken,
      final String displayableTokenId, final RegisteredIssuerJwks registeredIssuerJwks,
      final RequestAudienceValidator requestAudienceValidator, final boolean cookieAuth)
      throws IOException, ServletException {
    try {
      // A missing server-managed state record is tolerated only for a cookie, and only when the
      // provider opted in. Resolve it once per request: whether the record was genuinely absent is
      // also what decides the metadata lookup below, and a second round trip would be both wasteful
      // and racy.
      final boolean tolerateUnknownState = cookieAuth && allowUnknownCookieTokenState;
      Date stateExpiration;
      boolean stateAbsentTolerated = false;
      try {
        stateExpiration = getServerManagedStateExpiration(tokenId);
      } catch (UnknownTokenException e) {
        if (!tolerateUnknownState) {
          // The outer handler turns this into a 401, but logs only the generic
          // "unable to verify token expiration". Record the actual reason and the remedy here.
          log.unknownTokenStateRejected(displayableTokenId, ALLOW_UNKNOWN_COOKIE_TOKEN_STATE);
          throw e;
        }
        log.unknownCookieTokenStateTolerated(displayableTokenId, ALLOW_UNKNOWN_COOKIE_TOKEN_STATE);
        stateExpiration = null;
        stateAbsentTolerated = true;
      }
      if (isWithinExpiry(token, stateExpiration, stateAbsentTolerated)) {
        final AudienceValidationResult audienceValidationResult = validateAudience(request, token, requestAudienceValidator);
        if (audienceValidationResult.isValid()) {
          Date nbf = token.getNotBeforeDate();
          if (nbf == null || new Date().after(nbf)) {
            final TokenMetadata tokenMetadata = getTokenMetadata(tokenId, stateAbsentTolerated);
            if (isTokenEnabled(tokenMetadata)) {
              if (isIdleTimeoutLimitNotExceeded(tokenMetadata)) {
                final boolean sigOk = registeredIssuerJwks.uris().isEmpty()
                    ? verifyTokenSignature(token)
                    : verifyTokenSignatureWithJwks(token, registeredIssuerJwks);
                if (sigOk) {
                  markLastUsedAt(tokenId, tokenMetadata);
                  return true;
                } else {
                  log.failedToVerifyTokenSignature(displayableToken, displayableTokenId);
                  rejectToken(request, response, token, HttpServletResponse.SC_UNAUTHORIZED, null,
                      "signature_invalid", null);
                }
              } else {
                log.idleTimoutExceeded(token.getSubject(), displayableTokenId, idleTimeoutSeconds);
                rejectToken(request, response, token, HttpServletResponse.SC_UNAUTHORIZED,
                    TOKEN_PREFIX + displayableTokenId + IDLE_TIMEOUT_POSTFIX, "idle_timeout_exceeded", null);
              }
            } else {
              log.disabledToken(displayableTokenId);
              rejectToken(request, response, token, HttpServletResponse.SC_UNAUTHORIZED,
                  TOKEN_PREFIX + displayableTokenId + DISABLED_POSTFIX, "token_disabled", null);
            }
          } else {
            log.notBeforeCheckFailed();
            rejectToken(request, response, token, HttpServletResponse.SC_BAD_REQUEST,
                "Bad request: the NotBefore check failed", "not_before", null);
          }
        } else {
          // The reason can carry request header values and unverified claims, so it is sanitized.
          if (audienceValidationResult.message() != null) {
            log.failedToValidateAudience(displayableToken, displayableTokenId,
                DelegatedRequestAuditing.displayText(audienceValidationResult.message()));
          } else {
            log.failedToValidateAudience(displayableToken, displayableTokenId);
          }
          rejectToken(request, response, token, HttpServletResponse.SC_BAD_REQUEST,
              "Bad request: missing required token audience", "audience_invalid", audienceValidationResult.message());
        }
      } else {
        log.tokenHasExpired(displayableToken, displayableTokenId);
        // Explicitly evict the record of this token's signature verification (if present).
        // There is no value in keeping this record for expired tokens, and explicitly removing them
        // may prevent records for other valid tokens from being prematurely evicted from the cache.
        removeSignatureVerificationRecord(token.toString());
        rejectToken(request, response, token, HttpServletResponse.SC_UNAUTHORIZED, "Token has expired",
            "token_expired", null);
      }
    } catch (UnknownTokenException e) {
      log.unableToVerifyExpiration(e);
      rejectToken(request, response, token, HttpServletResponse.SC_UNAUTHORIZED, e.getMessage(),
          "token_state_unknown", e.getMessage());
    }
    return false;
  }

  private void rejectToken(final HttpServletRequest request, final HttpServletResponse response, final JWT token,
      final int status, final String error, final String auditReason, final String auditDetail) throws IOException {
    DelegatedRequestAuditing.rejected(request, token, auditReason, auditDetail);
    handleValidationError(request, response, status, error);
  }

  /**
   * Runs the configured {@link RequestAudienceValidator} and shields the caller from a
   * misbehaving implementation throwing out of {@code validate()}; such a failure is treated
   * as a rejected audience rather than propagating and failing the request some other way.
   */
  private AudienceValidationResult validateAudience(final HttpServletRequest request, final JWT token,
      final RequestAudienceValidator requestAudienceValidator) {
    try {
      return requestAudienceValidator.validate(request, token, audiences);
    } catch (final RuntimeException e) {
      return new AudienceValidationResult(false, "RequestAudienceValidator threw an exception: " + e.getMessage());
    }
  }

  /**
   * Verifies the token's signature against the given registered issuer JWKS URIs, fetched with the
   * issuer's TLS trust. Uses the filter's configured signature algorithm.
   */
  private boolean verifyTokenSignatureWithJwks(final JWT token, final RegisteredIssuerJwks registeredIssuerJwks) {
    final String serializedJWT = token.toString();
    if (hasSignatureBeenVerified(serializedJWT)) {
      return true;
    }
    try {
      // Tokens reaching this path have already been established (by the caller) to belong to a
      // dynamically registered, trusted OIDC issuer during an actual RFC 8693 token-exchange call.
      // Such issuers (e.g. Kubernetes) may omit the "typ" JOSE header, so a dedicated, permissive
      // verifier is used here instead of the filter-wide this.typeVerifier field.
      final JOSEObjectTypeVerifier<SecurityContext> registeredIssuerTypeVerifier =
              new DefaultJOSEObjectTypeVerifier<>(new HashSet<>(Arrays.asList(JOSEObjectType.JWT, null)));
      final boolean verified = authority.verifyToken(token, registeredIssuerJwks.uris(), expectedSigAlg,
          registeredIssuerTypeVerifier, registeredIssuerJwks.jwksTrust());
      if (verified) {
        recordSignatureVerification(serializedJWT);
      }
      return verified;
    } catch (TokenServiceException e) {
      log.unableToVerifyToken(e);
      return false;
    }
  }

  private boolean isTokenEnabled(TokenMetadata tokenMetadata) throws UnknownTokenException {
    return tokenMetadata == null ? true : tokenMetadata.isEnabled();
  }

  private boolean isIdleTimeoutLimitNotExceeded(TokenMetadata tokenMetadata) throws UnknownTokenException {
    if (idleTimeoutSeconds > 0) {
      final Instant lastUsedAt = tokenMetadata == null ? null : tokenMetadata.getLastUsedAt();
      final Instant idleTimeoutLimit = lastUsedAt == null ? null : lastUsedAt.plusSeconds(idleTimeoutSeconds);
      return idleTimeoutLimit == null ? true : (tokenMetadata.isKnoxSsoCookie() && idleTimeoutLimit.isAfter(Instant.now()));
    }
    return true; // no idle timeout is configured -> ignore idleness check
  }

  private void markLastUsedAt(String tokenId, TokenMetadata tokenMetadata) throws UnknownTokenException {
    if (tokenMetadata != null && tokenMetadata.isKnoxSsoCookie()) {
      // to avoid updating every single metadata value, we create a new token metadata
      // instance only with the updated "LAST_USED_AT" information
      final TokenMetadata updatedTokenMetadata = new TokenMetadata();
      updatedTokenMetadata.useTokenNow();
      tokenStateService.addMetadata(tokenId, updatedTokenMetadata);
    }
  }

  protected boolean validateToken(final HttpServletRequest request,
                                  final HttpServletResponse response,
                                  final FilterChain chain,
                                  final String tokenId,
                                  final String passcode)
          throws IOException, ServletException {

    final String displayableTokenId = tokenId == null ? "N/A" : Tokens.getTokenIDDisplayText(tokenId);
    if (tokenStateService != null) {
      try {
        if (tokenId != null) {
          if (tokenIsStillValid(tokenId)) {
            final TokenMetadata tokenMetadata = getTokenMetadata(tokenId);
            if (isTokenEnabled(tokenMetadata)) {
              if (isIdleTimeoutLimitNotExceeded(tokenMetadata)) {
                if (hasSignatureBeenVerified(passcodeVerificationCacheKey(tokenId, passcode)) || validatePasscode(tokenId, passcode)) {
                  markLastUsedAt(tokenId, tokenMetadata);
                  return true;
                } else {
                  log.wrongPasscodeToken(tokenId);
                  handleValidationError(request, response, HttpServletResponse.SC_UNAUTHORIZED, "Invalid passcode");
                }
              } else {
                // tokenMetadata at this point cannot be null (see isIdleTimeoutLimitNotExceeded(...))
                log.idleTimoutExceeded(tokenMetadata.getUserName(), displayableTokenId, idleTimeoutSeconds);
                handleValidationError(request, response, HttpServletResponse.SC_UNAUTHORIZED, "Token " + displayableTokenId + " exceeded idle timeout");
              }
            } else {
              log.disabledToken(displayableTokenId);
              handleValidationError(request, response, HttpServletResponse.SC_UNAUTHORIZED, "Token " + displayableTokenId + " is disabled");
            }
          } else {
            log.tokenHasExpired(displayableTokenId);
            // Explicitly evict the record of this token's signature verification (if present).
            // There is no value in keeping this record for expired tokens, and explicitly removing them may prevent
            // records for other valid tokens from being prematurely evicted from the cache.
            removeSignatureVerificationRecord(passcodeVerificationCacheKey(tokenId, passcode));
            handleValidationError(request, response, HttpServletResponse.SC_UNAUTHORIZED, "Token has expired");
          }
        } else {
          log.missingTokenPasscode();
          handleValidationError(request, response, HttpServletResponse.SC_BAD_REQUEST, "Bad request: missing token passcode.");
        }
      } catch (UnknownTokenException e) {
        log.unableToVerifyExpiration(e);
        handleValidationError(request, response, HttpServletResponse.SC_UNAUTHORIZED, e.getMessage());
      }
    } else {
      log.unableToVerifyPasscodeToken(displayableTokenId);
      handleValidationError(request, response, HttpServletResponse.SC_UNAUTHORIZED, TOKEN_STATE_SERVICE_DISABLED_ERROR);
    }

    return false;
  }

  private boolean validatePasscode(String tokenId, String passcode) throws UnknownTokenException {
    final long issueTime = tokenStateService.getTokenIssueTime(tokenId);
    final TokenMetadata tokenMetadata = getTokenMetadata(tokenId);
    final String userName = tokenMetadata == null ? "" : tokenMetadata.getUserName();
    final byte[] storedPasscode = tokenMetadata == null ? null : tokenMetadata.getPasscode().getBytes(UTF_8);
    final boolean validPasscode = Arrays.equals(tokenMAC.hash(tokenId, issueTime, userName, passcode).getBytes(UTF_8), storedPasscode);
    if (validPasscode) {
      recordSignatureVerification(passcodeVerificationCacheKey(tokenId, passcode));
    }
    return validPasscode;
  }

  protected boolean verifyTokenSignature(final JWT token) {
    boolean verified;

    final String serializedJWT = token.toString();

    // Check if the token has already been verified
    verified = hasSignatureBeenVerified(serializedJWT);

    // If it has not yet been verified, then perform the verification now
    if (!verified) {
      try {
        boolean attemptedPEMVerification  = false;
        boolean attemptedJWKSVerification = false;

        if (publicKey != null) {
          attemptedPEMVerification = true;
          verified = authority.verifyToken(token, publicKey);
          log.pemVerificationResultMessage(verified);
        }

        if (!verified && jwksUrls != null && !jwksUrls.isEmpty()) {
          attemptedJWKSVerification = true;
          verified = authority.verifyToken(token, jwksUrls, expectedSigAlg, typeVerifier);
          log.jwksVerificationResultMessage(verified);
        }

        if(!verified && ((!attemptedPEMVerification && !attemptedJWKSVerification) || isJwtInstanceKeyFallback)) {
          verified = authority.verifyToken(token);
          log.signingKeyVerificationResultMessage(verified);
        }
      } catch (TokenServiceException e) {
        log.unableToVerifyToken(e);
      }

      // Check received signature algorithm if expectation is configured
      if (verified && expectedSigAlg != null) {
        try {
          final String receivedSigAlg = JWSHeader.parse(token.getHeader()).getAlgorithm().getName();
          if (!receivedSigAlg.equals(expectedSigAlg)) {
            verified = false;
          }
        } catch (ParseException e) {
          log.unableToVerifyToken(e);
          verified = false;
        }
      }

      if (verified) { // If successful, record the verification for future reference
        recordSignatureVerification(serializedJWT);
      }
    }

    return verified;
  }

  /**
   * Determine if the specified JWT or Passcode token signature has previously been successfully verified.
   *
   * @param token A serialized JWT String or Passcode token.
   *
   * @return true, if the specified token has been previously verified; Otherwise, false.
   */
  protected boolean hasSignatureBeenVerified(final String token) {
    return signatureVerificationCache.hasSignatureBeenVerified(token);
  }

  /**
   * Record a successful JWT or Passcode token signature verification.
   *
   * @param token The serialized String for a JWT or Passcode token which has been successfully verified.
   */
  protected void recordSignatureVerification(final String token) {
    signatureVerificationCache.recordSignatureVerification(token);
  }

  /**
   * Explicitly evict the signature verification record for the specified JWT from the cache if it exists.
   *
   * @param token The serialized String for a JWT or Passcode token whose signature verification record should be evicted.
   */
  protected void removeSignatureVerificationRecord(final String token) {
    signatureVerificationCache.removeSignatureVerificationRecord(token);
  }

  protected abstract void handleValidationError(HttpServletRequest request, HttpServletResponse response, int status,
                                                String error) throws IOException;

  private String passcodeVerificationCacheKey(final String tokenId, final String passcode) {
    return tokenId + "::" + passcode;
  }
}
