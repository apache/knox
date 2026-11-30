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

import org.apache.knox.gateway.services.ldap.KnoxLDAPService;
import org.apache.knox.gateway.services.ldap.UserLookupResult;
import org.easymock.EasyMock;
import org.junit.Test;

import java.util.List;
import java.util.Map;

import static org.easymock.EasyMock.expect;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Verifies that {@link KnoxLdapServiceUserParamsProvider} maps the user entry the {@link KnoxLDAPService} returns to
 * the claims of the requested scopes, taking the roles from the groups the service resolves.
 */
public class KnoxLdapServiceUserParamsProviderTest {

  private static final String[] ATTRIBUTES = {"cn", "sn", "givenName", "mail"};
  private static final Map<String, String> SAM_ATTRIBUTES =
      Map.of("cn", "Sam Peterson", "sn", "Peterson", "givenName", "Sam", "mail", "sam@example.org");

  @Test
  public void testAllScopes() throws Exception {
    final KnoxLDAPService ldapService = ldapServiceReturning("sam",
        new UserLookupResult(true, SAM_ATTRIBUTES, List.of("analyst", "scientist"), false));

    final Map<String, Object> params = new KnoxLdapServiceUserParamsProvider(ldapService).getParamsFor("sam", "openid profile email roles");

    assertEquals("sam", params.get("sub"));
    assertEquals("Sam Peterson", params.get("name"));
    assertEquals("Peterson", params.get("family_name"));
    assertEquals("Sam", params.get("given_name"));
    assertEquals("sam@example.org", params.get("email"));
    assertEquals(Boolean.TRUE, params.get("email_verified"));
    assertEquals(List.of("analyst", "scientist"), params.get("roles"));
    EasyMock.verify(ldapService);
  }

  @Test
  public void testOnlyRequestedScopesAreMapped() throws Exception {
    final KnoxLDAPService ldapService = ldapServiceReturning("sam",
        new UserLookupResult(true, SAM_ATTRIBUTES, List.of("analyst"), false));

    final Map<String, Object> params = new KnoxLdapServiceUserParamsProvider(ldapService).getParamsFor("sam", "openid email");

    assertEquals(Map.of("sub", "sam", "email", "sam@example.org", "email_verified", Boolean.TRUE), params);
    EasyMock.verify(ldapService);
  }

  @Test
  public void testOpenidAloneIsNotLookedUp() {
    // No expectations: sub comes from the subject, so the user entry must not be looked up.
    final KnoxLDAPService ldapService = EasyMock.createStrictMock(KnoxLDAPService.class);
    EasyMock.replay(ldapService);

    final Map<String, Object> params = new KnoxLdapServiceUserParamsProvider(ldapService).getParamsFor("sam", "openid offline_access");

    assertEquals(Map.of("sub", "sam"), params);
    EasyMock.verify(ldapService);
  }

  @Test
  public void testMissingAttributesAreLeftOut() throws Exception {
    final KnoxLDAPService ldapService = ldapServiceReturning("sam",
        new UserLookupResult(true, Map.of("cn", "Sam Peterson"), List.of(), false));

    final Map<String, Object> params = new KnoxLdapServiceUserParamsProvider(ldapService).getParamsFor("sam", "openid profile email roles");

    // No email, so no email_verified either: an unverifiable email must not be claimed verified
    assertEquals(Map.of("sub", "sam", "name", "Sam Peterson", "roles", List.of()), params);
  }

  @Test
  public void testUserNotFoundYieldsNoParams() throws Exception {
    final KnoxLDAPService ldapService = ldapServiceReturning("ghost", UserLookupResult.notFound());

    final Map<String, Object> params = new KnoxLdapServiceUserParamsProvider(ldapService).getParamsFor("ghost", "openid profile email roles");

    assertTrue(params.isEmpty());
    EasyMock.verify(ldapService);
  }

  @Test
  public void testAnonymousIsNotLookedUp() {
    // No expectations: anonymous must not be looked up.
    final KnoxLDAPService ldapService = EasyMock.createStrictMock(KnoxLDAPService.class);
    EasyMock.replay(ldapService);

    final Map<String, Object> params = new KnoxLdapServiceUserParamsProvider(ldapService).getParamsFor("anonymous", "openid profile");

    assertTrue(params.isEmpty());
    EasyMock.verify(ldapService);
  }

  @Test
  public void testLookupFailureIsRethrown() throws Exception {
    final Exception cause = new Exception("LDAP backend unreachable");
    final KnoxLDAPService ldapService = EasyMock.createMock(KnoxLDAPService.class);
    expect(ldapService.lookupUser("sam", ATTRIBUTES)).andThrow(cause);
    EasyMock.replay(ldapService);

    try {
      new KnoxLdapServiceUserParamsProvider(ldapService).getParamsFor("sam", "openid profile");
      fail("A failed lookup must not be reported as a user without params");
    } catch (RuntimeException e) {
      assertSame(cause, e.getCause());
    }
  }

  private static KnoxLDAPService ldapServiceReturning(String username, UserLookupResult result) throws Exception {
    final KnoxLDAPService ldapService = EasyMock.createMock(KnoxLDAPService.class);
    expect(ldapService.lookupUser(username, ATTRIBUTES)).andReturn(result);
    EasyMock.replay(ldapService);
    return ldapService;
  }
}
