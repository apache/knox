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

import static org.apache.knox.gateway.provider.federation.jwt.filter.K8sAudienceTestSupport.actorChain;
import static org.apache.knox.gateway.provider.federation.jwt.filter.K8sAudienceTestSupport.filterConfig;
import static org.apache.knox.gateway.provider.federation.jwt.filter.K8sAudienceTestSupport.withAttributes;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import jakarta.servlet.http.HttpServletRequest;

import org.apache.knox.gateway.audit.api.Action;
import org.apache.knox.gateway.audit.api.ActionOutcome;
import org.apache.knox.gateway.audit.api.Auditor;
import org.apache.knox.gateway.audit.api.ResourceType;
import org.apache.knox.gateway.filter.AbstractGatewayFilter;
import org.apache.knox.gateway.services.security.token.impl.JWT;
import org.apache.knox.gateway.services.security.token.impl.JWTToken;
import org.easymock.EasyMock;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/** The audience-check audit record {@link K8sDestinationAudienceValidator} writes. */
public class K8sDestinationAudienceValidatorAuditTest {

  private static final String SERVER_NAME_HEADER = "x-dest-server-name";
  private static final String SPIFFE_HEADER = "x-dest-spiffe-id";
  private static final String PATH_HEADER = "x-dest-path";
  private static final String SOURCE_SPIFFE_HEADER = "x-source-spiffe-id";
  private static final String DEST_SERVICE = "secret-service.platform.svc.cluster.local";
  private static final String REQUEST_URI = "/gateway/console/auth/api/v1/extauthz/api/v1/secrets";
  private static final String SOURCE_URI = "https://localhost:8443" + REQUEST_URI;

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

  private static K8sDestinationAudienceValidator validator(final Map<String, String> params) throws Exception {
    final K8sDestinationAudienceValidator validator = new K8sDestinationAudienceValidator();
    validator.init(filterConfig(params));
    return validator;
  }

  private static K8sDestinationAudienceValidator serverNameValidator() throws Exception {
    final Map<String, String> params = new HashMap<>();
    params.put(K8sDestinationAudienceValidator.SERVER_NAME_HEADER_PARAM, SERVER_NAME_HEADER);
    return validator(params);
  }

  private static JWT token(final String subject, final Object actClaim, final String... audiences) {
    final JWT token = EasyMock.createNiceMock(JWT.class);
    EasyMock.expect(token.getSubject()).andReturn(subject).anyTimes();
    EasyMock.expect(token.getClaimAsObject(JWTToken.ACT_CLAIM)).andReturn(actClaim).anyTimes();
    EasyMock.expect(token.getAudienceClaims()).andReturn(audiences).anyTimes();
    EasyMock.replay(token);
    return token;
  }

  private static HttpServletRequest request(final Map<String, String> headers) {
    final HttpServletRequest request = EasyMock.createNiceMock(HttpServletRequest.class);
    for (final Map.Entry<String, String> header : headers.entrySet()) {
      EasyMock.expect(request.getHeader(header.getKey())).andReturn(header.getValue()).anyTimes();
      EasyMock.expect(request.getHeaders(header.getKey()))
          .andAnswer(() -> Collections.enumeration(Collections.singletonList(header.getValue()))).anyTimes();
    }
    EasyMock.expect(request.getRequestURI()).andReturn(REQUEST_URI).anyTimes();
    EasyMock.replay(request);
    final HttpServletRequest withAttributes = withAttributes(request);
    withAttributes.setAttribute(AbstractGatewayFilter.SOURCE_REQUEST_CONTEXT_URL_ATTRIBUTE_NAME,
        SOURCE_URI + "?page=2");
    return withAttributes;
  }

  /**
   * The message with the token_jti field removed, so the expected strings below neither repeat the
   * per-run digest nor depend on where in the record it sits. Fails if the field is absent, so
   * dropping it cannot go unnoticed. {@link #assertJtiMatchesSignatureDigest} checks the value.
   */
  private static String removeJti(final String message) {
    final String without = message.replaceFirst(" token_jti=\\S+", "");
    assertNotEquals("expected a token_jti field: " + message, message, without);
    return without;
  }

  /** These tokens are mocks, so the digest is of whatever their serialized form is. */
  private static void assertJtiMatchesSignatureDigest(final String message) {
    assertTrue(message, message.matches(".*token_jti=sha256:[0-9a-f]{16}( .*|$)"));
  }

