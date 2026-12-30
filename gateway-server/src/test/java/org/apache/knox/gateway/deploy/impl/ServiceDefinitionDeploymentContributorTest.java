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
package org.apache.knox.gateway.deploy.impl;

import org.apache.knox.gateway.config.GatewayConfig;
import org.apache.knox.gateway.deploy.DeploymentContext;
import org.apache.knox.gateway.deploy.ProviderDeploymentContributor;
import org.apache.knox.gateway.descriptor.FilterDescriptor;
import org.apache.knox.gateway.descriptor.FilterParamDescriptor;
import org.apache.knox.gateway.descriptor.ResourceDescriptor;
import org.apache.knox.gateway.descriptor.impl.GatewayDescriptorImpl;
import org.apache.knox.gateway.dispatch.GatewayDispatchFilter;
import org.apache.knox.gateway.filter.rewrite.api.UrlRewriteRulesDescriptor;
import org.apache.knox.gateway.service.definition.CustomDispatch;
import org.apache.knox.gateway.service.definition.Rewrite;
import org.apache.knox.gateway.service.definition.Route;
import org.apache.knox.gateway.service.definition.ServiceDefinition;
import org.apache.knox.gateway.topology.Provider;
import org.apache.knox.gateway.topology.Service;
import org.apache.knox.gateway.topology.Topology;
import org.apache.knox.gateway.websockets.WebSocketDispatchFilter;
import org.easymock.EasyMock;
import org.junit.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.fail;

public class ServiceDefinitionDeploymentContributorTest {

  @Test
  public void testServiceLoader() throws Exception {
    ServiceLoader loader = ServiceLoader.load( ProviderDeploymentContributor.class );
    Iterator iterator = loader.iterator();
    assertThat( "Service iterator empty.", iterator.hasNext() );
    while( iterator.hasNext() ) {
      Object object = iterator.next();
      if( object instanceof ServiceDefinitionDeploymentContributor ) {
        fail("The ServiceDefinition deployment contributor is not meant to be loaded using the service loader mechanism");
      }
    }
  }

