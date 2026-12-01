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

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import jakarta.servlet.http.HttpServletRequest;

import org.apache.commons.codec.digest.DigestUtils;

import org.apache.knox.gateway.audit.api.Action;
import org.apache.knox.gateway.audit.api.ActionOutcome;
import org.apache.knox.gateway.audit.api.AuditServiceFactory;
import org.apache.knox.gateway.audit.api.Auditor;
import org.apache.knox.gateway.audit.api.ResourceType;
import org.apache.knox.gateway.audit.log4j.audit.AuditConstants;
import org.apache.knox.gateway.filter.AbstractGatewayFilter;
import org.apache.knox.gateway.security.SubjectUtils;
import org.apache.knox.gateway.services.security.token.TokenUtils;
import org.apache.knox.gateway.services.security.token.impl.JWT;
import org.apache.knox.gateway.services.security.token.impl.JWTToken;
import org.apache.knox.gateway.util.Tokens;

/**
 * Audit records for a request presenting a bearer JWT: the audience check of every such request,
 * and the authentication failure of one carrying an RFC 8693 {@code act} claim.
 *
 * <p>Every value is read before the token's signature is verified, so any of them may be
 * attacker-supplied, and each is sanitized and quoted on the way out. The audience check in
 * particular runs before verification, so a request whose audience is accepted here can still be
 * rejected afterwards for an invalid signature. No token material is written.
 *
 * <p>Field convention, which config_audit.md repeats for operators: a REQUEST CONTEXT field is
 * written whenever its source header is configured, carrying what the check used when the value
 * was usable and what arrived when it was not, and the empty string when nothing arrived; it is
 * omitted only when the header is not configured. A TOKEN field is written when its claim exists.
 * An OUTCOME field is written only when it applies.
 */
final class JwtRequestAuditing {

  static final String DESTINATION_ATTRIBUTE = JwtRequestAuditing.class.getName() + ".destination";

  static final int MAX_VALUE_LENGTH = 512;

  // Non-final to allow test injection of a mock Auditor.
  static Auditor auditor = AuditServiceFactory.getAuditService()
      .getAuditor(AuditConstants.DEFAULT_AUDITOR_NAME,
          AuditConstants.KNOX_SERVICE_NAME, AuditConstants.KNOX_COMPONENT_NAME);

  private JwtRequestAuditing() {
  }

  /**
   * Raw destination header values: {@code ""} if the header is configured but absent, {@code null}
   * if it is not configured.
   */
  record Destination(String service, String spiffeId, String path) {
  }

  /**
   * What the audience check read and did, filled by the validator as it proceeds. One instance per
   * request: the validator is a single instance shared by every concurrent request, so none of
   * this may live in one of its fields.
   *
   * <p>Each value follows the request-context convention in the class javadoc, so {@code null}
   * means the header behind it is not configured. {@code skipped} holds the comparisons that could
   * not be made.
   */
  static final class AudienceCheck {
    /** A comparison the check could not make, for the skipped field. */
    static final String SKIPPED_DEST_SERVICE_NAME = "dest_service_name";
    static final String SKIPPED_ACT_SUB_SOURCE_MATCH = "act_sub_source_match";

    String destPath;
    String destUrl;
    String sourceSpiffeId;
    final List<String> skipped = new ArrayList<>();
  }

  static boolean isDelegated(final JWT token) {
    return token != null && token.getClaimAsObject(JWTToken.ACT_CLAIM) != null;
  }

  /**
   * The audience check of one request. The inbound request path is not a field here: it is already
   * this record's resource name, so repeating it would restate a column.
   */
  static void audienceChecked(final HttpServletRequest request, final JWT token, final Destination destination,
      final AudienceCheck check, final AudienceValidationResult result) {
    request.setAttribute(DESTINATION_ATTRIBUTE, destination);
    final StringBuilder message =
        commonFields(isDelegated(token) ? "delegated_audience_check" : "audience_check", token);
    message.append(' ').append(field("token_jti", tokenJti(token)));
    message.append(' ').append(field("sub", token.getSubject()));
    if (isDelegated(token)) {
      final List<Map<String, Object>> actorChain = TokenUtils.extractActorChain(token);
      message.append(' ').append(field("act_chain", SubjectUtils.renderActorChain(actorChain)));
      if (actorChain.isEmpty()) {
        // An act claim no actor chain can be read from: a field we neither mint nor rely on, so it
        // does not fail the request, but its corruption has to be visible.
        message.append(' ')
            .append(field("act_unreadable", String.valueOf(token.getClaimAsObject(JWTToken.ACT_CLAIM))));
      }
    }
    appendTokenAudience(message, token);
    appendDestinationIdentity(message, destination);
    appendIfPresent(message, "dest_path", check.destPath);
    appendIfPresent(message, "dest_url", check.destUrl);
    appendIfPresent(message, "source_spiffe_id", check.sourceSpiffeId);
    if (!check.skipped.isEmpty()) {
      message.append(' ').append(field("skipped", String.join(",", check.skipped)));
    }
    if (!result.isValid()) {
      appendReason(message, "audience_invalid", result.message());
    }
    auditor.audit(Action.AUDIENCE_VALIDATION, resourceName(request), ResourceType.URI,
        result.isValid() ? ActionOutcome.SUCCESS : ActionOutcome.FAILURE, message.toString());
  }

