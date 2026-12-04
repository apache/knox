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

import com.nimbusds.jose.JOSEObjectType;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.tuple.Pair;
import org.apache.knox.gateway.i18n.messages.MessagesFactory;
import org.apache.knox.gateway.provider.federation.jwt.JWTMessages;
import org.apache.knox.gateway.security.PrimaryPrincipal;
import org.apache.knox.gateway.services.security.token.UnknownTokenException;
import org.apache.knox.gateway.services.security.token.impl.JWT;
import org.apache.knox.gateway.services.security.token.impl.JWTToken;
import org.apache.knox.gateway.util.AuthFilterUtils;
import org.apache.knox.gateway.util.CertificateUtils;
import org.apache.knox.gateway.util.CookieUtils;
import org.apache.knox.gateway.util.Tokens;

import javax.security.auth.Subject;
import javax.servlet.FilterChain;
import javax.servlet.FilterConfig;
import javax.servlet.ServletException;
import javax.servlet.ServletRequest;
import javax.servlet.ServletResponse;
import javax.servlet.http.Cookie;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.text.ParseException;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.apache.knox.gateway.util.AuthFilterUtils.DEFAULT_AUTH_UNAUTHENTICATED_PATHS_PARAM;

public class JWTFederationFilter extends AbstractJWTFilter {

  private static final JWTMessages LOGGER = MessagesFactory.get( JWTMessages.class );
  /* A semicolon separated list of paths that need to bypass authentication */
  public static final String JWT_UNAUTHENTICATED_PATHS_PARAM = "jwt.unauthenticated.path.list";
  public static final String GRANT_TYPE = "grant_type";
  public static final String CLIENT_CREDENTIALS = "client_credentials";
  public static final String CLIENT_SECRET = "client_secret";
  public static final String CLIENT_ID = "client_id";
  public static final String MISMATCHING_CLIENT_ID_AND_CLIENT_SECRET = "Client credentials flow with mismatching client_id and client_secret";

  // Topology provider param (default false). An OAuth client secret issued by the CLIENTID service is
  // accepted only as a client_credentials grant credential, to be exchanged for an access token. While
  // off (the fail-safe default), presenting it directly as an access token (Bearer, or Basic with the
  // Passcode username) is rejected. Only an explicit "true" restores the old behavior of accepting it.
  public static final String ALLOW_CLIENT_SECRET_AS_ACCESS_TOKEN = "knox.token.allow.client.secret.as.access.token";

  public static final String CLIENT_SECRET_AS_ACCESS_TOKEN_ERROR =
      "A client secret is not an access token; exchange it for one using the client_credentials grant";

  public enum TokenType {
    JWT, Passcode;
  }

  public static final String KNOX_TOKEN_AUDIENCES = "knox.token.audiences";
  public static final String TOKEN_VERIFICATION_PEM = "knox.token.verification.pem";
  public static final String KNOX_TOKEN_QUERY_PARAM_NAME = "knox.token.query.param.name";
  public static final String TOKEN_PRINCIPAL_CLAIM = "knox.token.principal.claim";
  public static final String JWKS_URL = "knox.token.jwks.url";
  public static final String JWKS_URLS = "knox.token.jwks.urls";
  public static final String ALLOWED_JWS_TYPES = "knox.token.allowed.jws.types";
  public static final String BEARER   = "Bearer ";
  public static final String BASIC    = "Basic";
  public static final String TOKEN    = "Token";
  public static final String PASSCODE = "Passcode";

  //cookie verification support
  public static final String KNOX_TOKEN_USE_COOKIE = "knox.token.use.cookie";
  public static final String KNOX_TOKEN_COOKIE_NAME = "knox.token.cookie.name";
  private boolean useCookie; //defaults to false
  private String cookieName;

  private String paramName;
  private Set<String> unAuthenticatedPaths = new HashSet<>(20);
  private boolean allowClientSecretAsAccessToken;