  /** The whole record, with the digest checked separately and then dropped. */
  private static void assertMessage(final RecordingAuditor.Entry entry, final String expected) {
    assertJtiMatchesSignatureDigest(entry.message());
    assertEquals(expected, removeJti(entry.message()));
  }

  private static Map<String, String> serverNameHeader(final String value) {
    final Map<String, String> headers = new HashMap<>();
    headers.put(SERVER_NAME_HEADER, value);
    return headers;
  }

  // The record's shape depends on three things: the token kind, the outcome, and which headers
  // are configured. The tests vary one axis at a time -- first kind by outcome, then header
  // configuration -- and each asserts the whole message, which pins absent fields as well as
  // present ones.

  // ---- token kind by outcome ----

  @Test
  public void testAcceptedDelegatedTokenIsAudited() throws Exception {
    final HttpServletRequest request = request(serverNameHeader(DEST_SERVICE));
    final JWT token = token("alice", actorChain("spiffe://td/ns/engines/sa/engine"),
        "https://" + DEST_SERVICE);

    assertTrue(serverNameValidator().validate(request, token, null).isValid());

    assertEquals(auditor.entries.toString(), 1, auditor.entries.size());
    final RecordingAuditor.Entry entry = auditor.entries.get(0);
    assertEquals(Action.AUDIENCE_VALIDATION, entry.action());
    // the source URL without its query string
    assertEquals(SOURCE_URI, entry.resourceName());
    assertEquals(ResourceType.URI, entry.resourceType());
    assertEquals(ActionOutcome.SUCCESS, entry.outcome());
    assertMessage(entry, "event_type=delegated_audience_check aud_validation_rule=k8s_service token_id= sub=alice"
        + " act_chain=spiffe://td/ns/engines/sa/engine aud=https://" + DEST_SERVICE
        + " dest_service=" + DEST_SERVICE);
  }

  @Test
  public void testRejectedDelegatedTokenIsAuditedWithReason() throws Exception {
    final HttpServletRequest request = request(serverNameHeader(DEST_SERVICE));
    final JWT token = token("alice", actorChain("spiffe://td/ns/engines/sa/engine"),
        "https://other-service.platform.svc.cluster.local");

    final AudienceValidationResult result = serverNameValidator().validate(request, token, null);
    assertFalse(result.isValid());

    assertEquals(auditor.entries.toString(), 1, auditor.entries.size());
    final RecordingAuditor.Entry entry = auditor.entries.get(0);
    assertEquals(ActionOutcome.FAILURE, entry.outcome());
    assertMessage(entry, "event_type=delegated_audience_check aud_validation_rule=k8s_service token_id= sub=alice"
        + " act_chain=spiffe://td/ns/engines/sa/engine"
        + " aud=https://other-service.platform.svc.cluster.local dest_service=" + DEST_SERVICE
        + " reason=audience_invalid " + JwtRequestAuditing.field("detail", result.message()));
  }

  @Test
  public void testAcceptedTokenWithoutActClaimIsAudited() throws Exception {
    final JWT token = token("alice", null, "https://" + DEST_SERVICE);

    assertTrue(serverNameValidator()
        .validate(request(serverNameHeader(DEST_SERVICE)), token, null).isValid());

    assertEquals(auditor.entries.toString(), 1, auditor.entries.size());
    final RecordingAuditor.Entry entry = auditor.entries.get(0);
    assertEquals(ActionOutcome.SUCCESS, entry.outcome());
    assertEquals(SOURCE_URI, entry.resourceName());
    assertMessage(entry, "event_type=audience_check aud_validation_rule=k8s_service token_id= sub=alice"
        + " aud=https://" + DEST_SERVICE + " dest_service=" + DEST_SERVICE);
  }

  @Test
  public void testRejectedTokenWithoutActClaimIsAuditedWithReason() throws Exception {
    final JWT token = token("alice", null, "https://other-service.platform.svc.cluster.local");

    final AudienceValidationResult result = serverNameValidator()
        .validate(request(serverNameHeader(DEST_SERVICE)), token, null);
    assertFalse(result.isValid());

    assertEquals(auditor.entries.toString(), 1, auditor.entries.size());
    final RecordingAuditor.Entry entry = auditor.entries.get(0);
    assertEquals(ActionOutcome.FAILURE, entry.outcome());
    assertEquals(SOURCE_URI, entry.resourceName());
    assertMessage(entry, "event_type=audience_check aud_validation_rule=k8s_service token_id= sub=alice"
        + " aud=https://other-service.platform.svc.cluster.local dest_service=" + DEST_SERVICE
        + " reason=audience_invalid " + JwtRequestAuditing.field("detail", result.message()));
  }

