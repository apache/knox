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

import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.security.KeyStoreException;
import java.security.cert.Certificate;
import java.security.cert.CertificateEncodingException;
import java.security.cert.X509Certificate;
import java.text.ParseException;
import java.time.Duration;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Enumeration;
import java.util.Map;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;

import jakarta.annotation.PostConstruct;
import jakarta.inject.Singleton;
import javax.security.auth.Subject;
import jakarta.servlet.ServletContext;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.UriInfo;

import com.google.gson.Gson;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.KeyLengthException;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.util.ByteUtils;

import org.apache.commons.codec.binary.Base64;
import org.apache.commons.lang3.StringUtils;
import org.apache.knox.gateway.audit.api.Action;
import org.apache.knox.gateway.audit.api.ActionOutcome;
import org.apache.knox.gateway.audit.api.AuditServiceFactory;
import org.apache.knox.gateway.audit.api.Auditor;
import org.apache.knox.gateway.audit.api.ResourceType;
import org.apache.knox.gateway.audit.log4j.audit.AuditConstants;
import org.apache.knox.gateway.config.GatewayConfig;
import org.apache.knox.gateway.context.ContextAttributes;
import org.apache.knox.gateway.i18n.messages.MessagesFactory;
import org.apache.knox.gateway.security.ActorChainPrincipal;
import org.apache.knox.gateway.security.CommonTokenConstants;
import org.apache.knox.gateway.security.GroupPrincipal;
import org.apache.knox.gateway.security.SubjectUtils;
import org.apache.knox.gateway.security.TokenIdPrincipal;
import org.apache.knox.gateway.services.ServiceType;
import org.apache.knox.gateway.services.GatewayServices;
import org.apache.knox.gateway.services.ServiceLifecycleException;
import org.apache.knox.gateway.services.security.AliasService;
import org.apache.knox.gateway.services.security.AliasServiceException;
import org.apache.knox.gateway.services.security.KeystoreService;
import org.apache.knox.gateway.services.security.KeystoreServiceException;
import org.apache.knox.gateway.services.security.token.JWTokenAttributes;
import org.apache.knox.gateway.services.security.token.JWTokenAttributesBuilder;
import org.apache.knox.gateway.services.security.token.JWTokenAuthority;
import org.apache.knox.gateway.services.security.token.KnoxToken;
import org.apache.knox.gateway.services.security.token.PersistentTokenStateService;
import org.apache.knox.gateway.services.security.token.TokenMetadata;
import org.apache.knox.gateway.services.security.token.TokenMetadataType;
import org.apache.knox.gateway.services.security.token.TokenServiceException;
import org.apache.knox.gateway.services.security.token.TokenStateService;
import org.apache.knox.gateway.services.security.token.TokenUtils;
import org.apache.knox.gateway.services.security.token.UnknownTokenException;
import org.apache.knox.gateway.services.security.token.impl.JWT;
import org.apache.knox.gateway.services.security.token.impl.JWTToken;
import org.apache.knox.gateway.services.security.token.impl.TokenMAC;
import org.apache.knox.gateway.util.JsonUtils;
import org.apache.knox.gateway.util.knoxidf.KnoxIDFUtils;
import org.apache.knox.gateway.util.Tokens;

import static jakarta.ws.rs.core.MediaType.APPLICATION_JSON;
import static jakarta.ws.rs.core.MediaType.APPLICATION_XML;

/**
 * Some of the public REST API endpoints in this class (bound to
 * '/knoxtoken/v1/api/token/...') are no longer acceptable for token-related
 * operations. Please use the '/knoxtoken/v2/api/token/...' path instead.
 *
 * @see TokenResourceV2
 */
@Singleton
@Path(TokenResource.RESOURCE_PATH)
public class TokenResource {
  static final String LIFESPAN = "lifespan";
  static final String COMMENT = "comment";
  protected static final String EXPIRES_IN = "expires_in";
  protected static final String TOKEN_TYPE = "token_type";
  protected static final String ACCESS_TOKEN = "access_token";
  protected static final String TOKEN_ID = "token_id";
  public static final String PASSCODE = "passcode";
  protected static final String MANAGED_TOKEN = "managed";
  private static final String TARGET_URL = "target_url";
  private static final String ENDPOINT_PUBLIC_CERT = "endpoint_public_cert";
  protected static final String BEARER = "Bearer";
  private static final String TOKEN_PARAM_PREFIX = "knox.token.";
  protected static final String TOKEN_TTL_PARAM = TOKEN_PARAM_PREFIX + "ttl";
  public static final String TOKEN_TYPE_PARAM = TOKEN_PARAM_PREFIX + "type";
  private static final String TOKEN_AUDIENCES_PARAM = TOKEN_PARAM_PREFIX + "audiences";
  static final String RESOURCE_QUERY_PARAM = CommonTokenConstants.RESOURCE;
  private static final String TOKEN_AUDIENCE_VALIDATOR_PARAM = TOKEN_PARAM_PREFIX + "audience.validator";
  public static final String TOKEN_INCLUDE_GROUPS_IN_JWT_ALLOWED = TOKEN_PARAM_PREFIX + "include.groups.allowed";
  private static final String TOKEN_TARGET_URL = TOKEN_PARAM_PREFIX + "target.url";
  static final String TOKEN_CLIENT_DATA = TOKEN_PARAM_PREFIX + "client.data";
  private static final String TOKEN_CLIENT_CERT_REQUIRED = TOKEN_PARAM_PREFIX + "client.cert.required";
  private static final String TOKEN_ALLOWED_PRINCIPALS = TOKEN_PARAM_PREFIX + "allowed.principals";
  private static final String TOKEN_SIG_ALG = TOKEN_PARAM_PREFIX + "sigalg";
  private static final String TOKEN_EXP_RENEWAL_INTERVAL = TOKEN_PARAM_PREFIX + "exp.renew-interval";
  private static final String TOKEN_EXP_RENEWAL_MAX_LIFETIME = TOKEN_PARAM_PREFIX + "exp.max-lifetime";
  private static final String TOKEN_EXP_TOKENGEN_ALLOWED_TSS_BACKENDS = TOKEN_PARAM_PREFIX + "exp.tokengen.allowed.tss.backends";
  private static final String TOKEN_RENEWER_WHITELIST = TOKEN_PARAM_PREFIX + "renewer.whitelist";
  private static final String TOKEN_RENEWER_GROUP_WHITELIST = TOKEN_PARAM_PREFIX + "renewer.group.whitelist";
  private static final String TSS_STATUS_IS_MANAGEMENT_ENABLED = "tokenManagementEnabled";
  private static final String TSS_STATUS_CONFIFURED_BACKEND = "configuredTssBackend";
  private static final String TSS_STATUS_ACTUAL_BACKEND = "actualTssBackend";
  private static final String TSS_ALLOWED_BACKEND_FOR_TOKENGEN = "allowedTssForTokengen";
  private static final String TSS_MAXIMUM_LIFETIME_SECONDS = "maximumLifetimeSeconds";
  private static final String TSS_MAXIMUM_LIFETIME_TEXT = "maximumLifetimeText";
  private static final String LIFESPAN_INPUT_ENABLED_PARAM = TOKEN_PARAM_PREFIX + "lifespan.input.enabled";
  private static final String LIFESPAN_INPUT_ENABLED_TEXT = "lifespanInputEnabled";
  static final String KNOX_TOKEN_USER_LIMIT_PER_USER = TOKEN_PARAM_PREFIX + "limit.per.user";
  static final String KNOX_TOKEN_USER_LIMIT_PER_USER_BY_TYPE_ENABLED = TOKEN_PARAM_PREFIX + "limit.per.user.by.type.enabled";
  static final String KNOX_TOKEN_USER_LIMIT_EXCEEDED_ACTION = TOKEN_PARAM_PREFIX + "user.limit.exceeded.action";
  private static final String KNOX_TOKEN_HARDCODED_CLAIM_MAPPINGS = TOKEN_PARAM_PREFIX + "hardcoded.claim.mappings";
  private static final String METADATA_QUERY_PARAM_PREFIX = "md_";
  private static final String TOKEN_ENABLE_DELEGATED_AUTH = TOKEN_PARAM_PREFIX + "enable.delegated.auth";
  static final String DELEGATION_MAX_ACTOR_CHAIN_DEPTH = "delegation.max.actor.chain.depth";
  static final int DELEGATION_MAX_ACTOR_CHAIN_DEPTH_DEFAULT = 3;
  private static final long TOKEN_TTL_DEFAULT = 30000L;
  static final String TOKEN_API_PATH = "knoxtoken/api/v1";
  static final String RESOURCE_PATH = TOKEN_API_PATH + "/token";
  protected static final String GET_USER_TOKENS = "/getUserTokens";
  protected static final String GET_TSS_STATUS_PATH = "/getTssStatus";
  protected static final String RENEW_PATH = "/renew";
  protected static final String REVOKE_PATH = "/revoke";
  protected static final String BATCH_REVOKE_PATH = "/revokeTokens";
  protected static final String ENABLE_PATH = "/enable";
  protected static final String BATCH_ENABLE_PATH = "/enableTokens";
  protected static final String DISABLE_PATH = "/disable";
  protected static final String BATCH_DISABLE_PATH = "/disableTokens";
  private static final String TARGET_ENDPOINT_PULIC_CERT_PEM = TOKEN_PARAM_PREFIX + "target.endpoint.cert.pem";
  static final String QUERY_PARAMETER_DOAS = "doAs";
  private static final String IMPERSONATION_ENABLED_TEXT = "impersonationEnabled";
  public static final String KNOX_TOKEN_INCLUDE_GROUPS = TOKEN_PARAM_PREFIX + "include.groups";
  public static final String KNOX_TOKEN_ISSUER = TOKEN_PARAM_PREFIX + "issuer";
  private static TokenServiceMessages log = MessagesFactory.get(TokenServiceMessages.class);
  private static final Gson GSON = new Gson();
  // Non-final and package-private to allow test injection of a mock Auditor, matching the
  // already-established pattern in TokenExchangeAuditing.auditor / DelegationPolicyResource.auditor.
  static Auditor auditor = AuditServiceFactory.getAuditService()
      .getAuditor(AuditConstants.DEFAULT_AUDITOR_NAME,
          AuditConstants.KNOX_SERVICE_NAME, AuditConstants.KNOX_COMPONENT_NAME);
  protected long tokenTTL = TOKEN_TTL_DEFAULT;
  private String tokenType;
  private String tokenTTLAsText;
  private List<String> targetAudiences = new ArrayList<>();
  private AudienceValidator audienceValidator;
  private String tokenTargetUrl;
  private Map<String, Object> tokenClientDataMap;
  private List<String> allowedDNs = new ArrayList<>();
  private boolean clientCertRequired;
  private String signatureAlgorithm;
  private String endpointPublicCert;

