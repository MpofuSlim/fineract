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
package org.apache.fineract.infrastructure.security.alert;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.google.gson.JsonParser;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.apache.fineract.infrastructure.configuration.domain.GlobalConfigurationProperty;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.domain.EmailDetail;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.infrastructure.core.service.PlatformEmailService;
import org.apache.fineract.infrastructure.security.alert.SecurityAlertRules.CommandFact;
import org.apache.fineract.infrastructure.security.alert.SecurityAlertStore.Recipient;
import org.apache.fineract.infrastructure.security.alert.SecurityAlertStore.Stored;
import org.apache.fineract.infrastructure.security.seal.AuditSource;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.useradministration.domain.AppUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

class SecurityAlertServiceTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 11, 10, 0);
    private static final Instant MADE = NOW.minusMinutes(10).toInstant(ZoneOffset.UTC);

    private final SecurityAlertStore store = mock(SecurityAlertStore.class);
    private final PlatformSecurityContext context = mock(PlatformSecurityContext.class);
    private final PlatformEmailService mail = mock(PlatformEmailService.class);
    @SuppressWarnings("unchecked")
    private final ObjectProvider<PlatformEmailService> mailProvider = mock(ObjectProvider.class);
    private final AppUser admin = mock(AppUser.class);
    private SecurityAlertService service;

    @BeforeEach
    void setUp() {
        @SuppressWarnings("unchecked")
        final ObjectProvider<io.micrometer.core.instrument.MeterRegistry> noMetrics = mock(ObjectProvider.class);
        this.service = new SecurityAlertService(this.store, mock(JdbcTemplate.class), mock(PlatformTransactionManager.class), this.context,
                new FromJsonHelper(), this.mailProvider, new SecurityAlertMetrics(noMetrics));
        when(this.mailProvider.getIfAvailable()).thenReturn(this.mail);
        when(this.context.authenticatedUser()).thenReturn(this.admin);
        when(this.admin.getId()).thenReturn(1L);
        when(this.admin.getUsername()).thenReturn("reviewer");
    }

    private static CommandFact role(final long id) {
        return new CommandFact(id, "ROLE", "PERMISSIONS", 3L, "alice", 7L, "{\"permissions\":{\"ALL_FUNCTIONS\":true}}", null, null, 1L,
                MADE);
    }

    @Test
    void aCommandBatchRaisesAlertsAndStopsTheWatermarkAtTheFirstRecentOrPendingRow() {
        when(this.store.lockWatermark("COMMAND")).thenReturn(10L);
        when(this.store.commands(10L, NOW, SecurityAlertService.BATCH)).thenReturn(List.of(role(10),
                new CommandFact(11, "CLIENT", "CREATE", 3L, "alice", 99L, null, null, null, 1L, MADE), role(14)));
        when(this.store.insert(any(), eq("COMMAND"), anyLong(), any(), any(), any(), any(), eq(NOW))).thenReturn(true);
        when(this.store.lowestPendingCommand(10L, NOW)).thenReturn(Optional.of(13L));
        when(this.store.lowestRecent(AuditSource.COMMAND, 10L, NOW)).thenReturn(Optional.of(12L));

        final SecurityAlertService.Batch b = this.service.scanBatch("COMMAND", NOW, null, ZoneOffset.UTC);

        assertThat(b.read()).isEqualTo(3);
        assertThat(b.raised()).isEqualTo(2);
        verify(this.store).insert(any(), eq("COMMAND"), eq(10L), eq(LocalDateTime.ofInstant(MADE, ZoneOffset.UTC)), eq(3L), eq("alice"),
                eq(1L), eq(NOW));
        verify(this.store).setWatermark("COMMAND", 12L, NOW);
    }

    @Test
    void anAlertAlreadyKeptIsNotCountedAgain() {
        when(this.store.lockWatermark("COMMAND")).thenReturn(10L);
        when(this.store.commands(10L, NOW, SecurityAlertService.BATCH)).thenReturn(List.of(role(10)));
        when(this.store.insert(any(), any(), anyLong(), any(), any(), any(), any(), any())).thenReturn(false);
        assertThat(this.service.scanBatch("COMMAND", NOW, null, ZoneOffset.UTC).raised()).isZero();
        verify(this.store).setWatermark("COMMAND", 11L, NOW);
    }

    @Test
    void theAccessWatermarkPassesRowsOfEveryKindButNotRecentOnes() {
        final LocalDateTime cutoff = NOW.minusMinutes(2);
        when(this.store.lockWatermark("ACCESS")).thenReturn(100L);
        when(this.store.access(100L, cutoff, SecurityAlertService.BATCH)).thenReturn(List.of());
        when(this.store.lastFinalAccess(100L, cutoff)).thenReturn(Optional.of(180L));
        when(this.store.lowestPendingAccess(100L, cutoff)).thenReturn(Optional.of(150L));
        this.service.scanBatch("ACCESS", NOW, null, ZoneOffset.UTC);
        verify(this.store).setWatermark("ACCESS", 150L, NOW);
    }

    @Test
    void theWatermarkNeverMovesBack() {
        when(this.store.lockWatermark("SEALCHECK")).thenReturn(5L);
        when(this.store.failedSealChecks(5L, SecurityAlertService.BATCH)).thenReturn(List.of());
        when(this.store.lastSealCheck(5L)).thenReturn(Optional.empty());
        this.service.scanBatch("SEALCHECK", NOW, null, ZoneOffset.UTC);
        verify(this.store).setWatermark("SEALCHECK", 5L, NOW);
    }

    private static Stored stored(final long id, final String severity) {
        return new Stored(id, "ROLE_PERMISSIONS_CHANGED", severity, "COMMAND", 10L, NOW, NOW, 3L, "alice", 1L, "role 7", "changed by alice",
                null, null, null, null);
    }

    @Test
    void alertsAreEmailedOnceToEveryRecipient() {
        when(this.store.toNotify(any(), anyInt(), anyInt())).thenReturn(List.of(stored(1, "HIGH"), stored(2, "MEDIUM")));
        when(this.store.recipients()).thenReturn(List.of(new Recipient(5, "sec", "sec@bank.example", "Sec"),
                new Recipient(6, "ciso", "ciso@bank.example", null)));

        final SecurityAlertService.NotifyResult r = this.service.notifyPending(NOW);

        assertThat(r.sent()).isEqualTo(2);
        verify(this.mail, times(2)).sendDefinedEmail(any(EmailDetail.class));
        verify(this.store).markNotified(List.of(1L, 2L), NOW);
        verify(this.store, never()).countAttempt(any());
    }

    @Test
    void withNobodyToTellNothingIsMarkedSoTheyGoOutLater() {
        when(this.store.toNotify(any(), anyInt(), anyInt())).thenReturn(List.of(stored(1, "HIGH")));
        when(this.store.recipients()).thenReturn(List.of());
        assertThat(this.service.notifyPending(NOW).sent()).isZero();
        verify(this.store, never()).markNotified(any(), any());
        verify(this.store, never()).countAttempt(any());
    }

    @Test
    void whenEveryEmailFailsTheAttemptIsCounted() {
        when(this.store.toNotify(any(), anyInt(), anyInt())).thenReturn(List.of(stored(1, "HIGH")));
        when(this.store.recipients()).thenReturn(List.of(new Recipient(5, "sec", "sec@bank.example", "Sec")));
        doThrow(new IllegalStateException("smtp down")).when(this.mail).sendDefinedEmail(any());
        assertThat(this.service.notifyPending(NOW).failed()).isEqualTo(1);
        verify(this.store).countAttempt(List.of(1L));
        verify(this.store, never()).markNotified(any(), any());
    }

    @Test
    void theEmailNamesEachAlert() {
        assertThat(SecurityAlertService.subject(List.of(stored(1, "HIGH"), stored(2, "MEDIUM"))))
                .isEqualTo("Security alerts: 2 new, 1 HIGH");
        assertThat(SecurityAlertService.body(List.of(stored(1, "HIGH")))).contains("HIGH  ROLE_PERMISSIONS_CHANGED  #1").contains("role 7")
                .contains("changed by alice");
    }

    @Test
    void nobodyAcknowledgesAnAlertAboutTheirOwnAction() {
        when(this.store.get(4L)).thenReturn(Optional.of(new Stored(4L, "USER_CREATED", "MEDIUM", "COMMAND", 10L, NOW, NOW, 1L, "reviewer",
                1L, "user 9", "created by reviewer", null, null, null, null)));
        assertThatThrownBy(() -> this.service.acknowledge(command(4L, "{}"))).isInstanceOf(GeneralPlatformDomainRuleException.class)
                .hasMessageContaining("Another person");
        verify(this.store, never()).acknowledge(anyLong(), any(), any(), any(), any());
    }

    @Test
    void acknowledgingRecordsWhoAndTheNote() {
        when(this.store.get(4L)).thenReturn(Optional.of(stored(4L, "HIGH")));
        when(this.store.acknowledge(eq(4L), any(), eq(1L), eq("reviewer"), eq("checked with alice"))).thenReturn(true);
        final CommandProcessingResult r = this.service.acknowledge(command(4L, "{\"note\":\"checked with alice\"}"));
        assertThat(r.getChanges()).containsEntry("acknowledgedBy", "reviewer").containsEntry("note", "checked with alice");
    }

    @Test
    void workingHoursCanOnlyBeSwitchedOnInTheRightShape() {
        final GlobalConfigurationProperty property = mock(GlobalConfigurationProperty.class);
        when(property.getName()).thenReturn(SecurityAlertRules.WORKING_HOURS_CONFIG);
        when(property.isEnabled()).thenReturn(true);
        when(property.getStringValue()).thenReturn("all day");
        assertThatThrownBy(() -> this.service.check(property)).isInstanceOf(GeneralPlatformDomainRuleException.class);
        when(property.getStringValue()).thenReturn("MON-SAT 08:00-17:00");
        this.service.check(property);
        when(property.isEnabled()).thenReturn(false);
        when(property.getStringValue()).thenReturn("all day");
        this.service.check(property);
    }

    private static JsonCommand command(final Long id, final String body) {
        return JsonCommand.from(body, JsonParser.parseString(body), new FromJsonHelper(), "SECURITYALERT", id, null, null, null, null, null,
                null, null, null, null, null, null, null);
    }
}
