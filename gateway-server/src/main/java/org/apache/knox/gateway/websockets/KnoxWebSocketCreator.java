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
package org.apache.knox.gateway.websockets;

import jakarta.servlet.ServletContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.websocket.ClientEndpointConfig;
import org.apache.commons.lang3.StringUtils;
import org.apache.knox.gateway.config.GatewayConfig;
import org.apache.knox.gateway.i18n.messages.MessagesFactory;
import org.apache.knox.gateway.services.GatewayServices;
import org.apache.knox.gateway.services.ServiceType;
import org.apache.knox.gateway.services.registry.ServiceDefEntry;
import org.apache.knox.gateway.services.registry.ServiceDefinitionRegistry;
import org.apache.knox.gateway.services.registry.ServiceRegistry;
import org.apache.knox.gateway.services.security.AliasService;
import org.apache.knox.gateway.services.security.AliasServiceException;
import org.apache.knox.gateway.services.security.KeystoreService;
import org.apache.knox.gateway.services.security.KeystoreServiceException;
import org.apache.knox.gateway.webshell.WebshellWebSocketAdapter;
import org.eclipse.jetty.http.HttpField;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.util.Callback;
import org.eclipse.jetty.websocket.api.util.WSURI;
import org.eclipse.jetty.websocket.server.ServerUpgradeRequest;
import org.eclipse.jetty.websocket.server.ServerUpgradeResponse;
import org.eclipse.jetty.websocket.server.WebSocketCreator;

import java.io.UnsupportedEncodingException;
import java.net.MalformedURLException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

public class KnoxWebSocketCreator implements WebSocketCreator {
    private static final WebsocketLogMessages LOG = MessagesFactory
    .get(WebsocketLogMessages.class);

    public static final String WEBSOCKET_PROTOCOL_STRING = "ws://";

    public static final String SECURE_WEBSOCKET_PROTOCOL_STRING = "wss://";

    static final String REGEX_SPLIT_CONTEXT = "^((?:[^/]*/){2}[^/]*)";

    static final String REGEX_SPLIT_SERVICE_PATH = "^((?:[^/]*/){3}[^/]*)";

    static final String TRUSTSTORE_USER_PROPERTY = "org.apache.knox.gateway.websockets.truststore";

    static final String KEYSTORE_USER_PROPERTY = "org.apache.knox.gateway.websockets.keystore";

    static final String KEYSTORE_KEY_PASSPHRASE_USER_PROPERTY = "org.apache.knox.gateway.websockets.keystore.key.passphrase";

    static final String REGEX_WEBSHELL_REQUEST_PATH =
    "^(" + SECURE_WEBSOCKET_PROTOCOL_STRING+"|"+WEBSOCKET_PROTOCOL_STRING + ")[^/]+/[^/]+/webshell$";

    private static final Set<String> IGNORED_HEADERS = new HashSet<>(Arrays.asList(
    "sec-websocket-key",
    "sec-websocket-version",
    "sec-websocket-extensions",
    "sec-websocket-accept",
    "sec-websocket-protocol",
    "upgrade",
    "connection",
    "host" // The Jetty client will automatically set the correct Host for the backend
    ));

    /**
     * Request attribute under which {@link WebSocketDispatchFilter} hands over the servlet
     * request exactly as the topology's provider chain passed it to the dispatch step, i.e.
     * wrapped by identity assertion (which scrubs client-supplied {@code doAs} /
     * {@code user.name} and asserts the authenticated principal) and by URL rewriting. When
     * present, the backend handshake takes its headers and its identity parameters from this
     * request instead of from the raw client request; see {@link #backendQuery}.
     */
    static final String PROVIDER_CHAIN_REQUEST_ATTRIBUTE =
        KnoxWebSocketCreator.class.getName() + ".providerChainRequest";

    /** Context parameter in which identity assertion publishes its configured impersonation params. */
    static final String IMPERSONATION_PARAMS = "impersonation.params";

    /** Impersonation params identity assertion always scrubs (see CommonIdentityAssertionFilter). */
    private static final List<String> DEFAULT_IMPERSONATION_PARAMS = Arrays.asList("doAs", "user.name");