  // Optional token store service
  protected TokenStateService tokenStateService;
  private TokenMAC tokenMAC;
  private final Map<String, String> tokenStateServiceStatusMap = new HashMap<>();

  private Optional<Long> renewInterval = Optional.empty();

  private Optional<Long> maxTokenLifetime = Optional.empty();

  private int tokenLimitPerUser;
  private boolean enableTokenLimitPerUserByType;
  private Map<String, Object> hardCodedClaimMappings;
  private boolean includeGroupsInTokenAllowed;
  private String tokenIssuer;
  private boolean enableDelegatedAuth;
  private int maxActorChainDepth;

  enum UserLimitExceededAction {REMOVE_OLDEST, RETURN_ERROR};

  private UserLimitExceededAction userLimitExceededAction = UserLimitExceededAction.RETURN_ERROR;

  private List<String> allowedRenewers;
  private Set<String> allowedRenewerGroups;

  @Context
  HttpServletRequest request;

  @Context
  ServletContext context;

  public enum ErrorCode {
    UNKNOWN(0),
    CONFIGURATION_ERROR(10),
    UNAUTHORIZED(20),
    INTERNAL_ERROR(30),
    INVALID_TOKEN(40),
    UNKNOWN_TOKEN(50),
    ALREADY_DISABLED(60),
    ALREADY_ENABLED(70),
    DISABLED_KNOXSSO_COOKIE(80),
    TOKEN_EXPIRED(90),
    INVALID_AUDIENCE(100),
    INVALID_RESOURCE(110),
    ACTOR_CHAIN_DEPTH_EXCEEDED(120);

    private final int code;

    ErrorCode(int code) {
      this.code = code;
    }

    public int toInt() {
      return code;
    }
  }

  protected ServletContext wrapContextForDefaultParams(ServletContext context) throws ServletException {
    return context;
  }

  @PostConstruct
  public void init() throws AliasServiceException, ServiceLifecycleException, KeyLengthException, ServletException {
    context = wrapContextForDefaultParams(this.context);

    String audiences = context.getInitParameter(TOKEN_AUDIENCES_PARAM);
    if (audiences != null) {
      String[] auds = audiences.split(",");
      for (String aud : auds) {
        targetAudiences.add(aud.trim());
      }
    }

    try {
      audienceValidator = AudienceValidator.forName(context.getInitParameter(TOKEN_AUDIENCE_VALIDATOR_PARAM));
    } catch (IllegalArgumentException e) {
      throw new ServiceLifecycleException(e.getMessage(), e);
    }

    if (audienceValidator.requiresConfiguredAudiences() && targetAudiences.isEmpty()) {
      throw new ServiceLifecycleException("The '" + audienceValidator.name()
          + "' audience validator requires audiences to be configured in '" + TOKEN_AUDIENCES_PARAM
          + "', but none are set. Configure the allowed audiences or select a different audience validator.");
    }

    String clientCert = context.getInitParameter(TOKEN_CLIENT_CERT_REQUIRED);
    clientCertRequired = "true".equals(clientCert);

    String principals = context.getInitParameter(TOKEN_ALLOWED_PRINCIPALS);
    if (principals != null) {
      String[] dns = principals.split(";");
      for (String dn : dns) {
        allowedDNs.add(dn.replaceAll("\\s+", ""));
      }
    }

    String ttl = context.getInitParameter(TOKEN_TTL_PARAM);
    if (ttl != null) {
      try {
        tokenTTL = Long.parseLong(ttl);
        if (tokenTTL < -1 || (tokenTTL + System.currentTimeMillis() < 0)) {
          log.invalidTokenTTLEncountered(ttl);
          tokenTTL = TOKEN_TTL_DEFAULT;
        }
      } catch (NumberFormatException nfe) {
        log.invalidTokenTTLEncountered(ttl);
      }
    }

    String includeGroupsInTokenAllowedParam = context.getInitParameter(TOKEN_INCLUDE_GROUPS_IN_JWT_ALLOWED);
    includeGroupsInTokenAllowed = includeGroupsInTokenAllowedParam == null
            ? true
            : Boolean.parseBoolean(includeGroupsInTokenAllowedParam);

    String enableDelegatedAuthParam = context.getInitParameter(TOKEN_ENABLE_DELEGATED_AUTH);
    enableDelegatedAuth = enableDelegatedAuthParam != null && Boolean.parseBoolean(enableDelegatedAuthParam);
    setDelegationMaxActorChainDepth();

    this.tokenIssuer = StringUtils.isBlank(context.getInitParameter(KNOX_TOKEN_ISSUER))
            ? JWTokenAttributes.DEFAULT_ISSUER
            : context.getInitParameter(KNOX_TOKEN_ISSUER);
    this.tokenType = StringUtils.isBlank(context.getInitParameter(TOKEN_TYPE_PARAM))
            ? JWTokenAttributes.DEFAULT_TYPE
            : context.getInitParameter(TOKEN_TYPE_PARAM);

    tokenTTLAsText = getTokenTTLAsText();

    tokenTargetUrl = context.getInitParameter(TOKEN_TARGET_URL);

    String clientData = context.getInitParameter(TOKEN_CLIENT_DATA);
    if (clientData != null) {
      tokenClientDataMap = new HashMap<>();
      String[] tokenClientData = clientData.split(",");
      addClientDataToMap(tokenClientData, tokenClientDataMap);
    }

    setSignatureAlogrithm();

    String targetEndpointPublicCert = context.getInitParameter(TARGET_ENDPOINT_PULIC_CERT_PEM);
    if (targetEndpointPublicCert != null) {
      endpointPublicCert = targetEndpointPublicCert;
    }

    // If server-managed token expiration is configured, set the token state service
    if (isServerManagedTokenStateEnabled(context)) {
      String topologyName = getTopologyName();
      log.serverManagedTokenStateEnabled(topologyName);

      GatewayServices services = (GatewayServices) context.getAttribute(GatewayServices.GATEWAY_SERVICES_ATTRIBUTE);
      tokenStateService = services.getService(ServiceType.TOKEN_STATE_SERVICE);
      final GatewayConfig gatewayConfig = (GatewayConfig) context.getAttribute(GatewayConfig.GATEWAY_CONFIG_ATTRIBUTE);
      final AliasService aliasService = services.getService(ServiceType.ALIAS_SERVICE);
      tokenMAC = new TokenMAC(gatewayConfig.getKnoxTokenHashAlgorithm(), aliasService.getPasswordFromAliasForGateway(TokenMAC.KNOX_TOKEN_HASH_KEY_ALIAS_NAME));

      tokenLimitPerUser = gatewayConfig.getMaximumNumberOfTokensPerUser();
      final String tokenLimitPerUserParam = context.getInitParameter(KNOX_TOKEN_USER_LIMIT_PER_USER);
      if (StringUtils.isNotBlank(tokenLimitPerUserParam)) {
        try {
          tokenLimitPerUser = Integer.parseInt(tokenLimitPerUserParam);
        } catch (final NumberFormatException nfe) {
          log.invalidConfigValue(topologyName, KNOX_TOKEN_USER_LIMIT_PER_USER, tokenLimitPerUserParam, nfe);
          log.generalInfoMessage("Using the gateway-level token limit per user configuration.");
        }
      }

      final String enableTokenLimitPerUserByTypeParam = context.getInitParameter(KNOX_TOKEN_USER_LIMIT_PER_USER_BY_TYPE_ENABLED);
      enableTokenLimitPerUserByType = StringUtils.isBlank(enableTokenLimitPerUserByTypeParam) || Boolean.parseBoolean(enableTokenLimitPerUserByTypeParam);
      if (enableTokenLimitPerUserByType) {
        log.generalInfoMessage("Knox Token limit per user is enforced per token type; counted token types = " + getTokenTypesCountedTowardsLimit());
      } else {
        log.generalInfoMessage("Knox Token limit per user is enforced across all token types");
      }

      final String userLimitExceededActionParam = context.getInitParameter(KNOX_TOKEN_USER_LIMIT_EXCEEDED_ACTION);
      if (userLimitExceededActionParam != null) {
        userLimitExceededAction = UserLimitExceededAction.valueOf(userLimitExceededActionParam);
        log.generalInfoMessage("Configured Knox Token user limit exceeded action = " + userLimitExceededAction.name());
      }

      String renewIntervalValue = context.getInitParameter(TOKEN_EXP_RENEWAL_INTERVAL);
      if (renewIntervalValue != null && !renewIntervalValue.isEmpty()) {
        try {
          renewInterval = Optional.of(Long.parseLong(renewIntervalValue));
        } catch (NumberFormatException e) {
          log.invalidConfigValue(topologyName, TOKEN_EXP_RENEWAL_INTERVAL, renewIntervalValue, e);
        }
      }

      String maxLifetimeValue = context.getInitParameter(TOKEN_EXP_RENEWAL_MAX_LIFETIME);
      if (maxLifetimeValue != null && !maxLifetimeValue.isEmpty()) {
        try {
          maxTokenLifetime = Optional.of(Long.parseLong(maxLifetimeValue));
        } catch (NumberFormatException e) {
          log.invalidConfigValue(topologyName, TOKEN_EXP_RENEWAL_MAX_LIFETIME, maxLifetimeValue, e);
        }
      }

      allowedRenewers = new ArrayList<>();
      String renewerList = context.getInitParameter(TOKEN_RENEWER_WHITELIST);
      if (renewerList != null && !renewerList.isEmpty()) {
        for (String renewer : renewerList.split(",")) {
          allowedRenewers.add(renewer.trim());
        }
      } else {
        log.noRenewersConfigured(topologyName);
      }

      final String renewerGroups = context.getInitParameter(TOKEN_RENEWER_GROUP_WHITELIST);
      allowedRenewerGroups = StringUtils.isBlank(renewerGroups)
              ? new HashSet<>()
              : Arrays.stream(renewerGroups.split(","))
              .map(String::trim)
              .filter(s -> !s.isEmpty())
              .collect(Collectors.toSet());
    }

    parseHardcodedClaimMappings(context.getInitParameter(KNOX_TOKEN_HARDCODED_CLAIM_MAPPINGS));
    setTokenStateServiceStatusMap();
  }

