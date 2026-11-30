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
package org.apache.knox.gateway.webappsec.filter;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.FilterConfig;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;

/**
 * Cross-Origin Resource Sharing (CORS) filter for the WebAppSec provider.
 * <p>
 * It keeps the configuration parameters and the behavior of the javax-only
 * com.thetransactioncompany:cors-filter it replaces: requests from origins
 * that are not allowed are refused with 403, unsupported methods with 405,
 * preflight requests are answered by this filter, and non-CORS requests pass
 * through unless cors.allowGenericHttpRequests is false.
 * <p>
 * Parameter names are matched case-insensitively, because the WebAppSec
 * contributor lowercases them (cors.allowOrigin arrives as cors.alloworigin).
 */
public class CORSFilter implements Filter {
  static final String ALLOW_GENERIC_HTTP_REQUESTS = "cors.allowGenericHttpRequests";
  static final String ALLOW_ORIGIN = "cors.allowOrigin";
  static final String ALLOW_SUBDOMAINS = "cors.allowSubdomains";
  static final String SUPPORTED_METHODS = "cors.supportedMethods";
  static final String SUPPORTED_HEADERS = "cors.supportedHeaders";
  static final String EXPOSED_HEADERS = "cors.exposedHeaders";
  static final String SUPPORTS_CREDENTIALS = "cors.supportsCredentials";
  static final String MAX_AGE = "cors.maxAge";
  static final String TAG_REQUESTS = "cors.tagRequests";

  static final String ORIGIN = "Origin";
  static final String ACCESS_CONTROL_REQUEST_METHOD = "Access-Control-Request-Method";
  static final String ACCESS_CONTROL_REQUEST_HEADERS = "Access-Control-Request-Headers";
  static final String ACCESS_CONTROL_ALLOW_ORIGIN = "Access-Control-Allow-Origin";
  static final String ACCESS_CONTROL_ALLOW_CREDENTIALS = "Access-Control-Allow-Credentials";
  static final String ACCESS_CONTROL_ALLOW_METHODS = "Access-Control-Allow-Methods";
  static final String ACCESS_CONTROL_ALLOW_HEADERS = "Access-Control-Allow-Headers";
  static final String ACCESS_CONTROL_EXPOSE_HEADERS = "Access-Control-Expose-Headers";
  static final String ACCESS_CONTROL_MAX_AGE = "Access-Control-Max-Age";
  static final String VARY = "Vary";

  static final String TAG_IS_CORS_REQUEST = "cors.isCorsRequest";
  static final String TAG_ORIGIN = "cors.origin";
  static final String TAG_REQUEST_TYPE = "cors.requestType";
  static final String TAG_REQUEST_HEADERS = "cors.requestHeaders";

  private static final String ANY = "*";
  private static final Pattern LIST_SEPARATOR = Pattern.compile("\\s*,\\s*|\\s+");
  private static final Pattern HEADER_NAME = Pattern.compile("[!#$%&'*+.^_`|~0-9A-Za-z-]+");
  private static final String ERROR_PREFIX = "Cross-Origin Resource Sharing (CORS) Filter: ";

  private static final Set<String> CORS_RESPONSE_HEADERS = Set.of(
      ACCESS_CONTROL_ALLOW_ORIGIN, ACCESS_CONTROL_ALLOW_CREDENTIALS, ACCESS_CONTROL_ALLOW_METHODS,
      ACCESS_CONTROL_ALLOW_HEADERS, ACCESS_CONTROL_EXPOSE_HEADERS, ACCESS_CONTROL_MAX_AGE, VARY);

  enum RequestType { ACTUAL, PREFLIGHT, OTHER }

  private boolean allowGenericHttpRequests;
  private boolean allowAnyOrigin;
  private Set<String> allowedOrigins;
  private boolean allowSubdomains;
  private Set<String> supportedMethods;
  private String supportedMethodsValue;
  private boolean supportAnyHeader;
  private Set<String> supportedHeaders;
  private String supportedHeadersValue;
  private String exposedHeadersValue;
  private boolean supportsCredentials;
  private int maxAge;
  private boolean tagRequests;

