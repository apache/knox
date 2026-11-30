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
package org.apache.knox.gateway.service.knoxidf.userparams;

import org.apache.knox.gateway.config.GatewayConfig;
import org.apache.knox.gateway.services.GatewayServices;
import org.apache.knox.gateway.services.ServiceType;
import org.apache.knox.gateway.services.ldap.KnoxLDAPService;
import org.easymock.EasyMock;
import org.junit.Test;

import jakarta.servlet.ServletContext;

import static org.junit.Assert.assertTrue;
import static org.apache.knox.gateway.service.knoxidf.userparams.UserParamsProviderFactory.TOKEN_USER_PARAMS_ENABLED;
import static org.apache.knox.gateway.service.knoxidf.userparams.UserParamsProviderFactory.USE_LDAP_SERVICE;

/**
 * Verifies which {@link UserParamsProvider} {@link UserParamsProviderFactory} selects: the LDAP provider when
 * {@code user.params.provider.ldap.url} is set, unless {@code knoxidf.token.user.params.enabled} is {@code false},
 * which applies to the token endpoint only, not to /userinfo. With {@code user.params.provider.ldap.use.ldap.service}
 * the Knox LDAP service provider is selected instead, as long as the Knox LDAP service is enabled.
 */
public class UserParamsProviderFactoryTest {

  @Test
  public void testNoLdapUrlSelectsEmptyProvider() {
    final UserParamsProvider provider = UserParamsProviderFactory.getUserParamsProvider(servletContext(null, null));
    assertTrue(provider instanceof EmptyUserParamsProvider);
  }

  @Test
  public void testUserParamsLookupIsEnabledByDefault() {
    final UserParamsProvider provider = UserParamsProviderFactory.getUserParamsProvider(servletContext("ldap://localhost:33389", null));
    assertTrue("Without the switch the configured LDAP provider must be used.", provider instanceof LdapUserParamsProvider);
  }

  @Test
  public void testUserParamsLookupCanBeExplicitlyEnabled() {
    final UserParamsProvider provider = UserParamsProviderFactory.getUserParamsProvider(servletContext("ldap://localhost:33389", "true"));
    assertTrue(provider instanceof LdapUserParamsProvider);
  }

  @Test
  public void testUserParamsLookupCanBeDisabled() {
    final UserParamsProvider provider = UserParamsProviderFactory.getUserParamsProvider(servletContext("ldap://localhost:33389", "false"));
    assertTrue("A disabled lookup must never contact LDAP.", provider instanceof EmptyUserParamsProvider);
  }

  @Test
  public void testUserParamsLookupSwitchIsCaseInsensitive() {
    final UserParamsProvider provider = UserParamsProviderFactory.getUserParamsProvider(servletContext("ldap://localhost:33389", "FALSE"));
    assertTrue(provider instanceof EmptyUserParamsProvider);
  }

  @Test
  public void testExplicitlyEnabledProviderIgnoresTokenSwitch() {
    final UserParamsProvider provider = UserParamsProviderFactory.getUserParamsProvider(servletContext("ldap://localhost:33389", "false"), true);
    assertTrue("/userinfo must keep using the configured LDAP provider.", provider instanceof LdapUserParamsProvider);
  }

  @Test
  public void testExplicitlyEnabledProviderWithoutLdapUrlIsEmpty() {
    final UserParamsProvider provider = UserParamsProviderFactory.getUserParamsProvider(servletContext(null, null), true);
    assertTrue(provider instanceof EmptyUserParamsProvider);
  }

  @Test
  public void testExplicitlyDisabledProviderIsEmpty() {
    final UserParamsProvider provider = UserParamsProviderFactory.getUserParamsProvider(servletContext("ldap://localhost:33389", "true"), false);
    assertTrue(provider instanceof EmptyUserParamsProvider);
  }

  @Test
  public void testUseLdapServiceSelectsLdapServiceProvider() {
    final UserParamsProvider provider = UserParamsProviderFactory.getUserParamsProvider(servletContext(null, null, "true", true));
    assertTrue("No LDAP URL is needed with the Knox LDAP service.", provider instanceof KnoxLdapServiceUserParamsProvider);
  }

