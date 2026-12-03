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
<!---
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
--->

### Audit ###

The Audit facility within the Knox Gateway introduces functionality for tracking actions that are executed by Knox per user's request or that are produced by Knox internal events like topology deploy, etc.
The Knox Audit module is based on [Apache log4j](http://logging.apache.org/log4j/1.2/).

#### Configuration needed ####

Out of the box, the Knox Gateway includes preconfigured auditing capabilities. To change its configuration please read the following sections.

#### Where audit logs go ####

The Audit module is preconfigured to write audit records to the log file `{GATEWAY_HOME}/log/gateway-audit.log`.

This behavior can be changed in the `{GATEWAY_HOME}/conf/gateway-log4j.properties` file. `app.audit.file` can be used to change the location. The `log4j.appender.auditfile.*` properties can be used for further customization. For detailed information read the [Apache log4j](http://logging.apache.org/log4j/1.2/) documentation.

#### Audit format ####

Out of the box, the audit record format is defined by `org.apache.knox.gateway.audit.log4j.layout.AuditLayout`.
Its structure is as follows:

    EVENT_PUBLISHING_TIME ROOT_REQUEST_ID|PARENT_REQUEST_ID|REQUEST_ID|LOGGER_NAME|TARGET_SERVICE_NAME|USER_NAME|PROXY_USER_NAME|SYSTEM_USER_NAME|ACTION|RESOURCE_TYPE|RESOURCE_NAME|OUTCOME|LOGGING_MESSAGE

The audit record format can be changed by setting `log4j.appender.auditfile.layout` property in `{GATEWAY_HOME}/conf/gateway-log4j.properties` to another class that extends `org.apache.log4j.Layout` or its subclasses.

For detailed information read [Apache log4j](http://logging.apache.org/log4j/1.2/).

##### How to interpret audit log #####

Component | Description
---------|-----------
EVENT_PUBLISHING_TIME | Time when audit record was published.
ROOT_REQUEST_ID       | The root request ID if this is a sub-request. Currently it is empty.
PARENT_REQUEST_ID     | The parent request ID if this is a sub-request. Currently it is empty.
REQUEST_ID            | A unique value representing the current, active request. If the current request id value is different from the current parent request id value then the current request id value is moved to the parent request id before it is replaced by the provided request id. If the root request id is not set it will be set with the first non-null value of either the parent request id or the passed request id.
LOGGER_NAME           | The name of the logger
TARGET_SERVICE_NAME   | Name of Hadoop service. Can be empty if audit record is not linked to any Hadoop service, for example, audit record for topology deployment.
USER_NAME             | Name of user that initiated session with Knox
PROXY_USER_NAME       | Mapped user name. For detailed information read #[Identity Assertion].
SYSTEM_USER_NAME      | Currently is empty.
ACTION                | Type of action that was executed. Following actions are defined: authentication, authorization, redeploy, deploy, load, undeploy, identity-mapping, dispatch, access, webshell, delegation-lifecycle, token-exchange, audience-validation.
RESOURCE_TYPE         | Type of resource for which action was executed. Following resource types are defined: uri, topology, principal, process, trusted-issuer, delegation-policy.
RESOURCE_NAME         | Name of resource. For resource of type topology it is name of topology. For resource of type uri it is inbound or dispatch request path. For resource of type principal it is a name of mapped user.
OUTCOME               | Action result type. Following outcomes are defined: success, failure, unavailable, warning.
LOGGING_MESSAGE       | Logging message. Contains additional tracking information.

##### The audience-validation record's message #####

A record whose ACTION is `audience-validation` carries a space-separated list of
`name=value` fields in LOGGING_MESSAGE. A value containing whitespace or a double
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
token_id               | The `knox.id` claim, truncated for display. Empty for a token Knox did not mint.
token_jti              | The `jti` claim, or `sha256:` followed by sixteen hex characters of the SHA-256 of the token's signature when the token carries no `jti`. Knox sets no `jti`, so a Knox-minted token always takes the fallback. Searching for `token_id=` finds tokens Knox did not mint, `token_jti=sha256:` finds tokens whose issuer set no `jti`, and both on one line means neither identifier was available.
sub                    | The token's subject.
act_chain              | The token's actor chain, most recent actor first. Token field, so present only for a delegation token.
act_unreadable         | The raw `act` claim, when the claim is present but no actor chain can be read from it, so that what the corrupt value held is recoverable. An absent claim omits `act_chain` altogether, so an empty `act_chain` already means the claim was present and unreadable.
aud                    | The `aud` claim as presented, comma-joined. Empty when the token carries none.
dest_service           | The destination server-name header's value. Request context field.
dest_spiffe_id         | The destination SPIFFE-id header's value. Request context field.
dest_path              | The trusted request path: the normalized value that was compared when the path header was usable, and the raw value that arrived when it was not. Request context field. Any query string or fragment is removed, since those can carry credentials; note that a value configured to arrive as a full URL is not otherwise reduced, so userinfo in one would be recorded.
dest_url               | The trusted request URL, present when the path header is configured *and* `request.audience.k8s.path.header.from.url` is true, that being the configuration in which the header's value is the whole URL. Query string and fragment removed.
source_spiffe_id       | The source SPIFFE-id header's value, identifying the calling workload. Request context field.
skipped                | Comparisons the check could not make, comma-joined: `dest_service_name` and `act_sub_source_match`. Outcome field, so absent when nothing was skipped. Each value is produced by one of the relaxations described in [Request Audience Validator](config_request_audience_validator.md); both can appear on one record.
reason                 | On failure only. A stable code, today always `audience_invalid`.
detail                 | On failure only. The validator's own rejection message.

The inbound request path is not a message field: it is already this record's
RESOURCE_NAME column.

Every value above is read from the request or from the token *before* the token's
signature has been verified: the audience check runs after the expiry and
token-state checks but before the not-before, token-enabled and idle-timeout
checks and before signature verification. A request that produced an
`audience-validation` record with OUTCOME `success` can therefore still be
rejected afterwards, for a bad signature, a disabled token, an exceeded idle
timeout, or a not-before time in the future. Such a rejection is recorded under
ACTION `authentication` only for a delegation token; for a token with no `act`
claim, the `audience-validation` record is the only record the request leaves.

#### Audit log rotation ####

Audit logging is preconfigured with `org.apache.log4j.DailyRollingFileAppender`.
[Apache log4j](http://logging.apache.org/log4j/1.2/) contains information about other Appenders.

#### How to change the audit level or disable it ####

All audit messages are logged at `INFO` level and this behavior can't be changed.

Disabling auditing can be done by decreasing the log level for the Audit appender or setting it to `OFF`.