  @Override
  public void init( FilterConfig filterConfig ) throws ServletException {
    super.init(filterConfig);

    // expected audiences or null
    String expectedAudiences = filterConfig.getInitParameter(KNOX_TOKEN_AUDIENCES);
    if (expectedAudiences != null) {
      audiences = parseExpectedAudiences(expectedAudiences);
    }

    // query param name for finding the provided knoxtoken
    String queryParamName = filterConfig.getInitParameter(KNOX_TOKEN_QUERY_PARAM_NAME);
    if (queryParamName != null) {
      paramName = queryParamName;
    }

    //  JWKSUrl
    String oidcjwksurl = filterConfig.getInitParameter(JWKS_URL);
    if (oidcjwksurl != null) {
      expectedJWKSUrls = parseJwksUrlsFromConfig(oidcjwksurl);
    }

    /* in case knox.token.jwks.urls property is defined use it */
    final String oidcjwksurls = filterConfig.getInitParameter(JWKS_URLS);
    if (oidcjwksurls != null) {
      expectedJWKSUrls.addAll(parseJwksUrlsFromConfig(oidcjwksurls));
    }

    allowedJwsTypes = new HashSet<>();
    final String allowedTypes = filterConfig.getInitParameter(ALLOWED_JWS_TYPES);
    if (allowedTypes != null) {
      Stream.of(allowedTypes.trim().split(",")).forEach(allowedType -> allowedJwsTypes.add(new JOSEObjectType(allowedType.trim())));
    } else {
      allowedJwsTypes.add(JOSEObjectType.JWT);
    }

    //cookie auth support
    final String useCookieParam = filterConfig.getInitParameter(KNOX_TOKEN_USE_COOKIE);
    useCookie = StringUtils.isBlank(useCookieParam) ? false : Boolean.parseBoolean(useCookieParam);

    final String cookieNameParam = filterConfig.getInitParameter(KNOX_TOKEN_COOKIE_NAME);
    cookieName = StringUtils.isBlank(cookieNameParam) ? SSOCookieFederationFilter.DEFAULT_SSO_COOKIE_NAME : cookieNameParam;

    // expected claim
    String oidcPrincipalclaim = filterConfig.getInitParameter(TOKEN_PRINCIPAL_CLAIM);
    if (oidcPrincipalclaim != null) {
      expectedPrincipalClaim = oidcPrincipalclaim;
    }

    // token verification pem
    String verificationPEM = filterConfig.getInitParameter(TOKEN_VERIFICATION_PEM);
    // setup the public key of the token issuer for verification
    if (verificationPEM != null) {
      publicKey = CertificateUtils.parseRSAPublicKey(verificationPEM);
    }

    final String unAuthPathString = filterConfig
        .getInitParameter(JWT_UNAUTHENTICATED_PATHS_PARAM);
    /* prepare a list of allowed unauthenticated paths */
    AuthFilterUtils.addUnauthPaths(unAuthenticatedPaths, unAuthPathString, DEFAULT_AUTH_UNAUTHENTICATED_PATHS_PARAM);

    allowClientSecretAsAccessToken = Boolean.parseBoolean(filterConfig.getInitParameter(ALLOW_CLIENT_SECRET_AS_ACCESS_TOKEN));

    configureExpectedParameters(filterConfig);
  }

  /**
   * Helper function to extract URLs from given string
   * in the form of https://url:port/contxt/.wellknown, https://url2:port/contxt/.wellknown
   * into expectedJWKSUrl URL set.
   * @param oidcjwksurls
   */
  private Set<URI> parseJwksUrlsFromConfig(final String oidcjwksurls) {
    final Set<URI> jwksUrlSet = new HashSet<>();
    final Set<String> jwksurls = Arrays.stream(
            oidcjwksurls.split(","))
            .map(String::trim)
            .collect(Collectors.toSet());

    for (final String jwksurl : jwksurls) {
        try {
          jwksUrlSet.add(new URI(jwksurl));
        } catch (URISyntaxException e) {
          /* Not valid JWKS url, log and move on */
          log.invalidJwksUrl(jwksurl);
        }
    }
    return jwksUrlSet;
  }

  @Override
  public void destroy() {
  }

