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

# Configuration Reference

KnoxIDF is configured through two layers:

- **Topology `KNOXIDF` service parameters** — per-deployment behavior (token TTLs, consent,
  federation, user attributes). These live inside the `<service><role>KNOXIDF</role>…</service>`
  element of a topology file.
- **`gateway-site.xml` properties** — gateway-wide concerns shared with the rest of Knox (signing
  keys, persistence/database, trusted-issuer cache tuning).

This chapter lists every parameter, its default, and its effect.

## How KNOXIDF service parameters are read

### The `knoxidf.` → `knox.token.` prefix passthrough

KnoxIDF reuses Knox's existing server-managed token machinery. Any `KNOXIDF` service parameter
written with the **`knoxidf.` prefix** has that prefix stripped and the remainder passed through
to the underlying token configuration. So the topology parameter:

```xml
<param>
    <name>knoxidf.knox.token.ttl</name>
    <value>86400000</value>
</param>
```

is delivered to the token layer as `knox.token.ttl`. This lets you set any
[KnoxToken](../config_knox_token.md) parameter on the KnoxIDF service by prefixing it with
`knoxidf.`.

!!! note "Access-token TTL is managed by Knox"
    By default KnoxIDF issues **server-managed** tokens: the access-token lifetime is governed by the token
    layer (`knoxidf.knox.token.ttl`) and, on the token-exchange topology, by the `JWTProvider`'s
    `knox.token.exp.server-managed=true`. Clients cannot request an arbitrary lifetime. See
    [Unmanaged tokens](#unmanaged-tokens) to turn server management off.

## Core `KNOXIDF` service parameters

| Parameter | Default | Description |
|-----------|---------|-------------|
| `knoxidf.knox.token.ttl` | (token-layer default) | Access-token lifetime in **milliseconds** (passthrough to `knox.token.ttl`). |
| `knoxidf.knox.token.limit.per.user` | (token-layer default) | Max concurrent server-managed tokens per user; `-1` = unlimited (passthrough to `knox.token.limit.per.user`). |
| `knoxidf.knox.token.limit.per.user.by.type.enabled` | `true` | When `true`, only JWTs, authorization codes and refresh tokens count towards the per-user limit and the user's client credentials and API keys are ignored; when `false`, all of the user's tokens count (passthrough to `knox.token.limit.per.user.by.type.enabled`). |
| `knoxidf.knox.token.exp.server-managed` | `true` | When `false`, the token endpoint issues [unmanaged tokens](#unmanaged-tokens): they are not stored in token state and cannot be revoked. Do not use it with the `authorization_code` or `refresh_token` grants, or the authorize and registration endpoints, which need stored state (passthrough to `knox.token.exp.server-managed`). |
| `refresh.token.ttl` | `86400000` (24 h) | Refresh-token lifetime in milliseconds. Refresh tokens are issued only when the `offline_access` scope is granted, and are rotated on each use. |
| `knoxidf.token.user.params.enabled` | `true` | When `false`, the token endpoint does not add [user parameters](#ldap-user-parameter-provider) to access tokens, so issuing a token never contacts LDAP. UserInfo still returns them. |
| `knoxidf.auto.consent.enabled` | `false` | When `true`, the [consent screen](security.md#consent) is skipped. This is a **server-side** decision and is never read from a client request parameter. |
| `knoxidf.client.registration.anonymous.allowed` | `false` | When `true`, [dynamic client registration](security.md#dynamic-client-registration) accepts anonymous callers. Secure by default. |
| `knoxidf.client.registration.client.callers.denied` | `true` | When `true`, [dynamic client registration](security.md#dynamic-client-registration) rejects a caller that is itself a registered client. Secure by default. |
| `knoxidf.client.registration.delegated.callers.denied` | `true` | When `true`, [dynamic client registration](security.md#dynamic-client-registration) and the `/client` token listing, revoke, enable and disable endpoints reject a caller whose token carries an RFC 8693 actor chain (`act` claim). Secure by default. |
| `knoxidf.client.registration.denied.provenance.issuers` | *(empty)* | Comma-separated list of origin issuers whose laundered tokens may not register a client nor use the other `/client` token endpoints. [Dynamic client registration](security.md#dynamic-client-registration) rejects a caller whose `knox_token_provenance` claim (stamped by an upstream exchange with `token.exchange.provenance.claim.enabled`, then carried forward) is in this list. A token without the claim is never refused, whatever its `iss`; use `jwt.expected.issuer` to refuse an issuer outright. Empty (the default) => no provenance is denied. |
| `knoxidf.registration.allowed.scopes` | OIDC-standard set | Comma-separated server-side whitelist of scopes a client may put in its `allowed_scopes` at [registration](security.md#registerable-scope-whitelist). An explicit value is **authoritative** (replaces the default). `openid` is always registerable. Blank/unset ⇒ `openid,profile,email,address,phone,offline_access`. |
| `knoxidf.custom.loopback.hosts` | (none) | Comma-separated **additional** hostnames treated as loopback when validating a registered `redirect_uri`, permitting plain `http://` for those hosts (per RFC 8252). These are added to — they do not replace — the built-in `localhost`, `127.0.0.1`, and `::1`. |
| `token.exchange.topology.name` | (none) | Name of the token-exchange topology (fronted by `JWTProvider`) to which the `token_endpoint` and `userinfo_endpoint` are redirected in discovery. See the [two-topology model](getting_started.md#3-deploy-the-knoxidf-topologies). |
| `authorization.topology.name` | (none) | Name of the topology on which discovery advertises the `authorization_endpoint`, e.g. an SSO-fronted topology when discovery is served from another one. Unset ⇒ the current topology. |
| `client.registration.topology.name` | (none) | Name of the topology on which discovery advertises the `registration_endpoint`, e.g. one fronted by `JWTProvider` so clients register with a bearer token instead of an SSO login. Unset ⇒ the current topology. |
| `federated.op.names` | (none) | Comma-separated list of federated OP logical names to enable. See [Federated OP parameters](#federated-op-parameters). |

!!! warning "Secure-by-default flags"
    Both `knoxidf.auto.consent.enabled` and `knoxidf.client.registration.anonymous.allowed`
    default to **`false`**. The sample topologies set them to `true` only to keep experimentation
    frictionless — review them before any non-development deployment.

### Unmanaged tokens

Every token the token endpoint issues is stored in token state by default, so it can be listed,
disabled and revoked, at the cost of database writes on each request. For grants whose tokens are
never revoked or looked up, such as short-lived [token exchange](token_exchange.md) tokens, set:

```xml
<param>
    <name>knoxidf.knox.token.exp.server-managed</name>
    <value>false</value>
</param>
```

The token endpoint then issues tokens with `managed.token=false` and does not store them, so they
are checked by signature and expiry only and cannot be revoked. The gateway logs that server
management of token state is disabled for the topology.

Do not use anything that reads stored state on that topology: the `authorization_code` and
`refresh_token` grants, and the authorize and registration endpoints, which keep client
registrations, consent and authorization codes in token state. They are not supported with token
state disabled, and requests to them fail with a server error rather than an OAuth error. Set it
only on a topology that serves token exchange alone, such as the
[token-exchange topology](getting_started.md#3-deploy-the-knoxidf-topologies). Discovery advertises
that topology's `token_endpoint` (see `token.exchange.topology.name`), so codes issued elsewhere
cannot be redeemed either: the setting turns off the authorization code flow for every client that
uses this discovery document.

!!! warning "Verifiers must not require token state"
    A `JWTProvider` with `knox.token.exp.server-managed=true` rejects a token it has no state record
    for with `401`. Topologies that accept unmanaged tokens must leave it unset or `false`.

Combine the setting with [`jwt.allowed.grant.types`](../config_jwt_allowed_grant_types.md) limited to
`urn:ietf:params:oauth:grant-type:token-exchange`, so the other grants are rejected with
`400 unsupported_grant_type` and the discovery documents stop advertising them.

## Federated OP parameters

Each name listed in `federated.op.names` is configured with a block of
`federated.op.<name>.<suffix>` parameters. See [Federation](federation.md) for the full flow and a
complete example.

| Suffix | Required | Default | Description |
|--------|----------|---------|-------------|
| `enabled` | — | `false` | Activates this OP. Only enabled OPs are offered on the login page. |
| `issuer` | **Yes** | — | Expected `iss` of the OP's id_token. Validated exactly — must match the OP's issuer. |
| `jwks.endpoint` | **Yes** | — | OP JWKS URL used to verify the id_token signature. |
| `clientId` | Yes | — | Knox's client id at the OP; must appear in the id_token `aud`. |
| `clientSecret` | Conditional | — | Knox's client secret at the OP (plaintext). Prefer `clientSecret.alias`. |
| `clientSecret.alias` | Conditional | — | Alias name resolved via `AliasService`. **Takes precedence** over `clientSecret` and **fails closed** if unresolvable. See [Security → Secret handling](security.md#secret-handling). |
| `authorize.endpoint` | Yes | — | OP authorization endpoint Knox redirects the user to. |
| `token.endpoint` | Yes | — | OP token endpoint for the back-channel code exchange. |
| `userinfo.endpoint` | No | — | OP UserInfo endpoint. |
| `discovery.endpoint` | No | — | OP discovery document URL (alternative to listing endpoints individually). |
| `authorize.callback` | Yes | — | The Knox callback URL registered at the OP (`…/knoxidf/api/v1/authorize/callback`). |
| `signature.algorithm` | No | `RS256` | Expected id_token signing algorithm. |

## User parameters and claims

KnoxIDF can enrich issued tokens with additional claims — statically configured claims and, for
local users, attributes resolved from a **user-parameter provider**.

### Hard-coded claim mappings

| Parameter | Default | Description |
|-----------|---------|-------------|
| `knox.token.hardcoded.claim.mappings` | (none) | `;`-separated list of `key=value` pairs added as claims to every issued token. |

### LDAP user-parameter provider

If `user.params.provider.ldap.url` is set, KnoxIDF looks up the authenticated user in LDAP and adds
the resolved attributes to the token (and to the UserInfo response). If it is **absent**, an
`EmptyUserParamsProvider` is used and no LDAP lookup occurs. To read the user from the Knox embedded
LDAP server, [use the Knox LDAP service](#using-the-knox-ldap-service) instead of an LDAP URL.

The token endpoint (`authorization_code` and `refresh_token` grants) and UserInfo each do their own
lookup. Set `knoxidf.token.user.params.enabled=false` to skip the lookup on the token endpoint when
clients read these claims from UserInfo.

A failed lookup (e.g. LDAP unreachable) is handled differently by the two endpoints:

* The token endpoint logs a warning and issues the token **without** the user-parameter claims; the
  grant's audit entry records `user_params=unavailable`. Services that authorize on a claim such as
  `roles` in the access token see a token without it until the token expires.
* UserInfo answers `503` with `temporarily_unavailable`; the audit entry records
  `reason=user_params_unavailable`.

Configuration problems that do not depend on the request (a missing or unresolvable
`systemPasswordAlias`, a search filter without `{0}`) are also logged as errors when the KnoxIDF
service starts.

| Parameter | Default | Description |
|-----------|---------|-------------|
| `user.params.provider.ldap.use.ldap.service` | `false` | When `true`, the user is read through the [Knox LDAP service](#using-the-knox-ldap-service) and every other parameter in this table is ignored. Requires `gateway.ldap.enabled=true`; otherwise a warning is logged and the parameters below apply. |
| `user.params.provider.ldap.url` | (none) | LDAP(S) URL. Its presence selects the LDAP provider; absence selects the no-op provider. |
| `user.params.provider.ldap.baseDn` | `dc=hadoop,dc=apache,dc=org` | Base DN. |
| `user.params.provider.ldap.groupSearchBase` | `ou=groups,<baseDn>` | Groups (roles) are looked up directly under this DN. The default matches where the Knox embedded LDAP server's roles-lookup interceptor publishes roles. |
| `user.params.provider.ldap.groupSearchFilter` | `(&(objectClass=groupOfNames)(member={0}))` | Filter for the one-level group search under `groupSearchBase`, used when `memberOf` yields no roles; `{0}` is replaced with the (escaped) user DN. Must contain `{0}`, otherwise the lookup fails: a filter that does not name the user matches every group and would give every user every role. |
| `user.params.provider.ldap.userSearchBase` | (none) | If set, the user is found with a subtree search under this DN using `userSearchFilter`, instead of reading the `userDnTemplate` DN directly. Required for directories that cannot read a user entry by DN, such as the Knox embedded LDAP server proxying a backend. |
| `user.params.provider.ldap.userSearchFilter` | `(uid={0})` | Filter for the `userSearchBase` search; `{0}` is replaced with the (escaped) username. Must contain `{0}` when `userSearchBase` is set, otherwise the lookup fails. Ignored without `userSearchBase`. |
| `user.params.provider.ldap.userDnTemplate` | `uid=%s,ou=people,dc=hadoop,dc=apache,dc=org` | DN template; `%s` is replaced with the (escaped) username. Used only when `userSearchBase` is not set. |
| `user.params.provider.ldap.systemUser` | `uid=admin,ou=people,dc=hadoop,dc=apache,dc=org` | Bind DN for attribute lookups. |
| `user.params.provider.ldap.systemPasswordAlias` | (none) | **Required** name of the gateway alias holding the system-user password. There is no default alias and no plaintext fallback — if the parameter is not set or the alias is absent or unresolvable, the lookup fails with an `IllegalStateException` (fail-closed). |

The `roles` claim is taken from the user's `memberOf` attribute when the directory returns it: each
group DN directly under `groupSearchBase` contributes its `cn`. Otherwise KnoxIDF searches directly
under `groupSearchBase` with `groupSearchFilter` (by default, the `groupOfNames` entries whose `member`
is the user's DN), and each matching group contributes its `cn`.

For example, to read users and their roles from the Knox embedded LDAP server (with the
roles-lookup interceptor enabled), bind as its configured bind user:

```xml
<param><name>user.params.provider.ldap.url</name><value>ldap://localhost:10389</value></param>
<param><name>user.params.provider.ldap.baseDn</name><value>dc=proxy,dc=com</value></param>
<param><name>user.params.provider.ldap.userSearchBase</name><value>ou=people,dc=proxy,dc=com</value></param>
<param><name>user.params.provider.ldap.systemUser</name><value>uid=proxy-user,ou=people,dc=proxy,dc=com</value></param>
<param><name>user.params.provider.ldap.systemPasswordAlias</name><value>gateway_ldap_bind_password</value></param>
```

#### Using the Knox LDAP service

When the gateway runs the [Knox LDAP service](../service_ldap_server.md) (`gateway.ldap.enabled=true`
in `gateway-site.xml`), KnoxIDF can read users through it in-process, the same way the
`HadoopGroupProvider` does with `use.ldap.service`:

```xml
<param><name>user.params.provider.ldap.use.ldap.service</name><value>true</value></param>
```

This takes precedence over `user.params.provider.ldap.url`. No LDAP URL, bind user or password
alias is needed. The search runs below the service's `gateway.ldap.base.dn` for `(uid=<username>)`,
through the service's interceptors and backends, so it always follows the configured backend. The
claims are mapped from the same attributes (`cn`, `sn`, `givenName`, `mail`).

The `roles` claim holds every group the Knox LDAP service resolves for the user, which is the set
the `HadoopGroupProvider` sees with `use.ldap.service`. With the
[roles-lookup interceptor](../service_ldap_server.md#roles-lookup-interceptor-roleslookup) these are
the user's roles. Unlike the LDAP URL provider, the groups are not restricted to those directly
under `groupSearchBase`.

If the Knox LDAP service is not enabled, KnoxIDF logs a warning when the service starts and falls back to
`user.params.provider.ldap.url`, or to no user parameters if no URL is set. As with the LDAP URL
provider, `knoxidf.token.user.params.enabled=false` skips the lookup on the token endpoint, and a
failed lookup is handled as described above.

## Token exchange and delegation

[Token exchange and delegation](token_exchange.md) is configured across three places: provider
parameters on the `JWTProvider` fronting the token-exchange topology, a service parameter on
`KNOXTOKEN`, and the `KNOXIDF_ADMIN` delegation-policy resource. All of the switches are **off by
default** (fail-safe).

### `JWTProvider` provider parameters (token-exchange topology)

Set inside the `<provider><role>federation</role><name>JWTProvider</name>…</provider>` element of
the token-exchange topology.

| Parameter | Default | Description |
|-----------|---------|-------------|
| `delegation.server.enabled` | `false` | Master switch for delegated (on-behalf-of and headless) exchange. While `false`, any delegated exchange is rejected with `invalid_request` before any policy lookup. |
| `delegation.requested.subject.enabled` | `false` | Whether the `requested_subject` parameter is read, enabling **headless** delegation. Has no effect unless `delegation.server.enabled=true`. |
| `delegation.enforce.requested.audience.required` | `false` | For a delegated exchange, require at least one distinct requested `resource`/`audience`, else `invalid_request`. |
| `delegation.enforce.requested.audience.max.one` | `false` | For a delegated exchange, allow at most one distinct combined requested `resource`/`audience`, else `invalid_request`. Combine with the previous flag for an "exactly one audience" rule. |
| `token.exchange.same.subject.requested.audience.enabled` | `false` | For a **same-subject** exchange, whether a requested audience is honored. When `false`, requested audiences are silently dropped; when `true`, each is validated against the subject token's own `aud` (else `400 invalid_target`). |
| `token.exchange.provenance.claim.enabled` | `false` | When `true`, an exchange of a subject token without a `knox_token_provenance` claim stamps its issuer into the minted token as that sticky, single-valued claim. A claim already present is carried forward verbatim regardless of this flag. A downstream sink (e.g. client registration) can then refuse a token whose provenance is a login issuer. When unset, the gateway-site `gateway.knox.token.exchange.provenance.claim.enabled` applies. Secure, off by default. |

### `KNOXTOKEN` service parameter

| Parameter | Default | Description |
|-----------|---------|-------------|
| `delegation.max.actor.chain.depth` | `3` | Maximum depth of the `act` (actor) chain the KNOXTOKEN service will mint. Exceeding it rejects the exchange with `invalid_request`. A non-numeric or non-positive value is ignored and `3` applies — the cap is never disabled. Only active with `knox.token.enable.delegated.auth`. |

## Gateway-site properties

These are set in `$KNOX_HOME/conf/gateway-site.xml` and shared with the rest of Knox.

### Signing keys

| Property | Default | Description |
|----------|---------|-------------|
| `gateway.signing.key.alias` | `gateway-identity` | Alias of the primary key used to sign KnoxIDF-issued JWTs. |
| `gateway.signing.key.aliases.additional` | `none` | Comma-separated additional signing-key aliases to **also publish** on the JWKS endpoint. This is the mechanism behind zero-downtime [signing-key rotation](operations.md#signing-key-rotation). `none` means no additional keys. |
| `gateway.signing.keystore.name` | (gateway identity keystore) | Keystore holding the signing key(s). |
| `gateway.signing.keystore.type` | (gateway default) | Keystore type (e.g. `JKS`, `PKCS12`). |
| `gateway.signing.keystore.password.alias` | (gateway default) | Alias of the keystore password. |
| `gateway.signing.key.passphrase.alias` | `signing.key.passphrase` | Alias of the passphrase protecting the signing key itself. Consulted only when a dedicated `gateway.signing.keystore.name` is set; when no separate signing keystore is configured, the gateway identity key's passphrase alias is used instead. |

### Persistence and database

KnoxIDF's [federated-identity store](operations.md#federated-identity-persistence) and the trusted-issuer
registry share Knox's database configuration. With no external database configured, KnoxIDF
self-provisions an **embedded H2** database (the same physical store used by token state), so no
setup is required to get started. H2 lives in its own folder under the gateway security directory
(`h2db/`), separate from the legacy Derby folder.

| Property | Default | Description |
|----------|---------|-------------|
| `gateway.database.type` | `none` | External database backend used **when a KnoxIDF store is explicitly set to its JDBC implementation** (see [Operations → Backend selection](operations.md#backend-selection)): `postgresql`, `mysql`, `oracle`, …. With the default embedded-H2 backend this is managed automatically and need not be set. |
| `gateway.database.connection.url` | (none) | Full JDBC URL (overrides host/port/name if set). |
| `gateway.database.host` | (none) | Database host (when not using a full connection URL). |
| `gateway.database.port` | (none) | Database port. |
| `gateway.database.name` | `GATEWAY_DATABASE` | Database/schema name. |
| `gateway.database.ssl.enabled` | `false` | Enable TLS to the database. |
| `gateway.database.ssl.verify.server.cert` | `true` | Verify the database server's certificate when TLS is enabled. |
| `gateway.database.ssl.truststore.file` | (none) | Path to the truststore used to verify the database server certificate. |
| `gateway.database.ssl.truststore.type` | `JKS` | Type of the database truststore (e.g. `JKS`, `PKCS12`). |
| `gateway.database.h2.encryption.enabled` | `false` | Enable H2 at-rest encryption (`AES` cipher) for the embedded database. When `true`, the encryption passphrase is read from the credential-store alias named below. Has no effect on external database types. |
| `gateway.database.h2.encryption.passphrase.alias` | `h2_encryption_passphrase` | Name of the credential-store alias holding the H2 file-encryption passphrase. Provision it before enabling encryption; startup fails fast if enabled and the alias is missing. |

Database credentials are supplied as aliases (`gateway_database_user`,
`gateway_database_password`) — see [Getting Started](getting_started.md#2-install-and-start-knox). When
the database truststore is password-protected, its password is likewise read from the
`gateway_database_ssl_truststore_password` credential alias rather than being written in the clear.

> **`derbydb` is no longer supported.** The embedded backend is now H2 only; the Apache Derby driver
> has been removed from the Knox distribution. A `gateway.database.type=derbydb` value is no longer a
> valid external type. See [Embedded database encryption](#embedded-database-encryption) and
> [Migrating from Derby to H2](#migrating-from-derby-to-h2) below.

#### Embedded database encryption

At-rest encryption for the embedded H2 database is opt-in. To enable it:

1. Create a credential-store alias holding the passphrase (the operator chooses the value; Knox does
   not auto-generate it). Using the default alias name:

   ```bash
   bin/knoxcli.sh create-alias h2_encryption_passphrase --value '<strong-passphrase>'
   ```

2. Set `gateway.database.h2.encryption.enabled=true` in `gateway-site.xml`. To use a different alias
   name, also set `gateway.database.h2.encryption.passphrase.alias`.

When enabled, Knox appends `;CIPHER=AES` to the embedded H2 JDBC URL and unlocks the database file
with the aliased passphrase. If encryption is enabled but the alias resolves to nothing, startup
fails fast rather than silently falling back to an unencrypted store. The master secret is not used
as the encryption key.

Encryption is applied when the database file is first created. To encrypt an existing (previously
unencrypted) H2 database — or to change the passphrase — use H2's own tooling (e.g. the
`org.h2.tools.ChangeFileEncryption` utility) offline while the gateway is stopped.

#### Migrating from Derby to H2

A **fresh install needs nothing** — H2 is provisioned automatically on first start. The only data
ever persisted by a Derby-shipping Knox release was tokens, so migration scope is tokens only.

An operator with existing embedded-Derby token data who wants to preserve it uses the
`knoxcli.sh migrate-derby-tokens` command, which copies the `KNOX_TOKENS` and `KNOX_TOKEN_METADATA`
rows from the legacy Derby database into the configured H2 store. Because the Derby driver is no
longer shipped with Knox, the operator supplies one at runtime:

1. Stop the gateway (the embedded databases use an exclusive file lock).
2. Copy a Derby JDBC driver jar — e.g. `derby-10.14.2.0.jar`, the last version Knox shipped — into
   `$KNOX_GATEWAY_HOME/ext/`.
3. Run the migration:

   ```bash
   bin/knoxcli.sh migrate-derby-tokens
   ```

The command copies rows verbatim (preserving absolute expiration/lifetime timestamps and passcodes)
and is safe to re-run — tokens already present in the destination are skipped. The legacy Derby
folder (`tokens/`) is left untouched; it is simply no longer read. Afterwards, remove the Derby jar
from `ext/` and optionally delete the stale `tokens/` folder.

> See [Migrating tokens from a legacy embedded Derby database](../config_knox_token.md#migrating-tokens-from-a-legacy-embedded-derby-database)
> in the Token configuration guide for the full procedure and command arguments.

### JWKS retrieval

Timeouts of the HTTP client that downloads JWK sets to verify token signatures: the
`knox.token.jwks.url` / `sso.token.verification.jwks.urls` endpoints of the JWT and SSO cookie
providers, and the JWKS of [trusted OIDC issuers](#trusted-oidc-issuer-registry). A failed download
is retried once, so the worst case before a token is rejected is about twice the sum of the two
timeouts. Other requests for the same JWKS URL wait up to `gateway.jwks.cache.refresh.interval`
(default 15000 ms) for a download in progress and then fail, so keep that worst case (14 s with the
defaults) below it, and raise it together with the timeouts.

| Property | Default | Description |
|----------|---------|-------------|
| `gateway.jwks.http.connect.timeout.ms` | `2000` | Connect timeout of a JWKS download, including the TLS handshake. |
| `gateway.jwks.http.read.timeout.ms` | `5000` | Read (socket) timeout of a JWKS download. |

Both values must be positive. Zero or a negative value would leave the download unbounded, so it is
ignored with a `WARN` in `gateway.log` and the default is used instead.

### Trusted OIDC issuer registry

| Property | Default | Description |
|----------|---------|-------------|
| `gateway.trusted.oidc.issuer.discovery.cache.ttl.secs` | `600` | How long the `jwks_uri` resolved from an issuer's discovery document is cached before the document is fetched again. |
| `gateway.trusted.oidc.issuer.discovery.connect.timeout.ms` | `3000` | Connect timeout when fetching an issuer's discovery document. The JWKS download itself uses [`gateway.jwks.http.connect.timeout.ms`](#jwks-retrieval). |
| `gateway.trusted.oidc.issuer.discovery.read.timeout.ms` | `10000` | Read timeout when fetching an issuer's discovery document. The JWKS download itself uses [`gateway.jwks.http.read.timeout.ms`](#jwks-retrieval). |
| `gateway.trusted.oidc.issuer.ca.secret.max.age.secs` | `1800` | How long a CA bundle read from a Kubernetes Secret (an issuer's `jwksCa` of the form `secret:[<namespace>/]<name>#<key>`) is used before the Secret is read again on the next fetch. The Secret is also re-read after a TLS certificate failure and on `refresh-jwks`; see [Per-issuer CA bundle](endpoints.md#per-issuer-ca-bundle-jwksca). |
| `gateway.trusted.oidc.issuer.registry.cache.ttl.secs` | `60` | Upper bound on how long an instance serves its in-memory copy of the trusted issuer registry before re-reading the database, i.e. how long a registration or removal made on another instance can take to apply here. The registry is re-read in the background once half the TTL has elapsed; each instance shortens the TTL by up to 10% so instances do not reload in lockstep. See [High availability](operations.md#high-availability). |
| `gateway.trusted.oidc.issuer.max.issuers` | `10000` | Upper bound on the number of registered trusted issuers. Registration returns `409 issuer_limit_reached` once reached. |

### Authorization flow state

In-flight state of the interactive Authorization Code flows (pending consent, federated login). See
[High availability → In-flight authorization flow state](operations.md#in-flight-authorization-flow-state).

| Property | Default | Description |
|----------|---------|-------------|
| `gateway.service.knoxidfauthzflowstate.impl` | *(unset)* | `org.apache.knox.gateway.services.knoxidf.flowstate.JdbcAuthzFlowStateService` keeps the state in the external database so any instance can continue a flow; `...InMemoryAuthzFlowStateService` keeps it in the instance and needs load balancer session affinity. Unset selects JDBC when `gateway.database.type` names an external database, in-memory otherwise. |
| `gateway.knoxidf.authz.flow.state.ttl.secs` | `300` | How long a pending authorize request, consent state or federated login state stays valid, i.e. how long a user may take on the consent and login pages. |
| `gateway.knoxidf.authz.flow.state.cleanup.interval.secs` | `60` | How often expired state is deleted. `0` or less disables the background cleanup of the JDBC implementation; expired state is still ignored on read. |

The JDBC implementation uses the gateway's shared database connection pool
(`gateway.database.pool.*`); see
[Database load and connection pool sizing](operations.md#database-load-and-connection-pool-sizing).

### Delegation policy service

Gateway-wide settings for the [delegation policy service](token_exchange.md#delegation-policies)
and the minted delegated-token lifetime. The `knox.delegation.*` TTL bounds are **init-parameters of
the `KNOXIDF_ADMIN` delegation-policies resource** (the administrator topology), not gateway-site
properties; they validate `tokenTtlSec` at policy-authoring time.

| Property | Default | Description |
|----------|---------|-------------|
| `gateway.delegation.service.token.ttl.sec` | `3600` | Effective lifetime (seconds) of a minted delegated token when its policy does not set `tokenTtlSec`. Must fall within the `knox.delegation.min/max.token.ttl.sec` bounds, else the admin resource fails fast at startup. |
| `gateway.delegation.service.list.max.total` | `10000` | Maximum policies returned by an unfiltered list; reaching it sets `hasMore` in the response. |
| `gateway.delegation.service.list.max.per.authority` | `10000` | Maximum policies returned when listing is filtered by `actorAuthority`. |
| `knox.delegation.min.token.ttl.sec` | `60` | Lower bound (seconds) for a policy's `tokenTtlSec`. Set as an init-param on the `KNOXIDF_ADMIN` delegation-policies resource. |
| `knox.delegation.max.token.ttl.sec` | `86400` | Upper bound (seconds) for a policy's `tokenTtlSec`. Must be ≥ the min bound, and the `gateway.delegation.service.token.ttl.sec` default must fall within `[min, max]`, else the admin resource fails fast at startup. |

### Token exchange provenance

| Property | Default | Description |
|----------|---------|-------------|
| `gateway.knox.token.exchange.provenance.claim.enabled` | `false` | Gateway-wide default for the `JWTProvider` parameter `token.exchange.provenance.claim.enabled`: whether a token exchange stamps the subject's origin issuer as the `knox_token_provenance` claim. A topology that sets the parameter overrides it. See [Refusing laundered login tokens by provenance](security.md#refusing-laundered-login-tokens-by-provenance). |

### Federated OP back-channel

Timeouts for the HTTP client KnoxIDF uses for the [back-channel token exchange](federation.md)
against an external OP's `token.endpoint`. Without them an unresponsive OP endpoint would pin the
calling request thread indefinitely, so enough hung federated logins could exhaust the gateway's
request threads.

| Property | Default | Description |
|----------|---------|-------------|
| `gateway.knoxidf.federated.op.connect.timeout.ms` | `3000` | Connect timeout (also used as the connection-pool request timeout) for the federated-OP token-exchange call. |
| `gateway.knoxidf.federated.op.read.timeout.ms` | `10000` | Socket/read timeout for the same call. |

### Provider-related properties (sample topologies)

These are not KnoxIDF parameters but appear in the sample federation topologies:

| Property | Default | Description |
|----------|---------|-------------|
| `jwt.expected.issuer` | — | Expected issuer enforced by a `JWTProvider` fronting the token-exchange topology. |
| `knox.token.exchange.dynamic.jwks.allow.http` | `false` | On a `JWTProvider` fronting the token-exchange topology, whether a JWKS URI resolved from a trusted issuer's discovery document may use plain HTTP. Defaults to `false` (HTTPS enforced); a non-HTTPS dynamic JWKS URI is rejected and the exchange fails with `401`. Set to `true` only for development against an HTTP issuer. |
| `sso.unauthenticated.path.list` | — | On an `SSOCookieProvider` front topology, the `;`-separated list of KnoxIDF paths reachable before login (callback, JWKS, discovery, registration). See [Federation](federation.md#front-topology-for-federation). |

## See also

- [Getting Started](getting_started.md) — worked topology examples.
- [Security](security.md) — what the secure-by-default flags protect against.
- [Federation](federation.md) — configuring external OPs.
- [Operations](operations.md) — persistence backends and signing-key rotation.