  @Override
  public void init(FilterConfig filterConfig) throws ServletException {
    Map<String, String> params = getParams(filterConfig);

    allowGenericHttpRequests = getBoolean(params, ALLOW_GENERIC_HTTP_REQUESTS, true);

    allowedOrigins = new LinkedHashSet<>();
    for (String origin : parseList(params.getOrDefault(key(ALLOW_ORIGIN), ANY))) {
      if (ANY.equals(origin)) {
        allowAnyOrigin = true;
      } else {
        String normalized = normalizeOrigin(origin);
        if (normalized == null) {
          throw new ServletException("Bad origin URL in property " + ALLOW_ORIGIN + ": " + origin);
        }
        allowedOrigins.add(normalized);
      }
    }

    allowSubdomains = getBoolean(params, ALLOW_SUBDOMAINS, false);

    supportedMethods = new LinkedHashSet<>();
    for (String method : parseList(params.getOrDefault(key(SUPPORTED_METHODS), "GET, POST, HEAD, OPTIONS"))) {
      supportedMethods.add(method.toUpperCase(Locale.ROOT));
    }
    supportedMethodsValue = String.join(", ", supportedMethods);

    supportedHeaders = new LinkedHashSet<>();
    List<String> headers = parseList(params.getOrDefault(key(SUPPORTED_HEADERS), ANY));
    supportAnyHeader = headers.contains(ANY);
    if (!supportAnyHeader) {
      for (String header : validateHeaderNames(SUPPORTED_HEADERS, headers)) {
        supportedHeaders.add(header.toLowerCase(Locale.ROOT));
      }
      supportedHeadersValue = String.join(", ", headers);
    }

    exposedHeadersValue = String.join(", ",
        validateHeaderNames(EXPOSED_HEADERS, parseList(params.getOrDefault(key(EXPOSED_HEADERS), ""))));

    supportsCredentials = getBoolean(params, SUPPORTS_CREDENTIALS, true);

    String maxAgeValue = params.getOrDefault(key(MAX_AGE), "-1").trim();
    try {
      maxAge = Integer.parseInt(maxAgeValue);
    } catch (NumberFormatException e) {
      throw new ServletException("Bad integer value in property " + MAX_AGE + ": " + maxAgeValue, e);
    }

    tagRequests = getBoolean(params, TAG_REQUESTS, false);
  }

  @Override
  public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
      throws IOException, ServletException {
    if (!(request instanceof HttpServletRequest) || !(response instanceof HttpServletResponse)) {
      throw new ServletException("Cannot filter non-HTTP requests/responses");
    }
    HttpServletRequest httpRequest = (HttpServletRequest) request;
    HttpServletResponse httpResponse = (HttpServletResponse) response;

    RequestType type = detectRequestType(httpRequest);
    if (tagRequests) {
      tag(httpRequest, type);
    }

    switch (type) {
      case ACTUAL:
        if (handleActualRequest(httpRequest, httpResponse)) {
          chain.doFilter(httpRequest, new CORSResponseWrapper(httpResponse));
        }
        break;
      case PREFLIGHT:
        handlePreflightRequest(httpRequest, httpResponse);
        break;
      default:
        if (allowGenericHttpRequests) {
          chain.doFilter(httpRequest, httpResponse);
        } else {
          sendError(httpResponse, HttpServletResponse.SC_FORBIDDEN, "Generic HTTP requests not allowed");
        }
        break;
    }
  }

  @Override
  public void destroy() {
  }

  /*
   * A request without Origin, or whose Origin is the requested host itself, is not a CORS request.
   */
  static RequestType detectRequestType(HttpServletRequest request) {
    String origin = request.getHeader(ORIGIN);
    if (origin == null) {
      return RequestType.OTHER;
    }
    String host = request.getHeader("Host");
    if (host != null && isSameOrigin(origin, request.getScheme() + "://" + host)) {
      return RequestType.OTHER;
    }
    if (request.getHeader(ACCESS_CONTROL_REQUEST_METHOD) != null && "OPTIONS".equalsIgnoreCase(request.getMethod())) {
      return RequestType.PREFLIGHT;
    }
    return RequestType.ACTUAL;
  }

  private boolean handleActualRequest(HttpServletRequest request, HttpServletResponse response) throws IOException {
    String origin = request.getHeader(ORIGIN);
    if (!isAllowedOrigin(origin)) {
      sendError(response, HttpServletResponse.SC_FORBIDDEN, "CORS origin denied");
      return false;
    }
    if (!supportedMethods.contains(request.getMethod().toUpperCase(Locale.ROOT))) {
      sendError(response, HttpServletResponse.SC_METHOD_NOT_ALLOWED, "Unsupported HTTP method");
      return false;
    }
    addAllowOriginHeaders(response, origin);
    if (!exposedHeadersValue.isEmpty()) {
      response.addHeader(ACCESS_CONTROL_EXPOSE_HEADERS, exposedHeadersValue);
    }
    return true;
  }

