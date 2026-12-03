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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import jakarta.servlet.http.HttpServletRequest;

import org.apache.knox.gateway.audit.api.Auditor;
import org.apache.knox.gateway.services.security.token.impl.JWT;
import org.easymock.EasyMock;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

public class JwtRequestAuditingTest {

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

  @Test
  public void testDisplayTextReplacesControlCharactersAndLineSeparators() {
    assertEquals("a??b?c?d?e?f", JwtRequestAuditing.displayText("a\r\nb\tc\u0085d\u2028e\u2029f"));
    assertEquals("svc-a<-svc-b", JwtRequestAuditing.displayText("svc-a<-svc-b"));
    assertEquals("", JwtRequestAuditing.displayText(null));
  }

  @Test
  public void testDisplayTextTruncatesLongValues() {
    final String max = "x".repeat(JwtRequestAuditing.MAX_VALUE_LENGTH);
    assertEquals(max, JwtRequestAuditing.displayText(max));
    assertEquals(max + "...", JwtRequestAuditing.displayText(max + "tail"));
  }

  @Test
  public void testDisplayTextDoesNotSplitASurrogatePair() {
    final String prefix = "x".repeat(JwtRequestAuditing.MAX_VALUE_LENGTH - 1);
    assertEquals(prefix + "...", JwtRequestAuditing.displayText(prefix + "\uD83D\uDE00tail"));
  }

  @Test
  public void testFieldQuotesValuesThatWouldReadAsSeveralFields() {
    assertEquals("sub=alice", JwtRequestAuditing.field("sub", "alice"));
    assertEquals("sub=", JwtRequestAuditing.field("sub", null));
    assertEquals("sub=\"alice result=accepted\"", JwtRequestAuditing.field("sub", "alice result=accepted"));
    assertEquals("sub=\"alice\u00A0result=accepted\"",
        JwtRequestAuditing.field("sub", "alice\u00A0result=accepted"));
    assertEquals("sub=\"a\\\"b\\\\c\"", JwtRequestAuditing.field("sub", "a\"b\\c"));
    assertEquals("sub=a?b", JwtRequestAuditing.field("sub", "a\nb"));
    // "|" separates the record's own columns, so it must never appear unquoted in a value.
    assertEquals("sub=\"a|b\"", JwtRequestAuditing.field("sub", "a|b"));
  }

  @Test
  public void testDestinationFieldsAreThoseTheAudienceCheckRecorded() {
    final HttpServletRequest mock = EasyMock.createNiceMock(HttpServletRequest.class);
    EasyMock.replay(mock);
    final HttpServletRequest request = K8sAudienceTestSupport.withAttributes(mock);
    assertEquals("", JwtRequestAuditing.destinationFields(request));

    request.setAttribute(JwtRequestAuditing.DESTINATION_ATTRIBUTE,
        new JwtRequestAuditing.Destination("svc.ns.svc.cluster.local", null, "/a b"));
    assertEquals(" dest_service=svc.ns.svc.cluster.local path=\"/a b\"",
        JwtRequestAuditing.destinationFields(request));
  }

  @Test
  public void testRejectionOfTokenWithoutActClaimIsNotAudited() {
    final HttpServletRequest request = EasyMock.createNiceMock(HttpServletRequest.class);
    EasyMock.replay(request);
    final JWT token = EasyMock.createNiceMock(JWT.class);
    EasyMock.replay(token);

    JwtRequestAuditing.rejected(request, token, "token_expired", null);
    JwtRequestAuditing.rejected(request, null, "token_expired", null);

    assertTrue(auditor.entries.isEmpty());
  }

  @Test
  public void testWithoutQueryStripsQueryAndFragment() {
    assertEquals("/a/b", JwtRequestAuditing.withoutQuery("/a/b?token=x"));
    assertEquals("/a/b", JwtRequestAuditing.withoutQuery("/a/b#frag?x"));
    assertEquals("/a/b", JwtRequestAuditing.withoutQuery("/a/b"));
    assertNull(JwtRequestAuditing.withoutQuery(null));
  }

}