    /** Server attribute holding the single creator shared by every upgrade on the server. */
    private static final String SERVER_ATTRIBUTE = KnoxWebSocketCreator.class.getName();

    /** Guards the check-then-create in {@link #ensure}. */
    private static final Object SERVER_LOCK = new Object();

    private static final int POOL_SIZE = 10;
    private final AtomicInteger concurrentWebshells;

    /**
     * Manage the threads that are spawned
     * @since 0.13
     */
    private final ExecutorService pool;

    final GatewayConfig config;
    final GatewayServices services;

    public KnoxWebSocketCreator(GatewayConfig config, GatewayServices services) {
        this.config = config;
        this.services = services;
        this.pool = Executors.newFixedThreadPool(POOL_SIZE);
        this.concurrentWebshells = new AtomicInteger(0);
    }

    /**
     * Returns the one creator shared by every WebSocket upgrade on {@code server}: the global
     * Secure Shell mapping and the dispatch-step upgrade of every topology. It is created on first
     * use and kept as a server attribute, so the server has a single worker pool for its whole
     * lifetime rather than a new pool for every topology (re)deployment.
     */
    static KnoxWebSocketCreator ensure(final Server server, final GatewayConfig config,
                                       final GatewayServices services) {
        synchronized (SERVER_LOCK) {
            final Object existing = server.getAttribute(SERVER_ATTRIBUTE);
            if (existing instanceof KnoxWebSocketCreator) {
                return (KnoxWebSocketCreator) existing;
            }
            final KnoxWebSocketCreator creator = new KnoxWebSocketCreator(config, services);
            server.setAttribute(SERVER_ATTRIBUTE, creator);
            return creator;
        }
    }

    @Override
    public Object createWebSocket(ServerUpgradeRequest req, ServerUpgradeResponse resp, Callback callback) throws Exception {
        try {
            final URI requestURI = WSURI.toWebsocket(req.getHttpURI().toURI());

            if (isWebshellRequest(requestURI)) {
                return handleWebshellRequest(req);
            }

            /*
             * Upgraded at the dispatch step: apply identity assertion to the backend handshake,
             * using the request as the provider chain left it for its headers and identity
             * parameters.
             */
            final Object chainRequest = req.getAttribute(PROVIDER_CHAIN_REQUEST_ATTRIBUTE);
            final String query;
            final Map<String, List<String>> headers;
            if (chainRequest instanceof HttpServletRequest) {
                final HttpServletRequest chain = (HttpServletRequest) chainRequest;
                query = backendQuery(requestURI.getRawQuery(), chain.getQueryString(),
                                     impersonationParams(chain.getServletContext()));
                headers = forwardableHeaders(chain);
            } else {
                query = requestURI.getRawQuery();
                headers = forwardableHeaders(req);
            }

            final String backendURL = getMatchedBackendURL(requestURI, query);
            LOG.debugLog("Generated backend URL for websocket connection: " + backendURL);

            final ClientEndpointConfig clientConfig = getClientEndpointConfig(headers, backendURL);
            clientConfig.getUserProperties().put(TRUSTSTORE_USER_PROPERTY, getTruststore());
            configureClientIdentity(clientConfig.getUserProperties());
            return new ProxyWebSocketAdapter(URI.create(backendURL), pool, clientConfig, config);

        } catch (final Exception e) {
            LOG.failedCreatingWebSocket(e);
            throw e;
        }
    }

    private boolean isWebshellRequest(URI requestURI){
        return requestURI.toString().matches(REGEX_WEBSHELL_REQUEST_PATH);
    }

    private WebshellWebSocketAdapter handleWebshellRequest(ServerUpgradeRequest req){
        if (config.isWebShellEnabled()){
            if (concurrentWebshells.get() >= config.getMaximumConcurrentWebshells()){
                throw new RuntimeException("Number of allowed concurrent Web Shell sessions exceeded");
            }
            JWTValidator jwtValidator = JWTValidatorFactory.create(req, services, config);
            if (jwtValidator.validate()) {
                return new WebshellWebSocketAdapter(pool, config, jwtValidator, concurrentWebshells);
            }
            throw new RuntimeException("No valid token found for Web Shell connection");
        }
        throw new RuntimeException("Web Shell not enabled");
    }