  private void handlePreflightRequest(HttpServletRequest request, HttpServletResponse response) throws IOException {
    String origin = request.getHeader(ORIGIN);
    if (!isAllowedOrigin(origin)) {
      sendError(response, HttpServletResponse.SC_FORBIDDEN, "CORS origin denied");
      return;
    }

    String requestedMethod = request.getHeader(ACCESS_CONTROL_REQUEST_METHOD).trim().toUpperCase(Locale.ROOT);
    String requestedHeadersValue = request.getHeader(ACCESS_CONTROL_REQUEST_HEADERS);
    List<String> requestedHeaders = new ArrayList<>();
    if (requestedHeadersValue != null) {
      for (String header : requestedHeadersValue.split(",")) {
        String trimmed = header.trim();
        if (trimmed.isEmpty()) {
          continue;
        }
        if (!HEADER_NAME.matcher(trimmed).matches()) {
          sendError(response, HttpServletResponse.SC_BAD_REQUEST,
              "Invalid preflight CORS request: Bad request header value");
          return;
        }
        requestedHeaders.add(trimmed);
      }
    }

    if (!supportedMethods.contains(requestedMethod)) {
      sendError(response, HttpServletResponse.SC_METHOD_NOT_ALLOWED, "Unsupported HTTP method");
      return;
    }
    if (!supportAnyHeader) {
      for (String header : requestedHeaders) {
        if (!supportedHeaders.contains(header.toLowerCase(Locale.ROOT))) {
          sendError(response, HttpServletResponse.SC_FORBIDDEN, "Unsupported HTTP request header");
          return;
        }
      }
    }

    addAllowOriginHeaders(response, origin);
    if (maxAge > 0) {
      response.addHeader(ACCESS_CONTROL_MAX_AGE, Integer.toString(maxAge));
    }
    response.addHeader(ACCESS_CONTROL_ALLOW_METHODS, supportedMethodsValue);
    if (supportAnyHeader) {
      // Any header is supported: echo what the browser asked for
      if (requestedHeadersValue != null) {
        response.addHeader(ACCESS_CONTROL_ALLOW_HEADERS, requestedHeadersValue);
      }
    } else if (!supportedHeadersValue.isEmpty()) {
      response.addHeader(ACCESS_CONTROL_ALLOW_HEADERS, supportedHeadersValue);
    }
  }

  private void addAllowOriginHeaders(HttpServletResponse response, String origin) {
    if (supportsCredentials) {
      // "*" is not valid with credentials, so the origin is echoed back
      response.addHeader(ACCESS_CONTROL_ALLOW_ORIGIN, origin);
      response.addHeader(ACCESS_CONTROL_ALLOW_CREDENTIALS, "true");
      response.addHeader(VARY, ORIGIN);
    } else if (allowAnyOrigin) {
      response.addHeader(ACCESS_CONTROL_ALLOW_ORIGIN, ANY);
    } else {
      response.addHeader(ACCESS_CONTROL_ALLOW_ORIGIN, origin);
      response.addHeader(VARY, ORIGIN);
    }
  }

  private boolean isAllowedOrigin(String origin) {
    if (allowAnyOrigin) {
      return true;
    }
    String normalized = normalizeOrigin(origin);
    if (normalized == null) {
      return false;
    }
    if (allowedOrigins.contains(normalized)) {
      return true;
    }
    return allowSubdomains && isAllowedSubdomainOrigin(normalized);
  }

  /*
   * https://sub.example.com is a subdomain origin of https://example.com: same scheme,
   * and the host[:port] ends with "." followed by the allowed host[:port].
   */
  private boolean isAllowedSubdomainOrigin(String normalizedOrigin) {
    int separator = normalizedOrigin.indexOf("://");
    String scheme = normalizedOrigin.substring(0, separator);
    String suffix = normalizedOrigin.substring(separator + 3);
    for (String allowed : allowedOrigins) {
      int allowedSeparator = allowed.indexOf("://");
      if (scheme.equals(allowed.substring(0, allowedSeparator))
          && suffix.endsWith("." + allowed.substring(allowedSeparator + 3))) {
        return true;
      }
    }
    return false;
  }

