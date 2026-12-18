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
import java.util.List;
import java.util.Map;

import jakarta.servlet.ServletException;

import org.apache.knox.gateway.audit.api.Auditor;
import org.apache.knox.gateway.services.security.token.impl.JWT;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import static org.apache.knox.gateway.provider.federation.jwt.filter.K8sAudienceTestSupport.delegationToken;
import static org.apache.knox.gateway.provider.federation.jwt.filter.K8sAudienceTestSupport.filterConfig;
import static org.apache.knox.gateway.provider.federation.jwt.filter.K8sAudienceTestSupport.nonDelegationToken;
import static org.apache.knox.gateway.provider.federation.jwt.filter.K8sAudienceTestSupport.requestWithHeaders;

/**
 * Skipping the destination-service-name comparison when its trusted header cannot carry a service
 * name.
 *
 * <p>Every test configures both the namespace source and the server-name header, the tolerance
 * requiring both; what varies is whether a usable value arrives in the server-name header. The
 * {@code aud} is DNS-form throughout, so the namespace stays comparable while the service name is
 * the segment the tolerance affects.
 */
public class K8sServerNameHeaderToleranceTest {

  private static final String SPIFFE_HEADER = "x-dest-spiffe-id";
  private static final String SERVER_NAME_HEADER = "x-dest-server-name";
  private static final String NAMESPACE = "analytics";
  private static final String DEST_SPIFFE_VALUE = "spiffe://td/ns/" + NAMESPACE + "/sa/reporting";
  private static final String DEST_FQDN = "reporting-svc." + NAMESPACE + ".svc.cluster.local";
  /** Names the destination's namespace, but a different service than DEST_FQDN. */
  private static final String AUD_OTHER_SERVICE = "https://other-svc." + NAMESPACE;
  /** Names both the destination's namespace and the service DEST_FQDN carries. */
  private static final String AUD_MATCHING_SERVICE = "https://reporting-svc." + NAMESPACE;
  private static final String AUD_OTHER_NAMESPACE = "https://reporting-svc.other-ns";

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

  private static Map<String, String> params(final boolean tolerant) {
    final Map<String, String> params = new LinkedHashMap<>();
    params.put(K8sDestinationAudienceValidator.NAMESPACE_FROM_SPIFFE_ID_HEADER_PARAM, SPIFFE_HEADER);
    params.put(K8sDestinationAudienceValidator.SERVER_NAME_HEADER_PARAM, SERVER_NAME_HEADER);
    if (tolerant) {
      params.put(K8sDestinationAudienceValidator.SERVER_NAME_HEADER_VALUE_REQUIRED_PARAM, "false");
    }
    return params;
  }

  /** @param serverName the server-name header's value, or null to leave the header off entirely */
  private static Map<String, String> headers(final String serverName) {
    final Map<String, String> headers = new HashMap<>();
    headers.put(SPIFFE_HEADER, DEST_SPIFFE_VALUE);
    if (serverName != null) {
      headers.put(SERVER_NAME_HEADER, serverName);
    }
    return headers;
  }

  private static AudienceValidationResult validate(final Map<String, String> params,
      final Map<String, String> headers, final String audience) throws Exception {
    return init(params).validate(requestWithHeaders(headers), delegationToken(audience), null);
  }

  // ---- an unusable value skips the service-name comparison ----

  @Test
  public void testAbsentHeaderSkipsTheServiceNameComparison() throws Exception {
    assertTrue(validate(params(true), headers(null), AUD_OTHER_SERVICE).isValid());
  }

  @Test
  public void testUnparseableHeaderSkipsTheServiceNameComparison() throws Exception {
    assertTrue(validate(params(true), headers("10.42.0.17"), AUD_OTHER_SERVICE).isValid());
  }

  @Test
  public void testEmptyHeaderSkipsTheServiceNameComparison() throws Exception {
    assertTrue(validate(params(true), headers(""), AUD_OTHER_SERVICE).isValid());
  }

  @Test
  public void testHeaderCarriedTwiceSkipsTheServiceNameComparison() throws Exception {
    final JWT token = delegationToken(AUD_OTHER_SERVICE);
    assertTrue(init(params(true)).validate(
        requestWithHeaders(headers(DEST_FQDN), Collections.singleton(SERVER_NAME_HEADER)),
        token, null).isValid());
  }

  // ---- other validations and comparisons work, ignoring the service name value ----

  @Test
  public void testASkippedHeaderStillLeavesTheNamespaceCompared() throws Exception {
    final AudienceValidationResult result = validate(params(true), headers(null), AUD_OTHER_NAMESPACE);
    assertFalse(result.isValid());
    // Rejected on the namespace the other source still supplies, not on the skipped service name.
    assertTrue(result.message(), result.message().contains("does not match the destination"));
  }

  @Test
  public void testASkippedHeaderIsNoSourceOfANamespaceAndSoCannotDisagree() throws Exception {
    assertTrue(validate(params(true), headers("10.42.0.17"), AUD_MATCHING_SERVICE).isValid());
  }