    private KeyStore getTruststore() throws KeystoreServiceException {
        final KeystoreService ks = this.services
        .getService(ServiceType.KEYSTORE_SERVICE);
        KeyStore trustKeystore = null;
        trustKeystore = ks.getTruststoreForHttpClient();
        if (trustKeystore == null) {
            trustKeystore = ks.getKeystoreForGateway();
        }
        return trustKeystore;
    }

    /**
     * Mirrors DefaultHttpClientFactory#createSSLContext: when two-way SSL is
     * enabled, select the client identity keystore (single-EKU aware) and add it,
     * with its key passphrase, to the WebSocket client's user properties so the
     * outbound TLS handshake can present a client certificate.
     */
    void configureClientIdentity(final Map<String, Object> userProperties)
    throws KeystoreServiceException, AliasServiceException {
        if (!config.isHttpClientTwoWaySslEnabled()) {
            return;
        }

        final KeystoreService ks = this.services.getService(ServiceType.KEYSTORE_SERVICE);
        final AliasService as = this.services.getService(ServiceType.ALIAS_SERVICE);

        final KeyStore identityKeystore;
        final char[] identityKeyPassphrase;
        if (config.isSingleEkuEnabled()) {
            identityKeystore = ks.getKeystoreForHttpClient();
            identityKeyPassphrase = as.getHttpClientKeyPassphrase();
        } else {
            identityKeystore = ks.getKeystoreForGateway();
            identityKeyPassphrase = as.getGatewayIdentityPassphrase();
        }

        if (identityKeystore != null) {
            userProperties.put(KEYSTORE_USER_PROPERTY, identityKeystore);
            userProperties.put(KEYSTORE_KEY_PASSPHRASE_USER_PROPERTY, identityKeyPassphrase);
        } else {
            LOG.noClientIdentityForTwoWaySsl();
        }
    }

    /**
     * Query parameters that identity assertion owns: client-supplied values are scrubbed and
     * the asserted principal is set. Always {@code doAs} and {@code user.name}, plus any the
     * identity-assertion provider lists in {@code impersonation.params}, which it publishes as
     * a context parameter of the topology (see CommonIdentityAssertionFilter). Names compare
     * case-insensitively, as identity assertion compares them.
     */
    static Set<String> impersonationParams(final ServletContext servletContext) {
        final Set<String> names = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        names.addAll(DEFAULT_IMPERSONATION_PARAMS);
        final String configured = servletContext == null ? null : servletContext.getInitParameter(IMPERSONATION_PARAMS);
        if (configured != null) {
            for (String name : configured.split(",")) {
                if (!name.trim().isEmpty()) {
                    names.add(name.trim());
                }
            }
        }
        return names;
    }

    /**
     * The query string for the backend handshake: the client's parameters with identity
     * assertion applied. Impersonation parameters the client sent are dropped, and those the
     * provider chain set (the asserted principal) are taken from the chain's query string.
     * Every other client parameter is forwarded unchanged.
     *
     * <p>A parameter name is compared after URL decoding, as the backend will see it, so an
     * encoded impersonation parameter such as {@code doA%73} is scrubbed too; a name that
     * cannot be decoded is dropped.</p>
     */
    static String backendQuery(final String clientQuery, final String chainQuery,
                               final Set<String> impersonationParams) {
        final List<String> params = new ArrayList<>();
        for (String param : queryParams(clientQuery)) {
            final String name = decodedName(param);
            if (name != null && !impersonationParams.contains(name)) {
                params.add(param);
            }
        }
        for (String param : queryParams(chainQuery)) {
            final String name = decodedName(param);
            if (name != null && impersonationParams.contains(name)) {
                params.add(param);
            }
        }
        return params.isEmpty() ? null : String.join("&", params);
    }

    private static List<String> queryParams(final String query) {
        final List<String> params = new ArrayList<>();
        if (query != null) {
            for (String param : query.split("&")) {
                if (!param.isEmpty()) {
                    params.add(param);
                }
            }
        }
        return params;
    }

