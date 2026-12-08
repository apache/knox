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
package org.apache.knox.gateway.provider.federation.jwt.filter;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

import jakarta.servlet.ServletException;

import org.apache.knox.gateway.audit.api.Auditor;
import org.apache.knox.gateway.services.security.token.impl.JWT;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import static org.apache.knox.gateway.provider.federation.jwt.filter.K8sAudienceTestSupport.actorChain;
import static org.apache.knox.gateway.provider.federation.jwt.filter.K8sAudienceTestSupport.delegationTokenWithActClaim;
import static org.apache.knox.gateway.provider.federation.jwt.filter.K8sAudienceTestSupport.filterConfig;
import static org.apache.knox.gateway.provider.federation.jwt.filter.K8sAudienceTestSupport.nonDelegationToken;
import static org.apache.knox.gateway.provider.federation.jwt.filter.K8sAudienceTestSupport.requestWithHeaders;

/**
 * Skipping the actor-subject comparison for a request that arrived through an ingress gateway,
 * whose source identity is the gateway's own rather than the calling workload's.
 */
public class K8sIngressSourceIdentityTest {

  private static final String SPIFFE_HEADER = "x-dest-spiffe-id";
  private static final String SOURCE_SPIFFE_HEADER = "x-source-spiffe-id";
  private static final String TRUST_DOMAIN = "td";
  private static final String INGRESS_NAMESPACE = "istio-ingress";
  private static final String INGRESS_SERVICE_ACCOUNT = "gateway";
  private static final String DEST_SPIFFE_VALUE = spiffeId(TRUST_DOMAIN, "ns", "dest-sa");
  private static final String INGRESS = spiffeId(TRUST_DOMAIN, INGRESS_NAMESPACE, INGRESS_SERVICE_ACCOUNT);
  private static final String OTHER_INGRESS = spiffeId(TRUST_DOMAIN, "other-ingress", "other-gateway");
  private static final String CALLER = spiffeId(TRUST_DOMAIN, "ns", "caller-sa");
  private static final String AUD = "https://svc.ns";
  private static final String OTHER_AUD = "https://svc.other-ns";
  /** An actor subject matching no source identity used here, so the comparison always rejects. */
  private static final String UNMATCHED_ACTOR_SUB = "system:serviceaccount:ns:some-caller";
  private static final String UNUSABLE_SOURCE_REASON = "Missing or unparseable source SPIFFE id in header";
  private static final String ACTOR_MISMATCH_REASON = "does not match source SPIFFE id service account";

  private static String spiffeId(final String trustDomain, final String namespace,
      final String serviceAccount) {
    return "spiffe://" + trustDomain + "/ns/" + namespace + "/sa/" + serviceAccount;
  }

  private Auditor originalAuditor;
  private RecordingAuditor auditor;

  @Before
  public void setUp() {
    originalAuditor = JwtRequestAuditing.auditor;
    auditor = new RecordingAuditor();
    JwtRequestAuditing.auditor = auditor;
  }

  @After
  public void tearDown() {
    JwtRequestAuditing.auditor = originalAuditor;
  }

  private static K8sDestinationAudienceValidator init(final Map<String, String> params) throws Exception {
    final K8sDestinationAudienceValidator validator = new K8sDestinationAudienceValidator();
    validator.init(filterConfig(params));
    return validator;
  }

  /** The actor-subject check on, and the exemption configured as asked. */
  private static Map<String, String> params(final boolean exempt, final String ingressIds) {
    final Map<String, String> params = new LinkedHashMap<>();
    params.put(K8sDestinationAudienceValidator.NAMESPACE_FROM_SPIFFE_ID_HEADER_PARAM, SPIFFE_HEADER);
    params.put(K8sDestinationAudienceValidator.SOURCE_SPIFFE_ID_HEADER_PARAM, SOURCE_SPIFFE_HEADER);
    params.put(K8sDestinationAudienceValidator.ENFORCE_ACT_SUB_MATCHES_SOURCE_SPIFFE_ID_PARAM, "true");
    if (ingressIds != null) {
      params.put(K8sDestinationAudienceValidator.INGRESS_SOURCE_SPIFFE_IDS_PARAM, ingressIds);
    }
    if (exempt) {
      params.put(K8sDestinationAudienceValidator.ENFORCE_ACT_SUB_EXCEPT_FOR_INGRESS_SOURCE_PARAM, "true");
    }
    return params;
  }

