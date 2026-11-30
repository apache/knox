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
package org.apache.knox.gateway.service.knoxidf;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.security.PrivilegedAction;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

import javax.security.auth.Subject;

import org.apache.knox.gateway.security.PrimaryPrincipal;
import org.apache.knox.gateway.security.TokenProvenancePrincipal;
import org.junit.Test;

/**
 * Verifies that dynamic client registration refuses a caller whose token carries a
 * {@code knox_token_provenance} claim (its RFC 8693 exchange origin issuer) that is in the configured
 * denied-provenance list. This closes the token-laundering path where a login token is exchanged
 * same-subject into a registration-capable credential: the minted token still names the login issuer
 * as its provenance. Empty list (the default) denies nothing.
 */
public class RegistrationResourceProvenanceGuardTest {

  private static final String USER = "alice";
  private static final String LOGIN_ISSUER = "https://knox/gateway/knox-knoxidf-auth-sso/knoxidf";

  /** Exposes injection of the denied-provenance set without running the full JAX-RS/servlet lifecycle. */
  static final class TestableRegistrationResource extends RegistrationResource {
    TestableRegistrationResource(final Set<String> deniedProvenanceIssuers) {
      this.deniedProvenanceIssuers = deniedProvenanceIssuers;
    }
  }

  private static boolean deniedAs(final Subject subject, final Set<String> deniedProvenanceIssuers) {
    final TestableRegistrationResource resource = new TestableRegistrationResource(deniedProvenanceIssuers);
    if (subject == null) {
      return resource.provenanceDenied();
    }
    return Subject.doAs(subject, (PrivilegedAction<Boolean>) resource::provenanceDenied);
  }

  private static Set<String> denied(final String... issuers) {
    final Set<String> set = new HashSet<>();
    Collections.addAll(set, issuers);
    return set;
  }

  private static Subject userSubject() {
    final Subject subject = new Subject();
    subject.getPrincipals().add(new PrimaryPrincipal(USER));
    return subject;
  }

  private static Subject provenanceSubject(final String provenance) {
    final Subject subject = userSubject();
    subject.getPrincipals().add(new TokenProvenancePrincipal(provenance));
    return subject;
  }

  @Test
  public void testDeniedProvenanceRejected() {
    assertTrue(deniedAs(provenanceSubject(LOGIN_ISSUER), denied(LOGIN_ISSUER)));
  }

  @Test
  public void testUnlistedProvenanceAllowed() {
    assertFalse(deniedAs(provenanceSubject("https://knox/gateway/knox-knoxidf-tokenexchange/knoxidf"),
        denied(LOGIN_ISSUER)));
  }

  @Test
  public void testEmptyDenyListAllowsEvenDeniedLookingProvenance() {
    // Default configuration denies nothing, so even a token carrying provenance is permitted.
    assertFalse(deniedAs(provenanceSubject(LOGIN_ISSUER), Collections.emptySet()));
  }

  @Test
  public void testCallerWithoutProvenanceAllowed() {
    // A natively-issued service token carries no provenance principal, so the guard never fires.
    assertFalse(deniedAs(userSubject(), denied(LOGIN_ISSUER)));
  }

  @Test
  public void testNoSecurityContextAllowed() {
    assertFalse(deniedAs(null, denied(LOGIN_ISSUER)));
  }

  @Test
  public void testParseDeniedProvenanceIssuersDefaultsToEmpty() {
    // Null/blank config => deny nothing, preserving pre-KNOX-3623 behavior.
    assertTrue(RegistrationResource.parseDeniedProvenanceIssuers(null).isEmpty());
    assertTrue(RegistrationResource.parseDeniedProvenanceIssuers("   ").isEmpty());
  }

  @Test
  public void testParseDeniedProvenanceIssuersTrimsAndDropsBlanks() {
    final Set<String> issuers = RegistrationResource.parseDeniedProvenanceIssuers(
        " " + LOGIN_ISSUER + " , , https://other ");
    assertEquals(denied(LOGIN_ISSUER, "https://other"), issuers);
  }
}