  /*
   * Test that service param useTwoWaySsl in topologies overrides the corresponding custom dispatch property.
   */
  @Test
  public void testServiceAttributeUseTwoWaySSLParamOverride() throws Exception {

    final String TEST_SERVICE_ROLE     = "Test";
    final String USE_TWO_WAY_SSL_PARAM = "useTwoWaySsl";

    UrlRewriteRulesDescriptor clusterRules = EasyMock.createNiceMock(UrlRewriteRulesDescriptor.class);
    EasyMock.replay(clusterRules);

    UrlRewriteRulesDescriptor svcRules = EasyMock.createNiceMock(UrlRewriteRulesDescriptor.class);
    EasyMock.replay(svcRules);

    ServiceDefinition svcDef = EasyMock.createNiceMock(ServiceDefinition.class);
    EasyMock.expect(svcDef.getRole()).andReturn(TEST_SERVICE_ROLE).anyTimes();
    List<Route> svcRoutes = new ArrayList<>();
    Route route = EasyMock.createNiceMock(Route.class);
    List<Rewrite> filters = new ArrayList<>();
    EasyMock.expect(route.getRewrites()).andReturn(filters).anyTimes();
    svcRoutes.add(route);
    EasyMock.replay(route);
    EasyMock.expect(svcDef.getRoutes()).andReturn(svcRoutes).anyTimes();
    CustomDispatch cd = EasyMock.createNiceMock(CustomDispatch.class);
    EasyMock.expect(cd.getClassName()).andReturn("TestDispatch").anyTimes();
    EasyMock.expect(cd.getHaClassName()).andReturn("TestHADispatch").anyTimes();
    EasyMock.expect(cd.getHaContributorName()).andReturn(null).anyTimes();

    // Let useTwoWaySsl be FALSE by default
    EasyMock.expect(cd.getUseTwoWaySsl()).andReturn(false).anyTimes();

    EasyMock.replay(cd);
    EasyMock.expect(svcDef.getDispatch()).andReturn(cd).anyTimes();
    EasyMock.replay(svcDef);

    ServiceDefinitionDeploymentContributor sddc = new ServiceDefinitionDeploymentContributor(svcDef, svcRules);

    DeploymentContext context = EasyMock.createNiceMock(DeploymentContext.class);
    EasyMock.expect(context.getDescriptor("rewrite")).andReturn(clusterRules).anyTimes();
    GatewayConfig gc = EasyMock.createNiceMock(GatewayConfig.class);
    EasyMock.expect(gc.isXForwardedEnabled()).andReturn(false).anyTimes();
    EasyMock.expect(gc.isCookieScopingToPathEnabled()).andReturn(false).anyTimes();
    EasyMock.replay(gc);
    EasyMock.expect(context.getGatewayConfig()).andReturn(gc).anyTimes();

    // Configure the HaProvider
    Topology topology = EasyMock.createNiceMock(Topology.class);
    List<Provider> providers = new ArrayList<>();
    Provider haProvider = EasyMock.createNiceMock(Provider.class);
    EasyMock.expect(haProvider.getRole()).andReturn("ha").anyTimes();
    EasyMock.expect(haProvider.isEnabled()).andReturn(true).anyTimes();
    Map<String, String> providerParams = new HashMap<>();
    providerParams.put(TEST_SERVICE_ROLE, "whatever");
    EasyMock.expect(haProvider.getParams()).andReturn(providerParams).anyTimes();

    EasyMock.replay(haProvider);
    providers.add(haProvider);
    EasyMock.expect(topology.getProviders()).andReturn(providers).anyTimes();
    EasyMock.replay(topology);
    EasyMock.expect(context.getTopology()).andReturn(topology).anyTimes();

    TestGatewayDescriptor gd = new TestGatewayDescriptor();
    EasyMock.expect(context.getGatewayDescriptor()).andReturn(gd).anyTimes();
    EasyMock.replay(context);

    // Configure the service with the useTwoWaySsl param to OVERRIDE the value in the service definition
    Service service = EasyMock.createNiceMock(Service.class);
    Map<String, String> svcParams = new HashMap<>();
    svcParams.put(USE_TWO_WAY_SSL_PARAM, "true");
    EasyMock.expect(service.getParams()).andReturn(svcParams).anyTimes();
    EasyMock.replay(service);

    sddc.contributeService(context, service);

    List<ResourceDescriptor> resources = gd.resources();
    assertEquals(1, resources.size());
    ResourceDescriptor res = resources.get(0);
    assertNotNull(res);
    List<FilterDescriptor> filterList = res.filters();
    assertEquals(1, filterList.size());
    FilterDescriptor f = filterList.get(0);
    assertNotNull(f);
    assertEquals("dispatch", f.role());
    List<FilterParamDescriptor> fParams = f.params();
    assertNotNull(fParams);

    // Collect the values of filter params named useTwoWaySsl
    List<String> useTwoWaySslFilterParamValues = new ArrayList<>();
    for (FilterParamDescriptor param : fParams) {
      if (param.name().equals(USE_TWO_WAY_SSL_PARAM)) {
        useTwoWaySslFilterParamValues.add(param.value());
      }
    }

    assertEquals("Expected only a single filter param named " + USE_TWO_WAY_SSL_PARAM,
                 1, useTwoWaySslFilterParamValues.size());
    assertEquals("Expected the service param to override the service definition value for " + USE_TWO_WAY_SSL_PARAM,
                 "true", useTwoWaySslFilterParamValues.get(0));
  }

