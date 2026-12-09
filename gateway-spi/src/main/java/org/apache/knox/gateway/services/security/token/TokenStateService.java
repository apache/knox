/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements. See the NOTICE file distributed with this
 * work for additional information regarding copyright ownership. The ASF
 * licenses this file to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations under
 * the License.
 */
package org.apache.knox.gateway.services.security.token;

import java.util.Collection;

import org.apache.knox.gateway.services.Service;
import org.apache.knox.gateway.services.security.token.impl.JWT;
import org.apache.knox.gateway.services.security.token.impl.JWTToken;


/**
 * Service providing authentication token state management.
 */
public interface TokenStateService extends Service {

  String CONFIG_SERVER_MANAGED = "knox.token.exp.server-managed";

  /**
   * @return The default duration (in milliseconds) for which a token's life will be extended when it is renewed.
   */
  long getDefaultRenewInterval();

  /**
   * @return The default maximum lifetime duration (in milliseconds) of a token.
   */
  long getDefaultMaxLifetimeDuration();

  /**
   * Add state for the specified token.
   *
   * @param token     The token.
   * @param issueTime The time the token was issued.
   */
  void addToken(JWTToken token, long issueTime);

  /**
   * Add state for the specified token.
   *
   * @param tokenId    The token unique identifier.
   * @param issueTime  The time the token was issued.
   * @param expiration The token expiration time.
   */
  void addToken(String tokenId, long issueTime, long expiration);

  /**
   * Add state for the specified token.
   *
   * @param tokenId             The token unique identifier.
   * @param issueTime           The time the token was issued.
   * @param expiration          The token expiration time.
   * @param maxLifetimeDuration The maximum allowed lifetime for the token.
   */
  void addToken(String tokenId, long issueTime, long expiration, long maxLifetimeDuration);

  /**
   * Add state, along with its metadata, for the specified new token.
   * <p>
   * Persistent implementations are expected to store the token and all of its metadata in a single
   * operation, so that the token never exists without its metadata. The default implementation
   * delegates to {@link #addToken(String, long, long, long)} and {@link #addMetadata(String, TokenMetadata)}.
   * <p>
   * Use {@link #addMetadata(String, TokenMetadata)} to update the metadata of an existing token.
   *
   * @param tokenId             The token unique identifier.
   * @param issueTime           The time the token was issued.
   * @param expiration          The token expiration time.
   * @param maxLifetimeDuration The maximum allowed lifetime for the token.
   * @param metadata            The token metadata; may be null if the token has no metadata.
   */
  default void addToken(String tokenId, long issueTime, long expiration, long maxLifetimeDuration, TokenMetadata metadata) {
    addToken(tokenId, issueTime, expiration, maxLifetimeDuration);
    if (metadata != null) {
      addMetadata(tokenId, metadata);
    }
  }

  /**
   * @param tokenId
   *          The token unique identifier.
   * @return The time the token was issued.
   * @throws UnknownTokenException
   *           if token is not found.
   */
  long getTokenIssueTime(String tokenId) throws UnknownTokenException;

  /**
   * Checks if the token is expired.
   *
   * @param token The token.
   * @throws UnknownTokenException Exception if token is not found.
   *
   * @return true, if the token has expired; Otherwise, false.
   */
  boolean isExpired(JWTToken token) throws UnknownTokenException;

  /**
   * Disable any subsequent use of the specified token.
   *
   * @param token The token.
   * @throws UnknownTokenException Exception if token is not found.
   */
  void revokeToken(JWTToken token) throws UnknownTokenException;

  /**
   * Disable any subsequent use of the specified token.
   *
   * @param tokenId The token unique identifier.
   * @throws UnknownTokenException Exception if token is not found.
   */
  void revokeToken(String tokenId) throws UnknownTokenException;

