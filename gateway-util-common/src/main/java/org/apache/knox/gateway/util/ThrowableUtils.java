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

import java.util.List;

import org.apache.commons.lang3.exception.ExceptionUtils;

public final class ThrowableUtils {

  private ThrowableUtils() {
  }

  public static String describeCauseChain(Throwable throwable) {
    if (throwable == null) {
      return null;
    }
    final List<Throwable> chain = ExceptionUtils.getThrowableList(throwable);
    final StringBuilder description = new StringBuilder();
    String previous = null;
    for (int i = 0; i < chain.size(); i++) {
      final Throwable next = i + 1 < chain.size() ? chain.get(i + 1) : null;
      final String message = chain.get(i).getMessage() == null ? null : chain.get(i).getMessage().trim();
      if (message != null && !message.isEmpty() && !message.equals(previous)
          && (next == null || !message.equals(next.toString()))) {
        if (description.length() > 0) {
          description.append(": ");
        }
        description.append(message);
        previous = message;
      }
    }
    return description.length() > 0 ? description.toString() : chain.get(chain.size() - 1).getClass().getName();
  }
}
