/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements. See the NOTICE file distributed with this
 * work for additional information regarding copyright ownership. The ASF
 * licenses this file to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 * <p>
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations under
 * the License.
 */
package org.apache.knox.gateway.service.knoxidf;

import com.nimbusds.jose.KeyLengthException;
import org.apache.commons.lang3.StringUtils;
import org.apache.knox.gateway.audit.api.Action;
import org.apache.knox.gateway.audit.api.ActionOutcome;
import org.apache.knox.gateway.audit.api.ResourceType;
import org.apache.knox.gateway.security.SubjectUtils;
import org.apache.knox.gateway.service.knoxtoken.ClientCredentialsResource;
import org.apache.knox.gateway.services.ServiceLifecycleException;
import org.apache.knox.gateway.services.security.AliasServiceException;
import org.apache.knox.gateway.services.security.token.TokenMetadata;
import org.apache.knox.gateway.services.security.token.UnknownTokenException;
import org.glassfish.jersey.process.internal.RequestScoped;

import jakarta.annotation.PostConstruct;
import jakarta.servlet.ServletContext;
import jakarta.servlet.ServletException;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.FormParam;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.UriInfo;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import static jakarta.ws.rs.core.MediaType.APPLICATION_JSON;
import static jakarta.ws.rs.core.MediaType.APPLICATION_XML;
import static org.apache.knox.gateway.util.knoxidf.KnoxIDFConstants.BASE_RESOURCE_PATH;
import static org.apache.knox.gateway.util.knoxidf.KnoxIDFConstants.CLIENT_REGISTRATION_ALLOWED_SCOPES;
import static org.apache.knox.gateway.util.knoxidf.KnoxIDFConstants.CLIENT_REGISTRATION_ANONYMOUS_ALLOWED;
import static org.apache.knox.gateway.util.knoxidf.KnoxIDFConstants.CLIENT_REGISTRATION_CLIENT_CALLERS_DENIED;
import static org.apache.knox.gateway.util.knoxidf.KnoxIDFConstants.CLIENT_REGISTRATION_CUSTOM_LOOPBACK_HOSTS;
import static org.apache.knox.gateway.util.knoxidf.KnoxIDFConstants.CLIENT_REGISTRATION_DELEGATED_CALLERS_DENIED;
import static org.apache.knox.gateway.util.knoxidf.KnoxIDFConstants.CLIENT_REGISTRATION_DENIED_PROVENANCE_ISSUERS;
import static org.apache.knox.gateway.util.knoxidf.KnoxIDFConstants.DEFAULT_SCOPES;
import static org.apache.knox.gateway.util.knoxidf.KnoxIDFConstants.OIDC_STANDARD_SCOPES;
import static org.apache.knox.gateway.util.knoxidf.KnoxIDFUtils.error;

@Path(RegistrationResource.RESOURCE_PATH)
@RequestScoped //this is important because redirectUris/allowedScopes are part of the state of this class
public class RegistrationResource extends ClientCredentialsResource {

    static final String RESOURCE_PATH = BASE_RESOURCE_PATH + "/client";
    private static final String ANONYMOUS_PRINCIPAL = "anonymous";
    static final Set<String> DEFAULT_LOOPBACK_HOSTS = Set.of("localhost", "127.0.0.1", "::1");

    private List<String> redirectUris;
    private List<String> allowedScopes;
    boolean anonymousRegistrationAllowed;
    boolean clientCallersDenied;
    boolean delegatedCallersDenied;
    Set<String> deniedProvenanceIssuers = Collections.emptySet();
    Set<String> loopbackHosts;
    Set<String> registerableScopes;

    @Context
    private ServletContext servletContext;

    @Override
    public String getPrefix() {
        return "knoxidf.";
    }