  @Test
  public void testTheConfiguredAudienceListIsRecordedAsTheRuleThatDecided() throws Exception {
    final Map<String, String> params = new HashMap<>();
    params.put(K8sDestinationAudienceValidator.SERVER_NAME_HEADER_PARAM, SERVER_NAME_HEADER);
    params.put(K8sDestinationAudienceValidator.VALIDATE_AUDIENCES_WITHOUT_ACT_CLAIM_PARAM, "false");
    final JWT token = token("alice", null, "https://" + DEST_SERVICE);

    // No act claim and the parameter off, so the fixed list decides and the destination is never
    // consulted. dest_service is still recorded, and the rule is what says it did not decide.
    assertTrue(validator(params).validate(request(serverNameHeader(DEST_SERVICE)), token, null).isValid());

    assertEquals(auditor.entries.toString(), 1, auditor.entries.size());
    final RecordingAuditor.Entry entry = auditor.entries.get(0);
    assertMessage(entry, "event_type=audience_check aud_validation_rule=configured_audiences"
        + " token_id= sub=alice aud=https://" + DEST_SERVICE + " dest_service=" + DEST_SERVICE);
  }

  // ---- header configuration ----

  @Test
  public void testEveryConfiguredHeaderIsRecordedWithTheValueThatWasCompared() throws Exception {
    final Map<String, String> params = new HashMap<>();
    params.put(K8sDestinationAudienceValidator.SERVER_NAME_HEADER_PARAM, SERVER_NAME_HEADER);
    params.put(K8sDestinationAudienceValidator.NAMESPACE_FROM_SPIFFE_ID_HEADER_PARAM, SPIFFE_HEADER);
    params.put(K8sDestinationAudienceValidator.PATH_HEADER_PARAM, PATH_HEADER);
    params.put(K8sDestinationAudienceValidator.SOURCE_SPIFFE_ID_HEADER_PARAM, SOURCE_SPIFFE_HEADER);
    final Map<String, String> headers = serverNameHeader(DEST_SERVICE);
    headers.put(SPIFFE_HEADER, "spiffe://td/ns/platform/sa/dest");
    headers.put(PATH_HEADER, "/api/v1/secrets");
    headers.put(SOURCE_SPIFFE_HEADER, "spiffe://td/ns/callers/sa/caller");
    final JWT token = token("alice", actorChain("svc-a"), "https://" + DEST_SERVICE + "/api/v1/secrets");

    assertTrue(validator(params).validate(request(headers), token, null).isValid());

    assertEquals(auditor.entries.toString(), 1, auditor.entries.size());
    final RecordingAuditor.Entry entry = auditor.entries.get(0);
    assertMessage(entry, "event_type=delegated_audience_check aud_validation_rule=k8s_service token_id= sub=alice act_chain=svc-a"
        + " aud=https://" + DEST_SERVICE + "/api/v1/secrets dest_service=" + DEST_SERVICE
        + " dest_spiffe_id=spiffe://td/ns/platform/sa/dest dest_path=/api/v1/secrets"
        + " source_spiffe_id=spiffe://td/ns/callers/sa/caller");
  }

  @Test
  public void testConfiguredButAbsentHeaderIsAuditedEmptyAndPathQueryIsDropped() throws Exception {
    final Map<String, String> params = new HashMap<>();
    params.put(K8sDestinationAudienceValidator.SERVER_NAME_HEADER_PARAM, SERVER_NAME_HEADER);
    params.put(K8sDestinationAudienceValidator.NAMESPACE_FROM_SPIFFE_ID_HEADER_PARAM, SPIFFE_HEADER);
    params.put(K8sDestinationAudienceValidator.PATH_HEADER_PARAM, PATH_HEADER);
    params.put(K8sDestinationAudienceValidator.SOURCE_SPIFFE_ID_HEADER_PARAM, SOURCE_SPIFFE_HEADER);
    final Map<String, String> headers = serverNameHeader(DEST_SERVICE);
    headers.put(PATH_HEADER, "/api/v1/secrets?token=secret");
    final JWT token = token("alice", actorChain("svc-a"), "https://" + DEST_SERVICE + "/api/v1/secrets");

    validator(params).validate(request(headers), token, null);

    assertEquals(auditor.entries.toString(), 1, auditor.entries.size());
    final RecordingAuditor.Entry entry = auditor.entries.get(0);
    assertMessage(entry, "event_type=delegated_audience_check aud_validation_rule=k8s_service token_id= sub=alice act_chain=svc-a"
        + " aud=https://" + DEST_SERVICE + "/api/v1/secrets dest_service=" + DEST_SERVICE
        + " dest_spiffe_id= dest_path=/api/v1/secrets source_spiffe_id="
        + " reason=audience_invalid "
        + JwtRequestAuditing.field("detail", "Missing or unparseable destination SPIFFE id in header "
            + SPIFFE_HEADER + ": "));
  }

