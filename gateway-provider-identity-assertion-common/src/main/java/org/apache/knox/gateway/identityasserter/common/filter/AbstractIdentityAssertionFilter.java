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
package org.apache.knox.gateway.identityasserter.common.filter;

import java.io.IOException;
import java.security.Principal;
import java.security.PrivilegedActionException;
import java.security.PrivilegedExceptionAction;
import java.util.Arrays;
import java.util.Set;

import javax.security.auth.Subject;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;

import org.apache.knox.gateway.IdentityAsserterMessages;
import org.apache.knox.gateway.audit.api.Action;
import org.apache.knox.gateway.audit.api.ActionOutcome;
import org.apache.knox.gateway.audit.api.AuditContext;
import org.apache.knox.gateway.audit.api.AuditService;
import org.apache.knox.gateway.audit.api.AuditServiceFactory;
import org.apache.knox.gateway.audit.api.Auditor;
import org.apache.knox.gateway.audit.api.ResourceType;
import org.apache.knox.gateway.audit.log4j.audit.AuditConstants;
import org.apache.knox.gateway.filter.security.AbstractIdentityAssertionBase;
import org.apache.knox.gateway.i18n.GatewaySpiResources;
import org.apache.knox.gateway.i18n.messages.MessagesFactory;
import org.apache.knox.gateway.i18n.resources.ResourcesFactory;
import org.apache.knox.gateway.security.ActorChainPrincipal;
import org.apache.knox.gateway.security.GroupPrincipal;
import org.apache.knox.gateway.security.ImpersonatedPrincipal;
import org.apache.knox.gateway.security.PrimaryPrincipal;
import org.apache.knox.gateway.security.SubjectUtils;
import org.apache.knox.gateway.security.TokenExchangePrincipal;
import org.apache.knox.gateway.security.TokenIdPrincipal;
import org.apache.knox.gateway.security.TokenProvenancePrincipal;

public abstract class AbstractIdentityAssertionFilter extends AbstractIdentityAssertionBase implements Filter {

  private IdentityAsserterMessages LOG = MessagesFactory.get(IdentityAsserterMessages.class);

  private static final GatewaySpiResources RES = ResourcesFactory.get( GatewaySpiResources.class );
  private static AuditService auditService = AuditServiceFactory.getAuditService();
  private static Auditor auditor = auditService.getAuditor(
        AuditConstants.DEFAULT_AUDITOR_NAME, AuditConstants.KNOX_SERVICE_NAME,
        AuditConstants.KNOX_COMPONENT_NAME );

  public AbstractIdentityAssertionFilter() {
    super();
  }

  /**
   * This method returns a String[] of new group principal names to use
   * based on implementation specific mapping or lookup mechanisms.
   * Returning null means that whatever set of GroupPrincipals is in the
   * provided Subject is sufficient to use and no additional mapping is required.
   *
   * @param mappedPrincipalName username for the authenticated identity - post mapUserPrincipal mapping.
   * @param subject             the existing Subject from the authentication event which may or may not contain GroupPrincipals.
   * @param request             the request which may or may not be decorated with extra attributes (e.g. if LDAP roles lookup happened already)
   * @return String[] of new principal names to use as GroupPrincipals or null.
   */
  public abstract String[] mapGroupPrincipals(String mappedPrincipalName, Subject subject, ServletRequest request);

  /**
   * This method is used to map the username of the authenticated identity to some other
   * principal name based on an implementation specific mechanism. It will either return
   * a new principal name or the provided principal name if there is no mapping required.
   * @param principalName principal to try to map
   * @return new username or the provided principalName
   */
  public abstract String mapUserPrincipal(String principalName);