    @PostConstruct
    @Override
    public void init() throws ServletException, AliasServiceException, ServiceLifecycleException, KeyLengthException {
        super.init();
        // Secure by default: unless the deployment explicitly opts in, an anonymous caller cannot
        // register a client even when the topology wires this endpoint as 'anon'.
        this.anonymousRegistrationAllowed = Boolean.parseBoolean(servletContext.getInitParameter(CLIENT_REGISTRATION_ANONYMOUS_ALLOWED));
        // Secure by default: unless the deployment explicitly opts out, a registered client cannot
        // register further clients.
        final String configuredClientCallersDenied = servletContext.getInitParameter(CLIENT_REGISTRATION_CLIENT_CALLERS_DENIED);
        this.clientCallersDenied = StringUtils.isBlank(configuredClientCallersDenied) || Boolean.parseBoolean(configuredClientCallersDenied);
        // Secure by default: unless the deployment explicitly opts out, a delegated token cannot register a client.
        final String configuredDelegatedCallersDenied = servletContext.getInitParameter(CLIENT_REGISTRATION_DELEGATED_CALLERS_DENIED);
        this.delegatedCallersDenied = StringUtils.isBlank(configuredDelegatedCallersDenied) || Boolean.parseBoolean(configuredDelegatedCallersDenied);
        // Refuse a caller whose token's knox_token_provenance (its exchange origin issuer) is in this
        // list. Empty/undefined (default) => no provenance denied.
        this.deniedProvenanceIssuers = parseDeniedProvenanceIssuers(servletContext.getInitParameter(CLIENT_REGISTRATION_DENIED_PROVENANCE_ISSUERS));
        this.loopbackHosts = parseLoopbackHosts(servletContext.getInitParameter(CLIENT_REGISTRATION_CUSTOM_LOOPBACK_HOSTS));
        this.registerableScopes = parseRegisterableScopes(servletContext.getInitParameter(CLIENT_REGISTRATION_ALLOWED_SCOPES));
    }

    // Origin issuers whose laundered tokens may not register a client (comma-separated, trimmed). Blank => empty.
    static Set<String> parseDeniedProvenanceIssuers(String configured) {
        if (StringUtils.isBlank(configured)) {
            return Collections.emptySet();
        }
        final Set<String> issuers = new HashSet<>();
        for (String issuer : configured.split(",")) {
            final String trimmed = issuer.trim();
            if (!trimmed.isEmpty()) {
                issuers.add(trimmed);
            }
        }
        return issuers;
    }

    // Build the set of scopes a client is permitted to register: the operator-configured whitelist
    // (comma-separated, trimmed, blanks dropped) or, when unset/blank, the OIDC-standard scope set.
    // 'openid' is always registerable regardless of the configured value.
    static Set<String> parseRegisterableScopes(String configured) {
        if (StringUtils.isBlank(configured)) {
            return OIDC_STANDARD_SCOPES;
        }
        final Set<String> scopes = new HashSet<>();
        for (String s : configured.split(",")) {
            final String trimmed = s.trim();
            if (!trimmed.isEmpty()) {
                scopes.add(trimmed);
            }
        }
        scopes.add("openid");
        return scopes;
    }

    // Build the loopback-host set: the hard-coded defaults plus any admin-configured extra hosts from the
    // comma-separated config (trimmed, lowercased, blanks dropped). Null/blank config => defaults only.
    static Set<String> parseLoopbackHosts(String customLoopbackHosts) {
        if (StringUtils.isBlank(customLoopbackHosts)) {
            return DEFAULT_LOOPBACK_HOSTS;
        }
        final Set<String> hosts = new HashSet<>(DEFAULT_LOOPBACK_HOSTS);
        for (String h : customLoopbackHosts.split(",")) {
            final String trimmed = h.trim();
            if (!trimmed.isEmpty()) {
                hosts.add(trimmed.toLowerCase(Locale.ROOT));
            }
        }
        return hosts;
    }

    @Override
    @GET
    public Response doGet() {
        throw new UnsupportedOperationException("Not supported yet.");
    }

    @Override
    @POST
    public Response doPost() {
        throw new UnsupportedOperationException("Not supported yet.");
    }

