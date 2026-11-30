<!--
   Licensed to the Apache Software Foundation (ASF) under one or more
   contributor license agreements.  See the NOTICE file distributed with
   this work for additional information regarding copyright ownership.
   The ASF licenses this file to You under the Apache License, Version 2.0
   (the "License"); you may not use this file except in compliance with
   the License.  You may obtain a copy of the License at

       https://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License.
-->

# Security

This chapter describes the security controls KnoxIDF enforces as an OAuth 2.0 / OIDC provider.
Understanding them is important when hardening a deployment and when reasoning about the trust
boundary between clients, Knox, and any external OIDC Providers.

!!! warning "Always run over TLS"
    OAuth 2.0 and OIDC assume a confidential channel. Every token-bearing endpoint must be
    served over HTTPS in production. The `ssl.enabled=false` option is for local development
    only.

## Token-endpoint client authentication

The token endpoint independently authenticates the client when redeeming an authorization code —
it does not rely on the upstream `JWTProvider` (which authenticates the *request* but does not
verify the OAuth `client_secret`). The check is chosen by what was stored at authorize time:

- **PKCE path** — if the authorization request included a `code_challenge`, the client must
  present a matching `code_verifier`. See [PKCE](#pkce).
- **Client-secret path** — if no `code_challenge` was stored, the client must present a valid
  `client_secret`.

The two paths are mutually exclusive, and there is no path where neither applies.

The `refresh_token` grant requires a `client_secret`, unless the token chain was started by a
public client: one that redeemed its authorization code with PKCE and no `client_secret`. Knox
records how the client authenticated on each refresh token it issues and carries it forward on
rotation, so a public client keeps refreshing without a secret. The record is server-side and is
never taken from the request, so a refresh token of a confidential client (including one that sent
its `client_secret` alongside PKCE) cannot be redeemed without the secret. A refresh token issued
before Knox recorded the method requires the secret. A `client_secret` that is presented is always
verified. Every refresh token is single-use: a refresh consumes the presented token and issues a
new one.

Client-secret verification is **constant-time**. The secret on the wire encodes the token id and
a passcode; Knox recomputes an HMAC (keyed by the `knox.token.hash.key` alias, over the token id,
issue time, and user name as a per-token salt) and compares it to the stored value with a
constant-time comparison. The embedded token id must equal the request `client_id`, binding the
secret to the specific client.

## PKCE

Only the **S256** code-challenge method is accepted. `plain` (and an omitted method, which OAuth
would otherwise default to `plain`) is **rejected** — both at the authorization endpoint (which
refuses to store a non-S256 challenge) and at the token endpoint (which refuses to verify with
any other method). This is enforced as defense in depth at both ends of the flow. The S256
challenge is computed as `BASE64URL(SHA-256(ASCII(code_verifier)))` without padding, per
RFC 7636.

Public clients (no `client_secret`) must use PKCE; this is how a public client proves possession
of the authorization code at redemption time.

## Single-use authorization codes

Authorization codes are single-use. The code is **atomically consumed before any token is
issued**, so of any number of concurrent redemptions of the same code, exactly one succeeds and
the rest receive `invalid_grant`. This closes the check-then-issue replay window.

A code that fails *validation* (bad `redirect_uri`, wrong `client_id`, PKCE/secret failure) is
deliberately **not** consumed — this prevents a denial-of-service in which an attacker replays a
victim's code with bad parameters to burn it before the legitimate client redeems it.

## Redirect-URI validation

Open redirects are prevented both at registration and at authorization time.

**At registration** (`/client/register`):

- The **host** component may not contain a wildcard.
- **HTTPS is required.** Plain `http://` is accepted only for loopback hosts (`localhost`,
  `127.0.0.1`, `::1`), per RFC 8252 for native apps. Extra loopback hostnames can be added with the
  `knoxidf.custom.loopback.hosts` topology parameter (see
  [Configuration](configuration.md#core-knoxidf-service-parameters)); the built-in three are always included.
- A wildcard `*` is permitted only at the **end of the path**, never in the host, query, or
  fragment.

**At authorization** (`/authorize`):

- Non-wildcard URIs are matched by exact string equality.
- Wildcard URIs are matched by first comparing the **origin** (scheme + host + port) so that a
  registered `https://good.example*` cannot match `https://good.example.evil.com`. Only then is
  the path prefix compared, after both paths are `URI.normalize()`d — collapsing traversal
  segments (e.g. `/callback/../admin`) so a raw prefix match cannot be tricked into escaping the
  registered prefix.

## Consent

For the Authorization Code flow, KnoxIDF presents a [consent page](endpoints.md#consent-page)
where the user approves the scopes a client is requesting. Consent is **one-time per (user,
client, scopes)**: once granted, subsequent authorization requests for the same scopes proceed
without re-prompting.

Whether consent can be skipped is a **server-side deployment decision**, governed by the
topology parameter `knoxidf.auto.consent.enabled`. It is read from the topology configuration at
startup and is **never** read from the incoming HTTP request — a client cannot bypass the consent
screen by sending an `auto_consent=true` parameter.

Accepting consent is a **POST** and is **bound to the initiating subject**. Because acceptance
persists a consent record and issues an authorization code, it must not be reachable by passive
`GET` navigation, so the accept/deny endpoints are POST-only and the consent form posts directly
to them. In addition, `consentAccepted` verifies that the currently authenticated user is the same
subject that started the authorization request; a consent-URL replayed by a different authenticated
user is rejected with `403`. Without this binding, a leaked consent URL could otherwise record one
user's consent while routing an authorization code minted for a different user to the client's
`redirect_uri`.

Consent records are stored as metadata on the client's token record, under a fixed-width key
derived as `"consent_"` + the first 20 hex characters of `SHA-256(subject)` (28 characters
total). Hashing the subject keeps the key within the storage column width regardless of how long
the username or federated UUID subject is, and the read and write paths derive the key
identically so they always agree.

## Dynamic client registration

Dynamic client registration is a deliberately supported deployment mode, but it is **not open by
default**. The endpoint refuses anonymous callers unless the topology explicitly sets:

```xml
<param>
    <name>knoxidf.client.registration.anonymous.allowed</name>
    <value>true</value>
</param>
```

The default is **`false`** (secure by default). When open registration is enabled, the
token-endpoint client authentication described above is what still prevents a
registered-but-unauthenticated client from redeeming another client's authorization code.

A caller that is itself a registered client (its subject is a client id, as with a
`client_credentials` token, or one exchanged from it) is also refused. Each client it registered
would be owned by the client rather than a user, so it would get its own
`knoxidf.knox.token.limit.per.user` and could register more, and revoking the first client would
leave them working. To allow it anyway, set:

```xml
<param>
    <name>knoxidf.client.registration.client.callers.denied</name>
    <value>false</value>
</param>
```

The check uses the effective principal, after identity-assertion mapping. A client that has
been revoked or deleted no longer has a token record, so a token it obtained earlier passes the
check until that token expires.

A caller whose token carries an RFC 8693 actor chain (an `act` claim, added by a token exchange
with delegated auth enabled) is refused too: a delegated token lets its actor act for the user at
one audience, not create a client the user owns. The same caller is refused at the other `/client`
token endpoints (`getUserTokens`, `revoke`, `revokeTokens`, `enable`, `enableTokens`, `disable`,
`disableTokens`), which would otherwise let it list, revoke, re-enable or disable the user's tokens
and clients. To allow it anyway, set:

```xml
<param>
    <name>knoxidf.client.registration.delegated.callers.denied</name>
    <value>false</value>
</param>
```

Only the actor chain is checked. A token minted for an impersonated user without delegated auth
carries no `act` claim, and a token presented as a passcode carries no actor chain, so neither is
refused.

### Refusing laundered login tokens by provenance

The checks above refuse a caller that *is* a client or carries an `act` claim. They do not, on
their own, stop a different laundering path: a user's login token (issued by an SSO/login issuer)
run through a **same-subject** RFC 8693 exchange. That exchange normalizes the output's issuer and
audience to the exchange topology's own values and carries no `act` claim, so its output looks like
a natively-issued service token and would pass every check above.

A provenance claim closes this path, off by default. Enable stamping on every exchange topology that
accepts the login issuer's tokens, so an exchange records the subject's origin issuer in the minted
token as the sticky `knox_token_provenance` claim:

```xml
<param>
    <name>token.exchange.provenance.claim.enabled</name>
    <value>true</value>
</param>
```

This `JWTProvider` parameter overrides the gateway-wide default
`gateway.knox.token.exchange.provenance.claim.enabled` in `gateway-site.xml` (itself `false`), so
stamping can be turned on for every exchange topology at once and turned off where it is not wanted.

Then list the login issuer under `knoxidf.client.registration.denied.provenance.issuers` on the
registration topology:

```xml
<param>
    <name>knoxidf.client.registration.denied.provenance.issuers</name>
    <value>https://knox/gateway/knox-knoxidf-auth-sso/knoxidf</value>
</param>
```

A caller whose token carries a listed provenance cannot register a client, nor use the other
`/client` token endpoints (`getUserTokens`, `revoke`, `revokeTokens`, `enable`, `enableTokens`,
`disable`, `disableTokens`) to list, revoke, re-enable or disable the user's tokens and clients.

The provenance claim is single-valued and sticky. Once stamped, it is carried forward verbatim by
every later exchange (whether or not that topology enables stamping) and by a `KNOXTOKEN` mint
authenticated with the provenanced token, so for a token that already carries it, neither a second
exchange nor a re-mint can launder the origin away. The flag only gates stamping a *new* value from
a token's `iss`. A natively-issued service token carries no provenance claim, so it is unaffected.
The actor identity in a delegated exchange is carried separately by the `act` claim, not by
provenance.

The deny-list governs **derived** tokens, those whose provenance names the listed issuer. It never
refuses a token that carries no provenance claim, even when that token's own `iss` is listed. Which
issuers may call the registration topology **directly** is set by its `JWTProvider`'s
`jwt.expected.issuer`; to refuse an issuer's tokens outright, leave it out of that list.

Limits:

- A token minted outside an exchange gets no new provenance. A `KNOXTOKEN` mint by a user
  authenticated with an SSO cookie, or with a bearer JWT that carries no provenance, issues a token
  whose `iss` is the minting topology's issuer and which carries no provenance claim. Keep that
  issuer out of the registration topology's `jwt.expected.issuer`, so the minted token cannot
  register directly. Once exchanged at a stamping topology its provenance is the minting
  topology's issuer, so list that issuer in the deny-list too if such tokens must not register a
  client.
- Provenance lives only in the JWT. Credentials that authenticate by token id (passcodes, API keys,
  client secrets) are resolved from the token state store and do not carry it, even when the token
  they stand for does. List in the deny-list the issuer of every topology that mints tokens for
  callers authenticated with such credentials. A topology with unmanaged tokens
  (`knox.token.exp.server-managed=false`) issues no passcode, so keeping a stamping exchange
  topology's tokens unmanaged means its output never yields one.
- The claim on a subject token is trusted as presented. An issuer the exchange topology trusts can
  set it itself, and a value it sets is carried forward in place of its own `iss`. Do not rely on
  denying an issuer that can mint arbitrary claims.

### Registerable-scope whitelist

A client cannot self-assign an arbitrary scope at registration. The server bounds the scopes a
client may put in its `allowed_scopes` by a whitelist, so a client cannot register (and then mint
tokens carrying) a privileged scope name — e.g. `admin` — that a downstream service might trust.

- The whitelist is configured with the topology parameter `knoxidf.registration.allowed.scopes`
  (comma-separated). An explicit value is **authoritative**: it *replaces* the default rather than
  extending it, so a narrower operator policy is honored exactly as written.
- When the parameter is **unset or blank**, the whitelist defaults to the **OIDC-standard scope
  set** (`openid`, `profile`, `email`, `address`, `phone`, `offline_access`). This matches the
  baseline registerable set of well-known OPs, so no standards-compliant client is rejected out of
  the box, while a non-standard scope must be explicitly allowed.
- `openid` is **always** registerable regardless of the configured list (it is required in every
  client's `allowed_scopes`).
- A registration request naming any scope outside the whitelist is rejected with
  `invalid_scope`. A request that omits `allowed_scopes` receives the built-in defaults
  **intersected with** the whitelist, so the default grant can never exceed operator policy.

## Federated id_token validation

When Knox brokers login to an external OIDC Provider, the OP's `id_token` is **fully validated
before any claim is trusted** — it is never decoded and trusted as-is. Validation fails closed at
each stage:

1. **Signature + `exp`/`nbf`** — verified against the OP's JWKS (fetched from the configured
   `jwks.endpoint`) using the configured signature algorithm (default `RS256`).
2. **Issuer** — must equal the statically configured `federated.op.<name>.issuer`, not a value
   read from the token itself.
3. **Audience** — must contain the configured `federated.op.<name>.clientId` (Knox's client id
   at the OP).
4. **Subject** — `sub` must be present and non-blank.
5. **Nonce** — the token's `nonce` must equal the nonce Knox generated for that login session,
   binding the token to the specific authorization request.

If the OP configuration is missing its `jwks.endpoint`, `issuer`, or `clientId`, validation is
refused outright — no OP token can be accepted.

See [Federation](federation.md) for the full broker flow.

## Trusted issuer registry

The set of external issuers Knox will accept `id_token`s from is administered through the
[Trusted OIDC Issuers admin API](endpoints.md#trusted-oidc-issuers-admin) (`KNOXIDF_ADMIN`
role), which should be exposed only on an administrator-restricted topology. Registered issuer
URLs must be HTTPS, and there is a configurable upper bound on the number of trusted issuers.

During token exchange, the JWKS URI resolved from a trusted issuer's discovery document is also
required to be HTTPS — a non-HTTPS `jwks_uri` is rejected and the exchange fails with `401`, so a
tampered discovery document cannot point key resolution at an attacker-controlled plaintext
endpoint. This check can be relaxed for development with
`knox.token.exchange.dynamic.jwks.allow.http=true` on the token-exchange `JWTProvider` (see the
[Configuration Reference](configuration.md#provider-related-properties-sample-topologies)).

### Trusting self-signed issuer CAs

Kubernetes apiservers typically serve their discovery document and JWKS with a certificate from a
cluster-private, self-signed CA, and every cluster has its own. Rather than importing each CA into
the gateway truststore — which widens trust for every TLS client in Knox (LDAP, backend services)
and needs a restart on every rotation — register the issuer with a
[per-issuer CA bundle](endpoints.md#per-issuer-ca-bundle-jwksca) (`jwksCa`):

- **Pinned trust.** The issuer's discovery and JWKS connections trust only its `jwksCa`; the
  gateway truststore is not consulted for that issuer, and the bundle is not trusted by any other
  connection. Hostname verification still applies, so the endpoint certificate must name the
  issuer host.
- **Fail closed.** If a configured bundle cannot be loaded, the issuer's tokens are rejected; Knox
  does not fall back to the gateway truststore.
- **Secret references.** With `secret:[<namespace>/]<name>#<key>` (namespace defaults to `knox`),
  Knox reads the Secret through the Kubernetes API using its own ServiceAccount. Grant that
  ServiceAccount `get` on `secrets` in each referenced namespace, and only there. The Secret is
  read lazily, re-read after `gateway.trusted.oidc.issuer.ca.secret.max.age.secs`, after a TLS
  certificate failure (rate-limited to once per 30 seconds per issuer) and on `refresh-jwks`, so
  a CA rotated in the Secret applies without a restart. To roll a CA without a failed fetch,
  publish a bundle holding both the old and the new CA first, then drop the old one.
- **Shared roots.** If all clusters' apiserver certificates chain to one common root, the same
  bundle (or Secret) can be used for every issuer, or that root can be kept in the gateway
  truststore with `jwksCa` left unset.
- **Signing-key rotation** needs no configuration change: a token with an unknown `kid` makes Knox
  fetch the issuer's JWKS again (rate-limited), using the same CA bundle.
- **High availability.** Registry changes (including a re-registration with a new inline bundle)
  are applied immediately on the instance that served the admin request; other instances pick
  them up when they restart. A CA rotated inside a referenced Secret is picked up by every
  instance on its own, so Secret references are the better choice for multi-instance deployments.

## Delegation authorization

[Token exchange with delegation](token_exchange.md) lets one identity obtain a token that acts on
behalf of another, so it is governed by a chain of fail-safe controls. The full model is on the
[Token Exchange & Delegation](token_exchange.md) page; the security-relevant guarantees are:

- **Everything is off until explicitly enabled.** `delegation.server.enabled`,
  `delegation.requested.subject.enabled`, and the requested-audience switches all default to
  `false`. A topology that has not opted in performs no delegated exchange, and a same-subject
  exchange silently drops any requested audience rather than honoring it.
- **Delegation is default-denied and policy-gated.** Even with delegation enabled, an actor may act
  for another subject only when an operator-authored [delegation policy](token_exchange.md#delegation-policies)
  for that actor's `(actorAuthority, actorId)` authorizes it — via an explicit user allow-list or an
  LDAP-group allow-list. Headless (`requested_subject`) exchange additionally requires the policy's
  `allowHeadlessExchange`.
- **Denials leak nothing.** Whatever the reason a policy rejects an exchange
  (`actor_not_registered`, `headless_not_allowed`, `subject_not_allowed`, …), the caller receives
  the single generic response `400 invalid_request` "The token exchange request is rejected by
  policy". The specific reason is recorded only in the [audit log](operations.md#auditing), so the
  endpoint cannot be used to probe who may act for whom.
- **Requested audiences are authorized, not trusted.** A same-subject exchange may only convey an
  audience already present in the subject token's own `aud`; a mismatch is rejected with
  `400 invalid_target`. For delegated exchanges, `delegation.enforce.requested.audience.required`
  and `.max.one` further constrain how many audiences a caller may request.
- **Group evaluation fails closed on infrastructure loss.** A `canActForGroups` rule needs Knox's
  LDAP service to resolve the subject's membership. If LDAP is disabled or unreachable, the exchange
  fails with `500 server_error` — it is never treated as an implicit allow. Deploy LDAP wherever
  group-based policies are used.
- **The actor chain is bounded.** `delegation.max.actor.chain.depth` (default `3`) caps how deeply
  on-behalf-of exchanges may be nested; the cap cannot be disabled by misconfiguration.

The delegation-policy admin API carries the `KNOXIDF_ADMIN` role and must be exposed only on an
administrator-restricted topology, exactly like the [trusted issuer registry](#trusted-issuer-registry).

## Secret handling

- **Federated OP client secrets** can be resolved from Knox's `AliasService` rather than being
  written in plaintext in the topology. Set `federated.op.<name>.clientSecret.alias` to an alias
  name; it takes precedence over the plaintext `clientSecret` parameter. If an alias is
  configured but cannot be resolved, resolution **fails closed** — the request to the OP is not
  made, rather than silently falling back to a plaintext value.
- **Federated access tokens are never persisted.** Only the federated *identity* (ID-token–derived
  data) is stored; the OP's access token is discarded immediately after the token exchange.
  Persisting an OP bearer token in plaintext token metadata would be a secret-at-rest exposure.

## Subject derivation

For federated users, the Knox `sub` is a deterministic **UUIDv5** over a fixed namespace UUID
(`6ba7b811-9dad-11d1-80b4-00c04fd430c8`, the RFC 4122 "URL" namespace) with the name
`issuer + "|" + subject`. The same upstream user therefore always maps to the same Knox subject
across logins and gateway restarts.

!!! danger "Do not change the subject namespace"
    Because the `sub` is derived from a fixed namespace UUID, changing that namespace would
    rewrite the subject of **every** previously persisted federated user. The namespace is an
    immutable part of the deployment's identity contract.

## What is (and isn't) stored at rest

KnoxIDF persists **only ID-token–derived federated identity data** — the core identity mapping
(Knox subject, provider, external subject, external issuer) and a filtered set of profile
attributes (`preferred_username`, `email`, `email_verified`, `given_name`, `family_name`,
`name`, `locale`). It does **not** store access tokens, refresh tokens, or OP client secrets.
This keeps the persisted footprint to what is needed for traceability and attribute reuse.
