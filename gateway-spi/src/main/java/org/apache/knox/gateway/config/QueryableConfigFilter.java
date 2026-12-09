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
package org.apache.knox.gateway.config;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.regex.Pattern;

public final class QueryableConfigFilter {

  private static final String[] DENIED_NAME_PARTS = {
      "password", "passphrase", "passwd", "pwd", "secret", "credential", "token", "keystore", "truststore"
  };

  private QueryableConfigFilter() {
  }

  public static List<Pattern> compile(String csv) {
    if (csv == null || csv.trim().isEmpty()) {
      return Collections.emptyList();
    }
    final List<Pattern> patterns = new ArrayList<>();
    for (String glob : csv.split(",")) {
      final String trimmed = glob.trim();
      if (!trimmed.isEmpty()) {
        patterns.add(toPattern(trimmed));
      }
    }
    return patterns;
  }

  public static boolean isQueryable(String name, List<Pattern> patterns) {
    if (name == null || name.isEmpty() || isDenied(name)) {
      return false;
    }
    for (Pattern pattern : patterns) {
      if (pattern.matcher(name).matches()) {
        return true;
      }
    }
    return false;
  }

  public static Map<String, String> filter(Iterable<Map.Entry<String, String>> effective,
                                           Function<String, String> getter,
                                           Collection<String> requested,
                                           List<Pattern> patterns) {
    final Map<String, String> result = new TreeMap<>();
    if (patterns.isEmpty()) {
      return result;
    }
    if (requested == null || requested.isEmpty()) {
      for (Map.Entry<String, String> entry : effective) {
        addIfQueryable(result, entry.getKey(), getter, patterns);
      }
    } else {
      for (String name : requested) {
        addIfQueryable(result, name, getter, patterns);
      }
    }
    return result;
  }

  private static void addIfQueryable(Map<String, String> result, String name,
                                     Function<String, String> getter, List<Pattern> patterns) {
    if (isQueryable(name, patterns)) {
      final String value = getter.apply(name);
      if (value != null) {
        result.put(name, value);
      }
    }
  }

  private static boolean isDenied(String name) {
    final String lower = name.toLowerCase(Locale.ROOT);
    for (String part : DENIED_NAME_PARTS) {
      if (lower.contains(part)) {
        return true;
      }
    }
    return false;
  }

  private static Pattern toPattern(String glob) {
    final StringBuilder regex = new StringBuilder();
    int start = 0;
    int star;
    while ((star = glob.indexOf('*', start)) >= 0) {
      if (star > start) {
        regex.append(Pattern.quote(glob.substring(start, star)));
      }
      regex.append(".*");
      start = star + 1;
    }
    if (start < glob.length()) {
      regex.append(Pattern.quote(glob.substring(start)));
    }
    return Pattern.compile(regex.toString());
  }
}
