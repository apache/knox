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

import java.io.UnsupportedEncodingException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class PathAclCanonicalizer {
  /* Marks the end of the scheme; the path starts at the first '/' after it. */
  private static final String SCHEME_SEPARATOR = "://";
  /* Produced by the decoder for invalid UTF-8; its presence rejects the path. */
  private static final char REPLACEMENT_CHARACTER = '\uFFFD';
  /* A ';' matrix parameter up to the next '/', e.g. ";x=1" in "/a;x=1/b"; stripped from each segment. */
  private static final Pattern PARAMETER = Pattern.compile(";[^/]*");
  /* An encoded ';' anywhere in the raw path; rejected because backends disagree on whether it starts a parameter. */
  private static final Pattern ENCODED_SEMICOLON = Pattern.compile("%3[Bb]");
  /* An encoded '/' or '\', or a raw '\', inside a parameter; rejected because it changes the path depending on
     whether a backend strips parameters before or after decoding. */
  private static final Pattern AMBIGUOUS_PARAMETER_CHAR = Pattern.compile("%2[Ff]|%5[Cc]|\\\\");

  private PathAclCanonicalizer() {
  }

  static String canonicalize(final String url) {
    if (url == null) {
      return null;
    }
    final String path = rawPath(url);
    if (path == null) {
      return url;
    }
    if (isAmbiguous(path)) {
      return null;
    }
    try {
      final String stripped = PARAMETER.matcher(path).replaceAll("").replace("+", "%2B");
      final String decoded = URLDecoder.decode(stripped, StandardCharsets.UTF_8.name()).replace('\\', '/');
      if (decoded.indexOf(REPLACEMENT_CHARACTER) >= 0) {
        return null;
      }
      final String normalized = new URI(null, null, decoded, null).normalize().getRawPath();
      if (Arrays.asList(normalized.split("/")).contains("..")) {
        return null;
      }
      return url.substring(0, url.length() - path.length()) + normalized;
    } catch (IllegalArgumentException | URISyntaxException | UnsupportedEncodingException e) {
      return null;
    }
  }

  static boolean hasEncodedSemicolon(final String url) {
    final String path = url == null ? null : rawPath(url);
    return path != null && ENCODED_SEMICOLON.matcher(path).find();
  }

  private static String rawPath(final String url) {
    final int schemeEnd = url.indexOf(SCHEME_SEPARATOR);
    final int pathStart = schemeEnd < 0 ? 0 : url.indexOf('/', schemeEnd + SCHEME_SEPARATOR.length());
    return pathStart < 0 ? null : url.substring(pathStart);
  }

  private static boolean isAmbiguous(final String path) {
    if (ENCODED_SEMICOLON.matcher(path).find()) {
      return true;
    }
    final Matcher parameters = PARAMETER.matcher(path);
    while (parameters.find()) {
      if (AMBIGUOUS_PARAMETER_CHAR.matcher(parameters.group()).find()) {
        return true;
      }
    }
    return false;
  }
}