  private void setDelegationMaxActorChainDepth() {
    maxActorChainDepth = DELEGATION_MAX_ACTOR_CHAIN_DEPTH_DEFAULT;
    final String maxActorChainDepthParam = context.getInitParameter(DELEGATION_MAX_ACTOR_CHAIN_DEPTH);
    if (StringUtils.isNotBlank(maxActorChainDepthParam)) {
      try {
        final int configuredDepth = Integer.parseInt(maxActorChainDepthParam.trim());
        if (configuredDepth < 1) {
          logMaxActorChainDepthConfigurationError(maxActorChainDepthParam, new NumberFormatException("value must be a positive integer"));
        } else {
          maxActorChainDepth = configuredDepth;
        }
      } catch (final NumberFormatException nfe) {
        logMaxActorChainDepthConfigurationError(maxActorChainDepthParam, nfe);
      }
    }
  }

  private void logMaxActorChainDepthConfigurationError(final String maxActorChainDepthParam, final NumberFormatException nfe) {
    log.invalidConfigValue(getTopologyName(), DELEGATION_MAX_ACTOR_CHAIN_DEPTH, maxActorChainDepthParam, nfe);
    log.generalInfoMessage("Using the default maximum actor chain depth of " + DELEGATION_MAX_ACTOR_CHAIN_DEPTH_DEFAULT + ".");
  }

  private void parseHardcodedClaimMappings(String raw) {
    hardCodedClaimMappings = new HashMap<>();

    if (raw != null && !raw.isBlank()) {
      Arrays.stream(raw.split(";"))
              .map(String::trim)
              .filter(s -> !s.isEmpty())
              .map(entry -> entry.split("=", 2))
              .filter(kv -> kv.length == 2)
              .forEach(kv -> {
                String key = kv[0].trim();
                String value = kv[1].trim();

                Object mappedValue =
                        value.contains(",")
                                ? Arrays.stream(value.split(","))
                                .map(String::trim)
                                .filter(v -> !v.isEmpty())
                                .toList()
                                : value;

                hardCodedClaimMappings.put(key, mappedValue);
              });
    }
  }

  private String getTokenTTLAsText() {
    if (tokenTTL == -1) {
      return "Unlimited lifetime";
    }

    final Duration tokenTTLDuration = Duration.ofMillis(tokenTTL);
    long daysPart = tokenTTLDuration.toDays();
    long hoursPart = daysPart > 0 ? tokenTTLDuration.minusDays(daysPart).toHours() : tokenTTLDuration.toHours();
    long minutesPart = tokenTTLDuration.toHours() > 0 ? tokenTTLDuration.minusHours(tokenTTLDuration.toHours()).toMinutes() : tokenTTLDuration.toMinutes();
    long secondsPart = tokenTTLDuration.toMinutes() > 0 ? tokenTTLDuration.minusMinutes(tokenTTLDuration.toMinutes()).getSeconds() : tokenTTLDuration.getSeconds();
    final StringBuilder sb = new StringBuilder(32);
    if (daysPart > 0) {
      sb.append(daysPart).append(" days ");
    }
    if (hoursPart > 0) {
      sb.append(hoursPart).append(" hours ");
    }
    if (minutesPart > 0) {
      sb.append(minutesPart).append(" minutes ");
    }
    if (secondsPart > 0) {
      sb.append(secondsPart).append(" seconds");
    }
    return sb.toString();
  }

  private void setTokenStateServiceStatusMap() {
    if (isServerManagedTokenStateEnabled(context)) {
      tokenStateServiceStatusMap.put(TSS_STATUS_IS_MANAGEMENT_ENABLED, "true");
      final GatewayConfig config = (GatewayConfig) context.getAttribute(GatewayConfig.GATEWAY_CONFIG_ATTRIBUTE);
      final String configuredTokenStateServiceImpl = config.getServiceParameter(ServiceType.TOKEN_STATE_SERVICE.getShortName(), "impl");
      final String configuredTokenServiceName = StringUtils.isBlank(configuredTokenStateServiceImpl) ? ""
              : configuredTokenStateServiceImpl.substring(configuredTokenStateServiceImpl.lastIndexOf('.') + 1);
      final String actualTokenStateServiceImpl = tokenStateService.getClass().getCanonicalName();
      final String actualTokenServiceName = actualTokenStateServiceImpl.substring(actualTokenStateServiceImpl.lastIndexOf('.') + 1);
      tokenStateServiceStatusMap.put(TSS_STATUS_CONFIFURED_BACKEND, configuredTokenServiceName);
      tokenStateServiceStatusMap.put(TSS_STATUS_ACTUAL_BACKEND, actualTokenServiceName);
      populateAllowedTokenStateBackendForTokenGenApp(actualTokenServiceName);
      tokenStateServiceStatusMap.put(TSS_MAXIMUM_LIFETIME_SECONDS, String.valueOf(tokenTTL == -1 ? tokenTTL : (tokenTTL / 1000)));
      tokenStateServiceStatusMap.put(TSS_MAXIMUM_LIFETIME_TEXT, tokenTTLAsText);
    } else {
      tokenStateServiceStatusMap.put(TSS_STATUS_IS_MANAGEMENT_ENABLED, "false");
    }
    final String lifespanInputEnabledValue = context.getInitParameter(LIFESPAN_INPUT_ENABLED_PARAM);
    final Boolean lifespanInputEnabled = lifespanInputEnabledValue == null ? Boolean.TRUE : Boolean.parseBoolean(lifespanInputEnabledValue);
    tokenStateServiceStatusMap.put(LIFESPAN_INPUT_ENABLED_TEXT, lifespanInputEnabled.toString());

    final Boolean impersonationEnabled = (Boolean) context.getAttribute(ContextAttributes.IMPERSONATION_ENABLED_ATTRIBUTE);
    tokenStateServiceStatusMap.put(IMPERSONATION_ENABLED_TEXT, impersonationEnabled == null ? Boolean.FALSE.toString() : impersonationEnabled.toString());
  }

