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
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.apache.fineract.useradministration.domain.AppUser;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.stereotype.Component;

/**
 * Which accounts are dormant, read once per tenant every 30 seconds rather than on every API call. Changes made on this
 * instance take effect at once; another instance sees them within the 30 seconds.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DormantUsers {

    static final Duration TTL = Duration.ofSeconds(30);

    private final UserActivityStore store;
    private final Map<String, Snapshot> snapshots = new ConcurrentHashMap<>();

    record Snapshot(Set<Long> ids, LocalDateTime loadedAt) {
    }

    /**
     * Refuse a dormant account. Runs after the password or key is proven. Should the list be unreadable, the sign-in
     * goes on: the database being unreadable fails the sign-in anyway, and a monitoring fault must not lock everyone
     * out.
     */
    public void check(final UserDetails user) {
        if (!(user instanceof AppUser appUser) || appUser.getId() == null) {
            return;
        }
        if (isDormant(appUser.getId())) {
            throw new UserDormantException();
        }
    }

    public boolean isDormant(final Long userId) {
        try {
            return snapshot().ids().contains(userId);
        } catch (RuntimeException e) {
            log.warn("Dormant accounts could not be read; the sign-in goes on", e);
            return false;
        }
    }

    /** Re-read on the next sign-in: called by every change made on this instance. */
    public void invalidate() {
        this.snapshots.remove(tenant());
    }

    private Snapshot snapshot() {
        final String tenant = tenant();
        final LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        final Snapshot current = this.snapshots.get(tenant);
        if (current != null && current.loadedAt().plus(TTL).isAfter(now)) {
            return current;
        }
        final Snapshot fresh = new Snapshot(Set.copyOf(this.store.dormantIds()), now);
        this.snapshots.put(tenant, fresh);
        return fresh;
    }

    private static String tenant() {
        return ThreadLocalContextUtil.getTenant() == null ? "" : ThreadLocalContextUtil.getTenant().getTenantIdentifier();
    }
}
