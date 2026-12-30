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

import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;

import org.eclipse.jetty.http.HttpField;
import org.eclipse.jetty.util.Callback;
import org.eclipse.jetty.websocket.api.Session;
import org.eclipse.jetty.websocket.server.ServerUpgradeRequest;
import org.eclipse.jetty.websocket.server.ServerUpgradeResponse;
import org.eclipse.jetty.websocket.server.ServerWebSocketContainer;
import org.junit.AfterClass;
import org.junit.Assert;
import org.junit.BeforeClass;
import org.junit.Test;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.net.http.WebSocketHandshakeException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Verifies that WebSocket upgrades go through the topology provider chain: because the
 * upgrade is performed by {@link WebSocketDispatchFilter} at the dispatch step, a request
 * that an earlier provider rejects is never upgraded, and a request that passes is proxied
 * to the backend with the provider chain's view of the request.
 *
 * <p>The providers are simulated by one servlet filter installed ahead of the dispatch filter
 * (see {@link WebsocketEchoTestBase#wsAuthFilter}): it authenticates a bearer credential and
 * then wraps the request the way identity assertion does. This exercises the real
 * {@link KnoxWebSocketCreator} / {@link ProxyWebSocketAdapter} proxying path. The real
 * deployment path (service definitions, provider contributors, the gateway filter chain) is
 * covered by {@code GatewayWebsocketAuthFuncTest} in gateway-test.</p>
 */
public class WebsocketAuthDispatchTest extends WebsocketEchoTestBase {

  private static final String GOOD_CREDENTIAL = "Bearer good";
  private static final String ASSERTED_USER = "alice";
  private static final String ASSERTED_USER_HEADER = "X-Asserted-User";
  /** Ask the backend to reply with the query string of the handshake it received. */
  private static final String QUERY = "query?";
  /** Ask the backend to reply with the {@link #ASSERTED_USER_HEADER} it received. */
  private static final String HEADER = "header?";

  private final HttpClient client = HttpClient.newHttpClient();

  public WebsocketAuthDispatchTest() {
    super();
  }

  @BeforeClass
  public static void setUpBeforeClass() throws Exception {
    WebsocketEchoTestBase.setUpBeforeClass();
    handler = new ReportingHandler();
    wsAuthFilter = new AuthAndAssertFilter();
    WebsocketEchoTestBase.startServers("ws");
  }

  @AfterClass
  public static void tearDownAfterClass() {
    WebsocketEchoTestBase.tearDownAfterClass();
    handler = null;
  }

  private static URI echoUri(final String query) {
    return URI.create(serverUri.toString() + "gateway/websocket/ws" + (query == null ? "" : "?" + query));
  }

  private WebSocket connect(final ClientSocket socket, final String query) throws Exception {
    return client.newWebSocketBuilder().header("Authorization", GOOD_CREDENTIAL)
        .buildAsync(echoUri(query), socket).get(5, TimeUnit.SECONDS);
  }

  private static String ask(final WebSocket session, final ClientSocket socket, final String message)
      throws Exception {
    session.sendText(message, true).get(5, TimeUnit.SECONDS);
    return socket.messages.poll(5, TimeUnit.SECONDS);
  }

  /**
   * No credential: the provider rejects the handshake with 401 before the dispatch step, so
   * the upgrade fails with exactly that status and no session is established.
   */
  @Test
  public void testUnauthenticatedUpgradeRefusedWith401() throws Exception {
    try {
      client.newWebSocketBuilder().buildAsync(echoUri(null), new ClientSocket()).get(5, TimeUnit.SECONDS).abort();
      Assert.fail("Unauthenticated WebSocket upgrade should have been refused");
    } catch (final ExecutionException e) {
      Assert.assertTrue("Expected a refused handshake but got " + e.getCause(),
          e.getCause() instanceof WebSocketHandshakeException);
      Assert.assertEquals(HttpServletResponse.SC_UNAUTHORIZED,
          ((WebSocketHandshakeException) e.getCause()).getResponse().statusCode());
    }
  }

  /** Valid credential: the request reaches the dispatch step, is upgraded and proxied. */
  @Test
  public void testAuthenticatedUpgradeEchoes() throws Exception {
    final ClientSocket socket = new ClientSocket();
    final WebSocket session = connect(socket, null);
    try {
      Assert.assertEquals("Echo", ask(session, socket, "Echo"));
    } finally {
      session.abort();
    }
  }

  /**
   * The backend handshake carries the provider chain's view of the request: a client-supplied
   * {@code doAs} is scrubbed and the asserted principal is sent instead, and headers added by
   * the chain are forwarded.
   */
  @Test
  public void testBackendReceivesIdentityAssertedRequest() throws Exception {
    final ClientSocket socket = new ClientSocket();
    final WebSocket session = connect(socket, "doAs=admin&kernel=k1");
    try {
      final String backendQuery = ask(session, socket, QUERY);
      Assert.assertNotNull("backend did not report its query", backendQuery);
      Assert.assertFalse("client doAs reached the backend: " + backendQuery,
          backendQuery.toLowerCase(Locale.ROOT).contains("doas"));
      Assert.assertTrue(backendQuery, backendQuery.contains("kernel=k1"));
      Assert.assertTrue(backendQuery, backendQuery.contains("user.name=" + ASSERTED_USER));

      Assert.assertEquals(ASSERTED_USER, ask(session, socket, HEADER));
    } finally {
      session.abort();
    }
  }

  /**
   * Sessions live on the server's WebSocket container and run in the server's context, not
   * the topology's, so a topology redeploy (its context stopping) does not close the sessions
   * already open.
   */
  @Test
  public void testOpenSessionSurvivesTopologyContextStop() throws Exception {
    final ClientSocket socket = new ClientSocket();
    final WebSocket session = connect(socket, null);
    try {
      Assert.assertEquals("before", ask(session, socket, "before"));
      topologyContext.stop();
      Assert.assertEquals("session dropped when the topology context stopped (close: " + socket.closed.get() + ")",
          "after", ask(session, socket, "after"));
      Assert.assertFalse(session.isInputClosed());
    } finally {
      session.abort();
      if (!topologyContext.isStarted()) {
        topologyContext.start();
      }
    }
  }

  /**
   * The backend client container that each proxied session starts registers itself with the
   * context its thread is in. Sessions run in the server's context, so no container is left
   * registered on the topology context (one per connection, until the next redeploy).
   */
  @Test
  public void testProxiedSessionLeavesNoBeanOnTopologyContext() throws Exception {
    final ClientSocket socket = new ClientSocket();
    final WebSocket session = connect(socket, null);
    try {
      Assert.assertEquals("Echo", ask(session, socket, "Echo"));
      Assert.assertTrue("backend client container registered on the topology context: "
              + topologyContext.getBeans(jakarta.websocket.WebSocketContainer.class),
          topologyContext.getBeans(jakarta.websocket.WebSocketContainer.class).isEmpty());
    } finally {
      session.abort();
    }
  }

  /**
   * Stand-in for the provider chain: authentication (bearer credential, else 401) followed by
   * identity assertion, which scrubs client-supplied {@code doAs}/{@code user.name} from the
   * query string, asserts the principal, and adds a header.
   */
  public static class AuthAndAssertFilter implements Filter {
    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
        throws IOException, ServletException {
      final HttpServletRequest httpRequest = (HttpServletRequest) request;
      if (!GOOD_CREDENTIAL.equals(httpRequest.getHeader("Authorization"))) {
        ((HttpServletResponse) response).sendError(HttpServletResponse.SC_UNAUTHORIZED);
        return;
      }
      chain.doFilter(new AssertedRequest(httpRequest), response);
    }
  }

  private static class AssertedRequest extends HttpServletRequestWrapper {
    AssertedRequest(final HttpServletRequest request) {
      super(request);
    }

    @Override
    public String getQueryString() {
      final List<String> params = new ArrayList<>();
      final String query = super.getQueryString();
      if (query != null) {
        for (String param : query.split("&")) {
          final String name = param.split("=", 2)[0];
          if (!"doAs".equalsIgnoreCase(name) && !"user.name".equalsIgnoreCase(name)) {
            params.add(param);
          }
        }
      }
      params.add("user.name=" + ASSERTED_USER);
      return String.join("&", params);
    }

    @Override
    public String getHeader(final String name) {
      return ASSERTED_USER_HEADER.equalsIgnoreCase(name) ? ASSERTED_USER : super.getHeader(name);
    }

    @Override
    public Enumeration<String> getHeaders(final String name) {
      return ASSERTED_USER_HEADER.equalsIgnoreCase(name)
          ? Collections.enumeration(Collections.singletonList(ASSERTED_USER)) : super.getHeaders(name);
    }

    @Override
    public Enumeration<String> getHeaderNames() {
      final List<String> names = Collections.list(super.getHeaderNames());
      names.add(ASSERTED_USER_HEADER);
      return Collections.enumeration(names);
    }
  }

  /** Backend that echoes, and on request reports what its handshake carried. */
  public static class ReportingHandler extends AbstractWebSocketHandler {
    @Override
    protected void configure(ServerWebSocketContainer container) {
    }

    @Override
    public Object createWebSocket(ServerUpgradeRequest req, ServerUpgradeResponse resp, Callback callback) {
      final HttpField asserted = req.getHeaders().getField(ASSERTED_USER_HEADER);
      return new ReportingSocket(req.getHttpURI().getQuery(), asserted == null ? null : asserted.getValue());
    }
  }

  public static class ReportingSocket extends EchoSocket {
    private final String query;
    private final String assertedUser;
    private Session session;

    ReportingSocket(final String query, final String assertedUser) {
      this.query = query;
      this.assertedUser = assertedUser;
    }

    @Override
    public void onWebSocketOpen(final Session session) {
      super.onWebSocketOpen(session);
      this.session = session;
    }

    @Override
    public void onWebSocketText(final String message) {
      if (QUERY.equals(message)) {
        session.sendText(String.valueOf(query), org.eclipse.jetty.websocket.api.Callback.NOOP);
      } else if (HEADER.equals(message)) {
        session.sendText(String.valueOf(assertedUser), org.eclipse.jetty.websocket.api.Callback.NOOP);
      } else {
        super.onWebSocketText(message);
      }
    }
  }

  public static class ClientSocket implements WebSocket.Listener {
    final BlockingQueue<String> messages = new LinkedBlockingQueue<>();
    private final StringBuilder partial = new StringBuilder();
    final AtomicReference<String> closed = new AtomicReference<>();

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

    @Override
    public CompletionStage<?> onClose(final WebSocket webSocket, final int statusCode, final String reason) {
      closed.set(statusCode + " " + reason);
      return null;
    }
  }
}
