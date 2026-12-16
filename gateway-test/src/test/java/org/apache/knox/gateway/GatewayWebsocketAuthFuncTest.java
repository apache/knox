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
package org.apache.knox.gateway;

import com.mycila.xmltool.XMLDoc;
import com.mycila.xmltool.XMLTag;
import org.apache.commons.io.FileUtils;
import org.apache.knox.gateway.services.DefaultGatewayServices;
import org.apache.knox.gateway.services.ServiceLifecycleException;
import org.apache.knox.test.TestUtils;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.eclipse.jetty.websocket.api.Callback;
import org.eclipse.jetty.websocket.api.Session;
import org.eclipse.jetty.websocket.server.WebSocketUpgradeHandler;
import org.junit.AfterClass;
import org.junit.Assert;
import org.junit.BeforeClass;
import org.junit.Test;

import java.io.File;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.net.http.WebSocketHandshakeException;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * End-to-end check that a WebSocket upgrade to a topology service runs behind that topology's
 * provider chain, through the real deployment path: service definitions,
 * {@code ServiceDefinitionDeploymentContributor}, the gateway filter chain and the providers.
 *
 * <p>The topology uses HeaderPreAuth (authentication), Default identity assertion and
 * AclsAuthz (only {@code alice} may use JKGWS) in front of a JKGWS backend that echoes, and
 * on request reports the query string of the handshake it received.</p>
 */
public class GatewayWebsocketAuthFuncTest {

  private static final String ALLOWED_USER = "alice";
  private static final String DENIED_USER = "bob";
  private static final String USER_HEADER = "SM_USER";
  /** Ask the backend to reply with the query string of the handshake it received. */
  private static final String QUERY = "query?";

  private static Server backend;
  private static GatewayServer gateway;
  private static File gatewayHome;
  private static String channelsPath;

  @BeforeClass
  public static void setUpBeforeClass() throws Exception {
    backend = startBackend();

    gatewayHome = new File(new File(System.getProperty("user.dir"), "target"),
        "gateway-home-" + UUID.randomUUID());
    final GatewayTestConfig config = new GatewayTestConfig() {
      @Override
      public boolean isWebsocketEnabled() {
        return true;
      }
    };
    config.setGatewayHomeDir(gatewayHome.getAbsolutePath());
    for (String dir : new String[] {config.getGatewayTopologyDir(), config.getGatewayDescriptorsDir(),
        config.getGatewayProvidersConfigDir(), config.getGatewayDeploymentDir()}) {
      Assert.assertTrue(new File(dir).mkdirs());
    }
    final int backendPort = ((ServerConnector) backend.getConnectors()[0]).getLocalPort();
    try (OutputStream stream = Files.newOutputStream(new File(config.getGatewayTopologyDir(), "ws-cluster.xml").toPath())) {
      createTopology("ws://localhost:" + backendPort).toStream(stream);
    }

    final DefaultGatewayServices services = new DefaultGatewayServices();
    final Map<String, String> options = new HashMap<>();
    options.put("persist-master", "false");
    options.put("master", "password");
    try {
      services.init(config, options);
    } catch (final ServiceLifecycleException e) {
      e.printStackTrace(); // As the other gateway-test suites do: optional services may not start here.
    }

    gateway = GatewayServer.startGateway(config, services);
    Assert.assertNotNull("Failed to start gateway.", gateway);
    channelsPath = "localhost:" + gateway.getAddresses()[0].getPort() + "/" + config.getGatewayPath()
        + "/ws-cluster/jkgws/api/kernels/k1/channels";
  }

  @AfterClass
  public static void tearDownAfterClass() throws Exception {
    if (gateway != null) {
      gateway.stop();
    }
    if (backend != null) {
      backend.stop();
    }
    FileUtils.deleteQuietly(gatewayHome);
  }

  private static XMLTag createTopology(final String backendUrl) {
    return XMLDoc.newDocument(true)
        .addRoot("topology")
        .addTag("gateway")
          .addTag("provider")
            .addTag("role").addText("federation")
            .addTag("name").addText("HeaderPreAuth")
            .addTag("enabled").addText("true").gotoParent()
          .addTag("provider")
            .addTag("role").addText("identity-assertion")
            .addTag("name").addText("Default")
            .addTag("enabled").addText("true").gotoParent()
          .addTag("provider")
            .addTag("role").addText("authorization")
            .addTag("name").addText("AclsAuthz")
            .addTag("enabled").addText("true")
            .addTag("param")
              .addTag("name").addText("jkgws.acl")
              .addTag("value").addText(ALLOWED_USER + ";*;*").gotoParent()
          .gotoParent()
        .gotoRoot()
        .addTag("service")
          .addTag("role").addText("JKGWS")
          .addTag("url").addText(backendUrl)
        .gotoRoot();
  }