  /*
   * Test for a feature that sets dispatch the services defined in a
   * topology. The dispatch is defined per service in a topology.
   * @since 1.2.0
   */
  @Test
  public void testTopologyDispatch() throws Exception {

    final String TEST_SERVICE_ROLE     = "Test";
    final String DISPATCH = "dispatch-impl";
    final String EXPECTED_DISPATCH_CLASS = "org.apache.knox.gateway.hdfs.dispatch.HdfsHttpClientDispatch";
    final String EXPECTED_HA_DISPATCH_CLASS = "org.apache.knox.gateway.hdfs.dispatch.HdfsUIHaDispatch";

    UrlRewriteRulesDescriptor clusterRules = EasyMock.createNiceMock(UrlRewriteRulesDescriptor.class);
    EasyMock.replay(clusterRules);

    UrlRewriteRulesDescriptor svcRules = EasyMock.createNiceMock(UrlRewriteRulesDescriptor.class);
    EasyMock.replay(svcRules);

    ServiceDefinition svcDef = EasyMock.createNiceMock(ServiceDefinition.class);
    EasyMock.expect(svcDef.getRole()).andReturn(TEST_SERVICE_ROLE).anyTimes();
    List<Route> svcRoutes = new ArrayList<>();
    Route route = EasyMock.createNiceMock(Route.class);
    List<Rewrite> filters = new ArrayList<>();
    EasyMock.expect(route.getRewrites()).andReturn(filters).anyTimes();
    svcRoutes.add(route);
    EasyMock.replay(route);
    EasyMock.expect(svcDef.getRoutes()).andReturn(svcRoutes).anyTimes();

    CustomDispatch serviceDispatch = EasyMock.createNiceMock(CustomDispatch.class);
    EasyMock.expect(serviceDispatch.getClassName()).andReturn("TestDispatch").anyTimes();
    EasyMock.expect(serviceDispatch.getHaClassName()).andReturn("TestHADispatch").anyTimes();
    EasyMock.expect(serviceDispatch.getHaContributorName()).andReturn(null).anyTimes();
    EasyMock.expect(serviceDispatch.getUseTwoWaySsl()).andReturn(false).anyTimes();
    EasyMock.replay(serviceDispatch);

    EasyMock.expect(svcDef.getDispatch()).andReturn(serviceDispatch).anyTimes();
    EasyMock.replay(svcDef);

    ServiceDefinitionDeploymentContributor sddc = new ServiceDefinitionDeploymentContributor(svcDef, svcRules);

    DeploymentContext context = EasyMock.createNiceMock(DeploymentContext.class);
    EasyMock.expect(context.getDescriptor("rewrite")).andReturn(clusterRules).anyTimes();
    GatewayConfig gc = EasyMock.createNiceMock(GatewayConfig.class);
    EasyMock.expect(gc.isXForwardedEnabled()).andReturn(false).anyTimes();
    EasyMock.expect(gc.isCookieScopingToPathEnabled()).andReturn(false).anyTimes();
    EasyMock.replay(gc);
    EasyMock.expect(context.getGatewayConfig()).andReturn(gc).anyTimes();

    /* dispatch configured in topology */
    CustomDispatch topologyDispatch = EasyMock.createNiceMock(CustomDispatch.class);
    EasyMock.expect(topologyDispatch.getClassName()).andReturn(EXPECTED_DISPATCH_CLASS).anyTimes();
    EasyMock.expect(topologyDispatch.getHaClassName()).andReturn(EXPECTED_HA_DISPATCH_CLASS).anyTimes();
    EasyMock.expect(topologyDispatch.getHaContributorName()).andReturn(null).anyTimes();
    EasyMock.expect(topologyDispatch.getUseTwoWaySsl()).andReturn(false).anyTimes();
    EasyMock.replay(topologyDispatch);

    // Configure the topology
    Topology topology = EasyMock.createNiceMock(Topology.class);
    List<Provider> providers = new ArrayList<>();
    Provider haProvider = EasyMock.createNiceMock(Provider.class);
    EasyMock.expect(haProvider.getRole()).andReturn("ha").anyTimes();
    EasyMock.expect(haProvider.isEnabled()).andReturn(true).anyTimes();
    Map<String, String> providerParams = new HashMap<>();
    providerParams.put(TEST_SERVICE_ROLE, "whatever");
    EasyMock.expect(haProvider.getParams()).andReturn(providerParams).anyTimes();

    EasyMock.replay(haProvider);
    providers.add(haProvider);
    EasyMock.expect(topology.getProviders()).andReturn(providers).anyTimes();
    /* mock topology dispatch */
    //EasyMock.expect(topology.getDispatch()).andReturn(topologyDispatch).anyTimes();
    EasyMock.replay(topology);
    EasyMock.expect(context.getTopology()).andReturn(topology).anyTimes();

    TestGatewayDescriptor gd = new TestGatewayDescriptor();
    EasyMock.expect(context.getGatewayDescriptor()).andReturn(gd).anyTimes();
    EasyMock.replay(context);

    // Configure the service with the useTwoWaySsl param to OVERRIDE the value in the service definition
    Service service = EasyMock.createNiceMock(Service.class);
    Map<String, String> svcParams = new HashMap<>();
    EasyMock.expect(service.getParams()).andReturn(svcParams).anyTimes();
    EasyMock.expect(service.getRole()).andReturn(TEST_SERVICE_ROLE).anyTimes();
    EasyMock.expect(service.getUrl()).andReturn("http://localhost:8081").anyTimes();
    EasyMock.expect(service.getDispatch()).andReturn(topologyDispatch).anyTimes();
    EasyMock.replay(service);

    sddc.contributeService(context, service);

    List<ResourceDescriptor> resources = gd.resources();
    assertEquals(1, resources.size());
    ResourceDescriptor res = resources.get(0);
    assertNotNull(res);
    List<FilterDescriptor> filterList = res.filters();
    assertEquals(1, filterList.size());
    FilterDescriptor f = filterList.get(0);
    assertNotNull(f);
    assertEquals("dispatch", f.role());
    List<FilterParamDescriptor> fParams = f.params();
    assertNotNull(fParams);

    // Collect the values of filter params named useTwoWaySsl
    List<String> dispatchImpl = new ArrayList<>();
    for (FilterParamDescriptor param : fParams) {
      if (param.name().equals(DISPATCH)) {
        dispatchImpl.add(param.value());
      }
    }

    assertEquals("Expected the topology dispatch to override the service definition value for dispatch ",
        EXPECTED_HA_DISPATCH_CLASS, dispatchImpl.get(0));

  }

