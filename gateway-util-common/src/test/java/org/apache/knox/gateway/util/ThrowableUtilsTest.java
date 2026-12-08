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
package org.apache.knox.gateway.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class ThrowableUtilsTest {

  @Test
  public void testNull() {
    assertNull(ThrowableUtils.describeCauseChain(null));
  }

  @Test
  public void testJoinsMessagesOutermostFirst() {
    assertEquals("outer: root cause",
        ThrowableUtils.describeCauseChain(new IllegalStateException("outer", new IllegalArgumentException("root cause"))));
  }

  @Test
  public void testSkipsMissingAndBlankMessages() {
    assertEquals("Topology config error",
        ThrowableUtils.describeCauseChain(new RuntimeException("Topology config error", new NullPointerException())));
    assertEquals("root cause",
        ThrowableUtils.describeCauseChain(new RuntimeException("  ", new IllegalArgumentException("root cause"))));
  }

  @Test
  public void testSkipsGeneratedWrapperMessage() {
    assertEquals("root cause",
        ThrowableUtils.describeCauseChain(new RuntimeException(new IllegalArgumentException("root cause"))));
  }

  @Test
  public void testSkipsRepeatedMessages() {
    assertEquals("Failed to start: org.example.DoesNotExist",
        ThrowableUtils.describeCauseChain(new RuntimeException("Failed to start",
            new IllegalStateException("Failed to start", new ClassNotFoundException("org.example.DoesNotExist")))));
  }

  @Test
  public void testFallsBackToInnermostClassName() {
    assertEquals(IllegalArgumentException.class.getName(),
        ThrowableUtils.describeCauseChain(new IllegalStateException(new IllegalArgumentException())));
  }

  @Test(timeout = 5000)
  public void testCyclicCauseChain() {
    IllegalStateException first = new IllegalStateException();
    IllegalArgumentException second = new IllegalArgumentException();
    first.initCause(second);
    second.initCause(first);
    assertEquals(IllegalArgumentException.class.getName(), ThrowableUtils.describeCauseChain(first));
  }
}
