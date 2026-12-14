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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.google.gson.JsonParser;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.aml.AmlStore.CaseRow;
import org.apache.fineract.portfolio.aml.AmlStore.Rule;
import org.apache.fineract.useradministration.domain.AppUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class AmlServiceTest {

    private static final LocalDateTime OPENED = LocalDateTime.of(2026, 12, 10, 9, 0);

    private final AmlStore store = mock(AmlStore.class);
    private final PlatformSecurityContext context = mock(PlatformSecurityContext.class);
    private final AppUser user = mock(AppUser.class);
    private AmlService service;

    @BeforeEach
    void setUp() {
        this.service = new AmlService(this.store, this.context, new FromJsonHelper());
        when(this.context.authenticatedUser()).thenReturn(this.user);
        when(this.user.getId()).thenReturn(7L);
        when(this.user.getUsername()).thenReturn("analyst2");
        when(this.store.caseClients(anyLong())).thenReturn(List.of(41L));
        when(this.store.setStatus(anyLong(), anyString(), anyString())).thenReturn(true);
        when(this.store.hits(anyLong())).thenReturn(List.of());
        when(this.store.notes(anyLong())).thenReturn(List.of());
    }

    private static CaseRow caseRow(final String status, final Long requestedBy) {
        return new CaseRow(5L, AmlRules.STRUCTURING, "USD", 41L, "Tariro Moyo", "client 41", "3 cash deposits", status, OPENED, OPENED, 3,
                new BigDecimal("2850"), null, requestedBy, requestedBy == null ? null : "analyst1", null, null, null, null, null, null);
    }

    private static JsonCommand command(final String entity, final Long id, final String body) {
        return JsonCommand.from(body, JsonParser.parseString(body), new FromJsonHelper(), entity, id, null, null, null, null, null, null,
                null, null, null, null, null, null);
    }

    @Test
    void theOneWhoAskedToEscalateNeverApprovesIt() {
        when(this.store.lockCase(5L)).thenReturn(Optional.of(caseRow(AmlService.ESCALATION_PENDING, 7L)));
        assertThatThrownBy(() -> this.service.act(command("AMLCASE", 5L, "{}"), "APPROVEESCALATION"))
                .isInstanceOf(GeneralPlatformDomainRuleException.class).hasMessageContaining("Another person");
        verify(this.store, never()).insertReport(anyString(), anyLong(), anyString(), any(), anyString());
        verify(this.store, never()).setStatus(anyLong(), anyString(), anyString());
    }

    @Test
    void anotherPersonsApprovalEscalatesTheCaseAndDraftsTheStr() {
        when(this.store.lockCase(5L)).thenReturn(Optional.of(caseRow(AmlService.ESCALATION_PENDING, 3L)));
        when(this.store.insertReport(eq("STR"), eq(5L), anyString(), any(), eq("analyst2"))).thenReturn(12L);
        final CommandProcessingResult r = this.service.act(command("AMLCASE", 5L, "{\"note\":\"pattern confirmed\"}"),
                "APPROVEESCALATION");
        assertThat(r.getChanges()).containsEntry("status", AmlService.ESCALATED).containsEntry("reportId", 12L);
        verify(this.store).setStatus(5L, AmlService.ESCALATION_PENDING, AmlService.ESCALATED);
        verify(this.store).decide(eq(5L), eq(AmlService.ESCALATED), any(), eq(7L), eq("analyst2"), eq("pattern confirmed"), eq(12L));
    }

    @Test
    void nobodyWorksACaseAboutTheirOwnAccount() {
        when(this.store.lockCase(5L)).thenReturn(Optional.of(caseRow(AmlService.OPEN, null)));
        when(this.store.isUserOneOf(7L, List.of(41L))).thenReturn(true);
        assertThatThrownBy(() -> this.service.act(command("AMLCASE", 5L, "{\"reason\":\"FALSE_POSITIVE\",\"note\":\"fine\"}"), "CLOSE"))
                .isInstanceOf(GeneralPlatformDomainRuleException.class).hasMessageContaining("your own account");
        verify(this.store, never()).setStatus(anyLong(), anyString(), anyString());
    }

    @Test
    void closingNeedsAReasonAndANoteAndAnOpenCase() {
        when(this.store.lockCase(5L)).thenReturn(Optional.of(caseRow(AmlService.OPEN, null)));
        assertThatThrownBy(() -> this.service.act(command("AMLCASE", 5L, "{\"note\":\"fine\"}"), "CLOSE"))
                .isInstanceOf(PlatformApiDataValidationException.class);
        assertThatThrownBy(() -> this.service.act(command("AMLCASE", 5L, "{\"reason\":\"FALSE_POSITIVE\"}"), "CLOSE"))
                .isInstanceOf(PlatformApiDataValidationException.class);

        when(this.store.lockCase(6L)).thenReturn(Optional.of(caseRow(AmlService.ESCALATED, 3L)));
        assertThatThrownBy(() -> this.service.act(command("AMLCASE", 6L, "{\"reason\":\"FALSE_POSITIVE\",\"note\":\"x\"}"), "CLOSE"))
                .isInstanceOf(GeneralPlatformDomainRuleException.class).hasMessageContaining("ESCALATED");

        final CommandProcessingResult r = this.service.act(command("AMLCASE", 5L, "{\"reason\":\"FALSE_POSITIVE\",\"note\":\"salary\"}"),
                "CLOSE");
        assertThat(r.getChanges()).containsEntry("status", AmlService.CLOSED);
        verify(this.store).decide(eq(5L), eq("FALSE_POSITIVE"), any(), eq(7L), eq("analyst2"), eq("salary"), eq(null));
    }

    @Test
    void aCaseThatMovedMeanwhileIsRefused() {
        when(this.store.lockCase(5L)).thenReturn(Optional.of(caseRow(AmlService.OPEN, null)));
        when(this.store.setStatus(5L, AmlService.OPEN, AmlService.ESCALATION_PENDING)).thenReturn(false);
        assertThatThrownBy(() -> this.service.act(command("AMLCASE", 5L, "{\"note\":\"looks wrong\"}"), "ESCALATE"))
                .isInstanceOf(GeneralPlatformDomainRuleException.class).hasMessageContaining("changed meanwhile");
    }

    @Test
    void aRuleCannotBeSwitchedOnWithoutItsThresholdOrItsCurrency() {
        when(this.store.rule(1L)).thenReturn(Optional.of(new Rule(1L, AmlRules.STRUCTURING, null, false, "{}", null, null)));
        assertThatThrownBy(() -> this.service.updateRule(command("AMLRULE", 1L, "{\"enabled\":true}")))
                .isInstanceOf(PlatformApiDataValidationException.class);
        assertThatThrownBy(() -> this.service.updateRule(command("AMLRULE", 1L, "{\"enabled\":true,\"currency\":\"USD\"}")))
                .isInstanceOf(PlatformApiDataValidationException.class);
        verify(this.store, never()).updateRule(anyLong(), any(), anyBoolean(), any(), any(), any());

        final CommandProcessingResult r = this.service
                .updateRule(command("AMLRULE", 1L, "{\"enabled\":true,\"currency\":\"usd\",\"settings\":{\"threshold\":1000}}"));
        assertThat(r.getChanges()).containsEntry("enabled", true).containsEntry("currency", "USD");
        verify(this.store).updateRule(eq(1L), eq("USD"), eq(true), anyString(), any(), eq("analyst2"));
    }

    @Test
    void aRuleForACurrencyThatAlreadyHasOneIsRefused() {
        when(this.store.ruleExists(AmlRules.STRUCTURING, "ZWG", null)).thenReturn(true);
        assertThatThrownBy(() -> this.service.createRule(command("AMLRULE", null, "{\"code\":\"STRUCTURING\",\"currency\":\"ZWG\"}")))
                .isInstanceOf(GeneralPlatformDomainRuleException.class);
        assertThatThrownBy(() -> this.service.createRule(command("AMLRULE", null, "{\"code\":\"SHARED_IDENTITY\",\"currency\":\"ZWG\"}")))
                .isInstanceOf(PlatformApiDataValidationException.class);
    }

    @Test
    void theCashReportKeepsClientsWhoseCashThatDayReachedTheThreshold() {
        when(this.store.rules()).thenReturn(List.of(new Rule(1L, AmlRules.STRUCTURING, "USD", true, "{\"threshold\":1000}", null, null)));
        final OffsetDateTime at = OffsetDateTime.of(2026, 12, 11, 9, 0, 0, 0, ZoneOffset.UTC);
        when(this.store.cashOn(LocalDate.of(2026, 12, 11), "USD")).thenReturn(List.of(
                new Object[] { 1L, 41L, "Tariro Moyo", "EXT41", 9L, "000000009", AmlStore.DEPOSIT, new BigDecimal("600"), at, "Head Office" },
                new Object[] { 2L, 41L, "Tariro Moyo", "EXT41", 9L, "000000009", AmlStore.WITHDRAWAL, new BigDecimal("450"), at,
                        "Head Office" },
                new Object[] { 3L, 42L, "Bob Ncube", "=cmd()", 10L, "000000010", AmlStore.DEPOSIT, new BigDecimal("999"), at, "Head Office" }));
        final AmlService.CashReport r = this.service.cashReport(LocalDate.of(2026, 12, 11), "USD", null);
        assertThat(r.threshold()).isEqualByComparingTo("1000");
        assertThat(r.clients()).hasSize(1);
        assertThat(r.clients().get(0).clientId()).isEqualTo(41L);
        assertThat(r.clients().get(0).total()).isEqualByComparingTo("1050");
        assertThat(r.clients().get(0).singleOverThreshold()).isFalse();
        assertThat(r.clients().get(0).transactions()).extracting(AmlService.CashEntry::type).containsExactly("DEPOSIT", "WITHDRAWAL");

        assertThat(this.service.cashReport(LocalDate.of(2026, 12, 11), "USD", new BigDecimal("900")).clients()).hasSize(2);
        assertThatThrownBy(() -> this.service.cashReport(LocalDate.of(2026, 12, 11), "ZWG", null))
                .isInstanceOf(PlatformApiDataValidationException.class);
    }

    @Test
    void csvCellsNeverRunAsSpreadsheetFormulas() {
        assertThat(AmlService.csv("=cmd()")).isEqualTo("'=cmd()");
        assertThat(AmlService.csv("-1+1")).isEqualTo("'-1+1");
        assertThat(AmlService.csv("Moyo, T")).isEqualTo("\"Moyo, T\"");
        assertThat(AmlService.csv(null)).isEmpty();
    }

    @Test
    void declaredIncomeOfAClientOutsideTheUsersOfficeReadsAsMissing() {
        when(this.context.officeHierarchy()).thenReturn(".1.3.");
        when(this.store.clientOfficeHierarchy(41L)).thenReturn(Optional.of(".1.2."));
        assertThatThrownBy(() -> this.service.declaredIncome(41L)).isInstanceOf(AmlNotFoundException.class);
        verify(this.store, never()).declaredIncome(anyLong());
    }
}
