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
Metadata API
===

The Metadata API (`KNOX-METADATA` service) exposes read-only information about the gateway: general proxy information, the gateway's public TLS certificate, the topologies and services that are exposed, and home page profiles. The Knox Home Page is built on top of this API.

### Setup

The service is enabled by adding the `KNOX-METADATA` role to a topology:

```xml
<service>
    <role>KNOX-METADATA</role>
</service>
```

Knox ships it in two topologies:

* `metadata`: protected by the Shiro provider (HTTP Basic authentication against LDAP)
* `homepage`: protected by the SSO Cookie provider and used by the Knox Home Page

All endpoints require an authenticated user. Configure an authentication provider in every topology that exposes the service.

The base URL is:

    https://{gateway-host}:{gateway-port}/{gateway-path}/{topology}/api/v1/metadata

For example, `https://localhost:8443/gateway/metadata/api/v1/metadata`.

Unless stated otherwise, endpoints return JSON or XML depending on the `Accept` header.

### Endpoints

#### General Proxy Information

`GET /info`

Returns the gateway version, hostname, Admin UI and WebShell URLs, and which features are enabled.

    curl -iku guest:guest-password -H 'Accept: application/json' \
      'https://localhost:8443/gateway/metadata/api/v1/metadata/info'

```json
{
   "generalProxyInfo" : {
      "version" : "3.1.0 (hash=...)",
      "hostname" : "knox-host",
      "adminUiUrl" : "https://localhost:8443/gateway/manager/admin-ui/",
      "webShellUrl" : "https://localhost:8443/gateway/homepage/webshell-ui/index.html",
      "adminApiBookUrl" : "https://knox.apache.org/books/knox-3-1-0/user-guide.html#Admin+API",
      "enableTokenManagement" : "false",
      "enableWebshell" : "false",
      "truststoreType" : "jks"
   }
}
```

`truststoreType` is the preferred keystore type for the [Public Certificate](#public-certificate) download: `bcfks` when FIPS mode is enabled with the BouncyCastle provider, `jks` otherwise.

#### Public Certificate

`GET /publicCert?type={pem|jks|bcfks}`

Downloads a truststore that clients can use to trust the gateway. The response is a file attachment named `gateway-client-trust.{type}`.

| Parameter | Description | Default |
|-----------|-------------|---------|
| `type` | `pem` for a PEM file, `jks` or `bcfks` for a keystore of that type. Any other value returns `400 Bad Request`. | `pem` |

The password of the JKS and BCFKS keystores is `changeit`. The `bcfks` type requires a BouncyCastle FIPS provider in the gateway JVM; without it the endpoint returns `503 Service Unavailable`.

    curl -ku guest:guest-password -o gateway-client-trust.pem \
      'https://localhost:8443/gateway/metadata/api/v1/metadata/publicCert?type=pem'

**Which certificate is returned**

* When SSL is enabled, the endpoint returns the gateway's TLS certificate chain from the identity keystore (`gateway.tls.keystore.path`, alias `gateway.tls.key.alias`). This is the same chain the gateway presents to clients.
* When SSL is disabled, it returns the certificate of the signing key (`gateway.signing.key.alias`).
* If the certificate cannot be read, the endpoint returns `503 Service Unavailable`.

**Knox behind a load balancer**

If clients reach Knox through a load balancer or another TLS-terminating proxy, they need to trust the load balancer's certificate rather than Knox's. To return the load balancer's certificate chain, list its host and port in `gateway-site.xml`:

```xml
<property>
    <name>gateway.metadata.publiccert.allowed.hosts</name>
    <value>lb.example.com:443</value>
</property>
```

| Property | Description | Default |
|----------|-------------|---------|
| `gateway.metadata.publiccert.allowed.hosts` | Comma-separated list of `host[:port]` entries. The port defaults to `443` and host matching is case-insensitive. When the host and port the client used to access Knox match an entry, Knox connects to that entry and returns the certificate chain it presents. Otherwise the gateway's own chain is returned. | empty |

The host and port are matched exactly. Add one entry for each hostname and port clients use, for example both the load balancer's DNS name and any alias.

**Upgrade note:** before Knox 3.1.0, this endpoint returned the certificate chain of the endpoint the client accessed, for example a load balancer in front of Knox. From 3.1.0 on, it returns the gateway's own TLS certificate chain by default. Deployments behind a load balancer that rely on the previous behavior must add the load balancer host and port to `gateway.metadata.publiccert.allowed.hosts` before upgrading.

#### Topologies

`GET /topologies` and `GET /topologies/{name}`

Returns the deployed topologies (or the one named, case-insensitive) with their API and UI services, service URLs and samples. Topologies listed in `knox.homepage.hidden.topologies` are omitted (default: `admin`, `manager`, `knoxsso`, `metadata`, `homepage`).

    curl -iku guest:guest-password -H 'Accept: application/json' \
      'https://localhost:8443/gateway/metadata/api/v1/metadata/topologies/sandbox'

```json
{
   "topologyInformations" : {
      "topologyInformation" : [ {
         "topology" : "sandbox",
         "pinned" : false,
         "apiServicesViewVersion" : "v1",
         "apiServices" : {
            "service" : [ {
               "context" : "/webhdfs",
               "description" : "An HTTP REST API which supports the complete FileSystem interface for HDFS.",
               "serviceName" : "WEBHDFS",
               "serviceUrls" : [ "https://localhost:8443/gateway/sandbox/webhdfs" ],
               "shortDesc" : "Web HDFS",
               "type" : "API",
               "version" : ""
            } ]
         },
         "uiServices" : {
            "service" : [ ]
         }
      } ]
   }
}
```

The output is affected by these `gateway-site.xml` properties:

| Property | Description |
|----------|-------------|
| `knox.homepage.hidden.topologies` | Comma-separated topologies to omit |
| `knox.homepage.pinned.topologies` | Comma-separated topologies returned with `"pinned" : true` |
| `knox.homepage.api.services.view.version` | Value returned as `apiServicesViewVersion` |
| `knox.homepage.group.ui.services` | Whether a service with several URLs is returned once with all its URLs, or once per URL |

#### Home Page Profiles

`GET /profiles/{profile}`

Returns the elements of a home page profile configured with `knox.homepage.profile.{profile}` in `gateway-site.xml`, as JSON. An unknown profile returns an empty object.

    curl -iku guest:guest-password \
      'https://localhost:8443/gateway/metadata/api/v1/metadata/profiles/token'

```json
{
  "gpi_tokens" : "true",
  "gpi_version" : "true",
  "gpi_webshell" : "false",
  "gpi_md_api" : "false",
  "gpi_cert" : "true",
  "gpi_admin_ui" : "false",
  "gpi_admin_api" : "false",
  "gpi_hostname" : "true",
  "topologies" : ""
}
```