  @Test
  public void testServiceAttributeParameters() throws Exception {
    final String TEST_SERVICE_ROLE     = "Test";

    UrlRewriteRulesDescriptor clusterRules = EasyMock.createNiceMock(UrlRewriteRulesDescriptor.class);
    EasyMock.replay(clusterRules);

    UrlRewriteRulesDescriptor svcRules = EasyMock.createNiceMock(UrlRewriteRulesDescriptor.class);
    EasyMock.replay(svcRules);

    ServiceDefinition svcDef = EasyMock.createNiceMock(ServiceDefinition.class);
    EasyMock.expect(svcDef.getRole()).andReturn(TEST_SERVICE_ROLE).anyTimes();
    List<Route> svcRoutes = new ArrayList<>();
    Route route = EasyMock.createNiceMock(Route.class);
    List<Rewrite> filters = new ArrayList<>();
    EasyMock.expect(route.getRewrites()).andReturn(filters).anyTimes();
    svcRoutes.add(route);
    EasyMock.replay(route);
    EasyMock.expect(svcDef.getRoutes()).andReturn(svcRoutes).anyTimes();
    CustomDispatch cd = EasyMock.createNiceMock(CustomDispatch.class);
    EasyMock.expect(cd.getClassName()).andReturn("TestDispatch").anyTimes();
    EasyMock.expect(cd.getHaClassName()).andReturn("TestHADispatch").anyTimes();
    EasyMock.expect(cd.getHaContributorName()).andReturn(null).anyTimes();

    EasyMock.replay(cd);
    EasyMock.expect(svcDef.getDispatch()).andReturn(cd).anyTimes();
    EasyMock.replay(svcDef);

    ServiceDefinitionDeploymentContributor sddc = new ServiceDefinitionDeploymentContributor(svcDef, svcRules);

    DeploymentContext context = EasyMock.createNiceMock(DeploymentContext.class);
    EasyMock.expect(context.getDescriptor("rewrite")).andReturn(clusterRules).anyTimes();
    GatewayConfig gc = EasyMock.createNiceMock(GatewayConfig.class);
    EasyMock.expect(gc.isXForwardedEnabled()).andReturn(false).anyTimes();
    EasyMock.expect(gc.isCookieScopingToPathEnabled()).andReturn(false).anyTimes();
    EasyMock.replay(gc);
    EasyMock.expect(context.getGatewayConfig()).andReturn(gc).anyTimes();

    // Configure the HaProvider
    Topology topology = EasyMock.createNiceMock(Topology.class);
    List<Provider> providers = new ArrayList<>();
    Provider haProvider = EasyMock.createNiceMock(Provider.class);
    EasyMock.expect(haProvider.getRole()).andReturn("ha").anyTimes();
    EasyMock.expect(haProvider.isEnabled()).andReturn(true).anyTimes();
    Map<String, String> providerParams = new HashMap<>();
    providerParams.put(TEST_SERVICE_ROLE, "whatever");
    EasyMock.expect(haProvider.getParams()).andReturn(providerParams).anyTimes();

    EasyMock.replay(haProvider);
    providers.add(haProvider);
    EasyMock.expect(topology.getProviders()).andReturn(providers).anyTimes();
    EasyMock.replay(topology);
    EasyMock.expect(context.getTopology()).andReturn(topology).anyTimes();

    TestGatewayDescriptor gd = new TestGatewayDescriptor();
    EasyMock.expect(context.getGatewayDescriptor()).andReturn(gd).anyTimes();
    EasyMock.replay(context);

    // Configure the service with the useTwoWaySsl param to OVERRIDE the value in the service definition
    Service service = EasyMock.createNiceMock(Service.class);
    Map<String, String> svcParams = new HashMap<>();
    svcParams.put("test1", "test1abc");
    svcParams.put("test2", "test2def");
    EasyMock.expect(service.getParams()).andReturn(svcParams).anyTimes();
    EasyMock.replay(service);

    sddc.contributeService(context, service);

    assertEquals(1, gd.resources().size());
    ResourceDescriptor res = gd.resources().get(0);
    assertNotNull(res);
    List<FilterDescriptor> filterList = res.filters();
    assertEquals(1, filterList.size());
    FilterDescriptor f = filterList.get(0);
    assertNotNull(f);
    assertEquals("dispatch", f.role());
    List<FilterParamDescriptor> fParams = f.params();
    assertNotNull(fParams);

    Map<String, String> fparamKeyVal = new HashMap<>();
    for(FilterParamDescriptor fparam : fParams) {
      fparamKeyVal.put(fparam.name(), fparam.value());
    }

    assertEquals("test1abc", fparamKeyVal.get("test1"));
    assertEquals("test2def", fparamKeyVal.get("test2"));
  }