  @Test
  public void testUseLdapServiceTakesPrecedenceOverLdapUrl() {
    final UserParamsProvider provider = UserParamsProviderFactory.getUserParamsProvider(servletContext("ldap://localhost:33389", null, "true", true));
    assertTrue(provider instanceof KnoxLdapServiceUserParamsProvider);
  }

  @Test
  public void testUseLdapServiceIsCaseInsensitive() {
    final UserParamsProvider provider = UserParamsProviderFactory.getUserParamsProvider(servletContext(null, null, "TRUE", true));
    assertTrue(provider instanceof KnoxLdapServiceUserParamsProvider);
  }

  @Test
  public void testUseLdapServiceFalseKeepsLdapUrlProvider() {
    final UserParamsProvider provider = UserParamsProviderFactory.getUserParamsProvider(servletContext("ldap://localhost:33389", null, "false", true));
    assertTrue(provider instanceof LdapUserParamsProvider);
  }

  @Test
  public void testUseLdapServiceFallsBackToLdapUrlWhenLdapServiceDisabled() {
    final UserParamsProvider provider = UserParamsProviderFactory.getUserParamsProvider(servletContext("ldap://localhost:33389", null, "true", false));
    assertTrue(provider instanceof LdapUserParamsProvider);
  }

  @Test
  public void testUseLdapServiceFallsBackToEmptyWhenLdapServiceDisabled() {
    final UserParamsProvider provider = UserParamsProviderFactory.getUserParamsProvider(servletContext(null, null, "true", false));
    assertTrue(provider instanceof EmptyUserParamsProvider);
  }

  @Test
  public void testUseLdapServiceHonorsTokenSwitch() {
    final UserParamsProvider provider = UserParamsProviderFactory.getUserParamsProvider(servletContext(null, "false", "true", true));
    assertTrue("A disabled lookup must never contact LDAP.", provider instanceof EmptyUserParamsProvider);
  }

  @Test
  public void testUseLdapServiceExplicitlyEnabledIgnoresTokenSwitch() {
    final UserParamsProvider provider = UserParamsProviderFactory.getUserParamsProvider(servletContext(null, "false", "true", true), true);
    assertTrue("/userinfo must keep using the Knox LDAP service.", provider instanceof KnoxLdapServiceUserParamsProvider);
  }

  private static ServletContext servletContext(String ldapUrl, String userParamsEnabled) {
    final ServletContext context = EasyMock.createNiceMock(ServletContext.class);
    EasyMock.expect(context.getInitParameter(LdapUserParamsProvider.LDAP_URL)).andReturn(ldapUrl).anyTimes();
    EasyMock.expect(context.getInitParameter(TOKEN_USER_PARAMS_ENABLED)).andReturn(userParamsEnabled).anyTimes();
    EasyMock.replay(context);
    return context;
  }

  private static ServletContext servletContext(String ldapUrl, String userParamsEnabled, String useLdapService, boolean ldapEnabled) {
    final GatewayConfig gatewayConfig = EasyMock.createNiceMock(GatewayConfig.class);
    EasyMock.expect(gatewayConfig.isLDAPEnabled()).andReturn(ldapEnabled).anyTimes();
    final KnoxLDAPService ldapService = EasyMock.createNiceMock(KnoxLDAPService.class);
    final GatewayServices services = EasyMock.createNiceMock(GatewayServices.class);
    EasyMock.expect(services.getService(ServiceType.LDAP_SERVICE)).andReturn(ldapService).anyTimes();
    EasyMock.replay(gatewayConfig, ldapService, services);

    final ServletContext context = EasyMock.createNiceMock(ServletContext.class);
    EasyMock.expect(context.getInitParameter(LdapUserParamsProvider.LDAP_URL)).andReturn(ldapUrl).anyTimes();
    EasyMock.expect(context.getInitParameter(TOKEN_USER_PARAMS_ENABLED)).andReturn(userParamsEnabled).anyTimes();
    EasyMock.expect(context.getInitParameter(USE_LDAP_SERVICE)).andReturn(useLdapService).anyTimes();
    EasyMock.expect(context.getAttribute(GatewayConfig.GATEWAY_CONFIG_ATTRIBUTE)).andReturn(gatewayConfig).anyTimes();
    EasyMock.expect(context.getAttribute(GatewayServices.GATEWAY_SERVICES_ATTRIBUTE)).andReturn(services).anyTimes();
    EasyMock.replay(context);
    return context;
  }
}