    @Path("/register")
    @POST
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Response registerClient(@FormParam("redirect_uris") String redirectUris,
                                   @FormParam("allowed_scopes") String allowedScopes) {
        // Audit the outcome of every dynamic client-registration attempt exactly once, recording the
        // caller principal and the reason for a rejection. No secret (the minted client_secret) is
        // ever logged — only that a client was registered.
        final String caller = KnoxIDFAudit.subjectLabel(SubjectUtils.getCurrentEffectivePrincipalName());
        String outcome = ActionOutcome.FAILURE;
        String detail = "reason=unknown";
        try {
            if (anonymousRegistrationDenied()) {
                detail = "reason=anonymous_denied";
                return error("access_denied", "Anonymous client registration is disabled. Set '"
                        + CLIENT_REGISTRATION_ANONYMOUS_ALLOWED + "' to true in the KNOXIDF service configuration to enable it.");
            }
            if (clientCallerDenied()) {
                detail = "reason=client_caller_denied";
                return error("access_denied", "A registered client cannot register another client.");
            }
            if (delegatedCallerDenied()) {
                detail = "reason=delegated_caller_denied";
                return error("access_denied", "A delegated token cannot register a client.");
            }
            if (provenanceDenied()) {
                detail = "reason=provenance_denied";
                return error("access_denied", "A token whose origin issuer is denied cannot register a client.");
            }
            if (StringUtils.isBlank(redirectUris)) {
                detail = "reason=missing_redirect_uris";
                return error("invalid_request", "redirect_uris must be provided");
            }
            this.redirectUris = Arrays.asList(redirectUris.split(","));
            final Response redirectUriVerificationResponse = verifyRedirectUris();
            if (redirectUriVerificationResponse != null) {
                detail = "reason=invalid_redirect_uris";
                return redirectUriVerificationResponse;
            }

            if (StringUtils.isBlank(allowedScopes)) {
                // No scopes requested: grant the built-in defaults, bounded by the server-side
                // whitelist so a narrower operator policy is honored even for the default case.
                this.allowedScopes = DEFAULT_SCOPES.stream()
                        .filter(registerableScopes::contains)
                        .collect(Collectors.toList());
            } else {
                final List<String> requestedScopes = Arrays.asList(allowedScopes.split(","));
                if (!requestedScopes.contains("openid")) {
                    detail = "reason=invalid_scope";
                    return error("invalid_request", "allowed_scopes must include 'openid'");
                }
                // Server-side whitelist: a client cannot self-assign a scope outside the registerable
                // set, so it cannot mint tokens carrying a privileged scope a downstream service trusts.
                final Optional<String> disallowedScope = requestedScopes.stream()
                        .map(String::trim)
                        .filter(scope -> !scope.isEmpty())
                        .filter(scope -> !registerableScopes.contains(scope))
                        .findFirst();
                if (disallowedScope.isPresent()) {
                    detail = "reason=scope_not_registerable";
                    return error("invalid_scope", "Scope '" + disallowedScope.get() + "' is not permitted for registration");
                }
                this.allowedScopes = requestedScopes;
            }
            final Response response = super.doPost();
            outcome = ActionOutcome.SUCCESS;
            detail = "reason=client_registered";
            return response;
        } finally {
            KnoxIDFAudit.audit(Action.AUTHENTICATION, caller, ResourceType.PRINCIPAL, outcome,
                    "event=client_registration " + detail);
        }
    }

    // The inherited token endpoints authorize the user a delegated or laundered token acts for; refuse such callers.

    @Override
    @GET
    @Path(GET_USER_TOKENS)
    @Produces({ APPLICATION_JSON, APPLICATION_XML })
    public Response getUserTokens(@Context UriInfo uriInfo) {
        final Response denied = delegatedTokenAccessDenied("client_token_listing", "list");
        return denied != null ? denied : super.getUserTokens(uriInfo);
    }

    @Override
    @DELETE
    @Path(REVOKE_PATH)
    @Produces({ APPLICATION_JSON })
    public Response revoke(String token) {
        final Response denied = delegatedTokenAccessDenied("client_revocation", "revoke");
        return denied != null ? denied : super.revoke(token);
    }

    @Override
    @DELETE
    @Path(BATCH_REVOKE_PATH)
    @Produces({ APPLICATION_JSON })
    public Response revokeTokens(String tokenIds) {
        final Response denied = delegatedTokenAccessDenied("client_revocation", "revoke");
        return denied != null ? denied : super.revokeTokens(tokenIds);
    }