  @Test
  public void testAnUnconfiguredHeaderIsOmittedAltogether() throws Exception {
    final JWT token = token("alice", actorChain("svc-a"), "https://" + DEST_SERVICE);

    assertTrue(serverNameValidator()
        .validate(request(serverNameHeader(DEST_SERVICE)), token, null).isValid());

    assertEquals(auditor.entries.toString(), 1, auditor.entries.size());
    final RecordingAuditor.Entry entry = auditor.entries.get(0);
    assertMessage(entry, "event_type=delegated_audience_check aud_validation_rule=k8s_service token_id= sub=alice act_chain=svc-a"
        + " aud=https://" + DEST_SERVICE + " dest_service=" + DEST_SERVICE);
  }

  @Test
  public void testTheTrustedPathRecordsWhatArrivedWhenItWasNotUsed() throws Exception {
    final Map<String, String> params = new HashMap<>();
    params.put(K8sDestinationAudienceValidator.SERVER_NAME_HEADER_PARAM, SERVER_NAME_HEADER);
    params.put(K8sDestinationAudienceValidator.PATH_HEADER_PARAM, PATH_HEADER);
    final Map<String, String> headers = serverNameHeader(DEST_SERVICE);
    headers.put(PATH_HEADER, "/api/../v1");
    // A wildcard aud entry, so the path is never compared and cannot fail the request.
    final JWT token = token("alice", actorChain("svc-a"), "https://" + DEST_SERVICE);

    assertTrue(validator(params).validate(request(headers), token, null).isValid());

    assertEquals(auditor.entries.toString(), 1, auditor.entries.size());
    final RecordingAuditor.Entry entry = auditor.entries.get(0);
    assertMessage(entry, "event_type=delegated_audience_check aud_validation_rule=k8s_service token_id= sub=alice act_chain=svc-a"
        + " aud=https://" + DEST_SERVICE + " dest_service=" + DEST_SERVICE
        + " dest_path=/api/../v1");
  }

  @Test
  public void testTheTrustedPathRecordsWhatArrivedWhenItFailedTheRequest() throws Exception {
    final Map<String, String> params = new HashMap<>();
    params.put(K8sDestinationAudienceValidator.SERVER_NAME_HEADER_PARAM, SERVER_NAME_HEADER);
    params.put(K8sDestinationAudienceValidator.PATH_HEADER_PARAM, PATH_HEADER);
    final Map<String, String> headers = serverNameHeader(DEST_SERVICE);
    headers.put(PATH_HEADER, "/api/../v1");
    // This entry specifies a path, so the unusable header does fail the request.
    final JWT token = token("alice", actorChain("svc-a"), "https://" + DEST_SERVICE + "/api/v1");

    final AudienceValidationResult result = validator(params).validate(request(headers), token, null);
    assertFalse(result.isValid());

    assertEquals(auditor.entries.toString(), 1, auditor.entries.size());
    final RecordingAuditor.Entry entry = auditor.entries.get(0);
    assertMessage(entry, "event_type=delegated_audience_check aud_validation_rule=k8s_service token_id= sub=alice act_chain=svc-a"
        + " aud=https://" + DEST_SERVICE + "/api/v1 dest_service=" + DEST_SERVICE
        + " dest_path=/api/../v1 reason=audience_invalid "
        + JwtRequestAuditing.field("detail", result.message()));
  }