  /*
   * WebSocket upgrades are performed by a filter placed in front of whichever dispatch a
   * service resolves to, for every service, so the upgrade always runs behind the provider
   * chain and no service (custom, HA or topology-overridden) has to opt in.
   */

  @Test
  public void testWebSocketUpgradePrecedesHaDispatch() throws Exception {
    final List<FilterDescriptor> filters =
        contributeDispatchFilters(true, true, dispatch("TestDispatch", "TestHADispatch"), null);
    assertWebSocketUpgradeThenDispatch(filters, "TestHADispatch");
  }

  @Test
  public void testWebSocketUpgradePrecedesTopologyDispatchOverride() throws Exception {
    final List<FilterDescriptor> filters = contributeDispatchFilters(true, false,
        dispatch("TestDispatch", "TestHADispatch"), dispatch("TopologyDispatch", null));
    assertWebSocketUpgradeThenDispatch(filters, "TopologyDispatch");
  }

  @Test
  public void testWebSocketUpgradePrecedesDefaultDispatch() throws Exception {
    // Default dispatch is contributed through the context (the "http-client" contributor),
    // after the upgrade filter has been added to the resource.
    final List<FilterDescriptor> filters = contributeDispatchFilters(true, false, null, null);
    assertEquals(1, filters.size());
    assertEquals(ServiceDefinitionDeploymentContributor.WEBSOCKET_UPGRADE_FILTER_NAME, filters.get(0).name());
    assertEquals("dispatch", filters.get(0).role());
    assertEquals(WebSocketDispatchFilter.class.getName(), filters.get(0).impl());
  }

  @Test
  public void testNoWebSocketUpgradeWhenWebsocketDisabled() throws Exception {
    final List<FilterDescriptor> filters =
        contributeDispatchFilters(false, true, dispatch("TestDispatch", "TestHADispatch"), null);
    assertEquals(1, filters.size());
    assertEquals(GatewayDispatchFilter.class.getName(), filters.get(0).impl());
  }

  private static void assertWebSocketUpgradeThenDispatch(final List<FilterDescriptor> filters,
                                                         final String dispatchImpl) {
    assertEquals(2, filters.size());
    assertEquals(ServiceDefinitionDeploymentContributor.WEBSOCKET_UPGRADE_FILTER_NAME, filters.get(0).name());
    assertEquals(WebSocketDispatchFilter.class.getName(), filters.get(0).impl());
    assertEquals(GatewayDispatchFilter.class.getName(), filters.get(1).impl());
    String actualDispatchImpl = null;
    for (FilterParamDescriptor param : filters.get(1).params()) {
      if ("dispatch-impl".equals(param.name())) {
        actualDispatchImpl = param.value();
      }
    }
    assertEquals(dispatchImpl, actualDispatchImpl);
  }