    @Override
    @PUT
    @Path(ENABLE_PATH)
    @Produces({ APPLICATION_JSON })
    public Response enable(String tokenId) {
        final Response denied = delegatedTokenAccessDenied("client_enablement", "enable");
        return denied != null ? denied : super.enable(tokenId);
    }

    @Override
    @PUT
    @Path(BATCH_ENABLE_PATH)
    @Consumes({ APPLICATION_JSON })
    @Produces({ APPLICATION_JSON })
    public Response enableTokens(String tokenIds) {
        final Response denied = delegatedTokenAccessDenied("client_enablement", "enable");
        return denied != null ? denied : super.enableTokens(tokenIds);
    }

    @Override
    @PUT
    @Path(DISABLE_PATH)
    @Produces({ APPLICATION_JSON })
    public Response disable(String tokenId) {
        final Response denied = delegatedTokenAccessDenied("client_disablement", "disable");
        return denied != null ? denied : super.disable(tokenId);
    }

    @Override
    @PUT
    @Path(BATCH_DISABLE_PATH)
    @Consumes({ APPLICATION_JSON })
    @Produces({ APPLICATION_JSON })
    public Response disableTokens(String tokenIds) {
        final Response denied = delegatedTokenAccessDenied("client_disablement", "disable");
        return denied != null ? denied : super.disableTokens(tokenIds);
    }

    // Returns the access_denied response, audited, when a delegated caller or one whose token provenance is
    // denied must be refused (the same checks /register applies); null otherwise.
    private Response delegatedTokenAccessDenied(final String event, final String verb) {
        final String reason;
        final String description;
        if (delegatedCallerDenied()) {
            reason = "delegated_caller_denied";
            description = "A delegated token cannot " + verb + " tokens.";
        } else if (provenanceDenied()) {
            reason = "provenance_denied";
            description = "A token whose origin issuer is denied cannot " + verb + " tokens.";
        } else {
            return null;
        }
        KnoxIDFAudit.audit(Action.AUTHORIZATION, KnoxIDFAudit.subjectLabel(SubjectUtils.getCurrentEffectivePrincipalName()),
                ResourceType.PRINCIPAL, ActionOutcome.FAILURE, "event=" + event + " reason=" + reason);
        return error("access_denied", description);
    }

    /**
     * @return {@code true} when the request must be rejected because an anonymous caller is
     * attempting to register a client while open registration has not been explicitly enabled.
     */
    boolean anonymousRegistrationDenied() {
        return !anonymousRegistrationAllowed && isAnonymousCaller();
    }

    private boolean isAnonymousCaller() {
        return ANONYMOUS_PRINCIPAL.equalsIgnoreCase(SubjectUtils.getCurrentEffectivePrincipalName());
    }

    /**
     * @return {@code true} when the request must be rejected because the caller is itself a registered
     * client (its subject is the id of a CLIENT_ID token) while client callers have not been explicitly
     * allowed. Such a client would own the clients it registers, each with its own per-user token limit.
     */
    boolean clientCallerDenied() {
        return clientCallersDenied && isClientCaller();
    }

    /**
     * @return {@code true} when the request (client registration, or listing, revoking, enabling or disabling tokens)
     * must be rejected because the caller's token carries an RFC 8693 actor chain while delegated callers have
     * not been explicitly allowed. Only a token with an act claim has one: a delegated token minted without
     * delegated auth, or presented as a passcode, does not.
     */
    boolean delegatedCallerDenied() {
        return delegatedCallersDenied && SubjectUtils.getActorChainPrincipal(SubjectUtils.getCurrentSubject()) != null;
    }

    /**
     * @return {@code true} when the caller's token carries a knox_token_provenance claim (its exchange
     * origin issuer) in the configured denied list -- blocking a login token laundered through a
     * same-subject exchange into a registration-capable credential (client registration, or listing,
     * revoking, enabling or disabling tokens). A token without the claim is never refused here, even if
     * its own iss is in the list: which issuers may call this topology directly is jwt.expected.issuer's job.
     */
    boolean provenanceDenied() {
        if (deniedProvenanceIssuers.isEmpty()) {
            return false;
        }
        final String provenance = SubjectUtils.getTokenProvenance(SubjectUtils.getCurrentSubject());
        return provenance != null && deniedProvenanceIssuers.contains(provenance);
    }