  @Override
  public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
      throws IOException, ServletException {
    /* check for unauthenticated paths to bypass */
    if(AuthFilterUtils
        .doesRequestContainUnauthPath(unAuthenticatedPaths, request)) {
      continueWithAnonymousSubject(request, response, chain);
      return;
    }

    if (useCookie) {
      try {
        if (authenticateWithCookies((HttpServletRequest) request, (HttpServletResponse) response, chain)) {
          // if there was a valid cookie authentication was handled, there is no point in
          // going forward to check the JWT path in the header
          return;
        }
      } catch (NoValidCookiesException e) {
        log.missingValidCookie();
        handleValidationError((HttpServletRequest) request, (HttpServletResponse) response, HttpServletResponse.SC_UNAUTHORIZED,
            "There is no valid cookie found");
        return;
      }
    }

    WireToken wireToken = null;
    try {
      wireToken = parseWireToken(request);
    } catch (SecurityException e) {
      handleValidationError((HttpServletRequest) request, (HttpServletResponse) response, HttpServletResponse.SC_BAD_REQUEST, null);
      throw e;
    }

    if (wireToken != null && wireToken.getType() != null && wireToken.getValue() != null) {
      TokenType tokenType  = wireToken.getType();
      String    tokenValue = wireToken.getValue();

      if (TokenType.JWT.equals(tokenType)) {
        try {
          JWT token = new JWTToken(tokenValue);
          if (validateToken((HttpServletRequest) request, (HttpServletResponse) response, chain, token)) {
            Subject subject = createSubjectFromToken(token);
            continueWithEstablishedSecurityContext(subject, (HttpServletRequest) request, (HttpServletResponse) response, chain);
          }
        } catch (ParseException | UnknownTokenException ex) {
          ((HttpServletResponse) response).sendError(HttpServletResponse.SC_UNAUTHORIZED);
        }
      } else if (TokenType.Passcode.equals(tokenType)) {
        // Validate the token based on the server-managed metadata
        // The received token value must be a Base64 encoded value of Base64(tokenId)::Base64(rawPasscode)
        String tokenId = null;
        String passcode = null;
        try {
          final String[] base64DecodedTokenIdAndPasscode = decodeBase64(tokenValue).split("::");
          tokenId = decodeBase64(base64DecodedTokenIdAndPasscode[0]);
          passcode = decodeBase64(base64DecodedTokenIdAndPasscode[1]);
        } catch (Exception e) {
          log.failedToParsePasscodeToken(e);
          handleValidationError((HttpServletRequest) request, (HttpServletResponse) response, HttpServletResponse.SC_UNAUTHORIZED,
              "Error while parsing the received passcode token");
        }
        // Checked before validation: a client secret that is not accepted here is not worth verifying
        if (isClientSecretPresentedAsAccessToken(wireToken, tokenId)) {
          log.clientSecretRejectedAsAccessToken(Tokens.getTokenIDDisplayText(tokenId));
          handleValidationError((HttpServletRequest) request, (HttpServletResponse) response, HttpServletResponse.SC_UNAUTHORIZED,
              CLIENT_SECRET_AS_ACCESS_TOKEN_ERROR);
          return;
        }
        if (validateToken((HttpServletRequest) request, (HttpServletResponse) response, chain, tokenId, passcode)) {
          try {
            Subject subject = createSubjectFromTokenIdentifier(tokenId);
            continueWithEstablishedSecurityContext(subject, (HttpServletRequest) request, (HttpServletResponse) response, chain);
          } catch (UnknownTokenException e) {
            ((HttpServletResponse) response).sendError(HttpServletResponse.SC_UNAUTHORIZED);
          }
        }
      }
    } else {
      // no token provided in header
      log.missingTokenFromHeader(wireToken == null ? null : wireToken.asPair());
      ((HttpServletResponse) response).sendError(HttpServletResponse.SC_UNAUTHORIZED);
    }
  }

  /**
   * A CLIENTID client secret is a long-lived grant credential: it may only be exchanged for an access
   * token through the client_credentials grant, unless {@link #ALLOW_CLIENT_SECRET_AS_ACCESS_TOKEN} is set.
   * API keys share the passcode encoding but are meant to be presented directly, so they are not affected.
   */
  private boolean isClientSecretPresentedAsAccessToken(final WireToken wireToken, final String tokenId) {
    if (wireToken.isClientCredentialsGrant() || allowClientSecretAsAccessToken) {
      return false;
    }
    try {
      return isClientIdToken(tokenId);
    } catch (UnknownTokenException e) {
      // not a known token at all; validateToken rejects it with its usual error
      return false;
    }
  }