  private static Map<String, String> headers(final String sourceSpiffeId) {
    final Map<String, String> headers = new HashMap<>();
    headers.put(SPIFFE_HEADER, DEST_SPIFFE_VALUE);
    if (sourceSpiffeId != null) {
      headers.put(SOURCE_SPIFFE_HEADER, sourceSpiffeId);
    }
    return headers;
  }

  /** A delegation token whose actor matches no source identity used here. */
  private static JWT mismatchingActorToken(final String audience) {
    return delegationTokenWithActClaim(actorChain(UNMATCHED_ACTOR_SUB), audience);
  }

  private static AudienceValidationResult validate(final Map<String, String> params,
      final String sourceSpiffeId, final JWT token) throws Exception {
    return init(params).validate(requestWithHeaders(headers(sourceSpiffeId)), token, null);
  }

  /** Rejected, and rejected by the actor-subject comparison rather than by some other check. */
  private static void assertActorSubjectMismatch(final AudienceValidationResult result) {
    assertFalse(result.message(), result.isValid());
    assertTrue(result.message(), result.message().contains(ACTOR_MISMATCH_REASON));
  }

  /** Rejected because the source header carried nothing a comparison could use. */
  private static void assertUnusableSource(final AudienceValidationResult result) {
    assertFalse(result.message(), result.isValid());
    assertTrue(result.message(), result.message().startsWith(UNUSABLE_SOURCE_REASON));
  }

  // ---- which source identities are read as the ingress, and which are not ----

  @Test
  public void testActorSubjectCheckIsSkippedForAConfiguredIngressSource() throws Exception {
    assertTrue(validate(params(true, INGRESS), INGRESS, mismatchingActorToken(AUD)).isValid());
  }

  @Test
  public void testActorSubjectCheckStillRunsForANonIngressSource() throws Exception {
    assertActorSubjectMismatch(validate(params(true, INGRESS), CALLER, mismatchingActorToken(AUD)));
  }

  @Test
  public void testActorSubjectCheckIsNotSkippedWhenTheExemptionIsOff() throws Exception {
    assertActorSubjectMismatch(validate(params(false, INGRESS), INGRESS, mismatchingActorToken(AUD)));
  }

  @Test
  public void testAnyOneOfSeveralConfiguredIdentitiesMatches() throws Exception {
    final Map<String, String> params = params(true, OTHER_INGRESS + ',' + INGRESS);
    assertTrue(validate(params, INGRESS, mismatchingActorToken(AUD)).isValid());
  }

  @Test
  public void testTheMatchIsCaseInsensitive() throws Exception {
    assertTrue(validate(params(true, INGRESS), spiffeId("TD", "Istio-Ingress", "Gateway"),
        mismatchingActorToken(AUD)).isValid());
  }

  // ---- Ingress mismatches by spiffe id section ----

  @Test
  public void testADifferentNamespaceIsNotTheIngress() throws Exception {
    assertActorSubjectMismatch(validate(params(true, INGRESS), spiffeId(TRUST_DOMAIN, "elsewhere", INGRESS_SERVICE_ACCOUNT),
        mismatchingActorToken(AUD)));
  }

  @Test
  public void testADifferentServiceAccountIsNotTheIngress() throws Exception {
    assertActorSubjectMismatch(validate(params(true, INGRESS), spiffeId(TRUST_DOMAIN, INGRESS_NAMESPACE, "someone-else"),
        mismatchingActorToken(AUD)));
  }

  @Test
  public void testADifferentTrustDomainIsNotTheIngressByDefault() throws Exception {
    assertActorSubjectMismatch(validate(params(true, INGRESS), spiffeId("other-td", INGRESS_NAMESPACE, INGRESS_SERVICE_ACCOUNT),
        mismatchingActorToken(AUD)));
  }

