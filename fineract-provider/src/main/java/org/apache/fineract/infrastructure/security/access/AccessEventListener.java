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

import java.net.InetAddress;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.apache.fineract.useradministration.domain.AppUser;
import org.springframework.security.authentication.event.AuthenticationFailureBadCredentialsEvent;
import org.springframework.security.authentication.event.AuthenticationSuccessEvent;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;

/**
 * Logs sign-ins and failed sign-ins, and blocks an address once too many sign-ins from it fail. Delivered the
 * authentication events on the authenticating thread (SecurityConfig), beside the per-user login-retry count. Only a
 * sign-in at POST /authentication is logged when it succeeds: every API request authenticates, and logging each would
 * drown the log. Every failure is logged until its address is blocked. An internal address, or one on the tenant's
 * allow-list, is never blocked. Never changes the outcome of an authentication.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AccessEventListener {

    private final IpAccessStore store;
    private final AccessLogStore accessLog;

    public void onAuthenticationEvent(final Object event) {
        try {
            if (ThreadLocalContextUtil.getTenant() == null) {
                return;
            }
            if (event instanceof AuthenticationFailureBadCredentialsEvent failure) {
                onFailure(failure.getAuthentication());
            } else if (event instanceof AuthenticationSuccessEvent success) {
                onSuccess(success.getAuthentication());
            }
        } catch (RuntimeException e) {
            log.warn("Access bookkeeping failed; the authentication result is unchanged", e);
        }
    }

    private void onFailure(final Authentication authentication) {
        final ClientAddress.Current caller = ClientAddress.get();
        final String ip = caller == null ? null : caller.ip();
        final boolean apiKey = authentication instanceof ApiKeyAuthenticationToken;
        final String username = authentication == null ? null : authentication.getName();
        this.accessLog.record(apiKey ? AccessLogStore.APIKEY_REJECTED : AccessLogStore.LOGIN_FAILURE, null, username, ip,
                caller == null ? null : caller.userAgent(), null, null, caller == null ? null : caller.method() + " " + caller.path());
        if (ip == null || caller.internal()) {
            return;
        }
        final IpAccessStore.Snapshot snapshot = this.store.snapshot();
        final AccessSettings settings = snapshot.settings();
        final InetAddress address = IpNetwork.literal(ip);
        if (!settings.autoBlockEnabled() || snapshot.tenantAllows(address)) {
            return;
        }
        if (this.store.recordFailure(ip, username, settings)) {
            this.store.invalidate();
            log.warn("IP access: {} blocked after {} failed sign-ins within {} minutes", ip, settings.autoBlockFailures(),
                    settings.autoBlockWindowMinutes());
            this.accessLog.record(AccessLogStore.IP_BLOCKED, null, username, ip, caller.userAgent(), null, null,
                    settings.autoBlockFailures() + " failed sign-ins within " + settings.autoBlockWindowMinutes() + " minutes; "
                            + (settings.autoBlockMinutes() == 0 ? "until unblocked" : "for " + settings.autoBlockMinutes() + " minutes"));
        }
    }

    private void onSuccess(final Authentication authentication) {
        final ClientAddress.Current caller = ClientAddress.get();
        if (caller == null || caller.path() == null || !caller.path().endsWith("/authentication")
                || !(authentication.getPrincipal() instanceof AppUser user)) {
            return;
        }
        this.accessLog.record(AccessLogStore.LOGIN_SUCCESS, user.getId(), user.getUsername(), caller.ip(), caller.userAgent(), null, null,
                null);
    }
}
