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
package org.apache.knox.gateway.service.metadata;

import static jakarta.ws.rs.core.MediaType.APPLICATION_JSON;
import static jakarta.ws.rs.core.MediaType.APPLICATION_OCTET_STREAM;
import static jakarta.ws.rs.core.MediaType.APPLICATION_XML;

import java.io.IOException;
import java.nio.file.Paths;
import java.security.KeyStore;
import java.security.KeyStoreException;
import java.security.NoSuchAlgorithmException;
import java.security.cert.Certificate;
import java.security.cert.CertificateException;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;

import jakarta.inject.Singleton;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.ResponseBuilder;
import jakarta.ws.rs.core.Response.Status;

import org.apache.knox.gateway.config.GatewayConfig;
import org.apache.knox.gateway.dto.HomePageProfile;
import org.apache.knox.gateway.fips.FipsUtils;
import org.apache.knox.gateway.i18n.messages.MessagesFactory;
import org.apache.knox.gateway.service.definition.Metadata;
import org.apache.knox.gateway.service.definition.ServiceDefinitionPair;
import org.apache.knox.gateway.services.GatewayServices;
import org.apache.knox.gateway.services.ServerInfoService;
import org.apache.knox.gateway.services.ServiceType;
import org.apache.knox.gateway.services.registry.ServiceDefinitionRegistry;
import org.apache.knox.gateway.services.security.AliasService;
import org.apache.knox.gateway.services.security.AliasServiceException;
import org.apache.knox.gateway.services.security.KeystoreService;
import org.apache.knox.gateway.services.security.KeystoreServiceException;
import org.apache.knox.gateway.services.security.token.impl.TokenMAC;
import org.apache.knox.gateway.services.topology.TopologyService;
import org.apache.knox.gateway.topology.Service;
import org.apache.knox.gateway.topology.Topology;
import org.apache.knox.gateway.util.JsonUtils;
import org.apache.knox.gateway.util.TruststorePasswordSetter;
import org.apache.knox.gateway.util.X509CertificateUtil;

import com.kstruct.gethostname4j.Hostname;

import io.swagger.annotations.Api;
import io.swagger.annotations.ApiOperation;

@Api(value = "metadata",  description = "RESTful API to interact with metadata.")
@Singleton
@Path("/api/v1/metadata")
public class KnoxMetadataResource {
  private static final MetadataServiceMessages LOG = MessagesFactory.get(MetadataServiceMessages.class);
  private static final String SNAPSHOT_VERSION_POSTFIX = "-SNAPSHOT";
  private static final Set<String> UNREAL_SERVICES = Collections.unmodifiableSet(new HashSet<>(Arrays.asList("NAMENODE", "JOBTRACKER", "RESOURCEMANAGERAPI")));