  private static CustomDispatch dispatch(final String className, final String haClassName) {
    final CustomDispatch dispatch = EasyMock.createNiceMock(CustomDispatch.class);
    EasyMock.expect(dispatch.getClassName()).andReturn(className).anyTimes();
    EasyMock.expect(dispatch.getHaClassName()).andReturn(haClassName).anyTimes();
    EasyMock.expect(dispatch.getHaContributorName()).andReturn(null).anyTimes();
    EasyMock.expect(dispatch.getContributorName()).andReturn(null).anyTimes();
    EasyMock.replay(dispatch);
    return dispatch;
  }

  /** Contributes a one-route WEBSOCKET service and returns the filters on its resource. */
  private static List<FilterDescriptor> contributeDispatchFilters(final boolean websocketEnabled,
      final boolean haEnabled, final CustomDispatch serviceDefinitionDispatch,
      final CustomDispatch topologyDispatch) throws Exception {
    final String role = "WEBSOCKET";

    final ServiceDefinition svcDef = EasyMock.createNiceMock(ServiceDefinition.class);
    EasyMock.expect(svcDef.getRole()).andReturn(role).anyTimes();
    final Route route = EasyMock.createNiceMock(Route.class);
    EasyMock.expect(route.getRewrites()).andReturn(new ArrayList<>()).anyTimes();
    EasyMock.replay(route);
    final List<Route> routes = new ArrayList<>();
    routes.add(route);
    EasyMock.expect(svcDef.getRoutes()).andReturn(routes).anyTimes();
    EasyMock.expect(svcDef.getDispatch()).andReturn(serviceDefinitionDispatch).anyTimes();
    EasyMock.replay(svcDef);

    final UrlRewriteRulesDescriptor rules = EasyMock.createNiceMock(UrlRewriteRulesDescriptor.class);
    EasyMock.replay(rules);

    final GatewayConfig gc = EasyMock.createNiceMock(GatewayConfig.class);
    EasyMock.expect(gc.isWebsocketEnabled()).andReturn(websocketEnabled).anyTimes();
    EasyMock.replay(gc);

    final Topology topology = EasyMock.createNiceMock(Topology.class);
    final List<Provider> providers = new ArrayList<>();
    if (haEnabled) {
      final Provider haProvider = EasyMock.createNiceMock(Provider.class);
      EasyMock.expect(haProvider.getRole()).andReturn("ha").anyTimes();
      EasyMock.expect(haProvider.isEnabled()).andReturn(true).anyTimes();
      final Map<String, String> haParams = new HashMap<>();
      haParams.put(role, "enabled=true");
      EasyMock.expect(haProvider.getParams()).andReturn(haParams).anyTimes();
      EasyMock.replay(haProvider);
      providers.add(haProvider);
    }
    EasyMock.expect(topology.getProviders()).andReturn(providers).anyTimes();
    EasyMock.replay(topology);

    final TestGatewayDescriptor gd = new TestGatewayDescriptor();
    final DeploymentContext context = EasyMock.createNiceMock(DeploymentContext.class);
    EasyMock.expect(context.getDescriptor("rewrite")).andReturn(rules).anyTimes();
    EasyMock.expect(context.getGatewayConfig()).andReturn(gc).anyTimes();
    EasyMock.expect(context.getTopology()).andReturn(topology).anyTimes();
    EasyMock.expect(context.getGatewayDescriptor()).andReturn(gd).anyTimes();
    EasyMock.replay(context);

    final Service service = EasyMock.createNiceMock(Service.class);
    EasyMock.expect(service.getRole()).andReturn(role).anyTimes();
    EasyMock.expect(service.getParams()).andReturn(new HashMap<>()).anyTimes();
    EasyMock.expect(service.getDispatch()).andReturn(topologyDispatch).anyTimes();
    EasyMock.replay(service);

    new ServiceDefinitionDeploymentContributor(svcDef, rules).contributeService(context, service);

    final List<ResourceDescriptor> resources = gd.resources();
    assertEquals(1, resources.size());
    return resources.get(0).filters();
  }

  private static class TestGatewayDescriptor extends GatewayDescriptorImpl {
  }

}
