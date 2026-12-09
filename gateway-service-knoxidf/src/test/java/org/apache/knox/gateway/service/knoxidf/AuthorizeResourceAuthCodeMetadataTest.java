/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements. See the NOTICE file distributed with this
 * work for additional information regarding copyright ownership. The ASF
 * licenses this file to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 * <p>
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations under
 * the License.
 */
package org.apache.knox.gateway.service.knoxidf;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.lang.reflect.Field;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import jakarta.servlet.http.HttpServletRequest;

import org.apache.knox.gateway.services.security.token.TokenMetadata;
import org.apache.knox.gateway.services.security.token.TokenMetadataType;
import org.easymock.EasyMock;
import org.junit.Test;

/**
 * Verifies that the auth-code metadata stashed on the request is merged into the metadata of the token
 * being issued, so that the auth code and all of its metadata are stored in one shot (KNOX-2580) rather
 * than with a separate metadata update after the token was stored.
 */
public class AuthorizeResourceAuthCodeMetadataTest {

  @Test
  public void testAuthCodeMetadataIsMergedIntoTokenMetadata() throws Exception {
    final Map<String, String> authCodeMetadata = new HashMap<>();
    authCodeMetadata.put(TokenMetadata.TYPE, TokenMetadataType.AUTH_CODE.name());
    authCodeMetadata.put(TokenMetadata.USER_NAME, "subject");
    authCodeMetadata.put("client_id", "myClient");
    authCodeMetadata.put("redirect_uri", "https://app.example/cb");

    final TokenMetadata tokenMetadata = new TokenMetadata("userName");
    tokenMetadata.setPasscode("passcode");
    createResource(authCodeMetadata).addArbitraryTokenMetadata(tokenMetadata);

    // the auth-code entries win over the defaults set while issuing the token...
    assertEquals(TokenMetadataType.AUTH_CODE.name(), tokenMetadata.getMetadata(TokenMetadata.TYPE));
    assertEquals("subject", tokenMetadata.getUserName());
    assertEquals("myClient", tokenMetadata.getMetadata("client_id"));
    assertEquals("https://app.example/cb", tokenMetadata.getMetadata("redirect_uri"));
    // ...while the rest of the token metadata is kept
    assertEquals("passcode", tokenMetadata.getPasscode());
  }

  @Test
  public void testTokenMetadataIsUnchangedWithoutAuthCodeMetadata() throws Exception {
    final TokenMetadata tokenMetadata = new TokenMetadata("userName");
    final Map<String, String> before = new HashMap<>(tokenMetadata.getMetadataMap());
    createResource(null).addArbitraryTokenMetadata(tokenMetadata);

    assertEquals(before, tokenMetadata.getMetadataMap());
    assertNull(tokenMetadata.getMetadata("client_id"));
  }

  private static AuthorizeResource createResource(Map<String, String> authCodeMetadata) throws Exception {
    final HttpServletRequest request = EasyMock.createNiceMock(HttpServletRequest.class);
    EasyMock.expect(request.getParameterNames()).andReturn(Collections.emptyEnumeration()).anyTimes();
    EasyMock.expect(request.getAttribute(AuthorizeResource.AUTH_CODE_METADATA_ATTR)).andReturn(authCodeMetadata).anyTimes();
    EasyMock.replay(request);

    final AuthorizeResource resource = new AuthorizeResource();
    // both the resource's own and the inherited (KNOXTOKEN) @Context request are read
    setRequest(AuthorizeResource.class, resource, request);
    setRequest(org.apache.knox.gateway.service.knoxtoken.TokenResource.class, resource, request);
    return resource;
  }

  private static void setRequest(Class<?> clazz, AuthorizeResource resource, HttpServletRequest request) throws Exception {
    final Field field = clazz.getDeclaredField("request");
    field.setAccessible(true);
    field.set(resource, request);
  }
}
