/**
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements. See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership. The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License. You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied. See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package org.apache.fineract.infrastructure.security.access;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.apache.fineract.useradministration.domain.AppUser;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Logs who read which customer record: a client, group, centre, savings, deposit, share or loan account (any of its
 * sub-resources: transactions, documents, identifiers...), a list of clients, a report and a search. Only reads that
 * succeeded, by an authenticated user, and at most once per user and record within the dedup window, so a screen that
 * reloads, or the middleware reading the same customer over and over, does not flood the log. Reports and searches are
 * logged every time with their parameters. Writing the log never fails the request.
 */
@Slf4j
@RequiredArgsConstructor
public class ReadAccessAuditFilter extends OncePerRequestFilter {

    record Target(String eventType, String entityType, String entityRef, boolean dedup) {
    }

    private record Route(Pattern pattern, String entityType) {
    }

    private static final List<Route> RECORDS = List.of(new Route(Pattern.compile("^/api/v1/clients/(\\d+)(/.*)?$"), "CLIENT"),
            new Route(Pattern.compile("^/api/v1/clients/external-id/([^/]+)(/.*)?$"), "CLIENT"),
            new Route(Pattern.compile("^/api/v1/groups/(\\d+)(/.*)?$"), "GROUP"),
            new Route(Pattern.compile("^/api/v1/centers/(\\d+)(/.*)?$"), "CENTER"),
            new Route(Pattern.compile("^/api/v1/savingsaccounts/(\\d+)(/.*)?$"), "SAVINGSACCOUNT"),
            new Route(Pattern.compile("^/api/v1/savingsaccounts/external-id/([^/]+)(/.*)?$"), "SAVINGSACCOUNT"),
            new Route(Pattern.compile("^/api/v1/fixeddepositaccounts/(\\d+)(/.*)?$"), "FIXEDDEPOSITACCOUNT"),
            new Route(Pattern.compile("^/api/v1/recurringdepositaccounts/(\\d+)(/.*)?$"), "RECURRINGDEPOSITACCOUNT"),
            new Route(Pattern.compile("^/api/v1/shareaccounts/(\\d+)(/.*)?$"), "SHAREACCOUNT"),
            new Route(Pattern.compile("^/api/v1/loans/(\\d+)(/.*)?$"), "LOAN"),
            new Route(Pattern.compile("^/api/v1/loans/external-id/([^/]+)(/.*)?$"), "LOAN"));
    private static final Pattern REPORT = Pattern.compile("^/api/v1/runreports/([^/]+)$");
    private static final Pattern SEARCH = Pattern.compile("^/api/v1/search(/.*)?$");
    private static final Pattern CLIENT_LIST = Pattern.compile("^/api/v1/clients/?$");

    private final IpAccessStore store;
    private final AccessLogStore accessLog;
    /** When each (user, record) was last logged. */
    private final Map<String, LocalDateTime> lastLogged = new ConcurrentHashMap<>();

    @Override
    protected void doFilterInternal(final HttpServletRequest request, final HttpServletResponse response, final FilterChain chain)
            throws ServletException, IOException {
        chain.doFilter(request, response);
        if (!"GET".equalsIgnoreCase(request.getMethod()) || response.getStatus() < 200 || response.getStatus() >= 300) {
            return;
        }
        try {
            final Target target = target(IpAccessGuard.path(request), request.getQueryString());
            if (target == null) {
                return;
            }
            final Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
            if (authentication == null || !(authentication.getPrincipal() instanceof AppUser user)) {
                return;
            }
            final AccessSettings settings = this.store.settings();
            if (!settings.readAuditEnabled()) {
                return;
            }
            final LocalDateTime now = IpAccessStore.now();
            if (target.dedup() && settings.readAuditDedupMinutes() > 0) {
                final String tenant = ThreadLocalContextUtil.getTenant() == null ? ""
                        : ThreadLocalContextUtil.getTenant().getTenantIdentifier();
                final String key = tenant + "|" + user.getId() + "|" + target.entityType() + "|" + target.entityRef() + "|"
                        + target.eventType();
                final LocalDateTime last = this.lastLogged.get(key);
                if (last != null && last.plusMinutes(settings.readAuditDedupMinutes()).isAfter(now)) {
                    return;
                }
                if (this.lastLogged.size() > 200_000) {
                    this.lastLogged.clear();
                }
                this.lastLogged.put(key, now);
            }
            final ClientAddress.Current caller = ClientAddress.get();
            this.accessLog.record(target.eventType(), user.getId(), user.getUsername(), caller == null ? null : caller.ip(),
                    caller == null ? null : caller.userAgent(), target.entityType(), target.entityRef(),
                    IpAccessGuard.path(request) + (request.getQueryString() == null ? "" : "?" + request.getQueryString()));
        } catch (RuntimeException e) {
            log.warn("Access log: could not record a read; the request is unaffected", e);
        }
    }

    static Target target(final String path, final String query) {
        if (path == null) {
            return null;
        }
        for (final Route route : RECORDS) {
            final Matcher matcher = route.pattern().matcher(path);
            if (matcher.matches()) {
                final String ref = route.pattern().pattern().contains("external-id") ? "external-id:" + matcher.group(1) : matcher.group(1);
                return new Target(AccessLogStore.RECORD_VIEWED, route.entityType(), ref, true);
            }
        }
        final Matcher report = REPORT.matcher(path);
        if (report.matches()) {
            return new Target(AccessLogStore.REPORT_RUN, "REPORT", URLDecoder.decode(report.group(1), StandardCharsets.UTF_8), false);
        }
        if (SEARCH.matcher(path).matches()) {
            return new Target(AccessLogStore.SEARCH, null, null, false);
        }
        if (CLIENT_LIST.matcher(path).matches()) {
            return new Target(AccessLogStore.LIST_VIEWED, "CLIENT", query == null ? "" : AccessLogStore.cut(query, 100), true);
        }
        return null;
    }
}