  private void populateAllowedTokenStateBackendForTokenGenApp(final String actualTokenServiceName) {
    tokenStateServiceStatusMap.put(TSS_ALLOWED_BACKEND_FOR_TOKENGEN, "false");
    final String allowedTssBackends = context.getInitParameter(TOKEN_EXP_TOKENGEN_ALLOWED_TSS_BACKENDS);
    if (allowedTssBackends != null && !allowedTssBackends.isEmpty()) {
      for (String allowedTssBackend : allowedTssBackends.split(",")) {
        if (allowedTssBackend.trim().equals(actualTokenServiceName)) {
          tokenStateServiceStatusMap.put(TSS_ALLOWED_BACKEND_FOR_TOKENGEN, "true");
          break;
        }
      }
    } else {
      //if there is no custom configuration in the topology, then we allow the embedded H2 and custom DB back-ends for the tokengen application
      if ("H2DBTokenStateService".equals(actualTokenServiceName) || "JDBCTokenStateService".equals(actualTokenServiceName)) {
        tokenStateServiceStatusMap.put(TSS_ALLOWED_BACKEND_FOR_TOKENGEN, "true");
      }
    }
  }

  private void setSignatureAlogrithm() throws AliasServiceException, KeyLengthException {
    final String configuredSigAlg = context.getInitParameter(TOKEN_SIG_ALG);
    final GatewayConfig config = (GatewayConfig) request.getServletContext().getAttribute(GatewayConfig.GATEWAY_CONFIG_ATTRIBUTE);
    final GatewayServices services = (GatewayServices) request.getServletContext().getAttribute(GatewayServices.GATEWAY_SERVICES_ATTRIBUTE);
    AliasService aliasService = services.getService(ServiceType.ALIAS_SERVICE);
    signatureAlgorithm = TokenUtils.getSignatureAlgorithm(configuredSigAlg, aliasService, config.getSigningKeystoreName());
    char[] hmacSecret = aliasService.getPasswordFromAliasForGateway(TokenUtils.SIGNING_HMAC_SECRET_ALIAS);
    if (hmacSecret != null && !isAlgCompatibleWithSecret(signatureAlgorithm, hmacSecret)) {
      throw new KeyLengthException(JWSAlgorithm.parse(signatureAlgorithm));
    }
  }

  private boolean isAlgCompatibleWithSecret(String algName, char[] secret) {
    return MACSigner.getCompatibleAlgorithms(ByteUtils.bitLength(secret.length))
            .contains(JWSAlgorithm.parse(algName));
  }

  protected boolean isServerManagedTokenStateEnabled(ServletContext context) {
    boolean isServerManaged;

    // First, check for explicit service-level configuration
    String serviceParamValue = context.getInitParameter(TokenStateService.CONFIG_SERVER_MANAGED);

    // If there is no service-level configuration
    if (serviceParamValue == null || serviceParamValue.isEmpty()) {
      // Fall back to the gateway-level default
      GatewayConfig config = (GatewayConfig) context.getAttribute(GatewayConfig.GATEWAY_CONFIG_ATTRIBUTE);
      isServerManaged = (config != null) && config.isServerManagedTokenStateEnabled();
    } else {
      // Otherwise, apply the service-level configuration
      isServerManaged = Boolean.valueOf(serviceParamValue);
    }

    return isServerManaged;
  }

  @GET
  @Produces({APPLICATION_JSON, APPLICATION_XML})
  public Response doGet() {
    return getAuthenticationToken();
  }

  @POST
  @Produces({APPLICATION_JSON, APPLICATION_XML})
  public Response doPost() {
    return getAuthenticationToken();
  }

  @GET
  @Path(GET_USER_TOKENS)
  @Produces({APPLICATION_JSON, APPLICATION_XML})
  public Response getUserTokens(@Context UriInfo uriInfo) {
    if (tokenStateService == null) {
      return Response.status(Response.Status.SERVICE_UNAVAILABLE).entity("{\n  \"error\": \"Token management is not configured\"\n}\n").build();
    } else {
      if (uriInfo == null) {
        throw new IllegalArgumentException("URI info cannot be NULL.");
      }
      final Map<String, List<String>> metadataMap = new HashMap<>();
      uriInfo.getQueryParameters().entrySet().forEach(entry -> {
        if (entry.getKey().startsWith(METADATA_QUERY_PARAM_PREFIX)) {
          String metadataName = entry.getKey().substring(METADATA_QUERY_PARAM_PREFIX.length());
          metadataMap.put(metadataName, entry.getValue());
        }
      });

      final String userName = uriInfo.getQueryParameters().getFirst("userName");
      final String createdBy = uriInfo.getQueryParameters().getFirst("createdBy");
      final String userNameOrCreatedBy = uriInfo.getQueryParameters().getFirst("userNameOrCreatedBy");
      final boolean allTokens = Boolean.parseBoolean(uriInfo.getQueryParameters().getFirst("allTokens"));

      final String caller = SubjectUtils.getCurrentEffectivePrincipalName();
      if (!isAuthorizedToSeeTokens(caller, userName, createdBy, userNameOrCreatedBy, allTokens)) {
        log.unauthorizedGetUserTokensRequest(getTopologyName(), caller);
        return Response.status(Response.Status.FORBIDDEN)
            .entity("{\n  \"error\": \"Caller (" + caller + ") is not authorized to see other users' tokens.\"\n}\n").build();
      }

      final Collection<KnoxToken> userTokens;
      if (allTokens) {
        userTokens = tokenStateService.getAllTokens();
      } else if (userNameOrCreatedBy == null) {
        userTokens = createdBy == null ? tokenStateService.getTokens(userName) : tokenStateService.getDoAsTokens(createdBy);
      } else {
        userTokens = new HashSet<>(tokenStateService.getTokens(userNameOrCreatedBy));
        userTokens.addAll(tokenStateService.getDoAsTokens(userNameOrCreatedBy));
      }
      final Collection<KnoxToken> tokens = new TreeSet<>();
      if (metadataMap.isEmpty()) {
        tokens.addAll(userTokens);
      } else {
        userTokens.forEach(knoxToken -> {
          for (Map.Entry<String, List<String>> entry : metadataMap.entrySet()) {
            if (entry.getValue().contains("*")) {
              // we should only filter tokens by metadata name
              if (knoxToken.hasMetadata(entry.getKey())) {
                tokens.add(knoxToken);
              }
            } else {
              // metadata value should also match
              if (entry.getValue().contains(knoxToken.getMetadataValue(entry.getKey()))) {
                tokens.add(knoxToken);
              }
            }
          }
        });
      }
      return Response.status(Response.Status.OK).entity(JsonUtils.renderAsJsonString(Collections.singletonMap("tokens", tokens))).build();
    }
  }

  private boolean isAuthorizedToSeeTokens(String caller, String userName, String createdBy, String userNameOrCreatedBy, boolean allTokens) {
    if (StringUtils.isBlank(caller)) {
      return false;
    }
    final GatewayConfig config = (GatewayConfig) context.getAttribute(GatewayConfig.GATEWAY_CONFIG_ATTRIBUTE);
    if (config != null && config.canSeeAllTokens(caller)) {
      return true;
    }
    if (allTokens) {
      return false;
    }
    // an ordinary caller must scope the query to their own tokens
    final boolean hasIdentifier = userName != null || createdBy != null || userNameOrCreatedBy != null;
    return hasIdentifier
        && requestedIsCallerIfPresent(caller, userName)
        && requestedIsCallerIfPresent(caller, createdBy)
        && requestedIsCallerIfPresent(caller, userNameOrCreatedBy);
  }

  private static boolean requestedIsCallerIfPresent(String caller, String requested) {
    return requested == null || caller.equals(requested);
  }

  @GET
  @Path(GET_TSS_STATUS_PATH)
  @Produces({APPLICATION_JSON})
  public Response getTokenStateServiceStatus() {
    return Response.status(Response.Status.OK).entity(JsonUtils.renderAsJsonString(tokenStateServiceStatusMap)).build();
  }

