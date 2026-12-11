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

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.LocalDateTime;
import org.apache.fineract.infrastructure.core.domain.FineractPlatformTenant;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.apache.fineract.useradministration.domain.AppUser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.authentication.event.AuthenticationSuccessEvent;

class UserActivityTrackerTest {

    private static final LocalDateTime T0 = LocalDateTime.of(2026, 12, 11, 9, 0);

    private final UserActivityStore store = mock(UserActivityStore.class);
    private final UserActivityTracker tracker = new UserActivityTracker(this.store);

    @BeforeEach
    void tenant() {
        ThreadLocalContextUtil.setTenant(new FineractPlatformTenant(1L, "default", "Default", "Africa/Harare", null));
    }

    @AfterEach
    void clear() {
        ThreadLocalContextUtil.reset();
    }

    @Test
    void aBusyAccountIsWrittenAtMostOncePerTenMinutesFromOneAddress() {
        this.tracker.record(5L, "10.0.0.9", false, T0);
        this.tracker.record(5L, "10.0.0.9", false, T0.plusMinutes(3));
        this.tracker.record(5L, "10.0.0.9", false, T0.plusMinutes(9));
        verify(this.store, times(1)).touch(eq(5L), any(), eq("10.0.0.9"), eq(false));
        this.tracker.record(5L, "10.0.0.9", false, T0.plusMinutes(11));
        verify(this.store, times(2)).touch(eq(5L), any(), eq("10.0.0.9"), eq(false));
    }

    @Test
    void aNewAddressOrAConsoleSignInIsAlwaysWritten() {
        this.tracker.record(5L, "10.0.0.9", false, T0);
        this.tracker.record(5L, "10.0.0.10", false, T0.plusMinutes(1));
        this.tracker.record(5L, "10.0.0.10", true, T0.plusMinutes(2));
        verify(this.store, times(3)).touch(eq(5L), any(), any(), anyBoolean());
        verify(this.store).touch(5L, T0.plusMinutes(2), "10.0.0.10", true);
    }

    @Test
    void aBookkeepingFaultNeverEscapesTheSignIn() {
        doThrow(new IllegalStateException("database gone")).when(this.store).touch(anyLong(), any(), any(), anyBoolean());
        final AppUser user = mock(AppUser.class);
        when(user.getId()).thenReturn(5L);
        this.tracker
                .onAuthenticationEvent(new AuthenticationSuccessEvent(UsernamePasswordAuthenticationToken.authenticated(user, null, null)));
    }

    @Test
    void anythingButASuccessfulStaffAuthenticationIsIgnored() {
        this.tracker.onAuthenticationEvent("not an event");
        this.tracker
                .onAuthenticationEvent(new AuthenticationSuccessEvent(UsernamePasswordAuthenticationToken.authenticated("x", null, null)));
        ThreadLocalContextUtil.reset();
        final AppUser user = mock(AppUser.class);
        when(user.getId()).thenReturn(5L);
        this.tracker
                .onAuthenticationEvent(new AuthenticationSuccessEvent(UsernamePasswordAuthenticationToken.authenticated(user, null, null)));
        verify(this.store, never()).touch(anyLong(), any(), any(), anyBoolean());
    }
}
