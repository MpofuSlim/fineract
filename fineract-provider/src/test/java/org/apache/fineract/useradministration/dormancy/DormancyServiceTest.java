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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.google.gson.JsonParser;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.infrastructure.security.access.AccessLogStore;
import org.apache.fineract.infrastructure.security.service.OfficeScope;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.useradministration.domain.AppUser;
import org.apache.fineract.useradministration.exception.UserNotFoundException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class DormancyServiceTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 11, 1, 30);

    private final UserActivityStore store = mock(UserActivityStore.class);
    private final DormantUsers dormantUsers = mock(DormantUsers.class);
    private final AccessLogStore accessLog = mock(AccessLogStore.class);
    private final OfficeScope officeScope = mock(OfficeScope.class);
    private final PlatformSecurityContext context = mock(PlatformSecurityContext.class);
    private final AppUser admin = mock(AppUser.class);
    private DormancyService service;

    @BeforeEach
    void setUp() {
        this.service = new DormancyService(this.store, this.dormantUsers, this.accessLog, this.officeScope, this.context,
                new FromJsonHelper());
        when(this.context.authenticatedUser()).thenReturn(this.admin);
        when(this.admin.getId()).thenReturn(1L);
        when(this.admin.getUsername()).thenReturn("mifos");
        when(this.officeScope.sees(any())).thenReturn(true);
        when(this.store.user(7L)).thenReturn(Optional.of(new UserActivityStore.UserRef(7L, "teller7", 1L, true, false)));
    }

    @Test
    void withDormancyOffTheRunOnlyStartsCounting() {
        when(this.store.startCounting(NOW)).thenReturn(4);
        when(this.store.setting()).thenReturn(new UserActivityStore.Setting(false, 90L));

        final DormancyService.RunResult result = this.service.switchOffDormant(NOW);

        assertThat(result).isEqualTo(new DormancyService.RunResult(4, 0, 0));
        verify(this.store, never()).candidates(any());
        verify(this.dormantUsers, never()).invalidate();
    }

    @Test
    void anUnusedAccountIsSwitchedOffLoggedAndTheCacheDropped() {
        when(this.store.setting()).thenReturn(new UserActivityStore.Setting(true, 90L));
        when(this.store.candidates(NOW.minusDays(90)))
                .thenReturn(List.of(new UserActivityStore.Candidate(7L, "teller7", NOW.minusDays(120), NOW.minusDays(300))));
        when(this.store.holds(7L, "ALL_FUNCTIONS")).thenReturn(false);
        when(this.store.markDormant(7L, NOW, 90, NOW.minusDays(90))).thenReturn(true);

        final DormancyService.RunResult result = this.service.switchOffDormant(NOW);

        assertThat(result.switchedOff()).isEqualTo(1);
        verify(this.accessLog).record(eq(AccessLogStore.USER_DORMANT), eq(7L), eq("teller7"), any(), any(), eq("USER"), eq("7"), anyString());
        verify(this.dormantUsers).invalidate();
    }

    @Test
    void theLastWorkingAdministratorIsNeverSwitchedOff() {
        when(this.store.setting()).thenReturn(new UserActivityStore.Setting(true, 90L));
        when(this.store.candidates(any())).thenReturn(List.of(new UserActivityStore.Candidate(1L, "mifos", null, NOW.minusDays(200))));
        when(this.store.holds(1L, "ALL_FUNCTIONS")).thenReturn(true);
        when(this.store.otherWorkingHolders(1L, "ALL_FUNCTIONS")).thenReturn(0L);

        final DormancyService.RunResult result = this.service.switchOffDormant(NOW);

        assertThat(result.keptAsLastAdministrator()).isEqualTo(1);
        assertThat(result.switchedOff()).isZero();
        verify(this.store, never()).markDormant(anyLong(), any(), anyInt(), any());
    }

    @Test
    void anAdministratorWithAnotherWorkingAdministratorIsSwitchedOff() {
        when(this.store.setting()).thenReturn(new UserActivityStore.Setting(true, 90L));
        when(this.store.candidates(any())).thenReturn(List.of(new UserActivityStore.Candidate(1L, "mifos", null, NOW.minusDays(200))));
        when(this.store.holds(1L, "ALL_FUNCTIONS")).thenReturn(true);
        when(this.store.otherWorkingHolders(1L, "ALL_FUNCTIONS")).thenReturn(1L);
        when(this.store.markDormant(eq(1L), any(), anyInt(), any())).thenReturn(true);

        assertThat(this.service.switchOffDormant(NOW).switchedOff()).isEqualTo(1);
    }

    @Test
    void anAccountUsedBetweenTheReadAndTheWriteIsNotCounted() {
        when(this.store.setting()).thenReturn(new UserActivityStore.Setting(true, 90L));
        when(this.store.candidates(any())).thenReturn(List.of(new UserActivityStore.Candidate(7L, "teller7", null, NOW.minusDays(200))));
        when(this.store.markDormant(eq(7L), any(), anyInt(), any())).thenReturn(false);

        assertThat(this.service.switchOffDormant(NOW).switchedOff()).isZero();
        verify(this.dormantUsers, never()).invalidate();
    }

    @Test
    void nobodyExemptsTheirOwnAccount() {
        when(this.store.user(1L)).thenReturn(Optional.of(new UserActivityStore.UserRef(1L, "mifos", 1L, true, false)));

        assertThatThrownBy(() -> this.service.exempt(command(1L, "{\"reason\":\"break glass\"}")))
                .isInstanceOf(GeneralPlatformDomainRuleException.class).hasMessageContaining("Another administrator");
        verify(this.store, never()).exempt(anyLong(), anyString(), anyLong(), any());
    }

    @Test
    void anExemptionNeedsAReason() {
        assertThatThrownBy(() -> this.service.exempt(command(7L, "{}"))).isInstanceOf(PlatformApiDataValidationException.class);
        assertThatThrownBy(() -> this.service.exempt(command(7L, "{\"reason\":\"" + "x".repeat(501) + "\"}")))
                .isInstanceOf(PlatformApiDataValidationException.class);
    }

    @Test
    void exemptingADormantAccountSaysItIsStillDormant() {
        when(this.store.activity(7L)).thenReturn(Optional.of(new UserActivityStore.Activity(7L, null, null, null, NOW.minusDays(200),
                NOW.minusDays(5), 90, false, null, null, null, null, null)));

        final CommandProcessingResult result = this.service.exempt(command(7L, "{\"reason\":\"break glass\"}"));

        assertThat(result.getChanges()).containsEntry("exempt", true).containsEntry("stillDormant", true);
        verify(this.store).ensureRow(eq(7L), any());
        verify(this.store).exempt(eq(7L), eq("break glass"), eq(1L), any());
    }

    @Test
    void reactivatingAnAccountThatIsNotDormantChangesNothing() {
        when(this.store.reactivate(eq(7L), any(), eq(1L))).thenReturn(false);

        final CommandProcessingResult result = this.service.reactivate(command(7L, "{}"));

        assertThat(result.getChanges()).isNullOrEmpty();
        verify(this.accessLog, never()).record(any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void reactivatingADormantAccountIsLoggedWithWhoDidIt() {
        when(this.store.reactivate(eq(7L), any(), eq(1L))).thenReturn(true);

        final CommandProcessingResult result = this.service.reactivate(command(7L, "{\"note\":\"back from leave\"}"));

        assertThat(result.getChanges()).containsEntry("dormant", false);
        verify(this.accessLog).record(eq(AccessLogStore.USER_REACTIVATED), eq(7L), eq("teller7"), any(), any(), eq("USER"), eq("7"),
                eq("reactivated by mifos: back from leave"));
    }

    @Test
    void anAccountInAnotherOfficeOrDeletedIsNotFound() {
        when(this.officeScope.sees(1L)).thenReturn(false);
        assertThatThrownBy(() -> this.service.reactivate(command(7L, "{}"))).isInstanceOf(UserNotFoundException.class);
        when(this.store.user(8L)).thenReturn(Optional.of(new UserActivityStore.UserRef(8L, "gone", 2L, true, true)));
        assertThatThrownBy(() -> this.service.endExemption(command(8L, "{}"))).isInstanceOf(UserNotFoundException.class);
    }

    @Test
    void switchingDormancyOnNeedsAValueInRange() {
        final org.apache.fineract.infrastructure.configuration.domain.GlobalConfigurationProperty property = mock(
                org.apache.fineract.infrastructure.configuration.domain.GlobalConfigurationProperty.class);
        when(property.getName()).thenReturn(DormancyRules.CONFIG);
        when(property.isEnabled()).thenReturn(true);
        when(property.getValue()).thenReturn(7L);
        assertThatThrownBy(() -> this.service.check(property)).isInstanceOf(GeneralPlatformDomainRuleException.class);
        when(property.getValue()).thenReturn(90L);
        this.service.check(property);
        when(property.isEnabled()).thenReturn(false);
        when(property.getValue()).thenReturn(7L);
        this.service.check(property);
    }

    private static JsonCommand command(final Long id, final String body) {
        return JsonCommand.from(body, JsonParser.parseString(body), new FromJsonHelper(), "USER", id, null, null, null, null, null, null,
                null, null, null, null, null, null);
    }
}