  @Test
  public void testTheTrustedUrlIsRecordedWhenThePathComesFromOne() throws Exception {
    final Map<String, String> params = new HashMap<>();
    params.put(K8sDestinationAudienceValidator.SERVER_NAME_HEADER_PARAM, SERVER_NAME_HEADER);
    params.put(K8sDestinationAudienceValidator.PATH_HEADER_PARAM, PATH_HEADER);
    params.put(K8sDestinationAudienceValidator.PATH_HEADER_FROM_URL_PARAM, "true");
    final Map<String, String> headers = serverNameHeader(DEST_SERVICE);
    headers.put(PATH_HEADER, "https://gateway.example.com/api/v1/secrets?page=2");
    final JWT token = token("alice", actorChain("svc-a"), "https://" + DEST_SERVICE + "/api/v1/secrets");

    assertTrue(validator(params).validate(request(headers), token, null).isValid());

    assertEquals(auditor.entries.toString(), 1, auditor.entries.size());
    final RecordingAuditor.Entry entry = auditor.entries.get(0);
    assertMessage(entry, "event_type=delegated_audience_check aud_validation_rule=k8s_service token_id= sub=alice act_chain=svc-a"
        + " aud=https://" + DEST_SERVICE + "/api/v1/secrets dest_service=" + DEST_SERVICE
        + " dest_path=/api/v1/secrets dest_url=https://gateway.example.com/api/v1/secrets");
  }

  // ---- the token's own fields ----

  @Test
  public void testNestedActorChainIsAuditedMostRecentActorFirst() throws Exception {
    // svc-c acted for svc-b, which acted for svc-a, which acted for alice
    final JWT token = token("alice", actorChain("svc-c", "svc-b", "svc-a"), "https://" + DEST_SERVICE);

    assertTrue(serverNameValidator()
        .validate(request(serverNameHeader(DEST_SERVICE)), token, null).isValid());

    assertEquals(auditor.entries.toString(), 1, auditor.entries.size());
    final RecordingAuditor.Entry entry = auditor.entries.get(0);
    assertMessage(entry, "event_type=delegated_audience_check aud_validation_rule=k8s_service token_id= sub=alice"
        + " act_chain=svc-c<-svc-b<-svc-a aud=https://" + DEST_SERVICE
        + " dest_service=" + DEST_SERVICE);
  }

  @Test
  public void testAnUnreadableActClaimIsRecordedWithItsRawValue() throws Exception {
    final JWT token = token("alice", "not-a-chain", "https://" + DEST_SERVICE);

    assertTrue(serverNameValidator()
        .validate(request(serverNameHeader(DEST_SERVICE)), token, null).isValid());

    assertEquals(auditor.entries.toString(), 1, auditor.entries.size());
    final RecordingAuditor.Entry entry = auditor.entries.get(0);
    assertMessage(entry, "event_type=delegated_audience_check aud_validation_rule=k8s_service token_id= sub=alice act_chain="
        + " act_unreadable=not-a-chain aud=https://" + DEST_SERVICE
        + " dest_service=" + DEST_SERVICE);
  }

  // ---- skipped ----

  @Test
  public void testBothSkippedComparisonsAreRecordedTogether() throws Exception {
    final String ingress = "spiffe://td/ns/istio-ingress/sa/gateway";
    final Map<String, String> params = new HashMap<>();
    params.put(K8sDestinationAudienceValidator.SERVER_NAME_HEADER_PARAM, SERVER_NAME_HEADER);
    params.put(K8sDestinationAudienceValidator.NAMESPACE_FROM_SPIFFE_ID_HEADER_PARAM, SPIFFE_HEADER);
    params.put(K8sDestinationAudienceValidator.SERVER_NAME_HEADER_ALLOW_INVALID_VALUE_PARAM, "true");
    params.put(K8sDestinationAudienceValidator.SOURCE_SPIFFE_ID_HEADER_PARAM, SOURCE_SPIFFE_HEADER);
    params.put(K8sDestinationAudienceValidator.ENFORCE_ACT_SUB_MATCHES_SOURCE_SPIFFE_ID_PARAM, "true");
    params.put(K8sDestinationAudienceValidator.INGRESS_SOURCE_SPIFFE_IDS_PARAM, ingress);
    params.put(K8sDestinationAudienceValidator.ENFORCE_ACT_SUB_EXCEPT_FOR_INGRESS_SOURCE_PARAM, "true");
    final Map<String, String> headers = serverNameHeader("10.42.0.17");
    headers.put(SPIFFE_HEADER, "spiffe://td/ns/platform/sa/dest");
    headers.put(SOURCE_SPIFFE_HEADER, ingress);
    final JWT token = token("alice", actorChain("system:serviceaccount:platform:someone-else"),
        "https://secret-service.platform");

    assertTrue(validator(params).validate(request(headers), token, null).isValid());

    assertEquals(auditor.entries.toString(), 1, auditor.entries.size());
    final RecordingAuditor.Entry entry = auditor.entries.get(0);
    assertMessage(entry, "event_type=delegated_audience_check aud_validation_rule=k8s_service token_id= sub=alice"
        + " act_chain=system:serviceaccount:platform:someone-else"
        + " aud=https://secret-service.platform dest_service=10.42.0.17"
        + " dest_spiffe_id=spiffe://td/ns/platform/sa/dest source_spiffe_id=" + ingress
        + " skipped=dest_service_name,act_sub_source_match");
  }