  /**
   * @deprecated This method is no longer acceptable for token renewal. Please
   * use the '/knoxtoken/v2/api/token/renew' path; instead which is a
   * PUT HTTP request.
   */
  @POST
  @Path(RENEW_PATH)
  @Produces({APPLICATION_JSON})
  @Deprecated
  public Response renew(String token) {
    Response resp;

    long expiration = 0;

    String error = "";
    ErrorCode errorCode = ErrorCode.UNKNOWN;
    Response.Status errorStatus = Response.Status.BAD_REQUEST;

    if (tokenStateService == null) {
      // If the token state service is disabled, then return the expiration from the specified token
      try {
        JWTToken jwt = new JWTToken(token);
        log.renewalDisabled(getTopologyName(),
                Tokens.getTokenDisplayText(token),
                Tokens.getTokenIDDisplayText(TokenUtils.getTokenId(jwt)));
        expiration = Long.parseLong(jwt.getExpires());
      } catch (ParseException e) {
        log.invalidToken(getTopologyName(), Tokens.getTokenDisplayText(token), e);
        error = safeGetMessage(e);
        errorCode = ErrorCode.INVALID_TOKEN;
      } catch (Exception e) {
        error = safeGetMessage(e);
        errorCode = ErrorCode.INTERNAL_ERROR;
      }
    } else {
      final String renewer = SubjectUtils.getCurrentEffectivePrincipalName();

      if (tokenStateChangeAuthorized(renewer)) {
        try {
          JWTToken jwt = new JWTToken(token);
          if (tokenStateService.isExpired(jwt)) {
            errorCode = ErrorCode.TOKEN_EXPIRED;
            error = "Expired tokens must not be renewed.";
          } else {
            // If renewal fails, it should be an exception
            expiration = tokenStateService.renewToken(jwt, renewInterval.orElse(tokenStateService.getDefaultRenewInterval()));
            log.renewedToken(getTopologyName(), Tokens.getTokenDisplayText(token), Tokens.getTokenIDDisplayText(TokenUtils.getTokenId(jwt)), renewer);
          }
        } catch (ParseException e) {
          log.invalidToken(getTopologyName(), Tokens.getTokenDisplayText(token), e);
          errorCode = ErrorCode.INVALID_TOKEN;
          error = safeGetMessage(e);
        } catch (Exception e) {
          error = safeGetMessage(e);
          errorCode = ErrorCode.INTERNAL_ERROR;
        }
      } else {
        errorStatus = Response.Status.FORBIDDEN;
        error = "Caller (" + renewer + ") not authorized to renew tokens.";
        errorCode = ErrorCode.UNAUTHORIZED;
      }
    }

    if (error.isEmpty()) {
      resp = Response.status(Response.Status.OK)
              .entity("{\n  \"renewed\": \"true\",\n  \"expires\": \"" + expiration + "\"\n}\n")
              .build();
    } else {
      log.badRenewalRequest(getTopologyName(), Tokens.getTokenDisplayText(token), error);
      resp = Response.status(errorStatus)
              .entity("{\n  \"renewed\": \"false\",\n  \"error\": \"" + error + "\",\n  \"code\": " + errorCode.toInt() + "\n}\n")
              .build();
    }

    return resp;
  }

  private boolean tokenStateChangeAuthorized(final String principalName) {
    final boolean userAllowed = allowedRenewers.contains(principalName);
    final boolean groupAllowed = SubjectUtils.getCurrentGroupPrincipals().stream()
            .map(GroupPrincipal::getName)
            .anyMatch(allowedRenewerGroups::contains);
    return userAllowed || groupAllowed;
  }

  @DELETE
  @Path(BATCH_REVOKE_PATH)
  @Produces({APPLICATION_JSON})
  public Response revokeTokens(String tokenIds) {
    final List<String> ids = GSON.fromJson(tokenIds, List.class);
    Response response = null;
    Response error = null;
    for (String tokenId : ids) {
      response = revoke(tokenId);
      if (response.getStatus() != Response.Status.OK.getStatusCode()) {
        error = response;
      }
    }
    return error == null ? response : error;
  }

  /**
   * @deprecated This method is no longer acceptable for token revocation. Please
   * use the '/knoxtoken/v2/api/token/revoke' path; instead which is a
   * DELETE HTTP request.
   */
  @POST
  @Path(REVOKE_PATH)
  @Produces({APPLICATION_JSON})
  @Deprecated
  public Response revoke(String token) {
    Response resp;

    String error = "";
    ErrorCode errorCode = ErrorCode.UNKNOWN;
    Response.Status errorStatus = Response.Status.BAD_REQUEST;

    if (tokenStateService == null) {
      error = "Token revocation support is not configured";
      errorCode = ErrorCode.CONFIGURATION_ERROR;
    } else {
      try {
        final String revoker = SubjectUtils.getCurrentEffectivePrincipalName();
        final String tokenId = TokenUtils.getTokenId(token);
        if (isKnoxSsoCookie(tokenId)) {
          errorStatus = Response.Status.FORBIDDEN;
          error = "SSO cookie (" + Tokens.getTokenIDDisplayText(tokenId) + ") cannot not be revoked.";
          errorCode = ErrorCode.UNAUTHORIZED;
        } else if (triesToChangeOwnToken(tokenId, revoker) || tokenStateChangeAuthorized(revoker)) {
          tokenStateService.revokeToken(tokenId);
          log.revokedToken(getTopologyName(),
                  Tokens.getTokenDisplayText(token),
                  Tokens.getTokenIDDisplayText(tokenId),
                  revoker);
        } else {
          errorStatus = Response.Status.FORBIDDEN;
          error = "Caller (" + revoker + ") not authorized to revoke tokens.";
          errorCode = ErrorCode.UNAUTHORIZED;
        }
      } catch (ParseException e) {
        log.invalidToken(getTopologyName(), Tokens.getTokenDisplayText(token), e);
        error = safeGetMessage(e);
        errorCode = ErrorCode.INVALID_TOKEN;
      } catch (UnknownTokenException e) {
        error = safeGetMessage(e);
        errorCode = ErrorCode.UNKNOWN_TOKEN;
      }
    }

    if (error.isEmpty()) {
      resp = Response.status(Response.Status.OK)
              .entity("{\n  \"revoked\": \"true\"\n}\n")
              .build();
    } else {
      log.badRevocationRequest(getTopologyName(), Tokens.getTokenDisplayText(token), error);
      resp = Response.status(errorStatus)
              .entity("{\n  \"revoked\": \"false\",\n  \"error\": \"" + error + "\",\n  \"code\": " + errorCode.toInt() + "\n}\n")
              .build();
    }

    return resp;
  }

  private boolean isKnoxSsoCookie(String tokenId) throws UnknownTokenException {
    final TokenMetadata metadata = tokenStateService.getTokenMetadata(tokenId);
    return metadata == null ? false : metadata.isKnoxSsoCookie();
  }

  private boolean triesToChangeOwnToken(String tokenId, String revoker) throws UnknownTokenException {
    final TokenMetadata metadata = tokenStateService.getTokenMetadata(tokenId);
    final String tokenUserName = metadata == null ? "" : metadata.getUserName();
    final String tokenCreatedBy = metadata == null ? "" : metadata.getCreatedBy();
    return StringUtils.isNotBlank(revoker) && (revoker.equals(tokenUserName) || revoker.equals(tokenCreatedBy));
  }

  @PUT
  @Path(ENABLE_PATH)
  @Produces({APPLICATION_JSON})
  public Response enable(String tokenId) {
    return setTokenEnabledFlag(tokenId, true, false);
  }

  @PUT
  @Path(BATCH_ENABLE_PATH)
  @Consumes({APPLICATION_JSON})
  @Produces({APPLICATION_JSON})
  public Response enableTokens(String tokenIds) {
    return setTokenEnabledFlags(tokenIds, true);
  }

  @PUT
  @Path(DISABLE_PATH)
  @Produces({APPLICATION_JSON})
  public Response disable(String tokenId) {
    return setTokenEnabledFlag(tokenId, false, false);
  }

  @PUT
  @Path(BATCH_DISABLE_PATH)
  @Consumes({APPLICATION_JSON})
  @Produces({APPLICATION_JSON})
  public Response disableTokens(String tokenIds) {
    return setTokenEnabledFlags(tokenIds, false);
  }

  @SuppressWarnings("unchecked")
  private Response setTokenEnabledFlags(String tokenIds, boolean enabled) {
    final List<String> ids = GSON.fromJson(tokenIds, List.class);
    Response response = null;
    Response error = null;
    for (String tokenId : ids) {
      response = setTokenEnabledFlag(tokenId, enabled, true);
      if (response.getStatus() != Response.Status.OK.getStatusCode()) {
        error = response;
      }
    }
    return error == null ? response : error;
  }

  private Response setTokenEnabledFlag(String tokenId, boolean enable, boolean batch) {
    String error = "";
    ErrorCode errorCode = ErrorCode.UNKNOWN;
    Response.Status responseStatus = Response.Status.BAD_REQUEST;
    if (tokenStateService == null) {
      error = "Unable to " + (enable ? "enable" : "disable") + " tokens because token management is not configured";
      errorCode = ErrorCode.CONFIGURATION_ERROR;
    } else {
      try {
        final TokenMetadata tokenMetadata = tokenStateService.getTokenMetadata(tokenId);
        final String caller = SubjectUtils.getCurrentEffectivePrincipalName();
        if (!(triesToChangeOwnToken(tokenId, caller) || tokenStateChangeAuthorized(caller))) {
          responseStatus = Response.Status.FORBIDDEN;
          error = "Caller (" + caller + ") not authorized to " + (enable ? "enable" : "disable") + " tokens.";
          errorCode = ErrorCode.UNAUTHORIZED;
        } else if (!batch && enable && tokenMetadata.isEnabled()) {
          error = "Token is already enabled";
          errorCode = ErrorCode.ALREADY_ENABLED;
        } else if (!batch && !enable && !tokenMetadata.isEnabled()) {
          error = "Token is already disabled";
          errorCode = ErrorCode.ALREADY_DISABLED;
        } else if (enable && tokenMetadata.isKnoxSsoCookie() && !tokenMetadata.isEnabled()) {
          error = "Disabled KnoxSSO Cookies cannot not be enabled";
          errorCode = ErrorCode.DISABLED_KNOXSSO_COOKIE;
        } else {
          tokenMetadata.setEnabled(enable);
          tokenStateService.addMetadata(tokenId, tokenMetadata);
        }
      } catch (UnknownTokenException e) {
        error = safeGetMessage(e);
        errorCode = ErrorCode.UNKNOWN_TOKEN;
      }
    }

    if (error.isEmpty()) {
      responseStatus = Response.Status.OK;
      log.setEnabledFlag(getTopologyName(), enable, Tokens.getTokenIDDisplayText(tokenId));
      return Response.status(responseStatus).entity("{\n  \"setEnabledFlag\": \"true\",\n  \"isEnabled\": \"" + enable + "\"\n}\n").build();
    } else {
      log.badSetEnabledFlagRequest(getTopologyName(), Tokens.getTokenIDDisplayText(tokenId), error);
      return Response.status(responseStatus).entity("{\n  \"setEnabledFlag\": \"false\",\n  \"error\": \"" + error + "\",\n  \"code\": " + errorCode.toInt() + "\n}\n").build();
    }
  }

