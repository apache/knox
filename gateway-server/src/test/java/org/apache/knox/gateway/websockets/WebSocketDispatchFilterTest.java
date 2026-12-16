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

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.websocket.WebSocketContainer;

import org.apache.knox.gateway.config.GatewayConfig;
import org.apache.knox.gateway.config.impl.GatewayConfigImpl;
import org.apache.knox.gateway.services.GatewayServices;
import org.apache.knox.test.TestUtils;
import org.easymock.EasyMock;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.util.component.LifeCycle;
import org.eclipse.jetty.websocket.api.Callback;
import org.eclipse.jetty.websocket.api.Session;
import org.eclipse.jetty.websocket.api.StatusCode;
import org.eclipse.jetty.websocket.server.ServerWebSocketContainer;
import org.junit.Assert;
import org.junit.Test;

import java.lang.reflect.Field;
import java.net.URI;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Unit tests for the pieces of the dispatch-step WebSocket upgrade that are not exercised by
 * the end-to-end harness tests: the feature kill switch, the guarded server-scoped lookups,
 * the anchoring of the Web Shell mapping, and cleanup after a failed backend connect.
 */
public class WebSocketDispatchFilterTest {

  private static final int THREADS = 16;

  private static GatewayConfig websocketConfig(final boolean enabled) {
    final GatewayConfig config = EasyMock.createNiceMock(GatewayConfig.class);
    EasyMock.expect(config.isWebsocketEnabled()).andReturn(enabled).anyTimes();
    EasyMock.expect(config.getGatewayPath()).andReturn("gateway").anyTimes();
    EasyMock.expect(config.getWebsocketMaxTextMessageSize())
        .andReturn(GatewayConfigImpl.DEFAULT_WEBSOCKET_MAX_TEXT_MESSAGE_SIZE).anyTimes();
    EasyMock.expect(config.getWebsocketMaxBinaryMessageSize())
        .andReturn(GatewayConfigImpl.DEFAULT_WEBSOCKET_MAX_BINARY_MESSAGE_SIZE).anyTimes();
    EasyMock.expect(config.getWebsocketMaxTextMessageBufferSize())
        .andReturn(GatewayConfigImpl.DEFAULT_WEBSOCKET_MAX_TEXT_MESSAGE_BUFFER_SIZE).anyTimes();
    EasyMock.expect(config.getWebsocketMaxBinaryMessageBufferSize())
        .andReturn(GatewayConfigImpl.DEFAULT_WEBSOCKET_MAX_BINARY_MESSAGE_BUFFER_SIZE).anyTimes();
    EasyMock.expect(config.getWebsocketInputBufferSize())
        .andReturn(GatewayConfigImpl.DEFAULT_WEBSOCKET_INPUT_BUFFER_SIZE).anyTimes();
    EasyMock.expect(config.getWebsocketAsyncWriteTimeout())
        .andReturn(GatewayConfigImpl.DEFAULT_WEBSOCKET_ASYNC_WRITE_TIMEOUT).anyTimes();
    EasyMock.expect(config.getWebsocketIdleTimeout())
        .andReturn(GatewayConfigImpl.DEFAULT_WEBSOCKET_IDLE_TIMEOUT).anyTimes();
    EasyMock.replay(config);
    return config;
  }

  /**
   * With gateway.websocket.feature.enabled=false an upgrade request is not upgraded: it
   * continues to the HTTP dispatch, as it did before WebSocket upgrades moved into the
   * topology.
   */
  @Test
  public void testUpgradeNotPerformedWhenWebsocketDisabled() throws Exception {
    final ServletContext servletContext = EasyMock.createNiceMock(ServletContext.class);
    EasyMock.expect(servletContext.getAttribute(GatewayConfig.GATEWAY_CONFIG_ATTRIBUTE))
        .andReturn(websocketConfig(false)).anyTimes();
    EasyMock.expect(servletContext.getAttribute(GatewayServices.GATEWAY_SERVICES_ATTRIBUTE))
        .andReturn(EasyMock.createNiceMock(GatewayServices.class)).anyTimes();

    final HttpServletRequest request = EasyMock.createNiceMock(HttpServletRequest.class);
    EasyMock.expect(request.getHeader("Upgrade")).andReturn("websocket").anyTimes();
    EasyMock.expect(request.getServletContext()).andReturn(servletContext).anyTimes();

    final HttpServletResponse response = EasyMock.createNiceMock(HttpServletResponse.class);
    EasyMock.expect(response.isCommitted()).andReturn(false).anyTimes();

    final FilterChain chain = EasyMock.createMock(FilterChain.class);
    chain.doFilter(request, response);
    EasyMock.expectLastCall().once();

    EasyMock.replay(servletContext, request, response, chain);

    new WebSocketDispatchFilter().doFilter(request, response, chain);

    EasyMock.verify(chain);
  }

  /**
   * Filters are created and initialized lazily, possibly on several request threads at once,
   * so the server-scoped container lookup must hand every caller the same, started container.
   */
  @Test
  public void testConcurrentServerContainerLookupsShareOneStartedContainer() throws Exception {
    final Server server = new Server();
    server.start();
    try {
      final GatewayConfig config = websocketConfig(true);
      final List<ServerWebSocketContainer> containers =
          runConcurrently(() -> GatewayWebsocketHandler.ensureServerContainer(server, config));

      final Set<ServerWebSocketContainer> distinct = new HashSet<>(containers);
      Assert.assertEquals("one container per server", 1, distinct.size());
      final ServerWebSocketContainer container = distinct.iterator().next();
      Assert.assertTrue(container.isStarted());
      Assert.assertEquals(1, server.getBeans(ServerWebSocketContainer.class).size());
      Assert.assertTrue("container should be stopped with the server", server.isManaged(container));
    } finally {
      server.stop();
    }
  }