  /** Backend: echoes text, and answers {@link #QUERY} with its handshake's query string. */
  private static Server startBackend() throws Exception {
    final Server server = new Server();
    server.addConnector(new ServerConnector(server));
    server.setHandler(WebSocketUpgradeHandler.from(server, container ->
        container.addMapping("/*", (req, resp, callback) -> new ReportingEcho(req.getHttpURI().getQuery()))));
    server.start();
    return server;
  }

  /** An HTTP request to the channel path, so a refused upgrade can be compared with it. */
  private static int httpStatus(final String user) throws Exception {
    final HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://" + channelsPath)).GET();
    if (user != null) {
      request.header(USER_HEADER, user);
    }
    return HttpClient.newHttpClient().send(request.build(), HttpResponse.BodyHandlers.discarding()).statusCode();
  }

  private static WebSocket connect(final String user, final String query, final Listener listener) throws Exception {
    final WebSocket.Builder builder = HttpClient.newHttpClient().newWebSocketBuilder();
    if (user != null) {
      builder.header(USER_HEADER, user);
    }
    final URI uri = URI.create("ws://" + channelsPath + (query == null ? "" : "?" + query));
    return builder.buildAsync(uri, listener).get(10, TimeUnit.SECONDS);
  }

  private static int refusedUpgradeStatus(final String user) throws Exception {
    try {
      connect(user, null, new Listener()).abort();
      Assert.fail("WebSocket upgrade should have been refused for user " + user);
      return -1;
    } catch (final ExecutionException e) {
      Assert.assertTrue("Expected a refused handshake but got " + e.getCause(),
          e.getCause() instanceof WebSocketHandshakeException);
      return ((WebSocketHandshakeException) e.getCause()).getResponse().statusCode();
    }
  }

  private static String ask(final WebSocket socket, final Listener listener, final String text)
      throws Exception {
    socket.sendText(text, true).get(5, TimeUnit.SECONDS);
    return listener.messages.poll(5, TimeUnit.SECONDS);
  }

  /** No identity: the upgrade is refused with the status HeaderPreAuth gives the HTTP request. */
  @Test(timeout = TestUtils.MEDIUM_TIMEOUT)
  public void testUnauthenticatedUpgradeRefusedLikeHttp() throws Exception {
    final int httpStatus = httpStatus(null);
    Assert.assertEquals(403, httpStatus);
    Assert.assertEquals(httpStatus, refusedUpgradeStatus(null));
  }

  /** Authenticated but not allowed by AclsAuthz: the upgrade is refused like the HTTP request. */
  @Test(timeout = TestUtils.MEDIUM_TIMEOUT)
  public void testUnauthorizedUpgradeRefusedLikeHttp() throws Exception {
    final int httpStatus = httpStatus(DENIED_USER);
    Assert.assertEquals(403, httpStatus);
    Assert.assertEquals(httpStatus, refusedUpgradeStatus(DENIED_USER));
  }

  /** Authenticated and allowed: upgraded and proxied to the backend. */
  @Test(timeout = TestUtils.MEDIUM_TIMEOUT)
  public void testAuthorizedUpgradeEchoes() throws Exception {
    final Listener listener = new Listener();
    final WebSocket socket = connect(ALLOWED_USER, null, listener);
    try {
      Assert.assertEquals("hello", ask(socket, listener, "hello"));
    } finally {
      socket.abort();
    }
  }

  /**
   * Identity assertion applies to the backend handshake: a client-supplied {@code doAs} does
   * not reach the backend, which receives the asserted principal instead.
   */
  @Test(timeout = TestUtils.MEDIUM_TIMEOUT)
  public void testIdentityAssertionAppliesToUpgrade() throws Exception {
    final Listener listener = new Listener();
    final WebSocket socket = connect(ALLOWED_USER, "doAs=admin&session_id=s1", listener);
    try {
      final String backendQuery = ask(socket, listener, QUERY);
      Assert.assertNotNull("backend did not report its query", backendQuery);
      Assert.assertFalse("client doAs reached the backend: " + backendQuery,
          backendQuery.toLowerCase(Locale.ROOT).contains("doas"));
      Assert.assertTrue(backendQuery, backendQuery.contains("session_id=s1"));
      Assert.assertTrue(backendQuery, backendQuery.contains("user.name=" + ALLOWED_USER));
    } finally {
      socket.abort();
    }
  }

  private static class Listener implements WebSocket.Listener {
    final BlockingQueue<String> messages = new LinkedBlockingQueue<>();
    private final StringBuilder partial = new StringBuilder();

    @Override
    public CompletionStage<?> onText(final WebSocket webSocket, final CharSequence data, final boolean last) {
      partial.append(data);
      if (last) {
        messages.offer(partial.toString());
        partial.setLength(0);
      }
      webSocket.request(1);
      return null;
    }
  }

  public static class ReportingEcho extends Session.Listener.AbstractAutoDemanding {
    private final String query;

    ReportingEcho(final String query) {
      this.query = query;
    }

    @Override
    public void onWebSocketText(final String message) {
      getSession().sendText(QUERY.equals(message) ? String.valueOf(query) : message, Callback.NOOP);
    }
  }
}