  protected void continueChainAsPrincipal(HttpServletRequestWrapper request, ServletResponse response,
      FilterChain chain, String mappedPrincipalName, String[] groups) throws IOException,
      ServletException {
        Subject subject;
        Principal impersonationPrincipal;

        // get the current subject and determine whether we need another doAs with
        // an impersonatedPrincipal and/or mapped group principals
        boolean impersonationNeeded = false;
        boolean groupsMapped;

        // look up the current Java Subject and assosciated group principals
        Subject currentSubject = SubjectUtils.getCurrentSubject();
        if (currentSubject == null) {
          LOG.subjectNotAvailable();
          throw new IllegalStateException("Required Subject Missing");
        }

        // RFC 8693: Check if this is a token exchange request
        // For token exchange, we need to apply local policy mapping to the subject identity
        // BEFORE using it for impersonation. This ensures topology configuration takes precedence.
        TokenExchangePrincipal tokenExchangePrincipal = SubjectUtils.getTokenExchangePrincipal(currentSubject);
        if (tokenExchangePrincipal != null) {
          // Get the subject identity from token exchange
          String tokenExchangeSubject = tokenExchangePrincipal.getSubjectPrincipalName();

          // Apply local policy mapping to the subject identity
          // This allows topology configuration to map external identities to local ones
          String mappedTokenExchangeSubject = mapUserPrincipal(tokenExchangeSubject);

          // Use the mapped subject as the identity to impersonate
          // This respects local policy while honoring the token exchange semantics
          mappedPrincipalName = mappedTokenExchangeSubject;
        }

        String primaryPrincipalName = SubjectUtils.getPrimaryPrincipalName(currentSubject);
        if (primaryPrincipalName != null) {
          if (!primaryPrincipalName.equals(mappedPrincipalName)) {
            impersonationNeeded = true;
            AuditContext context = auditService.getContext();
            context.setProxyUsername( mappedPrincipalName );
            auditService.attachContext(context);
            auditor.audit( Action.IDENTITY_MAPPING, primaryPrincipalName,
                ResourceType.PRINCIPAL, ActionOutcome.SUCCESS, RES.effectiveUser(mappedPrincipalName) );
          }
        } else {
          // something is amiss - authentication/federation providers should have run
          // before identity assertion and should have ensured that the appropriate
          // principals were added to the current subject
          // TODO: log as appropriate
          primaryPrincipalName = ((HttpServletRequest) request).getUserPrincipal().getName();
        }

        final Set<?> currentGroups = SubjectUtils.getGroupPrincipals(currentSubject);
        groupsMapped = groups != null || !currentGroups.isEmpty();

        if (impersonationNeeded || groupsMapped) {
          // gonna need a new subject and doAs
          subject = new Subject();
          subject.getPrincipals().add(new PrimaryPrincipal(primaryPrincipalName));

          // map group principals from current Subject into newly created Subject
          for (Object obj : currentGroups) {
            subject.getPrincipals().add((Principal)obj);
          }

          if (impersonationNeeded) {
            impersonationPrincipal = new ImpersonatedPrincipal(mappedPrincipalName);
            subject.getPrincipals().add(impersonationPrincipal);
          }
          if (groupsMapped) {
            addMappedGroupsToSubject(mappedPrincipalName, groups, subject);
          }

          final Set<TokenIdPrincipal> tokenIdPrincipals = SubjectUtils.getTokenIdPrincipals(currentSubject);
          subject.getPrincipals().addAll(tokenIdPrincipals);

          // RFC 8693 Token Exchange: Preserve ActorChainPrincipal from the current subject
          // This ensures the delegation chain is maintained through identity assertion
          final Set<ActorChainPrincipal> actorChainPrincipals = SubjectUtils.getActorChainPrincipal(currentSubject, subject);
          subject.getPrincipals().addAll(actorChainPrincipals);

          // KNOX-3623: preserve the sticky knox_token_provenance origin issuer so a downstream sink
          // (e.g. KnoxIDF client registration) can still refuse a laundered token after reassertion
          final Set<TokenProvenancePrincipal> tokenProvenancePrincipals = SubjectUtils.getTokenProvenancePrincipals(currentSubject);
          subject.getPrincipals().addAll(tokenProvenancePrincipals);

          // RFC 8693 Token Exchange: Preserve TokenExchangePrincipal for audit trail
          if (tokenExchangePrincipal != null) {
            subject.getPrincipals().add(tokenExchangePrincipal);
          }

          /* Preservice caller's captured auth token as credential (and not as principal) */
          subject.getPrivateCredentials().addAll(SubjectUtils.getAuthTokenCredentials(currentSubject));

          doAs(request, response, chain, subject);
        }
        else {
          doFilterInternal(request, response, chain);
        }
      }

    private void doAs(final ServletRequest request, final ServletResponse response, final FilterChain chain, Subject subject)
      throws IOException, ServletException {
    try {
      Subject.doAs(
        subject,
        new PrivilegedExceptionAction<Object>() {
          @Override
          public Object run() throws Exception {
            doFilterInternal(request, response, chain);
            return null;
          }
        });
    }
    catch (PrivilegedActionException e) {
      Throwable t = e.getCause();
      if (t instanceof IOException) {
        throw (IOException) t;
      }
      else if (t instanceof ServletException) {
        throw (ServletException) t;
      }
      else {
        throw new ServletException(t);
      }
    }
  }

  private void addMappedGroupsToSubject(String mappedPrincipalName, String[] groups, Subject subject) {
    if (groups != null) {
      auditor.audit( Action.IDENTITY_MAPPING, mappedPrincipalName, ResourceType.PRINCIPAL,
          ActionOutcome.SUCCESS, RES.groupsList( Arrays.toString( groups ) ) );

      for (String group : groups) {
        subject.getPrincipals().add(new GroupPrincipal(group));
      }
    }
  }

  private void doFilterInternal(ServletRequest request, ServletResponse response, FilterChain chain)
      throws IOException, ServletException {
    chain.doFilter(request, response);
  }
}