  // ---- a value cannot forge or flood a log line ----

  @Test
  public void testLineBreaksInClaimsAndHeadersCannotForgeLogLines() throws Exception {
    final HttpServletRequest request = request(serverNameHeader(DEST_SERVICE + "\r\nforged=1"));
    final JWT token = token("alice\nresult=accepted", actorChain("svc-a\u2028x"), "https://" + DEST_SERVICE);

    serverNameValidator().validate(request, token, null);

    assertEquals(auditor.entries.toString(), 1, auditor.entries.size());
    final String message = auditor.entries.get(0).message();
    assertTrue(message, message.contains(" sub=alice?result=accepted "));
    assertTrue(message, message.contains(" act_chain=svc-a?x "));
    assertTrue(message, message.contains(" dest_service=" + DEST_SERVICE + "??forged=1 "));
    assertFalse(message, message.chars().anyMatch(c -> c == '\r' || c == '\n' || c == '\u2028'));
  }

  @Test
  public void testAnOverLongAudienceIsCappedWithAnEllipsis() throws Exception {
    final String longAudience = "https://api.example.invalid/" + "x".repeat(600);
    final JWT token = token("alice", actorChain("svc-a"), longAudience);

    serverNameValidator().validate(request(serverNameHeader(DEST_SERVICE)), token, null);

    final String recorded = auditedField("aud");
    assertEquals(JwtRequestAuditing.MAX_VALUE_LENGTH + "...".length(), recorded.length());
    assertEquals(longAudience.substring(0, JwtRequestAuditing.MAX_VALUE_LENGTH) + "...", recorded);
  }

  @Test
  public void testControlCharactersInTheAudienceAreReplacedWithoutTruncating() throws Exception {
    final JWT token = token("alice", actorChain("svc-a"), "https://aud\r\nforged=1");

    serverNameValidator().validate(request(serverNameHeader(DEST_SERVICE)), token, null);

    assertEquals("https://aud??forged=1", auditedField("aud"));
  }

  /** The value recorded for one field, unquoted. */
  private String auditedField(final String name) {
    assertEquals(auditor.entries.toString(), 1, auditor.entries.size());
    final String message = auditor.entries.get(0).message();
    final int start = message.indexOf(' ' + name + '=') + name.length() + 2;
    assertTrue(message, start > name.length() + 1);
    if (message.charAt(start) == '"') {
      return message.substring(start + 1, message.indexOf('"', start + 1));
    }
    final int end = message.indexOf(' ', start);
    return end < 0 ? message.substring(start) : message.substring(start, end);
  }

  // ---- the resource name ----

  @Test
  public void testTheInboundPathIsTheResourceNameRatherThanAField() throws Exception {
    final JWT token = token("alice", actorChain("svc-a"), "https://" + DEST_SERVICE);

    serverNameValidator().validate(request(serverNameHeader(DEST_SERVICE)), token, null);

    assertEquals(auditor.entries.toString(), 1, auditor.entries.size());
    final RecordingAuditor.Entry entry = auditor.entries.get(0);
    assertEquals(SOURCE_URI, entry.resourceName());
    assertFalse(entry.message(), entry.message().contains(" path="));
  }

  @Test
  public void testAnUnparseableServerNameIsRecordedAndStillFailsTheRequest() throws Exception {
    final JWT token = token("alice", actorChain("svc-a"), "https://" + DEST_SERVICE);

    final AudienceValidationResult result =
        serverNameValidator().validate(request(serverNameHeader("10.42.0.17")), token, null);
    assertFalse(result.isValid());

    assertEquals(auditor.entries.toString(), 1, auditor.entries.size());
    final RecordingAuditor.Entry entry = auditor.entries.get(0);
    assertMessage(entry, "event_type=delegated_audience_check aud_validation_rule=k8s_service token_id= sub=alice act_chain=svc-a"
        + " aud=https://" + DEST_SERVICE + " dest_service=10.42.0.17 reason=audience_invalid "
        + JwtRequestAuditing.field("detail", result.message()));
  }
}
