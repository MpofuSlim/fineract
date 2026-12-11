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
package org.apache.fineract.useradministration.dormancy;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.apache.fineract.infrastructure.security.access.ClientAddress;
import org.apache.fineract.useradministration.domain.AppUser;
import org.springframework.security.authentication.event.AuthenticationSuccessEvent;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;

/**
 * Records that an account was used, from every successful authentication: a console sign-in, a Basic-authenticated call
 * (how the middleware's service accounts work) or an API key. Written at most once per account per ten minutes on each
 * instance, or when the address changes, so busy accounts cost almost nothing. Never throws: a bookkeeping fault must
 * not fail a sign-in.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class UserActivityTracker {

    static final Duration WRITE_EVERY = Duration.ofMinutes(10);
    private static final int MAX_REMEMBERED = 50_000;

    private final UserActivityStore store;
    private final Map<String, Written> written = new ConcurrentHashMap<>();

    record Written(LocalDateTime at, String ip) {
    }

    public void onAuthenticationEvent(final Object event) {
        try {
            if (ThreadLocalContextUtil.getTenant() == null || !(event instanceof AuthenticationSuccessEvent success)) {
                return;
            }
            final Authentication authentication = success.getAuthentication();
            if (authentication == null || !(authentication.getPrincipal() instanceof AppUser user) || user.getId() == null) {
                return;
            }
            final ClientAddress.Current caller = ClientAddress.get();
            final boolean signIn = caller != null && caller.path() != null && caller.path().endsWith("/authentication");
            record(user.getId(), caller == null ? null : caller.ip(), signIn, LocalDateTime.now(ZoneOffset.UTC));
        } catch (RuntimeException e) {
            log.warn("Recording an account's use failed; the authentication result is unchanged", e);
        }
    }

    void record(final Long userId, final String ip, final boolean signIn, final LocalDateTime now) {
        final String key = ThreadLocalContextUtil.getTenant().getTenantIdentifier() + ":" + userId;
        final Written last = this.written.get(key);
        if (!signIn && last != null && Objects.equals(last.ip(), ip) && last.at().plus(WRITE_EVERY).isAfter(now)) {
            return;
        }
        this.store.touch(userId, now, ip, signIn);
        if (this.written.size() >= MAX_REMEMBERED) {
            this.written.clear();
        }
        this.written.put(key, new Written(now, ip));
    }
}