  /*
   * Returns scheme://host[:port] with the scheme and host lowercased, or null if the value
   * is not an origin with both a scheme and a host.
   */
  static String normalizeOrigin(String origin) {
    if (origin == null) {
      return null;
    }
    try {
      URI uri = new URI(origin.trim());
      if (uri.getScheme() == null || uri.getHost() == null) {
        return null;
      }
      String normalized = uri.getScheme().toLowerCase(Locale.ROOT) + "://" + uri.getHost().toLowerCase(Locale.ROOT);
      return uri.getPort() == -1 ? normalized : normalized + ":" + uri.getPort();
    } catch (URISyntaxException e) {
      return null;
    }
  }

  private static boolean isSameOrigin(String origin, String requestOrigin) {
    try {
      URI originUri = new URI(origin.trim());
      URI requestUri = new URI(requestOrigin);
      return originUri.getScheme() != null
          && originUri.getScheme().equalsIgnoreCase(requestUri.getScheme())
          && originUri.getHost() != null
          && originUri.getHost().equalsIgnoreCase(requestUri.getHost())
          && effectivePort(originUri) == effectivePort(requestUri);
    } catch (URISyntaxException e) {
      return origin.equals(requestOrigin);
    }
  }

  private static int effectivePort(URI uri) {
    if (uri.getPort() != -1) {
      return uri.getPort();
    }
    return "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
  }

  private static void tag(HttpServletRequest request, RequestType type) {
    switch (type) {
      case ACTUAL:
        request.setAttribute(TAG_IS_CORS_REQUEST, true);
        request.setAttribute(TAG_ORIGIN, request.getHeader(ORIGIN));
        request.setAttribute(TAG_REQUEST_TYPE, "actual");
        break;
      case PREFLIGHT:
        request.setAttribute(TAG_IS_CORS_REQUEST, true);
        request.setAttribute(TAG_ORIGIN, request.getHeader(ORIGIN));
        request.setAttribute(TAG_REQUEST_TYPE, "preflight");
        request.setAttribute(TAG_REQUEST_HEADERS, request.getHeader(ACCESS_CONTROL_REQUEST_HEADERS));
        break;
      default:
        request.setAttribute(TAG_IS_CORS_REQUEST, false);
        break;
    }
  }

  private static void sendError(HttpServletResponse response, int status, String message) throws IOException {
    response.setStatus(status);
    response.resetBuffer();
    response.setContentType("text/plain");
    response.getWriter().println(ERROR_PREFIX + message);
  }

  private static Map<String, String> getParams(FilterConfig filterConfig) {
    Map<String, String> params = new HashMap<>();
    Enumeration<String> names = filterConfig.getInitParameterNames();
    if (names != null) {
      for (String name : Collections.list(names)) {
        params.put(key(name), filterConfig.getInitParameter(name));
      }
    }
    return params;
  }

  private static String key(String name) {
    return name.toLowerCase(Locale.ROOT);
  }

  private static boolean getBoolean(Map<String, String> params, String name, boolean defaultValue)
      throws ServletException {
    String value = params.get(key(name));
    if (value == null) {
      return defaultValue;
    }
    String trimmed = value.trim();
    if ("true".equalsIgnoreCase(trimmed)) {
      return true;
    }
    if ("false".equalsIgnoreCase(trimmed)) {
      return false;
    }
    throw new ServletException("Bad boolean value in property " + name + ": " + value);
  }

  private static List<String> parseList(String value) {
    List<String> items = new ArrayList<>();
    if (value != null) {
      for (String item : LIST_SEPARATOR.split(value.trim())) {
        if (!item.isEmpty()) {
          items.add(item);
        }
      }
    }
    return items;
  }

  private static List<String> validateHeaderNames(String property, List<String> headers) throws ServletException {
    for (String header : headers) {
      if (!HEADER_NAME.matcher(header).matches()) {
        throw new ServletException("Bad header field name in property " + property + ": " + header);
      }
    }
    return headers;
  }

  /**
   * Keeps the CORS response headers when a downstream component resets the response.
   */
  static class CORSResponseWrapper extends HttpServletResponseWrapper {
    CORSResponseWrapper(HttpServletResponse response) {
      super(response);
    }

    @Override
    public void reset() {
      Map<String, Collection<String>> corsHeaders = new HashMap<>();
      for (String name : getHeaderNames()) {
        if (CORS_RESPONSE_HEADERS.contains(name)) {
          corsHeaders.put(name, new ArrayList<>(getHeaders(name)));
        }
      }
      super.reset();
      for (Map.Entry<String, Collection<String>> header : corsHeaders.entrySet()) {
        for (String value : header.getValue()) {
          addHeader(header.getKey(), value);
        }
      }
    }
  }
}