  /**
   * Atomically consume (revoke) the specified token, reporting whether <em>this</em> caller
   * performed the removal. This enforces single-use semantics (e.g. OAuth authorization codes)
   * under concurrent redemption: of N callers racing to consume the same token, exactly one
   * receives {@code true} and all others receive {@code false} because the token was already gone.
   * Unlike {@link #revokeToken(String)}, an absent token is reported as {@code false} rather than
   * raising {@link UnknownTokenException}.
   * <p>
   * The default implementation delegates to {@link #revokeToken(String)} and is only as atomic as
   * that method; implementations backed by a store that can remove-and-report atomically (a
   * concurrent-map removal or a primary-key {@code DELETE}) should override this to provide a true
   * single-winner guarantee.
   *
   * @param tokenId The token unique identifier.
   * @return {@code true} iff this invocation removed a present token; {@code false} if it was
   *         already absent (never existed, or consumed by a concurrent caller).
   */
  default boolean consumeToken(String tokenId) {
    try {
      revokeToken(tokenId);
      return true;
    } catch (UnknownTokenException e) {
      return false;
    }
  }

  /**
   * Extend the lifetime of the specified token by the default amount of time.
   *
   * @param token The token.
   * @throws UnknownTokenException Exception if token is not found.
   *
   * @return The token's updated expiration time in milliseconds.
   */
  long renewToken(JWTToken token) throws UnknownTokenException;

  /**
   * Extend the lifetime of the specified token by the specified amount of time.
   *
   * @param token The token.
   * @param renewInterval The amount of time that should be added to the token's lifetime.
   * @throws UnknownTokenException Exception if token is not found.
   *
   * @return The token's updated expiration time in milliseconds.
   */
  long renewToken(JWTToken token, long renewInterval) throws UnknownTokenException;

  /**
   * Extend the lifetime of the specified token by the default amount of time.
   *
   * @param tokenId The token unique identifier.
   * @throws UnknownTokenException Exception if token is not found.
   *
   * @return The token's updated expiration time in milliseconds.
   */
  long renewToken(String tokenId) throws UnknownTokenException;

  /**
   * Extend the lifetime of the specified token by the specified amount of time.
   *
   * @param tokenId The token unique identifier.
   * @param renewInterval The amount of time that should be added to the token's lifetime.
   * @throws UnknownTokenException Exception if token is not found.
   *
   * @return The token's updated expiration time in milliseconds.
   */
  long renewToken(String tokenId, long renewInterval) throws UnknownTokenException;

  /**
   * Get the token expiration.
   *
   * @param token The token.
   * @throws UnknownTokenException Exception if token is not found.
   *
   * @return The token's expiration time in milliseconds.
   */
  long getTokenExpiration(JWT token) throws UnknownTokenException;

  /**
   * Get the token expiration.
   *
   * @param tokenId The token unique identifier.
   * @throws UnknownTokenException Exception if token is not found.
   *
   * @return The token's expiration time in milliseconds.
   */
  long getTokenExpiration(String tokenId) throws UnknownTokenException;

  /**
   * Get the expiration for the specified token, optionally validating the token prior to accessing its expiration.
   * In some cases, the token has already been validated, and skipping an additional unnecessary validation improves
   * performance.
   *
   * @param tokenId  The token unique identifier.
   * @param validate Flag indicating whether the token needs to be validated.
   * @throws UnknownTokenException Exception if token is not found.
   *
   * @return The token's expiration time in milliseconds.
   */
  long getTokenExpiration(String tokenId, boolean validate) throws UnknownTokenException;

  /**
   * Adds metadata to the token identified by the given ID
   *
   * @param tokenId
   *          The token's unique identifier.
   * @param metadata
   *          The metadata to be added
   */
  void addMetadata(String tokenId, TokenMetadata metadata);

  /**
   *
   * @param tokenId
   *          The token's unique identifier.
   * @return The associated token metadata
   */
  TokenMetadata getTokenMetadata(String tokenId) throws UnknownTokenException;

  /**
   * @return a collection of all the existing (not yet evicted) tokens
   */
  Collection<KnoxToken> getAllTokens();

  /**
   * @param userName The name of the user to get tokens for
   * @return a collection of tokens associated to the given user; it's an empty
   *         collection if there is no associated token found in the underlying
   *         token management backend
   */
  Collection<KnoxToken> getTokens(String userName);

  /**
   * @param createdBy the user name that identified the CREATED_BY metadata (the
   *                  person who created the token for the token's user as 'doAs'
   * @return a collection of tokens associated to the given 'created by' user;
   *         it's an empty collection if there is no associated token found in the
   *         underlying token management backend
   */
  Collection<KnoxToken> getDoAsTokens(String createdBy);

}
