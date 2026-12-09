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
package org.apache.fineract.portfolio.accountalert;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.google.gson.JsonParser;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import org.apache.fineract.commands.domain.CommandSource;
import org.apache.fineract.infrastructure.businessdate.domain.BusinessDateType;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.domain.FineractPlatformTenant;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.apache.fineract.portfolio.accountalert.exception.AlertAcknowledgementRequiredException;
import org.apache.fineract.portfolio.accountalert.service.AccountAlertGuard;
import org.apache.fineract.portfolio.accountalert.service.AccountAlertStore;
import org.apache.fineract.portfolio.accountalert.service.AccountAlertStore.TargetFacts;
import org.apache.fineract.portfolio.accountalert.service.AccountAlertStore.Targets;
import org.apache.fineract.useradministration.domain.AppUser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class AccountAlertGuardTest {

    private static final OffsetDateTime MADE = OffsetDateTime.of(2026, 12, 9, 10, 0, 0, 0, ZoneOffset.ofHours(2));
    private static final LocalDateTime MADE_UTC = LocalDateTime.of(2026, 12, 9, 8, 0, 0);
    private static final Targets ACCOUNT = new Targets(Set.of(17L, 18L), Set.of(41L), Set.of());

    private AccountAlertStore store;
    private AccountAlertGuard guard;
    private AppUser teller;

    @BeforeEach
    void setUp() {
        ThreadLocalContextUtil.setTenant(new FineractPlatformTenant(1L, "default", "Default", "Africa/Harare", null));
        ThreadLocalContextUtil.setBusinessDates(new HashMap<>(Map.of(BusinessDateType.BUSINESS_DATE, LocalDate.of(2026, 12, 9))));
        store = mock(AccountAlertStore.class);
        guard = new AccountAlertGuard(store);
        teller = mock(AppUser.class);
        when(teller.getId()).thenReturn(9L);
        when(store.acknowledgementMinutes()).thenReturn(OptionalInt.of(60));
        when(store.isCashPaymentType(1L)).thenReturn(true);
        when(store.isCashPaymentType(2L)).thenReturn(false);
        when(store.savingsFacts(41L)).thenReturn(Optional.of(new TargetFacts(1L, 17L)));
        when(store.forSavings(41L, 17L)).thenReturn(ACCOUNT);
    }

    @Test
    void aCashWithdrawalWaitsForTheTellerToAcknowledge() {
        when(store.unacknowledged(eq(ACCOUNT), any(), eq(9L), eq(MADE_UTC.minusMinutes(60)), eq(MADE_UTC.plusSeconds(60))))
                .thenReturn(List.of(7L, 8L));
        final AlertAcknowledgementRequiredException refused = assertThrows(AlertAcknowledgementRequiredException.class,
                () -> guard.check(source("SAVINGSACCOUNT", "WITHDRAWAL", teller), savings(41L, "{\"paymentTypeId\":1}")));
        assertEquals("error.msg.account.alert.acknowledgement.required", refused.getGlobalisationMessageCode());
        assertEquals(List.of(7L, 8L), List.of(refused.getDefaultUserMessageArgs()));
    }

    @Test
    void anAcknowledgedAlertLetsTheCashPostingThrough() {
        when(store.unacknowledged(any(), any(), anyLong(), any(), any())).thenReturn(List.of());
        guard.check(source("SAVINGSACCOUNT", "DEPOSIT", teller), savings(41L, "{\"paymentTypeId\":1}"));
        verify(store).unacknowledged(eq(ACCOUNT), any(), eq(9L), any(), any());
    }

    @Test
    void aPostingWithNoPaymentTypeIsCash() {
        when(store.unacknowledged(any(), any(), anyLong(), any(), any())).thenReturn(List.of(7L));
        assertThrows(AlertAcknowledgementRequiredException.class,
                () -> guard.check(source("SAVINGSACCOUNT", "DEPOSIT", teller), savings(41L, "{}")));
    }

    @Test
    void aNonCashPostingIsNotHeld() {
        guard.check(source("SAVINGSACCOUNT", "DEPOSIT", teller), savings(41L, "{\"paymentTypeId\":2}"));
        verify(store, never()).unacknowledged(any(), any(), anyLong(), any(), any());
        verify(store, never()).savingsFacts(any());
    }

    @Test
    void nothingIsHeldWhenTheSettingIsOff() {
        when(store.acknowledgementMinutes()).thenReturn(OptionalInt.empty());
        guard.check(source("SAVINGSACCOUNT", "WITHDRAWAL", teller), savings(41L, "{\"paymentTypeId\":1}"));
        verify(store, never()).unacknowledged(any(), any(), anyLong(), any(), any());
    }

    @Test
    void commandsThatAreNotCounterPostingsAreNotLookedAt() {
        final AccountAlertStore untouched = mock(AccountAlertStore.class);
        final AccountAlertGuard quiet = new AccountAlertGuard(untouched);
        quiet.check(source("CLIENT", "CREATE", teller), JsonCommand.from("{}"));
        quiet.check(source("SAVINGSACCOUNT", "CLOSE", teller), savings(41L, "{}"));
        quiet.check(source("ACCOUNTTRANSFER", "CREATE", teller), JsonCommand.from("{}"));
        verifyNoInteractions(untouched);
    }

    @Test
    void aCashLoanRepaymentWaitsForAlertsOnTheLoanAndItsClient() {
        final Targets loan = new Targets(Set.of(17L), Set.of(), Set.of(5L));
        when(store.loanFacts(5L)).thenReturn(Optional.of(new TargetFacts(1L, 17L)));
        when(store.forLoan(5L, 17L)).thenReturn(loan);
        when(store.unacknowledged(eq(loan), any(), eq(9L), any(), any())).thenReturn(List.of(3L));
        assertThrows(AlertAcknowledgementRequiredException.class,
                () -> guard.check(source("LOAN", "REPAYMENT", teller), command("{\"paymentTypeId\":1}", 5L, null, 5L)));
    }

    @Test
    void theMakerIsTheOneWhoMustHaveAcknowledged() {
        final AppUser maker = mock(AppUser.class);
        when(maker.getId()).thenReturn(4L);
        when(store.unacknowledged(any(), any(), anyLong(), any(), any())).thenReturn(List.of());
        guard.check(source("SAVINGSACCOUNT", "WITHDRAWAL", maker), savings(41L, "{\"paymentTypeId\":1}"));
        verify(store).unacknowledged(eq(ACCOUNT), any(), eq(4L), any(), any());
    }

    @AfterEach
    void tearDown() {
        ThreadLocalContextUtil.reset();
    }

    private static CommandSource source(final String entity, final String action, final AppUser maker) {
        return CommandSource.builder().entityName(entity).actionName(action).commandAsJson("{}").maker(maker).madeOnDate(MADE).build();
    }

    private static JsonCommand savings(final Long savingsId, final String json) {
        return command(json, savingsId, savingsId, null);
    }

    private static JsonCommand command(final String json, final Long resourceId, final Long savingsId, final Long loanId) {
        return JsonCommand.from(json, JsonParser.parseString(json), new FromJsonHelper(), null, resourceId, null, null, null, loanId,
                savingsId, null, null, null, null, null, null, null);
    }
}