  @Test
  public void testADifferentTrustDomainIsTheIngressWhenTheSkipIsOn() throws Exception {
    final Map<String, String> params = params(true, INGRESS);
    params.put(K8sDestinationAudienceValidator.INGRESS_SOURCE_SPIFFE_IDS_SKIP_TRUST_DOMAIN_MATCH_PARAM, "true");
    assertTrue(validate(params, spiffeId("other-td", INGRESS_NAMESPACE, INGRESS_SERVICE_ACCOUNT),
        mismatchingActorToken(AUD)).isValid());
  }

  // The exemption reads the source identity, so a header carrying nothing usable fails the
  // request on that alone and is never mistaken for the ingress. Three ways it can be unusable:

  @Test
  public void testAnAbsentSourceHeaderValueIsUnusableAndFailsTheRequest() throws Exception {
    assertUnusableSource(validate(params(true, INGRESS), null, mismatchingActorToken(AUD)));
  }

  @Test
  public void testAnUnparseableSourceHeaderValueIsUnusableAndFailsTheRequest() throws Exception {
    assertUnusableSource(validate(params(true, INGRESS), "not-a-spiffe-id", mismatchingActorToken(AUD)));
  }

  @Test
  public void testASourceHeaderArrivingTwiceIsUnusableAndFailsTheRequest() throws Exception {
    assertUnusableSource(init(params(true, INGRESS)).validate(
        requestWithHeaders(headers(INGRESS), Collections.singleton(SOURCE_SPIFFE_HEADER)),
        mismatchingActorToken(AUD), null));
  }

  // ---- destination comparison still runs for an exempted request ----
  @Test
  public void testATokenWithNoActClaimFromTheIngressIsStillMatchedOnDestination() throws Exception {
    // The comparison the exemption skips never runs without an act claim, so this token reaches
    // the destination match either way.
    assertTrue(validate(params(true, INGRESS), INGRESS, nonDelegationToken(AUD)).isValid());
    final AudienceValidationResult rejected =
        validate(params(true, INGRESS), INGRESS, nonDelegationToken(OTHER_AUD));
    assertFalse(rejected.isValid());
    assertTrue(rejected.message(), rejected.message().contains("does not match the destination"));
  }


  @Test
  public void testAnIngressSourceDoesNotSkipTheDestinationComparison() throws Exception {
    final AudienceValidationResult result =
        validate(params(true, INGRESS), INGRESS, mismatchingActorToken(OTHER_AUD));
    assertFalse(result.isValid());
    // Rejected on the destination, not on the comparison the exemption skipped.
    assertTrue(result.message(), result.message().contains("does not match the destination"));
  }

  // ---- the act claim is read only to make the comparison, so the skip covers it ----

  @Test
  public void testAnUnreadableActClaimIsAcceptedForAnIngressSource() throws Exception {
    final JWT token = delegationTokenWithActClaim("opaque-string", AUD);
    assertTrue(validate(params(true, INGRESS), INGRESS, token).isValid());
  }

  @Test
  public void testAnUnreadableActClaimIsStillRejectedForANonIngressSource() throws Exception {
    final JWT token = delegationTokenWithActClaim("opaque-string", AUD);
    final AudienceValidationResult result =
        validate(params(true, INGRESS), CALLER, token);
    assertFalse(result.isValid());
    assertTrue(result.message(), result.message().contains("not a JSON object"));
  }

  @Test
  public void testTheExemptionIsANoOpWhenTheActorSubjectCheckIsOff() throws Exception {
    final Map<String, String> params = new LinkedHashMap<>();
    params.put(K8sDestinationAudienceValidator.NAMESPACE_FROM_SPIFFE_ID_HEADER_PARAM, SPIFFE_HEADER);
    params.put(K8sDestinationAudienceValidator.SOURCE_SPIFFE_ID_HEADER_PARAM, SOURCE_SPIFFE_HEADER);
    params.put(K8sDestinationAudienceValidator.INGRESS_SOURCE_SPIFFE_IDS_PARAM, INGRESS);
    params.put(K8sDestinationAudienceValidator.ENFORCE_ACT_SUB_EXCEPT_FOR_INGRESS_SOURCE_PARAM, "true");
    assertTrue(validate(params, INGRESS, mismatchingActorToken(AUD)).isValid());
    assertTrue(validate(params, CALLER, mismatchingActorToken(AUD)).isValid());
  }