  private X509Certificate extractCertificate(HttpServletRequest req) {
    X509Certificate[] certs = (X509Certificate[]) req.getAttribute("jakarta.servlet.request.X509Certificate");
    if (null != certs && certs.length > 0) {
      return certs[0];
    }
    return null;
  }

  protected Response getAuthenticationToken() {
    Response response = enforceClientCertIfRequired();
    if (response != null) { return response; }

    response = onlyAllowGroupsToBeAddedWhenEnabled();
    if (response != null) { return response; }

    UserContext context = buildUserContext(request);

    response = enforceTokenLimitsAsRequired(context.userName);
    if (response != null) { return response; }

    TokenResponseContext resp = getTokenResponse(context);
    return resp.build();
  }

  protected TokenResponseContext getTokenResponse(UserContext context) {
    TokenResponseContext response = null;
    long issueTime = System.currentTimeMillis();
    long expires = getExpiry();
    setupPublicCertPEM();
    String jku = getJku();

    final List<String> audiences;
    try {
      audiences = audienceValidator.validateAndResolve(new AudienceValidationContext(parseRequestedResources(), targetAudiences));
    } catch (RequestedAudienceValidationException e) {
      log.rejectedAudienceRequest(e.getMessage());
      return new TokenResponseContext(null,
          errorResponseBody(e.getMessage(), e.getErrorCode()),
          Response.status(Response.Status.BAD_REQUEST));
    }

    try
    {
      JWT token = getJWT(context, issueTime, expires, jku, audiences);
      if (token != null) {
        ResponseMap result = buildResponseMap(token, expires);
        String jsonResponse = JsonUtils.renderAsJsonString(result.map);
        persistTokenDetails(result, issueTime, expires, context.userName, context.createdBy);

        response = new TokenResponseContext(result, jsonResponse, Response.ok());
      } else {
        response = new TokenResponseContext(null, null, Response.serverError());
      }
    } catch (ActorChainDepthExceededException e) {
      log.rejectedTokenExchange(e.getMessage());
      final Response.Status status = Response.Status.BAD_REQUEST;
      final Response error = KnoxIDFUtils.error("invalid_request", e.getMessage(), status);
      return new TokenResponseContext(null, (String) error.getEntity(), Response.status(status));
    } catch (TokenServiceException e) {
      log.unableToIssueToken(e);
      response = new TokenResponseContext(null
              , "{ \"Unable to acquire token.\" }"
              , Response.serverError());
    }
    return response;
  }

  protected static class TokenResponseContext {
    public ResponseMap responseMap;
    public String responseStr;
    public Response.ResponseBuilder responseBuilder;

    public TokenResponseContext(ResponseMap respMap, String resp, Response.ResponseBuilder builder) {
      responseMap = respMap;
      responseStr = resp;
      responseBuilder = builder;
    }

    public Response build() {
      Response response = null;
      if (responseStr != null) {
        response = responseBuilder.entity(responseStr).build();
      } else {
        response = responseBuilder.build();
      }
      return response;
    }
  }

  protected GatewayServices getGatewayServices() {
      return (GatewayServices) request.getServletContext()
        .getAttribute(GatewayServices.GATEWAY_SERVICES_ATTRIBUTE);
  }

  protected String getJku() {
    String jku = null;
    /* remove .../token and replace it with ..../jwks.json */
    final int idx = request.getRequestURL().lastIndexOf("/");
    if(idx > 1) {
      jku = request.getRequestURL().substring(0, idx) + JWKSResource.JWKS_PATH;
    }
    return jku;
  }

  protected Response onlyAllowGroupsToBeAddedWhenEnabled() {
    Response response = null;
    if (shouldIncludeGroups() && !includeGroupsInTokenAllowed) {
      response = Response
              .status(Response.Status.BAD_REQUEST)
              .entity("{\n  \"error\": \"Including group information in tokens is disabled\"\n}\n")
              .build();
    }
    return response;
  }

  protected UserContext buildUserContext(HttpServletRequest request) {
    String userName = request.getUserPrincipal().getName();
    String createdBy = null;
    // When impersonation is in effect, the issued token's subject must be the effective (impersonated)
    // identity, not the primary principal. This applies to traditional doAs as well as RFC 8693 token
    // exchange (where the actor is the primary principal and the subject is the impersonated one).
    // This is independent of server-managed state: createdBy is only persisted for managed tokens (see
    // persistTokenDetails), so computing it here is harmless when there is no token state service.
    final Subject subject = SubjectUtils.getCurrentSubject();
    if (subject != null && SubjectUtils.isImpersonating(subject)) {
      String primaryPrincipalName = SubjectUtils.getPrimaryPrincipalName(subject);
      String impersonatedPrincipalName = SubjectUtils.getImpersonatedPrincipalName(subject);
      if (!primaryPrincipalName.equals(impersonatedPrincipalName)) {
        createdBy = primaryPrincipalName;
        userName = impersonatedPrincipalName;
        log.tokenImpersonationSuccess(createdBy, userName);
      }
    }
    return new UserContext(userName, createdBy);
  }

  protected static class UserContext {
    public final String userName;
    public final String createdBy;
    private final Map<String, Object> userParams;

    public UserContext(String userName, String createdBy) {
      this(userName, createdBy, Collections.emptyMap());
    }

    public UserContext(String userName, String createdBy, Map<String, Object> userParams) {
      this.userName = userName;
      this.createdBy = createdBy;
      this.userParams = userParams;
    }
  }

  protected Response enforceTokenLimitsAsRequired(String userName) {
    Response response = null;
    if (tokenStateService != null) {
      if (tokenLimitPerUser != -1) { // if -1 => unlimited tokens for all users
        final Collection<KnoxToken> allUserTokens = tokenStateService.getTokens(userName);
        final Collection<KnoxToken> userTokens = new LinkedList<>();
        allUserTokens.stream().forEach(token -> {
          if (isCountedTowardsTokenLimit(token.getMetadata())) {
            userTokens.add(token);
          }
        });
        if (userTokens.size() >= tokenLimitPerUser) {
          log.tokenLimitExceeded(userName);
          if (UserLimitExceededAction.RETURN_ERROR == userLimitExceededAction) {
            response = Response.status(Response.Status.FORBIDDEN).entity("{ \"Unable to get token - token limit exceeded.\" }").build();
          } else {
            // userTokens is an ordered collection (by issue time) -> the first element is the oldest one
            final String oldestTokenId = userTokens.iterator().next().getTokenId();
            log.generalInfoMessage(String.format(Locale.getDefault(), "Revoking %s's oldest token %s ...", userName, Tokens.getTokenIDDisplayText(oldestTokenId)));
            final Response revocationResponse = revoke(oldestTokenId);
            if (Response.Status.OK.getStatusCode() != revocationResponse.getStatus()) {
              response = Response.status(Response.Status.fromStatusCode(revocationResponse.getStatus()))
                  .entity("{\n  \"error\": \"An error occurred during the oldest token revocation of " + userName + " \"\n}\n").build();
            }
           }
        }
      }
    }
    return response;
  }

  /**
   * Returns the token types counted towards the per-user token limit of this resource when
   * {@value #KNOX_TOKEN_USER_LIMIT_PER_USER_BY_TYPE_ENABLED} is {@code true} (the default).
   * Unless overridden, regular JWTs, as well as KnoxIDF authorization codes and refresh tokens are counted.
   */
  protected Set<TokenMetadataType> getTokenTypesCountedTowardsLimit() {
    return EnumSet.of(TokenMetadataType.JWT, TokenMetadataType.AUTH_CODE, TokenMetadataType.REFRESH_TOKEN);
  }

  private boolean isCountedTowardsTokenLimit(TokenMetadata metadata) {
    final TokenMetadataType tokenType = metadata.getTokenType();
    if (TokenMetadataType.KNOXSSO_COOKIE == tokenType) {
      return false; // KnoxSSO cookies never count towards the limit
    }
    return !enableTokenLimitPerUserByType || getTokenTypesCountedTowardsLimit().contains(tokenType);
  }