    private static String decodedName(final String param) {
        final int eq = param.indexOf('=');
        try {
            return URLDecoder.decode(eq < 0 ? param : param.substring(0, eq), StandardCharsets.UTF_8.name());
        } catch (IllegalArgumentException | UnsupportedEncodingException e) {
            return null;
        }
    }

    /** Client headers to forward to the backend, minus the hop-by-hop handshake headers. */
    private static Map<String, List<String>> forwardableHeaders(final ServerUpgradeRequest req) {
        final Map<String, List<String>> headers = new LinkedHashMap<>();
        for (HttpField field : req.getHeaders()) {
            final String headerName = field.getName();
            if (!IGNORED_HEADERS.contains(headerName.toLowerCase(Locale.ROOT))) {
                headers.computeIfAbsent(headerName, k -> new ArrayList<>()).add(field.getValue());
            }
        }
        return headers;
    }

    /** As {@link #forwardableHeaders(ServerUpgradeRequest)}, read through the provider chain's request. */
    private static Map<String, List<String>> forwardableHeaders(final HttpServletRequest req) {
        final Map<String, List<String>> headers = new LinkedHashMap<>();
        final Enumeration<String> names = req.getHeaderNames();
        while (names != null && names.hasMoreElements()) {
            final String headerName = names.nextElement();
            if (IGNORED_HEADERS.contains(headerName.toLowerCase(Locale.ROOT))) {
                continue;
            }
            final List<String> values = headers.computeIfAbsent(headerName, k -> new ArrayList<>());
            final Enumeration<String> headerValues = req.getHeaders(headerName);
            while (headerValues != null && headerValues.hasMoreElements()) {
                values.add(headerValues.nextElement());
            }
        }
        return headers;
    }

    /**
     * Returns a {@link ClientEndpointConfig} config that contains the headers
     * to be passed to the backend.
     * @since 0.14.0
     */
    private ClientEndpointConfig getClientEndpointConfig(final Map<String, List<String>> forwardedHeaders,
                                                         final String backendURL) {

        return ClientEndpointConfig.Builder.create()
        .configurator(new ClientEndpointConfig.Configurator() {

            @Override
            public void beforeRequest(final Map<String, List<String>> headers) {

                forwardedHeaders.forEach((name, values) ->
                    headers.computeIfAbsent(name, k -> new ArrayList<>()).addAll(values));

                try {
                    final URI backendURI = new URI(backendURL);

                    // Handle implicit ports (where getPort() returns -1) to prevent "Host: example.com:-1"
                    int port = backendURI.getPort();
                    String hostValue = backendURI.getHost() + (port != -1 ? ":" + port : "");

                    headers.put("Host", Collections.singletonList(hostValue));

                } catch (final URISyntaxException e) {
                    LOG.onError(String.format(Locale.ROOT,
                    "Error getting backend url, this could cause 'Host does not match SNI' exception. Cause: %s",
                    e.toString()));
                }
            }
        }).build();
    }

    /**
     * This method looks at the context path and returns the backend websocket
     * url. If websocket url is found it is used as is, or we default to
     * ws://{host}:{port} which might or might not be right.
     * @param requestURI url to match
     * @return Websocket backend url
     */
    protected String getMatchedBackendURL(final URI requestURI) {
        return getMatchedBackendURL(requestURI, requestURI.getRawQuery());
    }