  // ---- the skip is audited; the two-skip combination is in the validator's audit test ----

  @Test
  public void testTheSkipIsRecordedWithTheSourceIdentity() throws Exception {
    assertTrue(validate(params(true, INGRESS), INGRESS, mismatchingActorToken(AUD)).isValid());

    final String message = auditor.entries.get(0).message();
    assertTrue(message, message.contains(" source_spiffe_id=" + INGRESS + " "));
    assertTrue(message, message.endsWith(" skipped=act_sub_source_match"));
  }

  @Test
  public void testNothingIsRecordedAsSkippedForANonIngressSource() throws Exception {
    final String caller = spiffeId(TRUST_DOMAIN, "ns", "some-caller");
    assertTrue(validate(params(true, INGRESS), caller,
        delegationTokenWithActClaim(actorChain("system:serviceaccount:ns:some-caller"), AUD)).isValid());

    assertFalse(auditor.entries.get(0).message(), auditor.entries.get(0).message().contains("skipped"));
  }

  // ---- init() ----

  @Test
  public void testInitThrowsOnAnUnparseableIdentityEntry() {
    final ServletException e = assertThrows(ServletException.class, () -> init(params(true, "not-a-spiffe-id")));
    assertTrue(e.getMessage(),
        e.getMessage().contains(K8sDestinationAudienceValidator.INGRESS_SOURCE_SPIFFE_IDS_PARAM));
  }

  @Test
  public void testInitThrowsOnAnIdentityListWithAStrayComma() {
    final ServletException e =
        assertThrows(ServletException.class, () -> init(params(true, INGRESS + ",," + OTHER_INGRESS)));
    assertTrue(e.getMessage(),
        e.getMessage().contains(K8sDestinationAudienceValidator.INGRESS_SOURCE_SPIFFE_IDS_PARAM));
  }

  @Test
  public void testInitValidatesTheIdentityListEvenWhenTheExemptionIsOff() {
    final ServletException e = assertThrows(ServletException.class, () -> init(params(false, "not-a-spiffe-id")));
    assertTrue(e.getMessage(),
        e.getMessage().contains(K8sDestinationAudienceValidator.INGRESS_SOURCE_SPIFFE_IDS_PARAM));
  }

  @Test
  public void testInitThrowsWhenTheExemptionIsOnWithoutTheSourceHeader() {
    final Map<String, String> params = new LinkedHashMap<>();
    params.put(K8sDestinationAudienceValidator.NAMESPACE_FROM_SPIFFE_ID_HEADER_PARAM, SPIFFE_HEADER);
    params.put(K8sDestinationAudienceValidator.INGRESS_SOURCE_SPIFFE_IDS_PARAM, INGRESS);
    params.put(K8sDestinationAudienceValidator.ENFORCE_ACT_SUB_EXCEPT_FOR_INGRESS_SOURCE_PARAM, "true");
    final ServletException e = assertThrows(ServletException.class, () -> init(params));
    assertTrue(e.getMessage(),
        e.getMessage().contains(K8sDestinationAudienceValidator.SOURCE_SPIFFE_ID_HEADER_PARAM));
  }

  @Test
  public void testInitThrowsWhenTheExemptionIsOnWithAnEmptyIdentityList() {
    final ServletException e = assertThrows(ServletException.class, () -> init(params(true, null)));
    assertTrue(e.getMessage(),
        e.getMessage().contains(K8sDestinationAudienceValidator.INGRESS_SOURCE_SPIFFE_IDS_PARAM));
  }

  @Test
  public void testInitSucceedsWithTheTrustDomainSkipOnWhileTheExemptionIsOff() throws Exception {
    final Map<String, String> params = params(false, INGRESS);
    params.put(K8sDestinationAudienceValidator.INGRESS_SOURCE_SPIFFE_IDS_SKIP_TRUST_DOMAIN_MATCH_PARAM, "true");
    init(params);
  }
}
