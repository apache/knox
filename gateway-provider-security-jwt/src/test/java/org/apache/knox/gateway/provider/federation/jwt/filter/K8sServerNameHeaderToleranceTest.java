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

import static org.apache.knox.gateway.provider.federation.jwt.filter.K8sAudienceTestSupport.delegationToken;
import static org.apache.knox.gateway.provider.federation.jwt.filter.K8sAudienceTestSupport.filterConfig;
import static org.apache.knox.gateway.provider.federation.jwt.filter.K8sAudienceTestSupport.requestWithHeaders;

/**
 * Skipping the destination-service-name comparison when its trusted header cannot carry a service
 * name, which is the case for a destination off the mesh reached through a sidecar.
 *
 * <p>Every test configures both the namespace source and the server-name header, which the
 * tolerance requires, and uses a DNS-form {@code aud} so the namespace remains comparable while
 * the service name is what the tolerance affects.
 */
public class K8sServerNameHeaderToleranceTest {

  private static final String SPIFFE_HEADER = "x-dest-spiffe-id";
  private static final String SERVER_NAME_HEADER = "x-dest-server-name";
  private static final String NAMESPACE = "analytics";
  private static final String DEST_SPIFFE_VALUE = "spiffe://td/ns/" + NAMESPACE + "/sa/reporting";
  private static final String DEST_FQDN = "reporting-svc." + NAMESPACE + ".svc.cluster.local";
  private static final String SAME_NAMESPACE_OTHER_SERVICE = "https://other-svc." + NAMESPACE;
  private static final String SAME_NAMESPACE_SAME_SERVICE = "https://reporting-svc." + NAMESPACE;
  private static final String OTHER_NAMESPACE = "https://reporting-svc.other-ns";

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
      params.put(K8sDestinationAudienceValidator.SERVER_NAME_HEADER_ALLOW_INVALID_VALUE_PARAM, "true");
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
    assertTrue(validate(params(true), headers(null), SAME_NAMESPACE_OTHER_SERVICE).isValid());
  }

  @Test
  public void testUnparseableHeaderSkipsTheServiceNameComparison() throws Exception {
    assertTrue(validate(params(true), headers("10.42.0.17"), SAME_NAMESPACE_OTHER_SERVICE).isValid());
  }

  @Test
  public void testEmptyHeaderSkipsTheServiceNameComparison() throws Exception {
    assertTrue(validate(params(true), headers(""), SAME_NAMESPACE_OTHER_SERVICE).isValid());
  }

  @Test
  public void testHeaderCarriedTwiceSkipsTheServiceNameComparison() throws Exception {
    final JWT token = delegationToken(SAME_NAMESPACE_OTHER_SERVICE);
    assertTrue(init(params(true)).validate(
        requestWithHeaders(headers(DEST_FQDN), Collections.singleton(SERVER_NAME_HEADER)),
        token, null).isValid());
  }

  // ---- what the skip does not give up ----

  @Test
  public void testASkippedHeaderStillLeavesTheNamespaceCompared() throws Exception {
    final AudienceValidationResult result = validate(params(true), headers(null), OTHER_NAMESPACE);
    assertFalse(result.isValid());
    // Rejected on the namespace the other source still supplies, not on the skipped service name.
    assertTrue(result.message(), result.message().contains("does not match the destination"));
  }

  @Test
  public void testASkippedHeaderLeavesNothingForTheAgreementCheckToReject() throws Exception {
    assertTrue(validate(params(true), headers("10.42.0.17"), SAME_NAMESPACE_SAME_SERVICE).isValid());
  }

  @Test
  public void testAUsableHeaderIsStillComparedWhenToleranceIsOn() throws Exception {
    final AudienceValidationResult result =
        validate(params(true), headers(DEST_FQDN), SAME_NAMESPACE_OTHER_SERVICE);
    assertFalse(result.isValid());
    assertTrue(result.message(), result.message().contains("does not match the destination"));
  }

  // ---- the default is unchanged ----

  @Test
  public void testAbsentHeaderRejectsWithItsExistingMessageWhenToleranceIsOff() throws Exception {
    final AudienceValidationResult result =
        validate(params(false), headers(null), SAME_NAMESPACE_OTHER_SERVICE);
    assertFalse(result.isValid());
    assertTrue(result.message(), result.message().startsWith(
        "Missing or unparseable destination server name in header " + SERVER_NAME_HEADER));
  }

  @Test
  public void testUnparseableHeaderRejectsWhenToleranceIsOff() throws Exception {
    final AudienceValidationResult result =
        validate(params(false), headers("10.42.0.17"), SAME_NAMESPACE_OTHER_SERVICE);
    assertFalse(result.isValid());
    assertTrue(result.message(), result.message().startsWith(
        "Missing or unparseable destination server name in header " + SERVER_NAME_HEADER));
  }

  // ---- the skip is audited ----

  @Test
  public void testTheSkipIsRecordedWithTheAudience() throws Exception {
    assertTrue(validate(params(true), headers(null), SAME_NAMESPACE_OTHER_SERVICE).isValid());

    final String message = auditor.entries.get(0).message();
    assertTrue(message, message.contains(" aud=" + SAME_NAMESPACE_OTHER_SERVICE + " "));
    assertTrue(message, message.endsWith(" skipped=dest_service_name"));
  }

  @Test
  public void testNothingIsRecordedAsSkippedWhenTheHeaderIsUsable() throws Exception {
    validate(params(true), headers(DEST_FQDN), SAME_NAMESPACE_SAME_SERVICE);

    assertFalse(auditor.entries.get(0).message(), auditor.entries.get(0).message().contains("skipped"));
  }

  // ---- init() ----

  @Test
  public void testInitThrowsWhenToleranceIsOnWithoutTheServerNameHeader() {
    final Map<String, String> params = new LinkedHashMap<>();
    params.put(K8sDestinationAudienceValidator.NAMESPACE_FROM_SPIFFE_ID_HEADER_PARAM, SPIFFE_HEADER);
    params.put(K8sDestinationAudienceValidator.SERVER_NAME_HEADER_ALLOW_INVALID_VALUE_PARAM, "true");
    final ServletException e = assertThrows(ServletException.class, () -> init(params));
    assertTrue(e.getMessage(),
        e.getMessage().contains(K8sDestinationAudienceValidator.SERVER_NAME_HEADER_PARAM));
  }

  @Test
  public void testInitThrowsWhenToleranceIsOnWithoutTheNamespaceSource() {
    final Map<String, String> params = new LinkedHashMap<>();
    params.put(K8sDestinationAudienceValidator.SERVER_NAME_HEADER_PARAM, SERVER_NAME_HEADER);
    params.put(K8sDestinationAudienceValidator.SERVER_NAME_HEADER_ALLOW_INVALID_VALUE_PARAM, "true");
    final ServletException e = assertThrows(ServletException.class, () -> init(params));
    assertTrue(e.getMessage(), e.getMessage()
        .contains(K8sDestinationAudienceValidator.NAMESPACE_FROM_SPIFFE_ID_HEADER_PARAM));
  }

  @Test
  public void testInitSucceedsWithBothRequiredHeadersConfigured() throws Exception {
    init(params(true));
  }
}