    private boolean isClientCaller() {
        final String subjectName = SubjectUtils.getCurrentEffectivePrincipalName();
        // Without token state there is no client id to look up.
        if (tokenStateService == null || StringUtils.isBlank(subjectName)) {
            return false;
        }
        try {
            final TokenMetadata metadata = tokenStateService.getTokenMetadata(subjectName);
            return metadata != null && metadata.isClientId();
        } catch (UnknownTokenException e) {
            // Not a token id: a user, not a client.
            return false;
        }
    }

    private Response verifyRedirectUris() {
        return verifyRedirectUris(redirectUris, loopbackHosts);
    }

    // Package-private and list-parameterized so the redirect-URI policy (https-only except loopback,
    // no wildcard host, restricted path/query/fragment wildcards) is unit-testable in isolation.
    static Response verifyRedirectUris(List<String> redirectUris) {
        return verifyRedirectUris(redirectUris, DEFAULT_LOOPBACK_HOSTS);
    }

    // loopbackHosts: normalized (lowercase) hosts allowed to use a plain-HTTP redirect_uri.
    static Response verifyRedirectUris(List<String> redirectUris, Set<String> loopbackHosts) {
        if (redirectUris == null || redirectUris.isEmpty()) {
            return error("invalid_request", "redirect_uris must be provided");
        }

        for (String uriStr : redirectUris) {
            URI uri;
            try {
                uri = new URI(uriStr);
            } catch (URISyntaxException e) {
                return error("invalid_request", "Invalid redirect URI: " + uriStr);
            }

            // Host check (no wildcard allowed)
            if (uri.getHost() == null || uri.getHost().contains("*")) {
                return error("invalid_request", "Wildcard not allowed in host: " + uriStr);
            }

            // Scheme check: require HTTPS per RFC 8252, allowing plain HTTP only for loopback
            // (localhost / 127.0.0.1 / ::1) native-app dev. Any other http:// redirect is rejected.
            final String scheme = uri.getScheme();
            final boolean https = "https".equalsIgnoreCase(scheme);
            final boolean loopbackHttp = "http".equalsIgnoreCase(scheme) && isLoopbackHost(uri.getHost(), loopbackHosts);
            if (!https && !loopbackHttp) {
                return error("invalid_request", "Redirect URI must use HTTPS (plain HTTP allowed only for localhost): " + uriStr);
            }

            // Path wildcard check
            String path = uri.getPath();
            if (path != null && path.contains("*") && !path.endsWith("*")) {
                return error("invalid_request", "Wildcard '*' only allowed at end of path: " + uriStr);
            }

            // Query/fragment check
            if ((uri.getQuery() != null && uri.getQuery().contains("*")) ||
                    (uri.getFragment() != null && uri.getFragment().contains("*"))) {
                return error("invalid_request", "Wildcard '*' not allowed in query or fragment: " + uriStr);
            }
        }
        return null;
    }

    private static boolean isLoopbackHost(String host, Set<String> loopbackHosts) {
        if (host == null) {
            return false;
        }
        // Strip brackets from an IPv6 literal (e.g. [::1]).
        final String h = host.startsWith("[") && host.endsWith("]") ? host.substring(1, host.length() - 1) : host;
        // Exact, case-insensitive match against the single loopback-host set (defaults + configured extras).
        // No sub/parent-domain widening: only hosts explicitly listed get the plain-HTTP exception.
        return loopbackHosts.contains(h.toLowerCase(Locale.ROOT));
    }

    @Override
    protected void addArbitraryTokenMetadata(TokenMetadata tokenMetadata) {
        tokenMetadata.add("redirect_uris", getRedirectUris());
        tokenMetadata.add("allowed_scopes", getAllowedScopes().replaceAll(",", " "));
        super.addArbitraryTokenMetadata(tokenMetadata);
    }

    @Override
    protected void decorateResponseMap(Map<String, Object> responseMap) {
        responseMap.put("redirect_uris", getRedirectUris());
        responseMap.put("allowed_scopes", getAllowedScopes());
    }

    private String getRedirectUris() {
        return String.join(",", redirectUris);
    }

    private String getAllowedScopes() {
        return String.join(",", allowedScopes);
    }
}