  /** Likewise every upgrade on a server shares one creator, and so one worker pool. */
  @Test
  public void testConcurrentCreatorLookupsShareOneCreator() throws Exception {
    final Server server = new Server();
    final GatewayConfig config = websocketConfig(true);
    final GatewayServices services = EasyMock.createNiceMock(GatewayServices.class);
    final List<KnoxWebSocketCreator> creators =
        runConcurrently(() -> KnoxWebSocketCreator.ensure(server, config, services));
    Assert.assertEquals("one creator per server", 1, new HashSet<>(creators).size());
  }

  /** The Web Shell mapping matches only {@code /<gatewayPath>/webshell}. */
  @Test
  public void testWebshellMappingAnchoredToGatewayPath() {
    final String spec = GatewayWebsocketHandler.webshellPathSpec(websocketConfig(true));
    Assert.assertTrue(spec, spec.startsWith("regex|"));
    final Pattern pattern = Pattern.compile(spec.substring("regex|".length()));

    Assert.assertTrue(pattern.matcher("/gateway/webshell").matches());
    Assert.assertFalse("default-topology path", pattern.matcher("/svc/webshell").matches());
    Assert.assertFalse("topology service path", pattern.matcher("/gateway/sandbox/webshell").matches());
    Assert.assertFalse(pattern.matcher("/gatewayx/webshell").matches());
  }

  /**
   * When the backend cannot be reached the client is closed with 1011 and the backend client
   * container is stopped straight away, not when the close handshake or idle timeout ends.
   */
  @Test
  public void testFailedBackendConnectClosesClientAndStopsBackendContainer() throws Exception {
    final URI deadBackend = URI.create("ws://localhost:" + TestUtils.findFreePort() + "/");
    final ExecutorService pool = Executors.newSingleThreadExecutor();
    try {
      final Session frontend = EasyMock.createNiceMock(Session.class);
      EasyMock.expect(frontend.isOpen()).andReturn(true).anyTimes();
      frontend.close(EasyMock.eq(StatusCode.SERVER_ERROR), EasyMock.anyString(), EasyMock.anyObject(Callback.class));
      EasyMock.expectLastCall().once();
      EasyMock.replay(frontend);

      final ProxyWebSocketAdapter adapter = new ProxyWebSocketAdapter(deadBackend, pool, null, websocketConfig(true));
      adapter.onWebSocketOpen(frontend);

      EasyMock.verify(frontend);
      final Field containerField = ProxyWebSocketAdapter.class.getDeclaredField("container");
      containerField.setAccessible(true);
      final WebSocketContainer backendContainer = (WebSocketContainer) containerField.get(adapter);
      Assert.assertTrue(backendContainer instanceof LifeCycle);
      final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
      while (!((LifeCycle) backendContainer).isStopped() && System.nanoTime() < deadline) {
        TimeUnit.MILLISECONDS.sleep(20);
      }
      Assert.assertTrue("backend client container still running", ((LifeCycle) backendContainer).isStopped());
    } finally {
      pool.shutdownNow();
    }
  }

  /**
   * The backend query keeps the client's own parameters as sent, drops every client-supplied
   * impersonation parameter (however it is spelled or encoded), and carries the principal
   * identity assertion set.
   */
  @Test
  public void testBackendQueryAppliesIdentityAssertion() {
    final Set<String> impersonation = KnoxWebSocketCreator.impersonationParams(null);
    final String query = KnoxWebSocketCreator.backendQuery(
        "doAs=admin&session_id=s1&DOAS=x&doA%73=y&user.name=mallory&q=a%20b",
        "user.name=alice", impersonation);
    Assert.assertEquals("session_id=s1&q=a%20b&user.name=alice", query);
  }

  /** Parameters identity assertion is configured to scrub are dropped as well. */
  @Test
  public void testBackendQueryScrubsConfiguredImpersonationParams() {
    final ServletContext servletContext = EasyMock.createNiceMock(ServletContext.class);
    EasyMock.expect(servletContext.getInitParameter(KnoxWebSocketCreator.IMPERSONATION_PARAMS))
        .andReturn(" proxyUser , other ").anyTimes();
    EasyMock.replay(servletContext);

    final Set<String> impersonation = KnoxWebSocketCreator.impersonationParams(servletContext);
    Assert.assertTrue(impersonation.contains("doas"));
    Assert.assertTrue(impersonation.contains("user.name"));
    Assert.assertTrue(impersonation.contains("PROXYUSER"));
    Assert.assertEquals("k=v&user.name=alice",
        KnoxWebSocketCreator.backendQuery("proxyUser=root&k=v&other=1", "user.name=alice", impersonation));
  }

  /** A name that cannot be decoded is dropped rather than forwarded unchecked. */
  @Test
  public void testBackendQueryDropsUndecodableNames() {
    Assert.assertNull(KnoxWebSocketCreator.backendQuery("do%zzAs=admin", null,
        KnoxWebSocketCreator.impersonationParams(null)));
  }

  private static <T> List<T> runConcurrently(final Callable<T> task) throws Exception {
    final ExecutorService executor = Executors.newFixedThreadPool(THREADS);
    try {
      final CountDownLatch start = new CountDownLatch(1);
      final List<Future<T>> futures = new ArrayList<>();
      for (int i = 0; i < THREADS; i++) {
        futures.add(executor.submit(() -> {
          start.await();
          return task.call();
        }));
      }
      start.countDown();
      final List<T> results = new ArrayList<>();
      for (Future<T> future : futures) {
        results.add(future.get(10, TimeUnit.SECONDS));
      }
      return results;
    } finally {
      executor.shutdownNow();
    }
  }
}
