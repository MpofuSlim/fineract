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

import jakarta.servlet.http.HttpServletRequest;
import java.net.InetAddress;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.fineract.infrastructure.security.access.IpAccessStore.Snapshot;
import org.apache.fineract.infrastructure.security.filter.RequestAccessGuard;
import org.springframework.stereotype.Component;

/**
 * The first check of every API request, before any credential is read: resolves the caller's address (kept for the rest
 * of the request in {@link ClientAddress}), refuses a blocked address, and, while the tenant's allow-list is enforced,
 * an address outside it. Internal addresses (the deployment's own network) are never held to the allow-list. Fails
 * open: a fault here is logged and the request goes on, held to every other check.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class IpAccessGuard implements RequestAccessGuard {

    static final String BLOCKED = "error.msg.ip.blocked";
    static final String NOT_ALLOWED = "error.msg.ip.not.allowed";
    private static final Duration REFUSAL_LOG_EVERY = Duration.ofMinutes(15);

    private final ClientAddressResolver resolver;
    private final IpAccessStore store;
    private final AccessLogStore accessLog;
    /** When each refused address was last logged, so a refused caller retrying cannot flood the log. */
    private final Map<String, LocalDateTime> refusalsLogged = new ConcurrentHashMap<>();

    @Override
    public Refusal check(final HttpServletRequest request) {
        final InetAddress address = this.resolver.resolve(request);
        final String ip = address == null ? null : IpNetwork.canonical(address);
        final boolean internal = this.resolver.isInternal(address);
        ClientAddress.set(new ClientAddress.Current(ip, internal, request.getHeader("User-Agent"), request.getMethod(), path(request)));
        if (ip == null) {
            return null;
        }
        try {
            final Snapshot snapshot = this.store.snapshot();
            final LocalDateTime now = IpAccessStore.now();
            if (snapshot.isBlocked(ip, now)) {
                return new Refusal(403, BLOCKED, "Access from this address is blocked. Ask your administrator to unblock it.");
            }
            if (snapshot.settings().allowListEnforced() && !internal && !snapshot.tenantAllows(address)) {
                logRefusal(ip, request, now);
                return new Refusal(403, NOT_ALLOWED, "Access from this address is not allowed.");
            }
        } catch (RuntimeException e) {
            log.warn("IP access check failed for {}; the request goes on", ip, e);
        }
        return null;
    }

    @Override
    public void clear() {
        ClientAddress.clear();
    }

    private void logRefusal(final String ip, final HttpServletRequest request, final LocalDateTime now) {
        final LocalDateTime last = this.refusalsLogged.get(ip);
        if (last != null && last.plus(REFUSAL_LOG_EVERY).isAfter(now)) {
            return;
        }
        this.refusalsLogged.put(ip, now);
        if (this.refusalsLogged.size() > 10_000) {
            this.refusalsLogged.clear();
        }
        this.accessLog.record(AccessLogStore.IP_REFUSED, null, null, ip, request.getHeader("User-Agent"), null, null,
                "not on the address allow-list: " + request.getMethod() + " " + path(request));
    }

    static String path(final HttpServletRequest request) {
        final String uri = request.getRequestURI();
        final String context = request.getContextPath();
        return uri != null && context != null && uri.startsWith(context) ? uri.substring(context.length()) : uri;
    }
}
