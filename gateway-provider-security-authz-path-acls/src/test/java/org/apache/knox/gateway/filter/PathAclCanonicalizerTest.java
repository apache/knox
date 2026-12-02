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
package org.apache.knox.gateway.filter;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class PathAclCanonicalizerTest {
  private static final String BASE = "https://localhost:8443";
  private static final String SVC = BASE + "/gateway/z/svc/";

  @Test
  public void testPlainPathIsUnchanged() {
    assertCanonical(SVC + "admin/op", SVC + "admin/op");
  }

  @Test
  public void testPercentEncodedCharactersAreDecoded() {
    assertCanonical(SVC + "admin/op", SVC + "%61dmin/op");
    assertCanonical(SVC + "admin/op", SVC + "%61%64%6D%69%6E/op");
  }

  @Test
  public void testMatrixParametersAreStripped() {
    assertCanonical(SVC + "admin/op", SVC + "admin;x=1/op");
    assertCanonical(SVC + "admin/op", SVC + "x/..;y/admin/op");
    assertCanonical(SVC + "a/op", SVC + "a;x%2e/op");
  }

  @Test
  public void testDotSegmentsAreRemoved() {
    assertCanonical(SVC + "admin/op", SVC + "./admin/op");
    assertCanonical(SVC + "admin/op", SVC + "public/../admin/op");
    assertCanonical(SVC + "admin/op", SVC + "public/%2e%2e/admin/op");
    assertCanonical(SVC + "admin/op", SVC + "public/%2E%2E/admin/op");
  }

  @Test
  public void testEncodedSeparatorsBecomeSegments() {
    assertCanonical(SVC + "admin/op", SVC + "public%2F..%2Fadmin/op");
    assertCanonical(SVC + "admin/op", SVC + "public%5C..%5Cadmin/op");
    assertCanonical(SVC + "a/b/op", SVC + "a%2Fb;x/op");
  }

  @Test
  public void testEmptySegmentsAreCollapsed() {
    assertCanonical(SVC + "admin/op", BASE + "/gateway//z/svc//admin/op");
  }

  @Test
  public void testTrailingSlashIsKept() {
    assertCanonical(SVC + "admin/", SVC + "admin/");
    assertCanonical(BASE + "/", BASE + "/");
  }

  @Test
  public void testDecodingHappensOnlyOnce() {
    assertCanonical(SVC + "%2561dmin/op", SVC + "%2561dmin/op");
  }

  @Test
  public void testHasEncodedSemicolon() {
    assertTrue(PathAclCanonicalizer.hasEncodedSemicolon(SVC + "admin%3Bx/op"));
    assertTrue(PathAclCanonicalizer.hasEncodedSemicolon(SVC + "admin%3b/op"));
    assertFalse(PathAclCanonicalizer.hasEncodedSemicolon(SVC + "admin;x/op"));
    assertFalse(PathAclCanonicalizer.hasEncodedSemicolon(SVC + "admin%253B/op"));
    assertFalse(PathAclCanonicalizer.hasEncodedSemicolon(BASE));
    assertFalse(PathAclCanonicalizer.hasEncodedSemicolon(null));
  }

  @Test
  public void testSpecialCharactersAreReEncoded() {
    assertCanonical(SVC + "a%3Fb/a%23b/a%20b/a+b", SVC + "a%3Fb/a%23b/a%20b/a+b");
  }

  @Test
  public void testUtf8IsDecoded() {
    assertCanonical(SVC + "été", SVC + "%C3%A9t%C3%A9");
  }

  @Test
  public void testEncodedSemicolonIsRejected() {
    assertRejected(SVC + "admin%3Bx=1/op");
    assertRejected(SVC + "admin%3b/op");
    assertRejected(SVC + "a%3Bb/op");
    assertRejected(SVC + "x/..%3Bx=1/admin/op");
    assertRejected(SVC + "x/%2e%2e%3b/admin/op");
    assertRejected(SVC + "admin%3Bx%2F..%2Fpublic/op");
  }

  @Test
  public void testParameterWithSeparatorIsRejected() {
    assertRejected(SVC + "public;x%2F..%2Fadmin/op");
    assertRejected(SVC + "public;x%2f..%2fadmin/op");
    assertRejected(SVC + "public;x%5c..%5Cadmin/op");
    assertRejected(SVC + "public;x\\..\\admin/op");
  }

  @Test
  public void testTraversalAboveRootIsRejected() {
    assertRejected(BASE + "/gateway/../../admin");
    assertRejected(BASE + "/%2e%2e/admin");
  }

  @Test
  public void testMalformedEncodingIsRejected() {
    assertRejected(SVC + "%zzdmin/op");
    assertRejected(SVC + "admin%2");
  }

  @Test
  public void testInvalidUtf8IsRejected() {
    assertRejected(SVC + "%C3/op");
    assertRejected(SVC + "%C0%AFadmin/op");
    assertRejected(SVC + "%FF/op");
    assertRejected(SVC + "%ED%A0%80/op");
  }

  @Test
  public void testUrlWithoutPath() {
    assertCanonical(BASE, BASE);
    assertRejected(null);
  }

  private static void assertCanonical(final String expected, final String url) {
    assertEquals(expected, PathAclCanonicalizer.canonicalize(url));
  }

  private static void assertRejected(final String url) {
    assertNull(PathAclCanonicalizer.canonicalize(url));
  }
}