  static void rejected(final HttpServletRequest request, final JWT token, final String reason, final String detail) {
    if (!isDelegated(token)) {
      return;
    }
    final StringBuilder message = commonFields("delegated_request_rejected", token);
    message.append(' ').append(field("sub", token.getSubject()));
    message.append(' ')
        .append(field("act_chain", SubjectUtils.renderActorChain(TokenUtils.extractActorChain(token))));
    final Destination destination = recordedDestination(request);
    appendDestination(message, destination != null ? destination
        : new Destination(null, null, request.getRequestURI()));
    appendReason(message, reason, detail);
    auditor.audit(Action.AUTHENTICATION, resourceName(request), ResourceType.URI, ActionOutcome.FAILURE,
        message.toString());
  }

  static String destinationFields(final HttpServletRequest request) {
    final Destination destination = recordedDestination(request);
    if (destination == null) {
      return "";
    }
    final StringBuilder fields = new StringBuilder();
    appendDestination(fields, destination);
    return fields.toString();
  }

  static String field(final String name, final String value) {
    return name + '=' + quoteIfNeeded(displayText(value));
  }

  /** Caps the length and replaces line-breaking characters, so a value cannot flood or forge log lines. */
  static String displayText(final String value) {
    if (value == null) {
      return "";
    }
    int end = Math.min(value.length(), MAX_VALUE_LENGTH);
    if (end < value.length() && Character.isHighSurrogate(value.charAt(end - 1))) {
      end--;
    }
    final StringBuilder displayText = new StringBuilder(end + 3);
    value.substring(0, end).codePoints()
        .forEach(c -> displayText.appendCodePoint(isLineBreaking(c) ? '?' : c));
    if (end < value.length()) {
      displayText.append("...");
    }
    return displayText.toString();
  }

  private static boolean isLineBreaking(final int codePoint) {
    final int type = Character.getType(codePoint);
    return Character.isISOControl(codePoint)
        || type == Character.LINE_SEPARATOR || type == Character.PARAGRAPH_SEPARATOR;
  }

  // So that, e.g., a sub of "alice result=accepted" cannot be read as two fields.
  private static String quoteIfNeeded(final String value) {
    if (value.chars().noneMatch(c -> Character.isWhitespace(c) || Character.isSpaceChar(c) || c == '"')) {
      return value;
    }
    return '"' + value.replace("\\", "\\\\").replace("\"", "\\\"") + '"';
  }

  /**
   * The fields every record here opens with. Deliberately minimal: the authentication records are
   * parsed field-by-field downstream, so a field added here would land in all of them. Anything
   * only one record needs is appended by that record's own writer.
   */
  private static StringBuilder commonFields(final String eventType, final JWT token) {
    final StringBuilder message = new StringBuilder();
    message.append("event_type=").append(eventType).append(' ')
        .append(field("token_id", Tokens.getTokenIDDisplayText(TokenUtils.getTokenId(token))));
    return message;
  }

  private static void appendTokenAudience(final StringBuilder message, final JWT token) {
    final String[] audienceClaims = token.getAudienceClaims();
    message.append(' ').append(field("aud", audienceClaims == null ? "" : String.join(",", audienceClaims)));
  }

  /**
   * The {@code jti} claim, or {@code sha256:} and the first 16 hex characters of the SHA-256 of the
   * token's signature segment when it carries none -- Knox mints no {@code jti}, so a Knox token
   * takes the fallback and only a federated one carries the claim. The digest is irreversible and
   * so is not token material; the prefix is what lets a log be queried for tokens carrying neither
   * identifier.
   */
  static String tokenJti(final JWT token) {
    final String jti = token.getClaim("jti");
    if (jti != null && !jti.isEmpty()) {
      return jti;
    }
    final String serialized = token.toString();
    final int lastDot = serialized == null ? -1 : serialized.lastIndexOf('.');
    if (lastDot < 0 || lastDot + 1 >= serialized.length()) {
      return "";
    }
    final byte[] digest = DigestUtils.sha256(serialized.substring(lastDot + 1));
    final StringBuilder hex = new StringBuilder("sha256:");
    for (int i = 0; i < 8; i++) {
      hex.append(String.format(Locale.ROOT, "%02x", digest[i]));
    }
    return hex.toString();
  }

  /**
   * The destination of an authentication record: the identity fields, then the inbound path. Only
   * the audience record separates the trusted path from the inbound one, so only it omits this.
   */
  private static void appendDestination(final StringBuilder message, final Destination destination) {
    appendDestinationIdentity(message, destination);
    message.append(' ').append(field("path", destination.path()));
  }

  private static void appendDestinationIdentity(final StringBuilder message, final Destination destination) {
    appendIfPresent(message, "dest_service", destination.service());
    appendIfPresent(message, "dest_spiffe_id", destination.spiffeId());
  }

  private static void appendIfPresent(final StringBuilder message, final String name, final String value) {
    if (value != null) {
      message.append(' ').append(field(name, value));
    }
  }

  private static void appendReason(final StringBuilder message, final String reason, final String detail) {
    message.append(' ').append(field("reason", reason));
    if (detail != null) {
      message.append(' ').append(field("detail", detail));
    }
  }

  private static Destination recordedDestination(final HttpServletRequest request) {
    final Object destination = request.getAttribute(DESTINATION_ATTRIBUTE);
    return destination instanceof Destination recorded ? recorded : null;
  }

  // The query string is dropped as it may carry credentials.
  static String resourceName(final HttpServletRequest request) {
    final Object sourceUri = request.getAttribute(AbstractGatewayFilter.SOURCE_REQUEST_CONTEXT_URL_ATTRIBUTE_NAME);
    return displayText(withoutQuery(sourceUri instanceof String uri ? uri : request.getRequestURI()));
  }

  static String withoutQuery(final String uri) {
    if (uri == null) {
      return null;
    }
    final int queryOrFragment = AudienceResource.indexOfFirst(uri, 0, '?', '#');
    return queryOrFragment < 0 ? uri : uri.substring(0, queryOrFragment);
  }
}
