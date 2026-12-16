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

import java.io.IOException;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletContext;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.apache.knox.gateway.config.GatewayConfig;
import org.apache.knox.gateway.filter.AbstractGatewayFilter;
import org.apache.knox.gateway.i18n.messages.MessagesFactory;
import org.apache.knox.gateway.services.GatewayServices;
import org.eclipse.jetty.ee10.servlet.ServletContextRequest;
import org.eclipse.jetty.server.Context;
import org.eclipse.jetty.server.Request;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.util.FutureCallback;
import org.eclipse.jetty.websocket.server.ServerWebSocketContainer;

/**
 * Dispatch-step filter that performs a WebSocket upgrade from <em>inside</em> the topology's
 * provider chain.
 *
 * <p>{@code ServiceDefinitionDeploymentContributor} places this filter in front of whichever
 * dispatch a service resolves to (default, custom, HA or a topology override), so by the time
 * it runs the provider chain has already rejected the request or let it through. For an
 * upgrade request it drives the upgrade on the server's WebSocket container and returns; any
 * other request continues to the HTTP dispatch unchanged. The upgrade still gets exactly the
 * authentication that the service's own policies give its HTTP requests: a service whose
 * definition declares Anonymous authentication stays anonymous.</p>
 *
 * <p>The request as the provider chain passed it (identity-asserted, rewritten) is handed to
 * {@link KnoxWebSocketCreator}, so the backend handshake carries the asserted identity: the
 * client's impersonation parameters are replaced by the asserted principal, and headers are
 * taken from the chain's view of the request.</p>
 *
 * <p>Nothing is upgraded when {@code gateway.websocket.feature.enabled} is false.</p>
 */
public class WebSocketDispatchFilter extends AbstractGatewayFilter {

  private static final WebsocketLogMessages LOG = MessagesFactory.get(WebsocketLogMessages.class);

  /** Resolved on the first upgrade request this filter sees; see {@link #upgrader}. */
  @SuppressWarnings("PMD.AvoidUsingVolatile")
  private volatile Upgrader upgrader;

  @Override
  protected void doFilter(final HttpServletRequest request, final HttpServletResponse response,
      final FilterChain chain) throws IOException, ServletException {
    if (isWebSocketUpgrade(request) && upgrader(request).upgrade(request)) {
      return;
    }

    // Not a WebSocket upgrade, or WebSocket support is disabled: continue to the HTTP
    // dispatch, which proxies the request to the backend as before.
    if (!response.isCommitted()) {
      chain.doFilter(request, response);
    }
  }

  private static boolean isWebSocketUpgrade(final HttpServletRequest request) {
    return "websocket".equalsIgnoreCase(request.getHeader("Upgrade"));
  }

  /**
   * The server-scoped container and creator, looked up on the first upgrade and cached. They
   * are resolved from the request rather than in {@code init}, because the gateway creates
   * and initializes filters lazily on the first request, possibly on several request threads
   * at once.
   */
  private Upgrader upgrader(final HttpServletRequest request) throws ServletException {
    Upgrader resolved = upgrader;
    if (resolved == null) {
      resolved = resolveUpgrader(request);
      upgrader = resolved;
    }
    return resolved;
  }

  private static Upgrader resolveUpgrader(final HttpServletRequest request) throws ServletException {
    final ServletContext servletContext = request.getServletContext();
    final GatewayConfig config =
        (GatewayConfig) servletContext.getAttribute(GatewayConfig.GATEWAY_CONFIG_ATTRIBUTE);
    final GatewayServices services =
        (GatewayServices) servletContext.getAttribute(GatewayServices.GATEWAY_SERVICES_ATTRIBUTE);
    if (config == null || services == null) {
      throw new ServletException(
          "WebSocketDispatchFilter requires the gateway config and services in the servlet context");
    }
    if (!config.isWebsocketEnabled()) {
      return Upgrader.DISABLED;
    }

    final Server server = coreRequest(request).getConnectionMetaData().getConnector().getServer();
    try {
      return new Upgrader(GatewayWebsocketHandler.ensureServerContainer(server, config),
                          KnoxWebSocketCreator.ensure(server, config, services));
    } catch (final Exception e) {
      throw new ServletException("Failed to start the WebSocket container", e);
    }
  }

  private static ServletContextRequest coreRequest(final HttpServletRequest request) throws ServletException {
    final ServletContextRequest coreRequest = ServletContextRequest.getServletContextRequest(request);
    if (coreRequest == null) {
      throw new ServletException("Cannot upgrade " + request.getRequestURI() + ": not a Jetty request");
    }
    return coreRequest;
  }

  /** Performs upgrades on the server's WebSocket container, or none when WebSocket support is off. */
  private static final class Upgrader {
    static final Upgrader DISABLED = new Upgrader(null, null);

    private final ServerWebSocketContainer container;
    private final KnoxWebSocketCreator creator;

    Upgrader(final ServerWebSocketContainer container, final KnoxWebSocketCreator creator) {
      this.container = container;
      this.creator = creator;
    }

    /** Returns true if the request was upgraded, false if it should continue to HTTP dispatch. */
    boolean upgrade(final HttpServletRequest request) throws IOException, ServletException {
      if (container == null) {
        return false;
      }
      final ServletContextRequest coreRequest = coreRequest(request);
      coreRequest.setAttribute(KnoxWebSocketCreator.PROVIDER_CHAIN_REQUEST_ATTRIBUTE, request);
      final FutureCallback callback = new FutureCallback();
      try {
        if (container.upgrade(creator, new ServerContextRequest(coreRequest),
                              coreRequest.getServletContextResponse(), callback)) {
          LOG.debugLog("WebSocket upgrade performed at the dispatch step for " + request.getRequestURI());
          // Block until the handshake completes so the servlet dispatch does not return
          // (and the response is not recycled) before the connection is established.
          callback.block();
          return true;
        }
        return false;
      } catch (final IOException e) {
        throw e;
      } catch (final Exception e) {
        LOG.failedCreatingWebSocket(e);
        throw new ServletException("WebSocket upgrade failed", e);
      } finally {
        coreRequest.removeAttribute(KnoxWebSocketCreator.PROVIDER_CHAIN_REQUEST_ATTRIBUTE);
      }
    }
  }

  /**
   * Presents the upgrade request as belonging to the server's root context instead of the
   * topology's.
   *
   * <p>Jetty runs the creator and every callback of the resulting WebSocket session in the
   * upgrade request's context. Left as the topology context, the session would be tied to the
   * topology's lifecycle: the backend client container that {@link ProxyWebSocketAdapter}
   * starts on open registers itself as a bean of the current context, so every connection
   * would leave a bean on the topology context, and a topology redeploy would stop those
   * containers and drop every live session. The server context keeps sessions independent of
   * topology redeploys, exactly as they were when the server-global handler did the upgrade.
   * Authentication is unaffected: the provider chain has already run by the time this
   * request is built.</p>
   */
  private static final class ServerContextRequest extends Request.Wrapper {
    ServerContextRequest(final Request request) {
      super(request);
    }

    @Override
    public Context getContext() {
      return getConnectionMetaData().getConnector().getServer().getContext();
    }
  }
}