    /**
     * As {@link #getMatchedBackendURL(URI)}, but appends {@code query} to the backend url
     * instead of the request's own query string.
     * @param requestURI url to match
     * @param query query string to send to the backend, or {@code null} for none
     * @return Websocket backend url
     */
    protected String getMatchedBackendURL(final URI requestURI, final String query) {
        final String path = requestURI.getRawPath();

        final ServiceRegistry serviceRegistryService = services
        .getService(ServiceType.SERVICE_REGISTRY_SERVICE);

        final ServiceDefinitionRegistry serviceDefinitionService = services
        .getService(ServiceType.SERVICE_DEFINITION_REGISTRY);

        /* Filter out the /cluster/topology to get the context we want */
        String[] pathInfo = path.split(REGEX_SPLIT_CONTEXT);

        final ServiceDefEntry entry = serviceDefinitionService
        .getMatchingService(pathInfo[1]);

        if (entry == null) {
            throw new RuntimeException(
            String.format(Locale.ROOT, "Cannot find service for the given path: %s", path));
        }

        /* Filter out /cluster/topology/service to get endpoint */
        String[] pathService = path.split(REGEX_SPLIT_SERVICE_PATH);

        /* URL used to connect to websocket backend */
        String backendURL = urlFromServiceDefinition(serviceRegistryService, entry, path);
        LOG.debugLog("Url obtained from services definition: " + backendURL);

        StringBuilder backend = new StringBuilder();
        try {
            if (StringUtils.containsAny(backendURL, WEBSOCKET_PROTOCOL_STRING, SECURE_WEBSOCKET_PROTOCOL_STRING)) {
                LOG.debugLog("ws or wss protocol found in service url");
                URI serviceUri = new URI(backendURL);
                backend.append(serviceUri);
                String pathSuffix = generateUrlSuffix(backend.toString(), pathService);
                backend.append(pathSuffix);
            } else if (StringUtils.containsAny(requestURI.toString(), WEBSOCKET_PROTOCOL_STRING, SECURE_WEBSOCKET_PROTOCOL_STRING)) {
                LOG.debugLog("ws or wss protocol found in request url");
                URL serviceUrl = new URL(backendURL);
                final String protocol = (serviceUrl.getProtocol().equals("https")) ? "wss" : "ws";
                backend.append(protocol).append("://");
                backend.append(serviceUrl.getHost()).append(':');
                backend.append(serviceUrl.getPort());
                // Only append a slash if getPath() doesn't already start with one
                String serviceUrlPath = serviceUrl.getPath();
                if (StringUtils.isNotEmpty(serviceUrlPath) && !serviceUrlPath.startsWith("/")) {
                    backend.append('/');
                }
                backend.append(serviceUrlPath);
                String pathSuffix = generateUrlSuffix(backend.toString(), pathService);
                backend.append(pathSuffix);
            } else {
                LOG.debugLog("ws or wss protocol not found in service url or request url");
                URL serviceUrl = new URL(backendURL);

                /* Use http host:port if ws url not configured */
                final String protocol = (serviceUrl.getProtocol().equals("ws")
                || serviceUrl.getProtocol().equals("wss")) ? serviceUrl.getProtocol()
                : "ws";
                backend.append(protocol).append("://");
                backend.append(serviceUrl.getHost()).append(':');
                backend.append(serviceUrl.getPort());
                // Only append a slash if getPath() doesn't already start with one
                String serviceUrlPath = serviceUrl.getPath();
                if (StringUtils.isNotEmpty(serviceUrlPath) && !serviceUrlPath.startsWith("/")) {
                    backend.append('/');
                }
                backend.append(serviceUrlPath);
            }
            /* in case we have query params */
            if(!StringUtils.isBlank(query)) {
                backend.append('?').append(query);
            }
            backendURL = backend.toString();

        } catch (MalformedURLException e){
            LOG.badUrlError(e);
            throw new RuntimeException(e.toString());
        } catch (Exception  e1) {
            LOG.failedCreatingWebSocket(e1);
            throw new RuntimeException(e1.toString());
        }

        return backendURL;
    }

    private static String urlFromServiceDefinition(
    final ServiceRegistry serviceRegistry, final ServiceDefEntry entry,
    final String path) {

        final String[] contexts = path.split("/");

        /*
         * we have a match, if ws:// is present it is returned else http:// is
         * returned
         */
        return serviceRegistry.lookupServiceURL(contexts[2],
        entry.getName().toUpperCase(Locale.ROOT));
    }

    private String generateUrlSuffix(String backendPart, String[] pathService) {
        /* Avoid Zeppelin Regression - as this would require ambari changes and break current knox websocket use case*/
        if (!StringUtils.endsWith(backendPart, "/ws") && pathService.length > 0
        &&  pathService[1] != null) {
            String newPathSuffix = pathService[1];
            if ((backendPart.endsWith("/")) && (pathService[1].startsWith("/"))) {
                newPathSuffix = pathService[1].substring(1);
            }
            return newPathSuffix;
        }
        return "";
    }
}
