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

import org.apache.commons.lang3.StringUtils;
import org.apache.knox.gateway.config.GatewayConfig;
import org.apache.knox.gateway.config.impl.GatewayConfigImpl;
import org.apache.knox.gateway.services.GatewayServices;
import org.eclipse.jetty.server.Handler;
import org.eclipse.jetty.server.Request;
import org.eclipse.jetty.server.Response;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.util.Callback;
import org.eclipse.jetty.websocket.server.ServerWebSocketContainer;
import org.eclipse.jetty.websocket.server.WebSocketUpgradeHandler;

import java.time.Duration;
import java.util.regex.Pattern;

/**
 * Websocket handler that will handle websocket connection request. This class
 * is responsible for creating a proxy socket for inbound and outbound
 * connections. This is also where the http to websocket handoff happens.
 *
 * @since 0.10
 */
public class GatewayWebsocketHandler extends Handler.Wrapper {

  /** Guards the check-then-start in {@link #ensureServerContainer}. */
  private static final Object SERVER_CONTAINER_LOCK = new Object();

  final GatewayConfig config;
  final GatewayServices services;
  private WebSocketUpgradeHandler wsHandler;

  public GatewayWebsocketHandler(final GatewayConfig config,
                                 final GatewayServices services) {
    super();
    this.config = config;
    this.services = services;
  }

  @Override
  protected void doStart() throws Exception {
    Server server = getServer();
    if (server == null) {
      throw new IllegalStateException("GatewayWebsocketHandler must be attached to a Server before starting");
    }

    ServerWebSocketContainer container = ServerWebSocketContainer.ensure(server, null);
    configureServerWebSocketContainer(container);

    this.wsHandler = new WebSocketUpgradeHandler(container);

    // Preserve the chain: this handler currently wraps PortMappingHelperHandler.
    // We must ensure the internal wsHandler also wraps it, so HTTP traffic flows downwards.
    this.wsHandler.setHandler(getHandler());

    this.wsHandler.start();

    super.doStart();
  }

  @Override
  protected void doStop() throws Exception {
    if (this.wsHandler != null) {
      this.wsHandler.stop();
    }
    super.doStop();
  }

  @Override
  public boolean handle(Request request, Response response, Callback callback) throws Exception {
    // Delegate to the WebSocketUpgradeHandler.
    // If it detects a WebSocket upgrade, it triggers KnoxWebSocketCreator and returns true.
    // If it's standard HTTP traffic, it delegates to its wrapped handler (PortMappingHelperHandler).
    return wsHandler.handle(request, response, callback);
  }

  public void configureServerWebSocketContainer(ServerWebSocketContainer container) {
    configure(container, config);

    /*
      Only secure shell upgrades will be upgraded here (global handler), all other ws
      upgrades will be upgraded at dispatch.
     */
    container.addMapping(webshellPathSpec(config), KnoxWebSocketCreator.ensure(getServer(), config, services));
  }

  /**
   * Path spec for the Web Shell endpoint, fixed to the configured gateway path so that
   * no other {@code /x/webshell} path is taken by this handler before default-topology and
   * port-mapping routing see it.
   */
  static String webshellPathSpec(final GatewayConfig config) {
    final String gatewayPath = StringUtils.defaultIfBlank(config.getGatewayPath(), GatewayConfigImpl.DEFAULT_HTTP_PATH);
    return "regex|^/" + Pattern.quote(gatewayPath) + "/webshell$";
  }

  /**
   * Applies the gateway's WebSocket limits to {@code container}. Shared by the Web Shell
   * handler and the topology dispatch-step upgrade so both honor the same configuration.
   */
  static void configure(final ServerWebSocketContainer container, final GatewayConfig config) {
    container.setMaxTextMessageSize(config.getWebsocketMaxTextMessageSize());
    container.setMaxBinaryMessageSize(config.getWebsocketMaxBinaryMessageSize());
    container.setInputBufferSize(config.getWebsocketInputBufferSize());
    container.setIdleTimeout(Duration.ofMillis(config.getWebsocketIdleTimeout()));
  }

  /**
   * Returns the server-scoped WebSocket container, making sure it is configured and running.
   *
   * <p>Topology upgrades use this one container (the same one the Secure Shell mapping lives on)
   * instead of a container scoped to the topology's context.
   *
   * Live sessions are not closed when a topology is redeployed, and a redeploy leaves nothing behind.
   * Normally this handler will be created and started the container at server start, otherwise it is
   * configured here and handed to the server's lifecycle.</p>
   */
  static ServerWebSocketContainer ensureServerContainer(final Server server, final GatewayConfig config)
      throws Exception {
    synchronized (SERVER_CONTAINER_LOCK) {
      final ServerWebSocketContainer container = ServerWebSocketContainer.ensure(server);
      if (!container.isStarted()) {
        configure(container, config);
        // ensure() only records the container as a server attribute; make it a managed bean
        // so it is stopped with the server, then start it (the server is already running).
        if (server.contains(container)) {
          server.manage(container);
        } else {
          server.addManaged(container);
        }
        container.start();
      }
      return container;
    }
  }

}
