/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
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

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.apache.knox.gateway.config.GatewayConfig;
import org.apache.knox.gateway.provider.federation.TestFilterConfig;
import org.apache.knox.gateway.services.GatewayServices;
import org.apache.knox.gateway.services.knoxidf.delegation.DelegationPolicyService;
import org.apache.knox.gateway.services.knoxidf.delegation.PolicyCheckRequest;
import org.apache.knox.gateway.services.knoxidf.delegation.PolicyDecision;
import org.easymock.EasyMock;
import org.junit.Test;

import jakarta.servlet.ServletContext;
import jakarta.servlet.ServletException;

import java.util.Collections;
import java.util.Properties;

public class JWTFederationFilterDelegationConfigTest {

  @Test
  public void testDelegationFlagsDefaultToFalse() throws ServletException {
    final JWTFederationFilter filter = new JWTFederationFilter();
    filter.init(new TestFilterConfig(new Properties()));

    assertFalse(filter.isDelegationServerEnabled());
    assertFalse(filter.isDelegationRequestedSubjectEnabled());
    assertFalse(filter.isDelegationEnforceRequestedAudienceRequired());
    assertFalse(filter.isDelegationEnforceRequestedAudienceMaxOne());
    assertFalse(filter.isTokenExchangeSameSubjectRequestedAudienceEnabled());
    assertFalse(filter.isTokenExchangeProvenanceClaimEnabled());
  }

  @Test
  public void testDelegationServerEnabledIsIndependentlyConfigurable() throws ServletException {
    final Properties props = new Properties();
    props.setProperty(JWTFederationFilter.DELEGATION_SERVER_ENABLED, "true");
    final JWTFederationFilter filter = new JWTFederationFilter();
    filter.init(new TestFilterConfig(props));

    assertTrue(filter.isDelegationServerEnabled());
    assertFalse(filter.isDelegationRequestedSubjectEnabled());
    assertFalse(filter.isDelegationEnforceRequestedAudienceRequired());
    assertFalse(filter.isDelegationEnforceRequestedAudienceMaxOne());
  }

  @Test
  public void testDelegationRequestedSubjectEnabledIsIndependentlyConfigurable() throws ServletException {
    final Properties props = new Properties();
    props.setProperty(JWTFederationFilter.DELEGATION_REQUESTED_SUBJECT_ENABLED, "true");
    final JWTFederationFilter filter = new JWTFederationFilter();
    filter.init(new TestFilterConfig(props));

    assertFalse(filter.isDelegationServerEnabled());
    assertTrue(filter.isDelegationRequestedSubjectEnabled());
    assertFalse(filter.isDelegationEnforceRequestedAudienceRequired());
    assertFalse(filter.isDelegationEnforceRequestedAudienceMaxOne());
  }

  @Test
  public void testDelegationEnforceRequestedAudienceRequiredIsIndependentlyConfigurable() throws ServletException {
    final Properties props = new Properties();
    props.setProperty(JWTFederationFilter.DELEGATION_ENFORCE_REQUESTED_AUDIENCE_REQUIRED, "true");
    final JWTFederationFilter filter = new JWTFederationFilter();
    filter.init(new TestFilterConfig(props));

    assertFalse(filter.isDelegationServerEnabled());
    assertFalse(filter.isDelegationRequestedSubjectEnabled());
    assertTrue(filter.isDelegationEnforceRequestedAudienceRequired());
    assertFalse(filter.isDelegationEnforceRequestedAudienceMaxOne());
  }

  @Test
  public void testDelegationEnforceRequestedAudienceMaxOneIsIndependentlyConfigurable() throws ServletException {
    final Properties props = new Properties();
    props.setProperty(JWTFederationFilter.DELEGATION_ENFORCE_REQUESTED_AUDIENCE_MAX_ONE, "true");
    final JWTFederationFilter filter = new JWTFederationFilter();
    filter.init(new TestFilterConfig(props));

    assertFalse(filter.isDelegationServerEnabled());
    assertFalse(filter.isDelegationRequestedSubjectEnabled());
    assertFalse(filter.isDelegationEnforceRequestedAudienceRequired());
    assertTrue(filter.isDelegationEnforceRequestedAudienceMaxOne());
    assertFalse(filter.isTokenExchangeSameSubjectRequestedAudienceEnabled());
  }

  @Test
  public void testTokenExchangeSameSubjectRequestedAudienceEnabledIsIndependentlyConfigurable() throws ServletException {
    final Properties props = new Properties();
    props.setProperty(JWTFederationFilter.TOKEN_EXCHANGE_SAME_SUBJECT_REQUESTED_AUDIENCE_ENABLED, "true");
    final JWTFederationFilter filter = new JWTFederationFilter();
    filter.init(new TestFilterConfig(props));

    assertFalse(filter.isDelegationServerEnabled());
    assertFalse(filter.isDelegationRequestedSubjectEnabled());
    assertFalse(filter.isDelegationEnforceRequestedAudienceRequired());
    assertFalse(filter.isDelegationEnforceRequestedAudienceMaxOne());
    assertTrue(filter.isTokenExchangeSameSubjectRequestedAudienceEnabled());
  }