  private static final String CERT_TYPE_PEM = "pem";
  private static final String CERT_TYPE_JKS = "jks";
  private static final String CERT_TYPE_BCFKS = "bcfks";
  private static final Set<String> CERT_TYPES = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(CERT_TYPE_PEM, CERT_TYPE_JKS, CERT_TYPE_BCFKS)));
  private static final String LOCAL_CERT_SOURCE = "local";
  private static final String CLIENT_TRUST_FILE_PREFIX = "gateway-client-trust";

  private Set<String> pinnedTopologies;
  private final Map<String, java.nio.file.Path> certFilePaths = new ConcurrentHashMap<>();

  @Context
  private HttpServletRequest request;

  @ApiOperation(value="Get general proxy information", notes="Get general proxy information such as TLS Public Certificate, Knox Admin UI Url, etc...", response=GeneralProxyInformation.class)
  @GET
  @Produces({ APPLICATION_JSON, APPLICATION_XML })
  @Path("info")
  public GeneralProxyInformation getGeneralProxyInformation() {
    final GatewayServices gatewayServices = (GatewayServices) request.getServletContext().getAttribute(GatewayServices.GATEWAY_SERVICES_ATTRIBUTE);
    if (gatewayServices == null) {
      return GeneralProxyInformation.builder().build();
    }
    final GatewayConfig config = (GatewayConfig) request.getServletContext().getAttribute(GatewayConfig.GATEWAY_CONFIG_ATTRIBUTE);
    final ServerInfoService serverInfo = gatewayServices.getService(ServiceType.SERVER_INFO_SERVICE);
    final String baseGatewayUrl = getBaseGatewayUrl(config);

    return GeneralProxyInformation.builder()
        .version(serverInfo.getBuildVersion() + " (hash=" + serverInfo.getBuildHash() + ")")
        .hostname(Hostname.getHostname())
        .adminUiUrl(baseGatewayUrl + "/manager/admin-ui/")
        .webShellUrl(baseGatewayUrl + "/homepage/webshell-ui/index.html")
        .adminApiBookUrl(buildAdminApiBookUrl(serverInfo.getBuildVersion()))
        .enableTokenManagement(isTokenManagementEnabled(gatewayServices))
        .enableWebshell(config.isWebShellEnabled())
        .truststoreType(preferredTruststoreType())
        .build();
  }

  private boolean isTokenManagementEnabled(final GatewayServices gatewayServices) {
    try {
      final AliasService aliasService = gatewayServices.getService(ServiceType.ALIAS_SERVICE);
      final List<String> aliases = aliasService.getAliasesForCluster(AliasService.NO_CLUSTER_NAME);
      final boolean tokenManagementEnabled = aliases.contains(TokenMAC.KNOX_TOKEN_HASH_KEY_ALIAS_NAME);
      if (!tokenManagementEnabled) {
        LOG.tokenManagementDisabled();
      }
      return tokenManagementEnabled;
    } catch (AliasServiceException e) {
      LOG.failedToFetchGatewayAliasList(e.getMessage(), e);
      return false;
    }
  }

  private String buildAdminApiBookUrl(String buildVersion) {
    return String.format(Locale.ROOT, "https://knox.apache.org/books/knox-%s/user-guide.html#Admin+API", getAdminApiBookVersion(buildVersion));
  }

  private String preferredTruststoreType() {
    return FipsUtils.isFipsEnabledWithBCProvider() ? "bcfks" : "jks";
  }

  private String getAdminApiBookVersion(String buildVersion) {
    return buildVersion.replaceAll(SNAPSHOT_VERSION_POSTFIX, "").replaceAll("\\.", "-");
  }

  @GET
  @Produces(APPLICATION_OCTET_STREAM)
  @Path("publicCert")
  public Response getPublicCertification(@QueryParam("type") @DefaultValue("pem") String certType) throws Exception {
    if (!CERT_TYPES.contains(certType)) {
      return generateFailureFileDownloadResponse(Status.BAD_REQUEST, "Invalid certification type provided!");
    }
    final GatewayConfig config = (GatewayConfig) request.getServletContext().getAttribute(GatewayConfig.GATEWAY_CONFIG_ATTRIBUTE);
    final String certSource = resolveCertificateSource(config);
    final String cacheKey = certSource + "|" + certType;
    java.nio.file.Path certFilePath = getCachedCertificateFile(cacheKey);
    if (certFilePath == null) {
      synchronized (certFilePaths) {
        certFilePath = getCachedCertificateFile(cacheKey);
        if (certFilePath == null) {
          final Certificate[] certificateChain = config.isSSLEnabled() ? getPublicCertificates(certSource, config) : getSigningkeyCerts(config);
          if (certificateChain == null) {
            return generateFailureFileDownloadResponse(Status.SERVICE_UNAVAILABLE, "Could not generate public certificate");
          }
          certFilePath = generateCertificateFile(certificateChain, certType, getCertificateFilePath(certSource, certType, config));
          if (certFilePath == null) {
            return generateFailureFileDownloadResponse(Status.SERVICE_UNAVAILABLE,
                "Could not generate " + certType.toUpperCase(Locale.ROOT) + " public certificate");
          }
          certFilePaths.put(cacheKey, certFilePath);
        }
      }
    }
    return generateSuccessFileDownloadResponse(certFilePath, CLIENT_TRUST_FILE_PREFIX + "." + certType);
  }

  private String resolveCertificateSource(GatewayConfig config) {
    if (config.isSSLEnabled()) {
      final String requestedHost = request.getServerName() == null ? "" : request.getServerName().toLowerCase(Locale.ROOT);
      final String requestedEndpoint = requestedHost + ":" + request.getServerPort();
      for (String allowedEndpoint : config.getMetadataPublicCertAllowedHosts()) {
        if (allowedEndpoint.equals(requestedEndpoint)) {
          return allowedEndpoint;
        }
      }
    }
    return LOCAL_CERT_SOURCE;
  }

  private java.nio.file.Path getCachedCertificateFile(String cacheKey) {
    final java.nio.file.Path cached = certFilePaths.get(cacheKey);
    return cached != null && cached.toFile().exists() ? cached : null;
  }

  private java.nio.file.Path getCertificateFilePath(String certSource, String certType, GatewayConfig config) {
    final String fileName = LOCAL_CERT_SOURCE.equals(certSource)
        ? CLIENT_TRUST_FILE_PREFIX + "." + certType
        : CLIENT_TRUST_FILE_PREFIX + "-" + certSource.replaceAll("[^a-z0-9.-]", "_") + "." + certType;
    return Paths.get(config.getGatewaySecurityDir(), fileName);
  }

  private Certificate[] getSigningkeyCerts(final GatewayConfig config) throws Exception {
    final GatewayServices gatewayServices = (GatewayServices) request.getServletContext().getAttribute(GatewayServices.GATEWAY_SERVICES_ATTRIBUTE);
    final KeystoreService keystoreService = gatewayServices.getService(ServiceType.KEYSTORE_SERVICE);
    return keystoreService.getSigningKeystore().getCertificateChain(config.getSigningKeyAlias());
  }

  private Response generateSuccessFileDownloadResponse(java.nio.file.Path publicCertFilePath, String downloadFileName) {
    final ResponseBuilder responseBuilder = Response.ok(publicCertFilePath.toFile());
    responseBuilder.header("Content-Disposition", "attachment;filename=" + downloadFileName);
    return responseBuilder.build();
  }

  private Response generateFailureFileDownloadResponse(Status status, String errorMessage) {
    final ResponseBuilder responseBuilder = Response.status(status);
    responseBuilder.entity(errorMessage);
    return responseBuilder.build();
  }

  private Certificate[] getPublicCertificates(String certSource, GatewayConfig config) {
    final GatewayServices gatewayServices = (GatewayServices) request.getServletContext().getAttribute(GatewayServices.GATEWAY_SERVICES_ATTRIBUTE);
    if (gatewayServices == null) {
      return null;
    }
    return LOCAL_CERT_SOURCE.equals(certSource)
        ? getGatewayIdentityCertificates(gatewayServices, config)
        : fetchPublicCertificates(gatewayServices, certSource);
  }

  private Certificate[] getGatewayIdentityCertificates(GatewayServices gatewayServices, GatewayConfig config) {
    try {
      final KeystoreService keystoreService = gatewayServices.getService(ServiceType.KEYSTORE_SERVICE);
      final KeyStore identityKeystore = keystoreService.getKeystoreForGateway();
      if (identityKeystore == null) {
        return null;
      }
      final String identityKeyAlias = config.getIdentityKeyAlias();
      final Certificate[] certificateChain = identityKeystore.getCertificateChain(identityKeyAlias);
      if (certificateChain != null && certificateChain.length > 0) {
        return certificateChain;
      }
      final Certificate certificate = identityKeystore.getCertificate(identityKeyAlias);
      return certificate == null ? null : new Certificate[] { certificate };
    } catch (KeystoreServiceException | KeyStoreException e) {
      LOG.failedToFetchPublicCert(e.getMessage(), e);
      return null;
    }
  }

  private Certificate[] fetchPublicCertificates(GatewayServices gatewayServices, String allowedEndpoint) {
    try {
      final AliasService aliasService = gatewayServices.getService(ServiceType.ALIAS_SERVICE);
      final char[] trustStorePassword = aliasService.getPasswordFromAliasForGateway(TruststorePasswordSetter.TRUSTSTORE_PASSWORD_ALIAS);
      return X509CertificateUtil.fetchPublicCertsFromServer("https://" + allowedEndpoint, trustStorePassword, true, null);
    } catch (Exception e) {
      LOG.failedToFetchPublicCert(e.getMessage(), e);
      return null;
    }
  }

  private java.nio.file.Path generateCertificateFile(Certificate[] certificateChain, String certType, java.nio.file.Path certFilePath) {
    try {
      if (CERT_TYPE_PEM.equals(certType)) {
        X509CertificateUtil.writeCertificatesToFile(certificateChain, certFilePath.toFile());
      } else if (CERT_TYPE_JKS.equals(certType)) {
        X509CertificateUtil.writeCertificatesToJks(certificateChain, certFilePath.toFile(), null);
      } else {
        X509CertificateUtil.writeCertificatesToBcfks(certificateChain, certFilePath.toFile(), null);
      }
      return certFilePath.toFile().exists() ? certFilePath : null;
    } catch (IOException | KeyStoreException | NoSuchAlgorithmException | CertificateException e) {
      LOG.failedToGeneratePublicCert(certType.toUpperCase(Locale.ROOT), e.getMessage(), e);
      return null;
    }
  }

  private String getBaseGatewayUrl(GatewayConfig config) {
    return request.getRequestURL().substring(0, request.getRequestURL().length() - request.getRequestURI().length()) + "/" + config.getGatewayPath();
  }

  @GET
  @Produces({ APPLICATION_XML, APPLICATION_JSON })
  @Path("topologies")
  public TopologyInformationWrapper getTopologies() {
    return getTopologies(null);
  }

  @GET
  @Produces({ APPLICATION_XML, APPLICATION_JSON })
  @Path("topologies/{name}")
  public TopologyInformationWrapper getTopology(@PathParam("name") String topologyName) {
    return getTopologies(topologyName);
  }

  private TopologyInformationWrapper getTopologies(String topologyName) {
    final TopologyInformationWrapper topologies = new TopologyInformationWrapper();
    final GatewayServices gatewayServices = (GatewayServices) request.getServletContext().getAttribute(GatewayServices.GATEWAY_SERVICES_ATTRIBUTE);
    final GatewayConfig config = (GatewayConfig) request.getServletContext().getAttribute(GatewayConfig.GATEWAY_CONFIG_ATTRIBUTE);
    final ServiceDefinitionRegistry serviceDefinitionRegistry = gatewayServices.getService(ServiceType.SERVICE_DEFINITION_REGISTRY);
    final Set<String> hiddenTopologies = config.getHiddenTopologiesOnHomepage();
    if (gatewayServices != null) {
      final TopologyService topologyService = gatewayServices.getService(ServiceType.TOPOLOGY_SERVICE);
      for (Topology topology : topologyService.getTopologies()) {
        if (!hiddenTopologies.contains(topology.getName()) && (topologyName == null || topology.getName().equalsIgnoreCase(topologyName))) {
          Set<ServiceModel> apiServices = new HashSet<>();
          Set<ServiceModel> uiServices = new HashSet<>();
          topology.getServices().stream().filter(service -> !UNREAL_SERVICES.contains(service.getRole())).forEach(service -> {
            if (!service.getUrls().isEmpty()) {
              if(config.getGroupUIServicesOnHomepage()) {
                final ServiceModel serviceModel = getServiceModel(request, config.getGatewayPath(), topology.getName(), service, getServiceMetadata(serviceDefinitionRegistry, service), null);
                addService(apiServices, uiServices, serviceModel);
              } else {
                service.getUrls().forEach(serviceUrl -> {
                  final ServiceModel serviceModel = getServiceModel(request, config.getGatewayPath(), topology.getName(), service, getServiceMetadata(serviceDefinitionRegistry, service), serviceUrl);
                  addService(apiServices, uiServices, serviceModel);
                });
              }
            }
          });
          topologies.addTopology(topology.getName(), isPinnedTopology(topology.getName(), config), config.getApiServicesViewVersionOnHomepage(), new TreeSet<>(apiServices), new TreeSet<>(uiServices));
        }
      }
    }
    return topologies;
  }

  private void addService(Set<ServiceModel> apiServices, Set<ServiceModel> uiServices, ServiceModel model) {
    switch (model.getType()) {
      case UI -> uiServices.add(model);
      case API_AND_UI -> {
        uiServices.add(model);
        apiServices.add(model);
      }
      default -> apiServices.add(model);
    }
  }

  boolean isPinnedTopology(String topologyName, GatewayConfig config) {
    if (pinnedTopologies == null) {
      pinnedTopologies = config.getPinnedTopologiesOnHomepage();
    }
    return pinnedTopologies.contains(topologyName);
  }

  private Metadata getServiceMetadata(ServiceDefinitionRegistry serviceDefinitionRegistry, Service service) {
    final Optional<ServiceDefinitionPair> serviceDefinition = serviceDefinitionRegistry.getServiceDefinitions().stream()
        .filter(serviceDefinitionPair -> serviceDefinitionPair.getService().getRole().equalsIgnoreCase(service.getRole()))
        .filter(serviceDefinitionPair -> service.getVersion() == null || service.getVersion().toString().equalsIgnoreCase(serviceDefinitionPair.getService().getVersion()))
        .findFirst();
    return serviceDefinition.isPresent() ? serviceDefinition.get().getService().getMetadata() : null;
  }

  private ServiceModel getServiceModel(HttpServletRequest request, String gatewayPath, String topologyName, Service service, Metadata serviceMetadata, String serviceUrl) {
    final ServiceModel serviceModel = new ServiceModel();
    serviceModel.setRequest(request);
    serviceModel.setGatewayPath(gatewayPath);
    serviceModel.setTopologyName(topologyName);
    serviceModel.setService(service);
    serviceModel.setServiceMetadata(serviceMetadata);
    serviceModel.setServiceUrl(serviceUrl);
    return serviceModel;
  }

  @GET
  @Produces({ APPLICATION_JSON })
  @Path("profiles/{profile}")
  public String getProfile(@PathParam("profile") String profileName) {
    final GatewayConfig config = (GatewayConfig) request.getServletContext().getAttribute(GatewayConfig.GATEWAY_CONFIG_ATTRIBUTE);
    final Map<String, Collection<String>> configuredProfiles = config.getHomePageProfiles();
    if (configuredProfiles.containsKey(profileName.toLowerCase(Locale.getDefault()))) {
      final HomePageProfile profile = new HomePageProfile(configuredProfiles.get(profileName));
      return JsonUtils.renderAsJsonString(profile.getProfileElements());
    } else {
      return JsonUtils.renderAsJsonString(Collections.emptyMap());
    }
  }

}
