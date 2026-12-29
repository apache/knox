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

### Request Audience Validator ###

The `JWTProvider` federation provider (`org.apache.knox.gateway.provider.federation.jwt.filter.JWTFederationFilter`) accepts a bearer JWT and, among other checks, validates the token's `aud` claim. By default this is a fixed-list check: the claim must contain at least one of the audiences configured in `knox.token.audiences`. That fixed-list check is the right model for a token that was minted for a known, static set of consumers, but it says nothing about *where* the token is actually being presented, so it cannot express a requirement like "this token may only be used against the destination it was issued for."

`request.audience.validator` selects a pluggable, alternate audience check in its place:

    <param>
        <name>request.audience.validator</name>
        <value>request.audience.k8s.destination.validation</value>
    </param>

Leaving `request.audience.validator` unset keeps the fixed-list behavior described above for every token that reaches this filter. `gateway-provider-security-jwt` ships one alternate implementation, described below.

#### Kubernetes Destination Audience Validator ####

The Kubernetes Destination Audience Validator (`request.audience.k8s.destination.validation`) checks a token's `aud` claim against the request's actual destination rather than against a fixed list.

It always validates a token carrying a delegation `act` claim, i.e. a token that was produced by [RFC 8693](https://www.rfc-editor.org/rfc/rfc8693) token exchange. A token with no `act` claim is validated the same way by default, as described in Non-delegated tokens below; setting `request.audience.k8s.validate.audiences.without.act.claim` to `false` sends such a token to the fixed `knox.token.audiences` check instead.

##### Audience format #####

Each entry in the `aud` claim of a token in scope is expected to be a URL in one of two forms. By default, both forms are tried for every entry, in this order:

1. The **DNS form**, the Kubernetes service DNS name a local caller uses to reach the destination:

       https://<service>[.<namespace>[.svc[.<cluster-domain>]]][:port][/resource-path]

2. The **custom form**:

       https://cluster-domain[:port]/[skipped-segments/]namespace/service-name[/resource-path]

An entry is accepted as a match candidate if either form accepts it, and is rejected only if neither does. `request.audience.k8s.dns.format.enabled` (default `true`) controls whether the DNS form is tried at all; see DNS form below for why a deployment might turn it off. When it is `false`, every entry is evaluated only as the custom form, and `request.audience.k8s.dns.format.cluster.domain` is unused.

Neither form is validated on the token-minting side by Knox itself or by any RFC; it is a deployment convention that an operator's delegation policies and the callers requesting a delegated token are responsible for following. An entry that does not parse as either shape it is tried against fails validation.

###### DNS form ######

The host may be shortened from the right, the same way an ordinary DNS resolver search path allows. With a service named `reporting-svc`, a namespace of `analytics`, and `request.audience.k8s.dns.format.cluster.domain` left at its default `cluster.local`, all of the following hosts parse:

Host | Meaning
---------|-----------
`reporting-svc` | Service name only. The entry carries no namespace of its own; see below.
`reporting-svc.analytics` | Service and namespace.
`reporting-svc.analytics.svc` | Service and namespace, with the literal `svc` label.
`reporting-svc.analytics.svc.cluster` | As above, plus the first label of the cluster domain.
`reporting-svc.analytics.svc.cluster.local` | The full cluster domain.

A host of three or more labels is rejected unless its third label is literally `svc`, and the labels after `svc`, if any, must be a label-boundary prefix of `dns.format.cluster.domain`'s own labels, taken from the left. For example, with `dns.format.cluster.domain` left at `cluster.local`, a host ending in `.svc.local` alone (skipping `cluster`) does not parse, even though `local` is itself one of `cluster.local`'s labels. A trailing dot on the host, or an empty label anywhere in it, is also rejected; a trailing dot is deliberately not accepted, since no normal client request produces one.

A one-label host carries no namespace. For such an entry, the namespace instead comes from the SOURCE workload's SPIFFE id (see `request.audience.k8s.source.spiffe-id.header.name` below), and that value must equal the destination namespace. If no destination namespace is configured at all, or no source SPIFFE id is available, the entry does not match. This is the one case in this validator where a segment with no configured source is still compared against, rather than being skipped.

A port in the DNS-form entry is parsed only so it does not break parsing of the rest of the host, then discarded: it is never compared against anything, since a mesh or sidecar in front of the destination may rewrite the port in flight.

A deployment that fronts more than one Kubernetes cluster, or more than one trust domain, behind a single validator instance should set `request.audience.k8s.dns.format.enabled` to `false`. A DNS-form host carries no cluster or trust-domain identifier of its own, so there is no way to tell, from the entry alone, which cluster or trust domain a bare `<service>.<namespace>` host belongs to. The custom form does not have this ambiguity, since its cluster-domain segment is checked against an explicit allow-list.

###### Custom form ######

    https://cluster-domain[:port]/namespace/service-name[/resource-path]

This is the simple case, and applies whenever `request.audience.k8s.audience.path.prefix` (see below) is left unset: namespace and service-name must begin straight after the authority. The cluster-domain segment (host and effective port) is always checked against the allow-list in `request.audience.k8s.cluster-domains`, with no way to disable the check. This is a separate check from the DNS form's `request.audience.k8s.dns.format.cluster.domain` above, not the same check applied to both forms: the custom form matches its authority segment literally against this allow-list, while the DNS form instead matches a label-boundary suffix of the whole host against a single configured domain. See How this validator matches a request below for both side by side.

###### Optional path prefix (custom form only) ######

`request.audience.k8s.audience.path.prefix` is an optional parameter for deployments that need a custom-form `aud` entry's path to carry extra leading segments before namespace and service-name, for example for network routing. Left unset (the default), a custom-form entry must take the simple form shown above. When set, a custom-form entry instead takes the form:

    https://cluster-domain[:port]/[skipped-segments/]path-prefix/namespace/service-name[/resource-path]

The path is searched for the first (leftmost) occurrence of `/path-prefix/`; namespace, service-name, and resource-path are then parsed starting right after it. Everything before that point, the `skipped-segments` if any, is skipped over unparsed, not validated: `audience.path.prefix` only locates where parsing resumes. It is ordinarily a single path segment, but it may itself contain `/` to require several contiguous segments to appear together, as one indivisible token, before parsing resumes. An entry whose path never contains `/path-prefix/` does not parse, the same as any other ill-shaped entry: this parameter relocates where namespace and service-name are read from, it does not make the check more permissive.

A DNS-form entry has no leading segments to skip, since its whole path is always the resource path, so `audience.path.prefix` plays no part in matching a DNS-form entry.

##### How this validator matches a request to an audience entry #####

Which of the URL's segments are actually compared against the request depends entirely on which of this validator's header parameters are configured. A segment with no configured source is not compared at all (the DNS form's namespace-less host is the one exception, described above), so an `aud` entry that differs from the request only in an unconfigured segment is accepted. At least one of the destination SPIFFE-id header, the server-name header, or the path header must be configured, or the topology fails to start.

Cluster domain is checked differently for each form, since the two forms carry it differently:

* **Cluster domain, DNS form.** Checked against `request.audience.k8s.dns.format.cluster.domain`: the labels after the required `svc` label must be a label-boundary prefix of it, taken from the left. See DNS form above for the exact rule.
* **Cluster domain, custom form.** Checked as a literal match of the authority against the `request.audience.k8s.cluster-domains` allow-list. See Custom form above.

Both checks are always enforced, with no way to disable either one. They are two different mechanisms, not two configurations of a single mechanism, so configuring one has no effect on the other.

The remaining segments are compared the same way regardless of which form an entry parsed as:

* **Namespace.** Compared when `request.audience.k8s.namespace.from.destination.spiffe-id.header.name` and/or `request.audience.k8s.server.name.header.name` is configured. Configuring both is supported and gives two independent sources for the same value; when both are configured, both are read and their namespaces must agree, or the request is rejected. A server-name header skipped under `request.audience.k8s.server.name.header.value.required` supplies no namespace, so there is nothing for that agreement check to reject.
* **Service name.** Compared only when `request.audience.k8s.server.name.header.name` is configured, and the comparison can additionally be skipped per request; see `request.audience.k8s.server.name.header.value.required`.
* **Resource path.** Compared when `request.audience.k8s.path.header.name` is configured, and when the `aud` entry itself carries a path other than exactly `/`. See Path matching below.

A configuration that sets a SPIFFE-id header and a path header but no server-name header (validating cluster domain, namespace, and path, but not service name) is supported. Under it, a delegation token minted to authorize calling one service in a namespace at a given path is also accepted when presented to a *different* service in that same namespace at that same path. The token is still bound to one cluster, one namespace, and one path, which is a large reduction from no destination binding at all, but it is not a binding to one specific service; closing that gap requires configuring the server-name header as well, which requires a trusted source for it (see Prerequisites below).

Namespace and service-name segments are compared case-insensitively. The resource path is compared case-sensitively, and never percent-decoded on either side: a raw and a percent-encoded candidate are both derived from the `aud` entry's path and either is accepted, but an escaped `%2F` in either value is never treated as equal to a literal `/`. A path taken from a header is required to already be free of `.` and `..` segments and of empty segments; such a value is rejected rather than normalized, since normalizing it here could disagree with however the component that actually routes the request resolves it.

##### Configuration parameters #####

All parameters are set as `<param>` entries on the `JWTProvider` provider, alongside `request.audience.validator`. They are grouped below by what they apply to.

###### Trusted-header parameters ######

These name the headers this validator reads; see Prerequisites below for why each one must come from a trusted source. They apply regardless of which `aud` form an entry takes.

Name | Description | Default
---------|-------------|--------
request.audience.k8s.namespace.from.destination.spiffe-id.header.name | HTTP header carrying the destination workload's SPIFFE id, e.g. `spiffe://trust-domain/ns/namespace/sa/service-account`. When set, the namespace inside the SPIFFE id is compared against the `aud` entry's namespace segment. | n/a (unset; namespace is then not matched from this source)
request.audience.k8s.server.name.header.name | HTTP header carrying the destination workload's FQDN, in the form `service-name.namespace<cluster-suffix>`, optionally followed by `:port`. When set, both the service-name and namespace segments are compared. | n/a (unset; this header is then not read at all)
request.audience.k8s.server.name.cluster-suffix | Suffix that terminates the FQDN read from the header above, e.g. `.svc.cluster.local`. Only read when that header parameter is itself configured. Independent of `request.audience.k8s.dns.format.cluster.domain` below, which plays the same role for a DNS-form `aud` entry rather than for this header. | `.svc.cluster.local`
request.audience.k8s.server.name.header.value.required | Whether the server-name header must carry a usable value. `true`, the default, fails a request whose header is absent, empty, unparseable as an FQDN, or carried more than once. `false` skips the service-name comparison for such a request instead; see Relaxations below for what that costs. Setting it `false` requires both the server-name header and the destination SPIFFE-id header, so that a skip can never remove the last source of the destination namespace, and fails topology startup without either. A value that is neither `true` nor `false` fails startup rather than being read as `false`. | `true`
request.audience.k8s.path.header.name | HTTP header carrying the path to match against the `aud` entry's resource-path segment. | n/a (unset; resource path is then not matched)
request.audience.k8s.path.header.from.url | Whether the header above carries a full URL whose path component should be extracted, rather than already being the bare path to match. Only read when that header parameter is itself configured. | `false`
request.audience.k8s.source.spiffe-id.header.name | HTTP header carrying the calling (source) workload's SPIFFE id. Supplies the namespace for a namespace-less DNS-form `aud` entry, and is the identity compared against the actor subject when actor-subject binding is enabled. | n/a (unset; a namespace-less DNS-form entry can then never match, and actor-subject binding cannot be enabled)

###### DNS-form parameters ######

Name | Description | Default
---------|-------------|--------
request.audience.k8s.dns.format.enabled | Whether an `aud` entry written as a k8s service DNS name is accepted at all. See DNS form above for why a multi-cluster or multi-trust-domain deployment may want this `false`. When `false`, `request.audience.k8s.dns.format.cluster.domain` is unused. | `true`
request.audience.k8s.dns.format.cluster.domain | The cluster domain a DNS-form `aud` entry's host is checked against, e.g. the `cluster.local` in `https://reporting-svc.analytics.svc.cluster.local`. See DNS form above for the exact shortening and matching rule. Only read when DNS-form entries are enabled. Named apart from `cluster-domains` below specifically so the two are not mistaken for each other. | `cluster.local`

###### Custom-form parameters ######

Name | Description | Default
---------|-------------|--------
request.audience.k8s.cluster-domains | Comma-separated allow-list of cluster domains (host, with an optional `:port`, defaulting to `443`) a custom-form `aud` entry's authority may match. Always enforced for a custom-form entry; there is no way to disable this check. Does not apply to a DNS-form entry; see `dns.format.cluster.domain` above. | `service.local` (a placeholder that matches no real cluster's host, so custom-form entries for any other host are rejected until this is set to the deployment's own cluster domain(s); an entry whose host is exactly `service.local` is accepted, so the default does not disable the custom form)
request.audience.k8s.audience.path.prefix | Optional path prefix searched for in a custom-form `aud` entry's path before namespace and service-name are parsed out of it; see Optional path prefix above. Never applies to a DNS-form entry. | n/a (unset; a custom-form entry's path must then begin with namespace and service-name straight after the authority)

###### Cross-cutting behavior parameters ######

Name | Description | Default
---------|-------------|--------
request.audience.k8s.require-all-audiences-match | Whether at least one `aud` entry matching the destination is sufficient (`false`, the ordinary "am I an intended audience" semantic of RFC 7519 section 4.1.3), or whether the claim must be non-empty and every entry must match (`true`). See the note below on combining this with the minting-side flags. | `false`
request.audience.k8s.validate.audiences.without.act.claim | Whether a token with no `act` claim is validated against the request destination (`true`) or against the fixed `knox.token.audiences` list (`false`). See Non-delegated tokens below. Has no effect on a token that does carry an `act` claim. | `true`
request.audience.k8s.enforce.act.sub.service-account.matches.source.spiffeid | Whether the most recent actor in the token's `act` chain must match the source workload's SPIFFE id. See Actor-subject binding below. Requires `source.spiffe-id.header.name` to be configured; setting this `true` without it fails topology startup. | `false`
request.audience.k8s.enforce.act.sub.is.service.account | Whether an actor subject that cannot be read as a k8s service-account subject fails validation (`true`) or passes unchecked (`false`). Only consulted when the parameter above is `true`. | `false`
request.audience.k8s.ingress.source.spiffe-ids | Comma-separated SPIFFE ids, each of the form `spiffe://trust-domain/ns/namespace/sa/service-account`, identifying a request as having arrived through an ingress gateway. Every entry is parsed at startup whether or not anything reads the list, so a malformed entry fails the topology rather than sitting inert until the exemption below is enabled. | n/a (unset)
request.audience.k8s.ingress.source.spiffe-ids.skip.trust.domain.match | Whether an entry above matches a source identity on namespace and service account alone (`true`) or on trust domain as well (`false`). See Ingress sources below. | `false`
request.audience.k8s.enforce.act.sub.except.for.ingress.source | Whether actor-subject binding is skipped for a request whose source identity names one of `ingress.source.spiffe-ids`. See Ingress sources below. Requires `source.spiffe-id.header.name` and a non-empty identity list; setting this `true` without either fails topology startup. Only has an effect when actor-subject binding is itself enabled. | `false`

`request.audience.k8s.require-all-audiences-match=true` rejects a token if its `aud` claim is empty or if any entry in it fails to match this request's destination. It does not validate that the token carries exactly one audience, and it does not make a token single-use. A token with several `aud` entries is accepted when every entry matches this destination, for example the same service written in both the full and the shortened DNS form, a repeated entry, or an entry with no path alongside one with a specific path. What it does do is narrow where a multi-audience token can be used: only at a destination that all of its audiences name, so an entry naming some other destination can no longer be carried along behind a matching one.

Limiting how many audiences a token carries is a minting-side concern. `JWTFederationFilter` exposes `delegation.enforce.requested.audience.required` and `delegation.enforce.requested.audience.max.one`, which constrain what a delegation token may be minted with. A deployment that wants every delegation token to carry exactly one audience must set both of those; `require-all-audiences-match` is not a substitute for them. Setting it as well is still worthwhile as a destination-side backstop: a multi-audience token that is minted anyway, for example by an older or misconfigured issuer, is accepted only where every one of its audiences names that destination.

##### Path matching #####

An `aud` entry with no resource path, or with a resource path of exactly `/`, matches ANY request path, for either form, including when `request.audience.k8s.path.header.name` is configured and the header is present on the request. This is deliberate, not an oversight: an entry with an empty path is a statement about which destination service a token may be presented to, not about which operations on that service it may invoke. An audience meant to be scoped to one endpoint must carry that endpoint's path.

##### Non-delegated tokens #####

`request.audience.k8s.validate.audiences.without.act.claim` controls how a token with no `act` claim, that is, a token that is not a delegation token, is handled. It defaults to `true`: such a token's `aud` claim is validated against the request's actual destination in exactly the same way as a delegation token's, and the request is rejected if the token carries no `aud` claim, or an `aud` that is not a valid destination for this request. Setting it to `false` sends a non-delegated token's `aud` claim to the fixed `knox.token.audiences` check (`AbstractJWTFilter.matchesConfiguredAudiences`) instead, the same as if this validator were not selected for it. This parameter has no effect on a token that does carry an `act` claim: that token is always destination-validated by this validator.

##### Actor-subject binding #####

Setting `request.audience.k8s.enforce.act.sub.service-account.matches.source.spiffeid` (default `false`) to `true` enables validating that the source SPIFFE id's service-account identity matches the most recent actor's service-account identity in the token's `act` chain, provided that actor's `sub` claim is of the form `system:serviceaccount:<namespace>:<service-account-name>`. This enforces that a delegated token can only be used by the service account that exchanged for it. Trust domain and issuer are not compared, since the two subject forms carry no comparable value for either, so this check is meaningful only within a single trust domain. If the actor's `sub` claim is not of the expected form, the check is skipped (the request passes), unless `request.audience.k8s.enforce.act.sub.is.service.account` is also `true`, in which case it fails. See below for that parameter.

Enabling this parameter requires `request.audience.k8s.source.spiffe-id.header.name` to also be configured; leaving it unset while this is `true` fails the topology at startup, rather than leaving a check the deployment asked for silently inactive.

A deployment whose requests reach the destination through an ingress gateway cannot satisfy this check on those requests as described; see Ingress sources below.

`request.audience.k8s.enforce.act.sub.is.service.account` (default `false`) is only consulted when the parameter above is `true`. It controls what happens when the actor subject cannot be read as a Kubernetes service-account subject at all: `false` (the default) passes such an actor without comparing it, since a legitimate actor subject may take another form; `true` fails validation instead.

A token whose `act` claim is present but is not a JSON object, so no actor subject can be read from it at all, fails validation when `enforce.act.sub.service-account.matches.source.spiffeid` is `true`, the same as any other actor subject this check rejects. A token with no `act` claim carries no actor at all, so this check does not apply to it regardless of either parameter's value.

##### Ingress sources #####

A request that reached the destination through an ingress gateway carries the gateway's own identity in the source SPIFFE-id header, not the calling workload's, because the gateway is the workload that opened the connection Knox sees. Actor-subject binding compares that header against the token's actor, so with the ingress in the path it rejects every delegation token: the actor is the service that exchanged for the token, which is never the gateway.

Setting `request.audience.k8s.enforce.act.sub.except.for.ingress.source` to `true` skips that comparison for a request whose source identity names one of `request.audience.k8s.ingress.source.spiffe-ids`. The skip includes the rejection of an `act` claim that is present but cannot be read as a JSON object, since that claim is read only in order to make the comparison being skipped.

Nothing else is skipped. The `aud` claim is still matched against the request's destination, so an exempted request is still confined to the destinations its token names. A source header that carries nothing usable is still not a usable identity and still fails the request where it is needed, so an unreadable header cannot be mistaken for the ingress.

An identity matches on namespace and service account, case-insensitively, and on trust domain as well unless `request.audience.k8s.ingress.source.spiffe-ids.skip.trust.domain.match` is `true`. That parameter exists for integrating a cluster whose trust domain is not known in advance; while it is on, the same namespace and service-account pair is indistinguishable across trust domains, so a workload of that name in any trust domain whose requests reach this gateway is read as the ingress.

##### Relaxations and what they risk #####

Both parameters below default to the behavior described elsewhere on this page and relax it only when explicitly set to do so -- `server.name.header.value.required` set to `false`, `enforce.act.sub.except.for.ingress.source` set to `true`. Each one skips a comparison the destination binding otherwise depends on, so each gives up part of that binding. What exactly is given up is the subject of this section; each is also audited, which the end of the section covers.

`request.audience.k8s.server.name.header.value.required` exists because a destination that is not on the service mesh, for example one reached through a sidecar, may not populate the destination service name header value properly. With it set `false`, a token naming service A is accepted at service B whenever the two are in the same namespace and the server-name header carries nothing usable, because the service name is then the only destination segment that is no longer compared. Separation between namespaces is not given up, since the destination SPIFFE-id header this parameter requires still supplies the namespace, and the cluster domain and any resource path carried by the `aud` entry are still compared as usual. What is given up is service-level separation within one namespace. Note that "carried more than once" is among the unusable cases, so a component that appends this header instead of replacing it would cause the skip on every request. That is a property of the trusted-header requirement rather than of this parameter; see Prerequisites below.

`request.audience.k8s.enforce.act.sub.except.for.ingress.source` exists for the ingress topology described above. With it enabled, a delegation token that has been stolen and replayed through the ingress is accepted at the destination its `aud` names, whatever service presents it: the binding between a delegation token and the service account that exchanged for it no longer holds for requests arriving that way. Destination binding still holds, so a stolen token is still usable only where it was already addressed. Requiring that an externally addressed token arrive through the ingress, and an internally addressed one not, would mitigate this vulnerability.

Because both relaxations weaken the binding, every skip is audited. The request's audit record carries a `skipped` field naming the comparison that was not made: `dest_service_name` for the first parameter, `act_sub_source_match` for the second, and both together when both applied. The server-name skip can appear for either kind of token, since it happens while the destination headers are read; the actor-subject skip appears only for a delegation token, there being no actor to compare otherwise. See The audit record this validator writes below.

##### The audit record this validator writes #####

This validator writes one audit record per request whose token carried an audience to check. The record's ACTION is `audience-validation`, its OUTCOME is the result of the check, and its RESOURCE_NAME is the inbound request path; see [Audit](config_audit.md) for those columns and for when the check runs relative to the rest of token validation.

The record's LOGGING_MESSAGE carries a space-separated list of `name=value`
fields. A value containing whitespace or a double
quote is wrapped in double quotes; any value is capped at 512 characters with a
trailing `...`, and line-breaking characters within it are replaced with `?`, so
that a value taken from a request or a token cannot forge or flood log lines.

Which fields appear is itself information, by one convention:

* A **request context** field appears whenever the header it reads is *configured*
  on the provider, and is omitted only when that header is not configured. It
  carries the value the check used when the header was usable, and the value that
  arrived when it was not; an empty value means nothing arrived at all. Presence
  therefore says "this deployment configured this input", not "this request
  supplied it".
* A **token** field appears when its claim exists on the token and is omitted when
  it does not.
* An **outcome** field appears only when it applies.

Field                  | Description
-----------------------|-----------
event_type             | `delegated_audience_check` for a token carrying an `act` claim, `audience_check` for one without.
aud_validation_rule    | Which rule decided: `k8s_service` for the destination match this page describes, `configured_audiences` for the fixed `knox.token.audiences` list. Always present. See Which rule decided below.
token_id               | The `knox.id` claim, truncated for display. Empty for a token Knox did not mint.
token_jti              | The `jti` claim, or `sha256:` followed by sixteen hex characters of the SHA-256 of the token's signature when the token carries no `jti`. Knox sets no `jti`, so a Knox-minted token always takes the fallback. Searching for `token_id= ` finds tokens Knox did not mint, `token_jti=sha256:` finds tokens whose issuer set no `jti`, and both on one line means neither identifier was available.
sub                    | The token's subject.
act_chain              | The token's actor chain, most recent actor first. Token field, so present only for a delegation token.
act_unreadable         | The raw `act` claim, when the claim is present but no actor chain can be read from it, so that what the corrupt value held is recoverable. An absent claim omits `act_chain` altogether, so an empty `act_chain` already means the claim was present and unreadable.
aud                    | The `aud` claim as presented, comma-joined. Empty when the token carries none.
dest_service           | The destination server-name header's value. Request context field.
dest_spiffe_id         | The destination SPIFFE-id header's value. Request context field.
dest_path              | The trusted request path: the normalized value that was compared when the path header was usable, and the raw value that arrived when it was not. Request context field. Any query string or fragment is removed, since those can carry credentials; note that a value configured to arrive as a full URL is not otherwise reduced, so userinfo in one would be recorded.
dest_url               | The trusted request URL, present when the path header is configured *and* `request.audience.k8s.path.header.from.url` is true, that being the configuration in which the header's value is the whole URL. Query string and fragment removed.
source_spiffe_id       | The source SPIFFE-id header's value, identifying the calling workload. Request context field.
skipped                | Comparisons the check could not make, comma-joined: `dest_service_name` and `act_sub_source_match`. Outcome field, so absent when nothing was skipped. Each value is produced by one of the relaxations described under Relaxations above; both can appear on one record.
reason                 | On failure only. A stable code, today always `audience_invalid`.
detail                 | On failure only. The validator's own rejection message.

##### Which rule decided #####

A token carrying an `act` claim is always matched against the destination, so
its record always reads `aud_validation_rule=k8s_service`. A token without one
is matched against the destination too while
`request.audience.k8s.validate.audiences.without.act.claim` keeps its default of
`true`; set that parameter `false` and such a token is instead checked against
the fixed `knox.token.audiences` list, and the record reads
`aud_validation_rule=configured_audiences`.

That distinction matters because the destination fields are recorded either way.
They are read for the record before the check runs, so on a
`configured_audiences` record `dest_service`, `dest_spiffe_id`, `dest_path`,
`dest_url` and `source_spiffe_id` are present and describe where the request was
headed -- but took no part in the decision. Without the rule field a single line
could not be told apart from a destination check that passed, and working it out
otherwise needs the topology as it was when the line was written.

The value also tells you whose field names the rest of the line uses. `ACTION`
is `audience-validation` for whichever validator is configured, and the record
carries nothing else naming its writer, so `k8s_service` is what identifies the
remaining fields as this validator's and this page as their documentation.

The inbound request path is not a message field: it is already this record's
RESOURCE_NAME column.

Every value above is read before the token's signature was verified. A request
that produced a record with OUTCOME `success` can still be rejected afterwards,
and such a rejection is recorded under ACTION `authentication` only for a
delegation token; for a token with no `act` claim, this record is the only one
the request leaves.

##### Correlating a token from minting to use #####

Two records identify a token, and neither is a direct join key to the record
written when the token was minted.

`token_exchange_minted`, emitted by the KNOXTOKEN service, records
`issued_token_jti` as the **full** `knox.id` of the token it issued. This
validator records `token_id` as that same id's **display truncation**, which for
a UUID is its first dash-separated segment, an ellipsis, then its last. So a
query from minting to use has to derive the display form from the full id rather
than matching the two directly:

    issued_token_jti=3f2a1b4c-9d8e-4f7a-b6c5-0a1b2c3d4e5f
    token_id=3f2a1b4c...0a1b2c3d4e5f

The truncation is Knox-wide behaviour, not this validator's; see
[Audit](config_audit.md).

`token_jti` does **not** correlate to minting. It carries the token's `jti`
claim, and Knox mints no `jti`, so for a Knox-issued token it falls back to a
digest of the signature -- a different identifier from `issued_token_jti`
entirely. It is useful for recognising the same token across requests, and for
tokens from a federated issuer that does set `jti`, but not for finding the mint.

Records from the same request join on the audit log's REQUEST_ID column instead,
which is how an `audience-validation` record pairs with the `authentication`
record for the same request.

##### Why the request path is never used for matching #####

This validator matches only against trusted headers, never against the request
path or the record's RESOURCE_NAME, and it fails closed when a header it needs
carries nothing usable rather than falling back to the request.

That is deliberate, and it is the point of the trusted headers. Their value is
not that they cannot be altered in transit. It is that the platform clears
whatever arrived in them and sets them itself, on every request, so their
**absence is detectable and fatal**. A fallback
to the request line would convert "the platform asserted nothing" into "the
caller chose the destination", which is exactly what someone who can reach Knox
without the header injection needs -- by routing straight to a pod, through a
namespace with no injector, or past a misconfigured route.

The request path could not serve anyway. Which service a request reaches is
decided by the mesh from the authority and its routing rules, and the authority
is caller-settable, so the destination service is not in the request line at
all. In an external-authorization deployment the path this validator's process
sees is its own endpoint's path with the caller's path appended, making it a
composite of Knox's routing and the caller's request rather than the
destination's path.

RESOURCE_NAME is still recorded on every record, as every Knox audit record
records it. It is not header-forgeable -- it is built from the servlet request
line, with no header input -- but it is what the caller asked for and an ingress
may have rewritten it, so it is context rather than a platform assertion about
the destination. The fields below are what the check actually used.

##### Field trust #####

Field                   | Source
------------------------|-------
`dest_service`, `dest_spiffe_id`, `dest_path`, `dest_url`, `source_spiffe_id` | Platform-asserted, from the configured trusted headers. These are what the check compares.
`token_id`, `token_jti`, `sub`, `act_chain`, `act_unreadable`, `aud` | From the token, and read **before its signature is verified**. Treat as caller-supplied until the matching `authentication` record shows the request was accepted.
RESOURCE_NAME | From the request line. Not header-forgeable, but caller-chosen and possibly rewritten upstream; see above.
`event_type`, `aud_validation_rule`, `skipped`, `reason`, `detail` | The validator's own account of what it did.

##### Prerequisites #####

Each of the four header parameters below (destination SPIFFE-id, server-name, path, and source SPIFFE-id) names a header this validator trusts at face value, with no independent verification. Every one of them **must** be populated only by a component upstream of Knox that is trusted to set or overwrite it correctly with a value it independently determined, never a header an untrusted caller could set or influence. If that guarantee does not hold for a configured header, an untrusted caller controls the corresponding side of the comparison, and the destination binding this validator provides is defeated. Establishing that guarantee is the responsibility of the deployment's network/ingress layer, not something this validator can check.

Setting the header is not sufficient on its own: the component responsible must also **remove** any occurrence of it that arrived with the request, since a caller that sets the same header name adds a value rather than replacing one. This validator treats a header that arrived more than once as carrying nothing usable, so it fails closed where the value is needed -- it never resolves the ambiguity by picking one. The exception is where a relaxation is enabled to skip that comparison, which is why those are recorded.

A configured header is read only where the request needs its value: the destination namespace and service name whenever an `aud` entry is compared against the destination, the source SPIFFE id when actor-subject binding runs or when an entry's host carries no namespace of its own, and the request path only for an entry that specifies one. A header whose value is needed but carries nothing usable -- absent, empty, unparseable in the shape required for it, or carried more than once, which is ambiguous about which component set it -- fails the request. A header whose value this request does not need cannot fail it. An `aud` entry with no resource path needs no path header, so configuring that header does not, by itself, require every request to carry one.

If the path this validator checks can be changed by the surrounding infrastructure after this validator runs (for example, a routing rule that rewrites the request path), configure the path header to carry the path as it was *before* any such rewrite: the audience being validated describes the resource the caller requested, not the path an internal rewrite happens to route it to.

##### Example topology #####

This example is the combination that validates the destination namespace and path for every token (including non-delegated ones), binds a delegation token's actor to the workload presenting it, and deliberately does not validate service-name. It is written for service DNS audiences such as `https://reporting-svc.analytics.svc.cluster.local/v1/reports`. The custom `aud` form is still enabled since it cannot be disabled. `request.audience.k8s.cluster-domains` is left at its default of `service.local`, so a custom-form entry whose host is exactly `service.local` (for example `https://service.local/analytics/reporting-svc/v1/reports`) is still accepted when it passes the namespace and path checks below, while a custom-form entry for any other host is rejected. Every parameter this validator reads is shown, each marked `(default)` or `(non-default)`, so the full configuration surface, and what it does and does not bind, is visible in one place. Header names are examples; the real ones depend on what the service mesh sets.

    <provider>
        <role>federation</role>
        <name>JWTProvider</name>
        <enabled>true</enabled>

        <!-- Selects this validator. No default: without it, no destination checking happens. -->
        <param>
            <name>request.audience.validator</name>
            <value>request.audience.k8s.destination.validation</value>
        </param>

        <!-- (default) The k8s cluster domain, for aud entries written as a service DNS name.
             Set explicitly so the cluster domain is visible in the topology, not implied. -->
        <param>
            <name>request.audience.k8s.dns.format.cluster.domain</name>
            <value>cluster.local</value>
        </param>

        <!-- (non-default: no default exists) Destination workload SPIFFE id.
             Must be set by a trusted upstream component; see Prerequisites.
             This is what makes the namespace check active. -->
        <param>
            <name>request.audience.k8s.namespace.from.destination.spiffe-id.header.name</name>
            <value>x-destination-spiffe-id</value>
        </param>

        <!-- DELIBERATELY NOT SET. Setting this would turn on service-name validation and add a
             second source for the destination namespace. It is omitted because the service name
             is not available in this deployment. Shown here so its absence is a visible,
             intentional choice rather than an oversight:

             request.audience.k8s.server.name.header.name
        -->

        <!-- (default) Suffix terminating the FQDN in the server-name header. INERT in this
             configuration, since that header is not set. Listed for completeness. -->
        <param>
            <name>request.audience.k8s.server.name.cluster-suffix</name>
            <value>.svc.cluster.local</value>
        </param>

        <!-- (non-default: no default exists) Routed request path.
             Must be set by a trusted upstream component; see Prerequisites.
             This is what makes the path check active, for aud entries that carry a path. -->
        <param>
            <name>request.audience.k8s.path.header.name</name>
            <value>x-destination-path</value>
        </param>

        <!-- (default) The path header carries a bare path, not a full URL. -->
        <param>
            <name>request.audience.k8s.path.header.from.url</name>
            <value>false</value>
        </param>

        <!-- (non-default: no default exists) Source workload SPIFFE id.
             Must be set by a trusted upstream component; see Prerequisites.
             Supplies the namespace for an aud entry whose host, in DNS form, omits one,
             and is the identity the actor subject is compared against below. -->
        <param>
            <name>request.audience.k8s.source.spiffe-id.header.name</name>
            <value>x-source-spiffe-id</value>
        </param>

        <!-- (default) Validate the aud claim of non-delegated tokens, those with no act claim,
             against the request destination. Set explicitly because this is the parameter that
             extends destination checking beyond delegated tokens. -->
        <param>
            <name>request.audience.k8s.validate.audiences.without.act.claim</name>
            <value>true</value>
        </param>

        <!-- (non-default: the default is false) Bind the most recent actor in the act chain to
             the source workload's service account. Requires the source SPIFFE id header above;
             setting this true without it fails startup. -->
        <param>
            <name>request.audience.k8s.enforce.act.sub.service-account.matches.source.spiffeid</name>
            <value>true</value>
        </param>

        <!-- (default) Do NOT require every actor subject to be a k8s service account. An actor
             subject that is not in system:serviceaccount:<namespace>:<name> form is passed
             without being compared, rather than failed. Set explicitly because leaving the
             default implicit here would hide a real policy choice: only service-account actors
             are checked, others are not. -->
        <param>
            <name>request.audience.k8s.enforce.act.sub.is.service.account</name>
            <value>false</value>
        </param>

        <!-- (default) Allow-list of cluster domains for aud entries in the custom
             https://cluster-domain/namespace/service-name/path form. Left at the placeholder
             default: this deployment presents service DNS audiences, which do not consult this
             list. The custom form is not disabled by this: an entry whose host is exactly
             service.local (for example https://service.local/analytics/reporting-svc/v1/reports)
             is still accepted if its namespace and path match, and a custom-form entry for any
             other host is rejected. There is no setting that turns the custom form off; leaving
             the placeholder just means no real cluster's host is on the list. -->
        <param>
            <name>request.audience.k8s.cluster-domains</name>
            <value>service.local</value>
        </param>

        <!-- (non-default) Every aud entry must match the destination, rather than the ordinary
             RFC 7519 semantic where one matching entry is sufficient. This does not limit a
             token to one audience and does not make it single-use: a token with several aud
             entries is accepted if all of them match this destination. Limiting the number of
             audiences is done at minting time, with delegation.enforce.requested.audience.required
             and delegation.enforce.requested.audience.max.one on JWTFederationFilter. -->
        <param>
            <name>request.audience.k8s.require-all-audiences-match</name>
            <value>true</value>
        </param>

        <!-- DELIBERATELY NOT SET. A routing prefix searched for in a custom-form aud path before
             namespace and service-name are parsed. Not used here, and it never applies to a
             service DNS audience in any case. Shown so its absence is intentional:

             request.audience.k8s.audience.path.prefix
        -->

    </provider>

What this configuration enforces, derived from it item by item:

aud entry form accepted | BOTH. Each entry is tried as a k8s service DNS name first and as the custom form second, and is accepted if either matches.
---------|-----------
cluster domain, DNS form | ENFORCED, via `dns.format.cluster.domain`. Labels after `svc` must be a label-boundary prefix of `cluster.local`. Shortened hosts are accepted; a trailing dot is not.
cluster domain, custom form | ENFORCED, via `cluster-domains`, left at the default `service.local`. The custom form is not disabled: an entry whose host is exactly `service.local` (port 443) is accepted if its namespace and path match, and a custom-form entry for any other host is rejected. No parameter turns the custom form off.
port | NOT enforced for a service DNS audience; parsed and ignored. Part of the authority match for a custom-form entry.
namespace | ENFORCED, from the destination SPIFFE id header. For a service DNS audience whose host omits the namespace, the namespace comes from the SOURCE SPIFFE id header and must equal this destination namespace.
second namespace source | NOT present, because the server-name header is not set. With both configured the two destination namespaces would have to agree.
service name | NOT enforced. The server-name header is not set, and it is the only source for it. A token minted to call service A in namespace N is therefore accepted when presented to service B in namespace N. Closing that gap needs the cluster-IP-to-service-name lookup, which this configuration does not have.
resource path | ENFORCED when the aud entry carries a path: it must match the routed path from the path header. NOT enforced when the aud entry carries no path, or only `/`, in which case the entry matches any request path and the path header is not consulted for it. An audience meant to be scoped to one endpoint must carry that endpoint's path.
actor subject | ENFORCED for service-account actors. The most recent actor in the act chain must name the same namespace and service-account name as the source workload's SPIFFE id. Trust domain and issuer are not compared. Valid only within a single trust domain.
non-service-account actor | NOT failed. Such an actor subject is passed without comparison, because `is.service.account` is `false`. Only service-account actors are checked.
token with no act claim | VALIDATED, the same as a delegated token, because `validate.audiences.without.act.claim` is `true`. Such a token is rejected if it carries no aud claim, or an aud that is not a valid destination for this request.
multiple aud entries | All audiences must match the destination, one matching entry is NOT sufficient (`require-all-audiences-match` is `true`).
custom-form routing prefix | Not configured, so a custom-form aud path must begin with namespace and service-name immediately after the authority.

##### Example request #####

Given the topology above, a delegation token minted for workload `frontend/analytics-ui` (actor subject `system:serviceaccount:frontend:analytics-ui`) to call `analytics/reporting-svc` at `/v1/reports`, with an `aud` claim containing `https://reporting-svc.analytics.svc.cluster.local/v1/reports`, presented alongside headers set by a trusted upstream component:

    curl -k -i \
        --header "Authorization: Bearer <delegation-token>" \
        --header "x-destination-spiffe-id: spiffe://example.org/ns/analytics/sa/reporting-svc" \
        --header "x-destination-path: /v1/reports" \
        --header "x-source-spiffe-id: spiffe://example.org/ns/frontend/sa/analytics-ui" \
        -v https://knox.example.org:8443/gateway/sandbox/webhdfs/v1/tmp?op=LISTSTATUS

The request is accepted:

* the DNS-form `aud` entry's host (`reporting-svc.analytics.svc.cluster.local`) parses, with namespace `analytics`, and its `svc.cluster.local` tail is the full configured cluster domain;
* the namespace (`analytics`) taken from `x-destination-spiffe-id` matches the entry's namespace;
* the path (`/v1/reports`) taken from `x-destination-path` matches the entry's resource path;
* the token's most recent actor subject (`frontend`/`analytics-ui`) matches the namespace and service-account name in `x-source-spiffe-id`.

Presenting the same token with `x-destination-spiffe-id` naming a different namespace, `x-destination-path` naming a different path, or `x-source-spiffe-id` naming a workload other than the one the token's actor names, is rejected.

If the `aud` entry instead carried no path, or exactly `/` (e.g. `https://reporting-svc.analytics.svc.cluster.local`), the same request would still be accepted, and so would an otherwise identical request against `/v1/other` or any other path on the same destination: `x-destination-path` would not be consulted for this entry at all. Every other check above still applies unchanged; only the resource-path check is skipped. To scope an audience to one endpoint, keep its path, as in the example above.

##### Failure modes #####

The validator rejects the request (a bad-request response, since audience validation runs as part of token validation) and logs a diagnostic message when:

* a token in scope (one carrying an `act` claim, or one with no `act` claim while `validate.audiences.without.act.claim` is `true`) has no `aud` claim at all;
* a header whose value this request needs carries nothing usable: missing, empty, carried more than once, or failing to parse in the shape this validator requires for it (an unparseable SPIFFE id, a server-name header that doesn't end in the configured cluster-suffix with exactly two labels before it, and so on). See Prerequisites above for which values a given request needs, and `server.name.header.value.required` for the one case that can be configured to skip instead;
* both namespace sources are configured and disagree;
* `audience.path.prefix` is configured and a custom-form entry's path never contains it as its own segment (or contiguous run of segments), so namespace and service-name cannot be located;
* `enforce.act.sub.service-account.matches.source.spiffeid` is `true` and the most recent actor in the token's `act` chain does not match the source SPIFFE id's namespace and service-account name, including when the `act` claim's value is not a JSON object at all, or when the actor subject cannot be read as a service-account subject and `enforce.act.sub.is.service.account` is `true` -- unless the request's source identity names a configured ingress source and `enforce.act.sub.except.for.ingress.source` is `true`, which skips all of these;
* no `aud` entry both parses as a supported URL shape (DNS form, custom form, or either depending on `dns.format.enabled`) and matches every segment this validator is configured to check (or, with `require-all-audiences-match=true`, any entry fails to).

A token with no `act` claim is validated against the fixed `knox.token.audiences` list instead of all of the above only when `validate.audiences.without.act.claim` is set to `false`.