  /**
   * A token found on the request, and whether it was presented as the client secret of a
   * {@code client_credentials} grant (the {@code client_secret} body parameter). That grant is the
   * only way a CLIENTID client secret may be used, unless {@link #ALLOW_CLIENT_SECRET_AS_ACCESS_TOKEN} is set.
   */
  private static final class WireToken {
    private final TokenType type;
    private final String value;
    private final boolean clientCredentialsGrant;

    private WireToken(final TokenType type, final String value, final boolean clientCredentialsGrant) {
      this.type = type;
      this.value = value;
      this.clientCredentialsGrant = clientCredentialsGrant;
    }

    static WireToken of(final TokenType type, final String value) {
      return new WireToken(type, value, false);
    }

    static WireToken clientSecret(final String value) {
      return new WireToken(TokenType.Passcode, value, true);
    }

    TokenType getType() {
      return type;
    }

    String getValue() {
      return value;
    }

    boolean isClientCredentialsGrant() {
      return clientCredentialsGrant;
    }

    Pair<TokenType, String> asPair() {
      return Pair.of(type, value);
    }
  }

  private void validateClientID(HttpServletRequest request, String tokenValue) {
    final String clientID = request.getParameter(CLIENT_ID);
    String tokenId;
    try {
      final String[] base64DecodedTokenIdAndPasscode = decodeBase64(tokenValue).split("::");
      tokenId = decodeBase64(base64DecodedTokenIdAndPasscode[0]);
    } catch (Exception e) {
      throw new SecurityException("Error while parsing the received client secret", e);
    }
    // if there is no client_id then this is not a client credentials flow
    if (clientID != null && !tokenId.equals(clientID)) {
     throw new SecurityException(MISMATCHING_CLIENT_ID_AND_CLIENT_SECRET);
    }
  }

  private String decodeBase64(String toBeDecoded) {
    return new String(Base64.getDecoder().decode(toBeDecoded.getBytes(UTF_8)), UTF_8);
  }

  public Pair<TokenType, String> getWireToken(final ServletRequest request) throws IOException {
    final WireToken wireToken = parseWireToken(request);
    return wireToken == null ? null : wireToken.asPair();
  }

  private WireToken parseWireToken(final ServletRequest request) throws IOException {
      WireToken parsed = null;
      String token = null;
      final String header = ((HttpServletRequest)request).getHeader("Authorization");
      if (header != null) {
          if (header.startsWith(BEARER)) {
              // what follows the bearer designator should be the JWT token being used
              // to request or as an access token
              token = header.substring(BEARER.length());

              // if this appears to be a JWT token then attempt to use it as such
              // otherwise assume it is a passcode token
              if (isJWT(token)) {
                parsed = WireToken.of(TokenType.JWT, token);
              } else {
                parsed = WireToken.of(TokenType.Passcode, token);
              }
          } else if (header.toLowerCase(Locale.ROOT).startsWith(BASIC.toLowerCase(Locale.ROOT))) {
              // what follows the Basic designator should be the JWT token or the unique token ID being used
              // to request or as an access token
              parsed = parseFromHTTPBasicCredentials(header);
          }
      }

      if (parsed == null) {
        parsed = parseFromClientCredentialsFlow(request);
      }

      if (parsed == null) {
        token = request.getParameter(this.paramName);
        if (token != null) {
          parsed = WireToken.of(TokenType.JWT, token);
        }
      }

      return parsed;
    }

    private WireToken parseFromClientCredentialsFlow(ServletRequest request) throws IOException {
      /*
        POST /{tenant}/oauth2/v2.0/token HTTP/1.1
        Host: login.microsoftonline.com:443
        Content-Type: application/x-www-form-urlencoded

        client_id=535fb089-9ff3-47b6-9bfb-4f1264799865
        &scope=https%3A%2F%2Fgraph.microsoft.com%2F.default
        &client_secret=sampleCredentials
        &grant_type=client_credentials
       */

      final HttpServletRequest httpRequest = (HttpServletRequest) request;
      final boolean clientSecretPresentAsQueryString = httpRequest.getQueryString() != null && httpRequest.getQueryString().contains("client_secret=");
      if (clientSecretPresentAsQueryString) {
        throw new SecurityException("client_secret must not be sent as a query parameter");
      }
      return getClientCredentialsFromRequestBody(request);
    }

