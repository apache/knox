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

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class QueryableConfigFilterTest {

  private static final List<Pattern> DEFAULT_PATTERNS =
      QueryableConfigFilter.compile(GatewayConfig.ADMIN_QUERYABLE_CONFIGS_DEFAULT);

  private static Map<String, String> effective() {
    final Map<String, String> config = new HashMap<>();
    config.put("gateway.ldap.port", "10389");
    config.put("gateway.ldap.interceptor.proxy.url", "ldaps://ldap:636");
    config.put("gateway.ldap.interceptor.proxy.systemPassword", "${ALIAS=bind}");
    config.put("gateway.ldap.ssl.keystore.password.alias", "ks");
    config.put("gateway.group.config.hadoop.security.group.mapping.ldap.bind.password", "pw");
    config.put("gateway.group.config.hadoop.security.group.mapping.ldap.url", "ldaps://ldap:636");
    config.put("gateway.port", "8443");
    config.put("gateway.client.secret", "s");
    return config;
  }

  private static Map<String, String> filter(List<String> requested, List<Pattern> patterns) {
    final Map<String, String> config = effective();
    return QueryableConfigFilter.filter(config.entrySet(), config::get, requested, patterns);
  }

  @Test
  public void testGlobMatching() {
    final List<Pattern> patterns = QueryableConfigFilter.compile(" gateway.ldap.* , gateway.*.url ,gateway.port,");
    assertEquals(3, patterns.size());
    assertTrue(QueryableConfigFilter.isQueryable("gateway.ldap.port", patterns));
    assertTrue(QueryableConfigFilter.isQueryable("gateway.foo.bar.url", patterns));
    assertTrue(QueryableConfigFilter.isQueryable("gateway.port", patterns));
    assertFalse(QueryableConfigFilter.isQueryable("gateway.portx", patterns));
    assertFalse(QueryableConfigFilter.isQueryable("gateway.path", patterns));
    assertFalse(QueryableConfigFilter.isQueryable("", patterns));
    assertFalse(QueryableConfigFilter.isQueryable(null, patterns));
  }

  @Test
  public void testRegexMetacharactersAreLiteral() {
    final List<Pattern> patterns = QueryableConfigFilter.compile("gateway.ldap.port");
    assertTrue(QueryableConfigFilter.isQueryable("gateway.ldap.port", patterns));
    assertFalse(QueryableConfigFilter.isQueryable("gatewayXldapXport", patterns));
  }

  @Test
  public void testEmptyPatterns() {
    assertTrue(QueryableConfigFilter.compile(null).isEmpty());
    assertTrue(QueryableConfigFilter.compile("  ").isEmpty());
    assertTrue(filter(Collections.emptyList(), Collections.emptyList()).isEmpty());
    assertTrue(filter(Collections.singletonList("gateway.port"), Collections.emptyList()).isEmpty());
  }

  @Test
  public void testSecretsAreNeverQueryable() {
    final List<Pattern> all = QueryableConfigFilter.compile("*");
    assertFalse(QueryableConfigFilter.isQueryable("gateway.ldap.interceptor.proxy.systemPassword", all));
    assertFalse(QueryableConfigFilter.isQueryable("gateway.ldap.ssl.keystore.password.alias", all));
    assertFalse(QueryableConfigFilter.isQueryable("gateway.client.SECRET", all));
    assertFalse(QueryableConfigFilter.isQueryable("gateway.tls.key.passphrase.alias", all));
    assertFalse(QueryableConfigFilter.isQueryable("gateway.signing.key.passphrase.alias", all));
    assertFalse(QueryableConfigFilter.isQueryable("gateway.httpclient.key.PassPhrase.alias", all));
    assertFalse(QueryableConfigFilter.isQueryable("gateway.ldap.bind.credential", all));
    assertFalse(QueryableConfigFilter.isQueryable("gateway.ldap.interceptor.x.keystorePass", all));
    assertFalse(QueryableConfigFilter.isQueryable("gateway.ldap.interceptor.x.tokenFile", all));
    assertFalse(QueryableConfigFilter.isQueryable("gateway.ldap.bind.passwd", all));
    assertFalse(QueryableConfigFilter.isQueryable("gateway.ldap.bind.pwd", all));
    assertFalse(QueryableConfigFilter.isQueryable("gateway.ldap.ssl.keystore.path", all));
    assertFalse(QueryableConfigFilter.isQueryable("gateway.group.config.hadoop.security.group.mapping.ldap.ssl.truststore", all));
    assertTrue(QueryableConfigFilter.isQueryable("gateway.port", all));
  }

  @Test
  public void testAllQueryableReturnedWhenNothingRequested() {
    final Map<String, String> expected = new TreeMap<>();
    expected.put("gateway.ldap.port", "10389");
    expected.put("gateway.ldap.interceptor.proxy.url", "ldaps://ldap:636");
    expected.put("gateway.group.config.hadoop.security.group.mapping.ldap.url", "ldaps://ldap:636");
    assertEquals(expected, filter(Collections.emptyList(), DEFAULT_PATTERNS));
    assertEquals(expected, filter(null, DEFAULT_PATTERNS));
  }

  @Test
  public void testRequestedSubset() {
    assertEquals(Collections.singletonMap("gateway.ldap.port", "10389"),
        filter(Collections.singletonList("gateway.ldap.port"), DEFAULT_PATTERNS));
  }

  @Test
  public void testDisallowedRequestedNamesAreDropped() {
    final Map<String, String> result = filter(Arrays.asList("gateway.ldap.port", "gateway.port",
        "gateway.ldap.interceptor.proxy.systemPassword", "gateway.ldap.unset"), DEFAULT_PATTERNS);
    assertEquals(Collections.singletonMap("gateway.ldap.port", "10389"), result);
  }

  @Test
  public void testOnlyDisallowedRequestedReturnsEmpty() {
    assertTrue(filter(Arrays.asList("gateway.port", "gateway.client.secret"), DEFAULT_PATTERNS).isEmpty());
  }
}
