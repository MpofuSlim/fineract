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
package org.apache.fineract.portfolio.aml;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.apache.fineract.portfolio.aml.AmlStore.Hit;
import org.apache.fineract.portfolio.aml.AmlStore.Rule;
import org.apache.fineract.portfolio.aml.AmlStore.Txn;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;

class AmlMonitoringServiceTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 11, 10, 0);
    private static final OffsetDateTime MADE = NOW.minusMinutes(30).atOffset(ZoneOffset.UTC);

    private final AmlStore store = mock(AmlStore.class);
    private AmlMonitoringService service;

    @BeforeEach
    void setUp() {
        this.service = new AmlMonitoringService(this.store, mock(PlatformTransactionManager.class));
    }

    private static Txn deposit(final long id, final String amount, final boolean cash) {
        return new Txn(id, 9L, 41L, 1L, "USD", AmlStore.DEPOSIT, new BigDecimal(amount), NOW.toLocalDate(), MADE, cash);
    }

    private static Hit hit(final String key) {
        return new Hit(key, 41L, 9L, 100L, new BigDecimal("950"), NOW, "deposit 950 USD cash");
    }

    @Test
    void aHitAlreadyRecordedIsNeverRecordedAgain() {
        when(this.store.hitExists(AmlRules.STRUCTURING, "txn:100")).thenReturn(true);
        assertThat(this.service.keep(AmlRules.STRUCTURING, "USD", 41L, "client:41", "client 41", "s", hit("txn:100"), NOW)).isFalse();
        verify(this.store, never()).addHit(anyLong(), anyString(), any(), anyString(), any());
        verify(this.store, never()).openCase(anyString(), any(), any(), anyString(), anyString(), anyString(), any());
    }

    @Test
    void aNewHitJoinsTheLiveCaseOrOpensOne() {
        when(this.store.lockLiveCase(AmlRules.STRUCTURING, "client:41")).thenReturn(Optional.of(5L));
        when(this.store.addHit(eq(5L), eq(AmlRules.STRUCTURING), any(), anyString(), any())).thenReturn(true);
        assertThat(this.service.keep(AmlRules.STRUCTURING, "USD", 41L, "client:41", "client 41", "s", hit("txn:101"), NOW)).isTrue();
        verify(this.store, never()).openCase(anyString(), any(), any(), anyString(), anyString(), anyString(), any());

        when(this.store.lockLiveCase(AmlRules.STRUCTURING, "client:42")).thenReturn(Optional.empty());
        when(this.store.openCase(AmlRules.STRUCTURING, "USD", 42L, "client:42", "client 42", "s", NOW)).thenReturn(6L);
        when(this.store.addHit(eq(6L), eq(AmlRules.STRUCTURING), any(), anyString(), any())).thenReturn(true);
        assertThat(this.service.keep(AmlRules.STRUCTURING, "USD", 42L, "client:42", "client 42", "s", hit("txn:102"), NOW)).isTrue();
        verify(this.store).addHit(eq(6L), eq(AmlRules.STRUCTURING), any(), anyString(), any());
    }

    @Test
    void structuringJudgesOnlyCashDepositsInTheBand() {
        final Rule rule = new Rule(1L, AmlRules.STRUCTURING, "USD", true, "{\"threshold\":1000}", null, null);
        when(this.store.depositsInBand(eq(41L), eq("USD"), any(), any(), any(), any(), eq(true)))
                .thenReturn(new Object[] { 3L, new BigDecimal("2850") });
        when(this.store.lockLiveCase(anyString(), anyString())).thenReturn(Optional.of(5L));
        when(this.store.addHit(anyLong(), anyString(), any(), anyString(), any())).thenReturn(true);

        assertThat(this.service.structuring(rule, deposit(100L, "1200", true), NOW)).isZero();
        assertThat(this.service.structuring(rule, deposit(101L, "950", false), NOW)).isZero();
        assertThat(this.service.structuring(rule, deposit(102L, "950", true), NOW)).isOne();
        verify(this.store).depositsInBand(41L, "USD", NOW.toLocalDate().minusDays(6), NOW.toLocalDate(), new BigDecimal("900.000000"),
                new BigDecimal("1000"), true);
    }

    @Test
    void rapidMovementCountsWhereTheMoneyWent() {
        final Rule rule = new Rule(2L, AmlRules.RAPID_MOVEMENT, "USD", true, "{\"minInflow\":500}", null, null);
        when(this.store.lockLiveCase(anyString(), anyString())).thenReturn(Optional.of(5L));
        when(this.store.addHit(anyLong(), anyString(), any(), anyString(), any())).thenReturn(true);
        when(this.store.withdrawalsBetween(eq(9L), any(), any())).thenReturn(List.of(new Object[] { 1L, new BigDecimal("300"), 20L },
                new Object[] { 2L, new BigDecimal("300"), 21L }, new Object[] { 3L, new BigDecimal("300"), null }));
        assertThat(this.service.rapidMovement(rule, deposit(100L, "1000", false), NOW)).isOne();

        when(this.store.withdrawalsBetween(eq(9L), any(), any()))
                .thenReturn(List.of(new Object[] { 1L, new BigDecimal("450"), 20L }, new Object[] { 2L, new BigDecimal("450"), 20L }));
        assertThat(this.service.rapidMovement(rule, deposit(101L, "1000", false), NOW)).isZero();
        assertThat(this.service.rapidMovement(rule, deposit(102L, "499", false), NOW)).isZero();
    }

    @Test
    void dormantReactivationLooksAtTheLastActivityBeforeTheTransaction() {
        final Rule rule = new Rule(3L, AmlRules.DORMANT_REACTIVATION, "USD", true, "{\"minAmount\":5000}", null, null);
        when(this.store.lockLiveCase(anyString(), anyString())).thenReturn(Optional.of(5L));
        when(this.store.addHit(anyLong(), anyString(), any(), anyString(), any())).thenReturn(true);
        when(this.store.lastActivityBefore(9L, 100L)).thenReturn(Optional.of(LocalDate.of(2026, 3, 1)));
        when(this.store.lastActivityBefore(9L, 101L)).thenReturn(Optional.of(NOW.toLocalDate().minusDays(10)));
        assertThat(this.service.dormant(rule, deposit(100L, "8000", false), NOW)).isOne();
        assertThat(this.service.dormant(rule, deposit(101L, "8000", false), NOW)).isZero();
        assertThat(this.service.dormant(rule, deposit(102L, "100", false), NOW)).isZero();
        verify(this.store, never()).lastActivityBefore(9L, 102L);
    }

    @Test
    void incomeMismatchNeedsADeclaredIncomeInTheSameCurrency() {
        final Rule rule = new Rule(4L, AmlRules.INCOME_MISMATCH, "USD", true, "{}", null, null);
        when(this.store.lockLiveCase(anyString(), anyString())).thenReturn(Optional.of(5L));
        when(this.store.addHit(anyLong(), anyString(), any(), anyString(), any())).thenReturn(true);
        when(this.store.depositsBetween(eq(41L), eq("USD"), any(), any())).thenReturn(new BigDecimal("2000"));
        assertThat(this.service.income(rule, deposit(100L, "900", false), NOW)).isZero();

        when(this.store.declaredIncome(41L)).thenReturn(
                Optional.of(new AmlStore.DeclaredIncome(41L, new BigDecimal("500"), "ZWG", "Salary", NOW.toLocalDate(), NOW, "officer")));
        assertThat(this.service.income(rule, deposit(101L, "900", false), NOW)).isZero();

        when(this.store.declaredIncome(41L)).thenReturn(
                Optional.of(new AmlStore.DeclaredIncome(41L, new BigDecimal("500"), "USD", "Salary", NOW.toLocalDate(), NOW, "officer")));
        assertThat(this.service.income(rule, deposit(102L, "900", false), NOW)).isOne();
    }

    @Test
    void clientsAreGroupedByTheNumberHoweverItWasTyped() {
        final Map<String, Map<Long, String>> g = AmlMonitoringService.group(List.of(new Object[] { 1L, "A", "+263 77 123 4567" },
                new Object[] { 2L, "B", "0771234567" }, new Object[] { 3L, "C", "0712000000" }, new Object[] { 4L, "D", null }), 2,
                AmlRules::normalMobile);
        assertThat(g.get("771234567")).containsOnlyKeys(1L, 2L);
        assertThat(g.get("712000000")).containsOnlyKeys(3L);
        assertThat(g).hasSize(2);
    }

    @Test
    void theWatermarkNeverPassesATransactionStillCommitting() {
        when(this.store.lockWatermark(AmlMonitoringService.TXN)).thenReturn(100L);
        when(this.store.enabledRules()).thenReturn(List.of());
        when(this.store.txns(eq(100L), any(), anyInt())).thenReturn(List.of(deposit(100L, "10", false), deposit(103L, "10", false)));
        when(this.store.lastBefore(eq(100L), any())).thenReturn(Optional.of(103L));
        when(this.store.firstFrom(eq(100L), any())).thenReturn(Optional.of(101L));
        final AmlMonitoringService.Batch b = this.service.batch(AmlMonitoringService.TXN, NOW);
        assertThat(b.read()).isEqualTo(2);
        verify(this.store).setWatermark(AmlMonitoringService.TXN, 101L, NOW);
    }
}