  @Test
  public void testAllDelegationFlagsTrueWhenConfigured() throws ServletException {
    final Properties props = new Properties();
    props.setProperty(JWTFederationFilter.DELEGATION_SERVER_ENABLED, "true");
    props.setProperty(JWTFederationFilter.DELEGATION_REQUESTED_SUBJECT_ENABLED, "true");
    props.setProperty(JWTFederationFilter.DELEGATION_ENFORCE_REQUESTED_AUDIENCE_REQUIRED, "true");
    props.setProperty(JWTFederationFilter.DELEGATION_ENFORCE_REQUESTED_AUDIENCE_MAX_ONE, "true");
    props.setProperty(JWTFederationFilter.TOKEN_EXCHANGE_SAME_SUBJECT_REQUESTED_AUDIENCE_ENABLED, "true");
    final JWTFederationFilter filter = new JWTFederationFilter();
    filter.init(new TestFilterConfig(props));

    assertTrue(filter.isDelegationServerEnabled());
    assertTrue(filter.isDelegationRequestedSubjectEnabled());
    assertTrue(filter.isDelegationEnforceRequestedAudienceRequired());
    assertTrue(filter.isDelegationEnforceRequestedAudienceMaxOne());
    assertTrue(filter.isTokenExchangeSameSubjectRequestedAudienceEnabled());
  }

  @Test
  public void testEvaluateDelegationPolicyDelegatesToResolvedService() throws ServletException {
    final PolicyCheckRequest request = new PolicyCheckRequest("authority", "actorId", "subject",
        Collections.emptySet(), Collections.emptySet(), false);
    final PolicyDecision decision = new PolicyDecision(null, 3600);

    final DelegationPolicyService mockService = EasyMock.createMock(DelegationPolicyService.class);
    EasyMock.expect(mockService.evaluate(request)).andReturn(decision).once();
    EasyMock.replay(mockService);

    final JWTFederationFilter filter = new JWTFederationFilter();
    filter.init(new TestFilterConfig(new Properties(), null, mockService));

    final PolicyDecision result = filter.evaluateDelegationPolicy(request);

    assertSame(decision, result);
    EasyMock.verify(mockService);
  }

  @Test
  public void testProvenanceClaimFallsBackToGatewayLevelDefault() throws ServletException {
    final JWTFederationFilter filter = new JWTFederationFilter();
    filter.init(filterConfigWithGatewayProvenanceDefault(new Properties(), true));

    assertTrue(filter.isTokenExchangeProvenanceClaimEnabled());
  }

  @Test
  public void testProvenanceClaimTopologyParamOverridesGatewayLevelDefault() throws ServletException {
    final Properties disabled = new Properties();
    disabled.setProperty(JWTFederationFilter.TOKEN_EXCHANGE_PROVENANCE_CLAIM_ENABLED, "false");
    final JWTFederationFilter disabledFilter = new JWTFederationFilter();
    disabledFilter.init(filterConfigWithGatewayProvenanceDefault(disabled, true));
    assertFalse(disabledFilter.isTokenExchangeProvenanceClaimEnabled());

    final Properties enabled = new Properties();
    enabled.setProperty(JWTFederationFilter.TOKEN_EXCHANGE_PROVENANCE_CLAIM_ENABLED, "true");
    final JWTFederationFilter enabledFilter = new JWTFederationFilter();
    enabledFilter.init(filterConfigWithGatewayProvenanceDefault(enabled, false));
    assertTrue(enabledFilter.isTokenExchangeProvenanceClaimEnabled());
  }

  private static TestFilterConfig filterConfigWithGatewayProvenanceDefault(final Properties props, final boolean gatewayDefault) {
    final GatewayConfig gatewayConfig = EasyMock.createNiceMock(GatewayConfig.class);
    EasyMock.expect(gatewayConfig.isTokenExchangeProvenanceClaimEnabled()).andReturn(gatewayDefault).anyTimes();
    final ServletContext context = EasyMock.createNiceMock(ServletContext.class);
    EasyMock.expect(context.getAttribute(GatewayServices.GATEWAY_CLUSTER_ATTRIBUTE)).andReturn("jwt-test-topology").anyTimes();
    EasyMock.expect(context.getAttribute(GatewayConfig.GATEWAY_CONFIG_ATTRIBUTE)).andReturn(gatewayConfig).anyTimes();
    EasyMock.replay(gatewayConfig, context);
    return new TestFilterConfig(props) {
      @Override
      public ServletContext getServletContext() {
        return context;
      }
    };
  }
}