  @Test
  public void testAUsableHeaderStillHasItsServiceNameComparedWhenToleranceIsOn() throws Exception {
    final AudienceValidationResult result =
        validate(params(true), headers(DEST_FQDN), AUD_OTHER_SERVICE);
    assertFalse(result.isValid());
    assertTrue(result.message(), result.message().contains("does not match the destination"));
  }

  /**
   * That an unusable server name rejects at all predates this parameter and belongs to
   * {@link K8sDestinationAudienceValidatorTest}; this covers only the part that does not, namely
   * that setting the parameter true explicitly is the same as never setting it.
   */
  @Test
  public void testRequiringTheValueExplicitlyRejectsExactlyAsLeavingItUnsetDoes() throws Exception {
    final Map<String, String> explicitlyRequired = params(false);
    explicitlyRequired.put(K8sDestinationAudienceValidator.SERVER_NAME_HEADER_VALUE_REQUIRED_PARAM, "true");

    for (final Map<String, String> params : List.of(params(false), explicitlyRequired)) {
      final AudienceValidationResult result = validate(params, headers("10.42.0.17"), AUD_OTHER_SERVICE);
      assertFalse(result.isValid());
      assertTrue(result.message(), result.message().startsWith(
          "Missing or unparseable destination server name in header " + SERVER_NAME_HEADER));
    }
  }

  @Test
  public void testASkippedServiceNameIsRecordedForATokenWithNoActClaim() throws Exception {
    // The skip is reached whenever an aud entry is compared, which a token with no act claim does
    // too while validate.audiences.without.act.claim keeps its default.
    final AudienceValidationResult result = init(params(true))
        .validate(requestWithHeaders(headers(null)), nonDelegationToken(AUD_OTHER_SERVICE), null);
    assertTrue(result.message(), result.isValid());

    final String message = auditor.entries.get(0).message();
    assertTrue(message, message.contains("event_type=audience_check"));
    assertTrue(message, message.endsWith(" skipped=dest_service_name"));
  }

  // ---- the skip is audited; the two-skip combination is in the validator's audit test ----

  @Test
  public void testTheSkipIsRecordedWithTheAudience() throws Exception {
    assertTrue(validate(params(true), headers(null), AUD_OTHER_SERVICE).isValid());

    final String message = auditor.entries.get(0).message();
    assertTrue(message, message.contains(" aud=" + AUD_OTHER_SERVICE + " "));
    assertTrue(message, message.endsWith(" skipped=dest_service_name"));
  }

  @Test
  public void testNothingIsRecordedAsSkippedWhenTheHeaderIsUsable() throws Exception {
    validate(params(true), headers(DEST_FQDN), AUD_MATCHING_SERVICE);

    assertFalse(auditor.entries.get(0).message(), auditor.entries.get(0).message().contains("skipped"));
  }

  // ---- init() ----

  @Test
  public void testInitThrowsOnAValueThatIsNeitherTrueNorFalse() {
    // Boolean.parseBoolean reads anything but "true" as false, which here is the value that
    // relaxes the check, so a typo must fail the topology rather than enable the skip.
    for (final String value : List.of("flase", "no", "0", "True1")) {
      final Map<String, String> params = params(false);
      params.put(K8sDestinationAudienceValidator.SERVER_NAME_HEADER_VALUE_REQUIRED_PARAM, value);
      final ServletException e = assertThrows(ServletException.class, () -> init(params));
      assertTrue(e.getMessage(), e.getMessage().contains("must be true or false"));
    }
  }

  @Test
  public void testInitAcceptsTrueAndFalseInAnyCaseAndWithSurroundingSpace() throws Exception {
    for (final String value : List.of("TRUE", " true ", "False", " false ")) {
      final Map<String, String> params = params(false);
      params.put(K8sDestinationAudienceValidator.SERVER_NAME_HEADER_VALUE_REQUIRED_PARAM, value);
      init(params);
    }
  }

  @Test
  public void testInitThrowsWhenToleranceIsOnWithoutTheServerNameHeader() {
    final Map<String, String> params = new LinkedHashMap<>();
    params.put(K8sDestinationAudienceValidator.NAMESPACE_FROM_SPIFFE_ID_HEADER_PARAM, SPIFFE_HEADER);
    params.put(K8sDestinationAudienceValidator.SERVER_NAME_HEADER_VALUE_REQUIRED_PARAM, "false");
    final ServletException e = assertThrows(ServletException.class, () -> init(params));
    assertTrue(e.getMessage(),
        e.getMessage().contains(K8sDestinationAudienceValidator.SERVER_NAME_HEADER_PARAM));
  }

  @Test
  public void testInitThrowsWhenToleranceIsOnWithoutTheNamespaceSource() {
    final Map<String, String> params = new LinkedHashMap<>();
    params.put(K8sDestinationAudienceValidator.SERVER_NAME_HEADER_PARAM, SERVER_NAME_HEADER);
    params.put(K8sDestinationAudienceValidator.SERVER_NAME_HEADER_VALUE_REQUIRED_PARAM, "false");
    final ServletException e = assertThrows(ServletException.class, () -> init(params));
    assertTrue(e.getMessage(), e.getMessage()
        .contains(K8sDestinationAudienceValidator.NAMESPACE_FROM_SPIFFE_ID_HEADER_PARAM));
  }

}