  protected void setupPublicCertPEM() {
    GatewayServices services = getGatewayServices();
    if (endpointPublicCert == null) {
      // acquire PEM for gateway identity of this gateway instance
      KeystoreService ks = services.getService(ServiceType.KEYSTORE_SERVICE);
      if (ks != null) {
        try {
          Certificate cert = ks.getCertificateForGateway();
          byte[] bytes = cert.getEncoded();
          endpointPublicCert = Base64.encodeBase64String(bytes);
        } catch (KeyStoreException | KeystoreServiceException | CertificateEncodingException e) {
          // assuming that certs will be properly provisioned across all clients
          log.unableToAcquireCertForEndpointClients(e);
        }
      }
    }
  }

  protected Response enforceClientCertIfRequired() {
    Response response = null;
    if (clientCertRequired) {
      X509Certificate cert = extractCertificate(request);
      if (cert != null) {
        if (!allowedDNs.contains(cert.getSubjectX500Principal().getName().replaceAll("\\s+", ""))) {
          response = Response.status(Response.Status.FORBIDDEN)
                         .entity("{ \"Unable to get token - untrusted client cert.\" }")
                         .build();
        }
      } else {
        response = Response.status(Response.Status.FORBIDDEN)
                       .entity("{ \"Unable to get token - client cert required.\" }")
                       .build();
      }
    }
    return response;
  }

  protected void persistTokenDetails(ResponseMap result, long issueTime, long expires, String userName, String createdBy) {
    // Optional token store service persistence
    if (tokenStateService != null) {
      final String comment = request.getParameter(COMMENT);
      final TokenMetadata tokenMetadata = new TokenMetadata(userName, StringUtils.isBlank(comment) ? null : comment);
      tokenMetadata.setPasscode(tokenMAC.hash(result.tokenId, issueTime, userName, result.passcode));
      addArbitraryTokenMetadata(tokenMetadata);
      if (createdBy != null) {
        tokenMetadata.setCreatedBy(createdBy);
      }
      // store the token along with all of its metadata in one shot
      tokenStateService.addToken(result.tokenId, issueTime, expires,
                                 maxTokenLifetime.orElse(tokenStateService.getDefaultMaxLifetimeDuration()), tokenMetadata);
      log.storedToken(getTopologyName(), Tokens.getTokenDisplayText(result.accessToken), Tokens.getTokenIDDisplayText(result.tokenId));
    }
  }

  protected ResponseMap buildResponseMap(JWT token, long expires) throws TokenServiceException {
    String accessToken = token.toString();
    String tokenId = TokenUtils.getTokenId(token);
    final boolean managedToken = tokenStateService != null;

    log.issuedToken(getTopologyName(), Tokens.getTokenDisplayText(accessToken), Tokens.getTokenIDDisplayText(tokenId));

    final Map<String, Object> map = new HashMap<>();
    map.put(ACCESS_TOKEN, accessToken);
    map.put(TOKEN_ID, tokenId);
    map.put(MANAGED_TOKEN, String.valueOf(managedToken));
    map.put(TOKEN_TYPE, BEARER);
    map.put(EXPIRES_IN, expires);
    if (tokenTargetUrl != null) {
      map.put(TARGET_URL, tokenTargetUrl);
    }
    if (tokenClientDataMap != null) {
      map.putAll(tokenClientDataMap);
    }
    if (endpointPublicCert != null) {
      map.put(ENDPOINT_PUBLIC_CERT, endpointPublicCert);
    }

    final String passcode = UUID.randomUUID().toString();
    if (tokenStateService != null && tokenStateService instanceof PersistentTokenStateService) {
      map.put(PASSCODE, generatePasscodeField(tokenId, passcode));
    }
    return new ResponseMap(accessToken, tokenId, map, passcode);
  }

  protected static class ResponseMap {
    public final String accessToken;
    public final String tokenId;
    public final Map<String, Object> map;
    public final String passcode;

    public ResponseMap(String accessToken, String tokenId, Map<String, Object> map, String passcode) {
      this.accessToken = accessToken;
      this.tokenId = tokenId;
      this.map = map;
      this.passcode = passcode;
    }
  }

  private List<String> parseRequestedResources() throws RequestedAudienceValidationException {
    // An upstream authentication/federation component may have already resolved and validated the
    // requested audiences for this request and stashed them as a request attribute. When present,
    // those pre-resolved values take precedence over the resource query parameter.
    @SuppressWarnings("unchecked")
    final List<String> requestedAudiences =
        (List<String>) request.getAttribute(CommonTokenConstants.REQUESTED_AUDIENCES_REQUEST_ATTR);
    if (requestedAudiences != null) {
      return requestedAudiences;
    }
    final Map<String, String[]> parameterMap = request.getParameterMap();
    final String[] rawValues = parameterMap == null ? null : parameterMap.get(RESOURCE_QUERY_PARAM);
    final List<String> requested = new ArrayList<>();
    if (rawValues != null) {
      for (String rawValue : rawValues) {
        for (String value : rawValue.split(",")) {
          requested.add(validateResourceUri(value.trim()));
        }
      }
    }
    return requested;
  }

  /**
   * Validates that a requested {@code resource} value is an absolute URI without a fragment, as
   * required by RFC 8707 (Resource Indicators for OAuth 2.0) section 2 and RFC 3986 section 4.3.
   * A query component is permitted; a fragment component is not. Returns the value unchanged when
   * it is valid.
   */
  private String validateResourceUri(String value) throws RequestedAudienceValidationException {
    final URI uri;
    try {
      uri = new URI(value);
    } catch (URISyntaxException e) {
      throw new RequestedAudienceValidationException(
          "The requested resource '" + value + "' is not a valid URI.", ErrorCode.INVALID_RESOURCE);
    }
    if (!uri.isAbsolute() || uri.getFragment() != null) {
      throw new RequestedAudienceValidationException(
          "The requested resource '" + value + "' must be an absolute URI without a fragment.",
          ErrorCode.INVALID_RESOURCE);
    }
    return value;
  }

  /**
   * Renders a token-issuance error body as {@code {"error": ..., "code": ...}}. The {@code error}
   * message may embed a caller-supplied value (e.g. an invalid {@code resource} indicator), so it is
   * serialized through {@link JsonUtils} to escape it rather than being concatenated verbatim, which
   * would allow the value to break out of the JSON string.
   */
  private static String errorResponseBody(String error, ErrorCode code) {
    final Map<String, Object> body = new LinkedHashMap<>();
    body.put("error", error);
    body.put("code", code.toInt());
    return JsonUtils.renderAsJsonString(body);
  }

  /**
   * Hook for a subclass to supply the token's {@code knox.id}/{@code token_id}. Defaults to null
   * (generate a UUID); {@link ClientCredentialsResource} overrides it to honor a user-supplied
   * {@code clientId}.
   */
  protected String getRequestedTokenId() {
    return null;
  }

  private JWT getJWT(UserContext userContext, long issueTime, long expires, String jku, List<String> audiences)
      throws TokenServiceException, ActorChainDepthExceededException {
    JWTokenAttributes jwtAttributes;
    JWT token;
    JWTokenAuthority ts = getGatewayServices().getService(ServiceType.TOKEN_SERVICE);
    final boolean managedToken = tokenStateService != null;
    final JWTokenAttributesBuilder jwtAttributesBuilder = new JWTokenAttributesBuilder();
    jwtAttributesBuilder
        .setIssuer(tokenIssuer)
        .setUserName(userContext.userName)
        .setAlgorithm(signatureAlgorithm)
        .setIssueTime(issueTime)
        .setExpires(expires)
        .setManaged(managedToken)
        .setJku(jku)
        .setType(tokenType)
        .setTokenId(getRequestedTokenId());
    if (audiences != null && !audiences.isEmpty()) {
      jwtAttributesBuilder.setAudiences(audiences);
    }
    if (shouldIncludeGroups()) {
      jwtAttributesBuilder.setGroups(groups());
    }

    final Subject subject = SubjectUtils.getCurrentSubject();
    if (subject != null) {
      Set<TokenIdPrincipal> tokenIdPrincipals = subject.getPrincipals(TokenIdPrincipal.class);
      if (!tokenIdPrincipals.isEmpty()) {
        jwtAttributesBuilder.setClientId(tokenIdPrincipals.iterator().next().getName());
      }

      // RFC 8693 Token Exchange: Build the actor chain if delegated auth is enabled
      handleDelegatedAuthentication(subject, jwtAttributesBuilder);
    }

    // This resource is a @Singleton, so hardCodedClaimMappings is shared across all requests and
    // must never be mutated per-request. Merge the topology-configured mappings with this request's
    // user params into a fresh map; otherwise one user's params would leak into other users' tokens.
    final Map<String, Object> customAttributes = new HashMap<>(hardCodedClaimMappings);
    if (userContext.userParams != null) {
      customAttributes.putAll(userContext.userParams);
    }

    // KNOX-3623: the knox_token_provenance claim (CommonTokenConstants) is reserved -- never taken from
    // claim mappings or user params. An exchange mint uses the value the exchange path resolved; any other
    // mint carries forward the provenance of the caller's own authenticated token, so re-minting a
    // laundered token outside an exchange does not drop it. A plain mint never stamps a new value.
    customAttributes.remove(CommonTokenConstants.TOKEN_EXCHANGE_PROVENANCE_CLAIM);
    final String provenanceIssuer = Boolean.TRUE.equals(request.getAttribute(CommonTokenConstants.TOKEN_EXCHANGE_REQUEST_ATTR))
        ? (String) request.getAttribute(CommonTokenConstants.TOKEN_EXCHANGE_PROVENANCE_REQUEST_ATTR)
        : SubjectUtils.getTokenProvenance(subject);
    if (StringUtils.isNotBlank(provenanceIssuer)) {
      customAttributes.put(CommonTokenConstants.TOKEN_EXCHANGE_PROVENANCE_CLAIM, provenanceIssuer);
    }

    if (!customAttributes.isEmpty()) {
      jwtAttributesBuilder.setCustomAttributes(customAttributes);
    }

    jwtAttributes = jwtAttributesBuilder.build();
    token = ts.issueToken(jwtAttributes);
    auditTokenExchangeMint(token, expires, userContext.userName);
    return token;
  }