    private WireToken getClientCredentialsFromRequestBody(ServletRequest request) {
        final String grantType = request.getParameter(GRANT_TYPE);
        if (CLIENT_CREDENTIALS.equals(grantType)) {
          // this is indeed a client credentials flow client_id and
          // client_secret are expected now the client_id will be in
          // the token as the token_id so we will get that later
          final String clientSecret = request.getParameter(CLIENT_SECRET);
          validateClientID((HttpServletRequest) request, clientSecret);
          return WireToken.clientSecret(clientSecret);
        }
      return null;
    }

    private WireToken parseFromHTTPBasicCredentials(final String header) {
      WireToken parsed = null;
      final String base64Credentials = header.substring(BASIC.length()).trim();
      final byte[] credDecoded = Base64.getDecoder().decode(base64Credentials);
      final String credentials = new String(credDecoded, UTF_8);
      final String[] values = credentials.split(":", 2);
      String username = values[0];
      String passcode = values[1].isEmpty() ? null : values[1];
      if (TOKEN.equalsIgnoreCase(username) || PASSCODE.equalsIgnoreCase(username)) {
          parsed = WireToken.of(TOKEN.equalsIgnoreCase(username) ? TokenType.JWT : TokenType.Passcode, passcode);
      }

      return parsed;
  }

  /*
   * Attempts to authenticate using session cookies.
   */
  private boolean authenticateWithCookies(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws NoValidCookiesException, ServletException, IOException {
    final List<Cookie> relevantCookies = CookieUtils.getCookiesForName(request, cookieName);
    for (Cookie ssoCookie : relevantCookies) {
      try {
        final JWT token = new JWTToken(ssoCookie.getValue());
        if (validateToken(request, response, chain, token)) {
          final Subject subject = createSubjectFromToken(token);
          continueWithEstablishedSecurityContext(subject, request, response, chain);
          // we found a valid cookie we don't need to keep checking anymore
          return true;
        }
      } catch (ParseException | UnknownTokenException ignore) {
        // Ignore the error since cookie was invalid
        // Fall through to keep checking if there are more cookies
      }
    }

    if (!relevantCookies.isEmpty()) {
      // No valid cookies found but cookie was present so reject this request and do
      // no further processing
      throw new NoValidCookiesException();
    }

    return false;
  }

  @Override
  protected void handleValidationError(HttpServletRequest request, HttpServletResponse response, int status,
                                       String error) throws IOException {
    if (error != null) {
      response.sendError(status, error);
    }
    else {
      response.sendError(status);
    }
  }

  /**
   * A function that let's configured unauthenticated path requests to
   * pass through without requiring authentication.
   * An anonymous subject is created and the request is audited.
   *
   * Fail gracefully by logging error message.
   * @param request
   * @param response
   * @param chain
   */
  private void continueWithAnonymousSubject(final ServletRequest request,
      final ServletResponse response, final FilterChain chain)
      throws ServletException, IOException {
    try {
      /* This path is configured as an unauthenticated path let the request through */
      final Subject sub = new Subject();
      sub.getPrincipals().add(new PrimaryPrincipal("anonymous"));
      LOGGER.unauthenticatedPathBypass(((HttpServletRequest) request).getRequestURI(), unAuthenticatedPaths.toString());
      continueWithEstablishedSecurityContext(sub, (HttpServletRequest) request,
          (HttpServletResponse) response, chain);

    } catch (final Exception e) {
      LOGGER.unauthenticatedPathError(
          ((HttpServletRequest) request).getRequestURI(), e.toString());
      throw e;
    }
  }

  /**
   * An exception indicating that cookies are present, but none of them contain a
   * valid JWT.
   */
  @SuppressWarnings("serial")
  private class NoValidCookiesException extends Exception {
    NoValidCookiesException() {
      super("None of the presented cookies are valid.");
    }
  }
}