  /**
   * Emit a mint-time TOKEN_EXCHANGE audit for an RFC 8693 exchange-originated mint, carrying the
   * fields only known after minting: the token id (jti), the token's expiry, and the issued subject.
   * The request is exchange-originated when the token-exchange path (JWTFederationFilter) marked it
   * via {@link CommonTokenConstants#TOKEN_EXCHANGE_REQUEST_ATTR}; ordinary (non-exchange) token
   * issuance carries no such marker and is deliberately not audited here. This mint record shares the
   * request's audit correlation id with the pre-mint decision record emitted by the exchange handler,
   * tying the two together.
   *
   * @param token         the freshly minted token
   * @param expires       the token's expiry (epoch millis), as resolved for this mint
   * @param issuedSubject the effective (possibly impersonated) subject the token was issued for
   */
  private void auditTokenExchangeMint(JWT token, long expires, String issuedSubject) {
    if (!Boolean.TRUE.equals(request.getAttribute(CommonTokenConstants.TOKEN_EXCHANGE_REQUEST_ATTR))) {
      return;
    }
    final String jti = Tokens.getTokenIDDisplayText(TokenUtils.getTokenId(token));
    auditor.audit(Action.TOKEN_EXCHANGE, issuedSubject, ResourceType.PRINCIPAL, ActionOutcome.SUCCESS,
        "event_type=token_exchange_minted issued_token_jti=" + jti
            + " issued_token_expiry=" + expires + " issued_subject=" + issuedSubject);
  }

  private void handleDelegatedAuthentication(Subject subject, JWTokenAttributesBuilder jwtAttributesBuilder)
      throws ActorChainDepthExceededException {
    if (enableDelegatedAuth) {
      // First check if there's an existing actor chain from a previous token exchange
      Set<ActorChainPrincipal> actorChainPrincipals = subject.getPrincipals(ActorChainPrincipal.class);
      List<Map<String, Object>> existingChain = null;
      if (!actorChainPrincipals.isEmpty()) {
        existingChain = actorChainPrincipals.iterator().next().getActorChain();
        log.generalInfoMessage("Found existing actor chain with " + existingChain.size() + " actors");
      }

      // Check if impersonation is occurring to add a new actor to the chain
      if (SubjectUtils.isImpersonating(subject)) {
        String primaryPrincipalName = SubjectUtils.getPrimaryPrincipalName(subject);
        String impersonatedPrincipalName = SubjectUtils.getImpersonatedPrincipalName(subject);
        if (primaryPrincipalName != null && impersonatedPrincipalName != null && !primaryPrincipalName.equals(impersonatedPrincipalName)) {
          // Build the new actor chain by adding the current actor (primary principal) to the existing chain
          List<Map<String, Object>> newActorChain = TokenUtils.addActorToChain(existingChain, primaryPrincipalName);
          // Last chance before minting: reject the exchange if adding this actor would push the 'act'
          // chain past the configured maximum depth. TokenUtils.addActorToChain / buildNestedActClaim
          // are otherwise unbounded, so a chain could grow without limit across successive exchanges.
          if (newActorChain.size() > maxActorChainDepth) {
            log.actorChainDepthExceeded(newActorChain.size(), maxActorChainDepth);
            throw new ActorChainDepthExceededException("The resulting actor chain depth (" + newActorChain.size()
                    + ") would exceed the configured maximum of " + maxActorChainDepth + ".",
                ErrorCode.ACTOR_CHAIN_DEPTH_EXCEEDED);
          }
          jwtAttributesBuilder.setActorChain(newActorChain);
          log.addingActorClaimToToken(primaryPrincipalName, impersonatedPrincipalName);
        }
      } else if (existingChain != null && !existingChain.isEmpty()) {
        // No new impersonation, but preserve existing actor chain
        jwtAttributesBuilder.setActorChain(existingChain);
        log.generalInfoMessage("Preserving existing actor chain without adding new actor");
      }
    }
  }

  private boolean shouldIncludeGroups() {
    return Boolean.parseBoolean(request.getParameter(KNOX_TOKEN_INCLUDE_GROUPS));
  }

  protected Set<String> groups() {
    Subject subject = SubjectUtils.getCurrentSubject();
    Set<String> groups = subject.getPrincipals(GroupPrincipal.class).stream()
            .map(GroupPrincipal::getName)
            .collect(Collectors.toSet());
    return groups;
  }

  protected void addArbitraryTokenMetadata(TokenMetadata tokenMetadata) {
    final Enumeration<String> paramNames = request.getParameterNames();
    while (paramNames.hasMoreElements()) {
      final String paramName = paramNames.nextElement();
      if (paramName.startsWith(METADATA_QUERY_PARAM_PREFIX)) {
        final String metadataName = paramName.substring(METADATA_QUERY_PARAM_PREFIX.length());
        final String metadataValue = request.getParameter(paramName);
        tokenMetadata.add(metadataName, metadataValue);
      }
    }
  }

  private String generatePasscodeField(String tokenId, String passcode) {
    final String base64TokenIdPasscode = Base64.encodeBase64String(tokenId.getBytes(StandardCharsets.UTF_8)) + "::" + Base64.encodeBase64String(passcode.getBytes(StandardCharsets.UTF_8));
    return Base64.encodeBase64String(base64TokenIdPasscode.getBytes(StandardCharsets.UTF_8));
  }

  void addClientDataToMap(String[] tokenClientData,
      Map<String,Object> map) {
    String[] kv;
    for (String tokenClientDatum : tokenClientData) {
      //client data value may contain the '=' itself. For instance "homepage_url=homepage/home?profile=token&amp;topologies=sandbox"
      kv = tokenClientDatum.split("=", 2);
      if (kv.length == 2) {
        map.put(kv[0], kv[1]);
      }
    }
  }

  protected long getExpiry() {
    // An upstream component (the RFC 8693 token-exchange path) may have resolved an authoritative TTL
    // from trusted, operator-configured delegation policy. When present it is the expiry basis
    // directly: it deliberately bypasses the topology knox.token.ttl upper bound and the client-supplied
    // lifespan clamp below, since the policy value is server-side state (a peer of the topology config),
    // not untrusted client input, and its purpose is longer-lived tokens for headless/batch delegations.
    // The value is not unbounded: it was constrained at policy-authoring time to the delegation TTL
    // bounds [knox.delegation.min.token.ttl.sec, knox.delegation.max.token.ttl.sec], which default to
    // 60 sec (1 minute) and 86400 sec (24 hours) respectively (see DelegationPolicyResource).
    final Object requestedTtlSec = request.getAttribute(CommonTokenConstants.REQUESTED_TTL_REQUEST_ATTR);
    if (requestedTtlSec instanceof Integer && (Integer) requestedTtlSec > 0) {
      return System.currentTimeMillis() + ((Integer) requestedTtlSec) * 1000L;
    }

    long expiry = 0L;
    long millis = tokenTTL;

    String lifetimeStr = request.getParameter(LIFESPAN);
    if (lifetimeStr == null || lifetimeStr.isEmpty()) {
      if (tokenTTL == -1) {
        return -1;
      }
    } else {
      try {
        long lifetime = Duration.parse(lifetimeStr).toMillis();
        if (tokenTTL == -1) {
          // if TTL is set to -1 the topology owner grants unlimited lifetime therefore no additional check is needed on lifespan
          millis = lifetime;
        } else if (lifetime <= tokenTTL) {
          //this is expected due to security reasons: the configured TTL acts as an upper limit regardless of the supplied lifespan
          millis = lifetime;
        }
      }
      catch (DateTimeParseException e) {
        log.invalidLifetimeValue(lifetimeStr);
      }
    }
    expiry = System.currentTimeMillis() + millis;

    return expiry;
  }

  private String getTopologyName() {
    return (String) context.getAttribute("org.apache.knox.gateway.gateway.cluster");
  }

  /**
   * Safely get the message from the specified Throwable.
   *
   * @param t A Throwable
   * @return The result of t.getMessage(), or &quot;null&quot; if that result is null.
   */
  private String safeGetMessage(Throwable t) {
    String message = t.getMessage();
    return message != null ? message : "null";
  }
}
