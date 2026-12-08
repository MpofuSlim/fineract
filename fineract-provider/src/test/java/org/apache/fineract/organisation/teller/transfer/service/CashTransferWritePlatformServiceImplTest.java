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
package org.apache.fineract.organisation.teller.transfer.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.apache.fineract.accounting.common.AccountingConstants.FinancialActivity;
import org.apache.fineract.accounting.glaccount.domain.GLAccount;
import org.apache.fineract.accounting.journalentry.domain.JournalEntryType;
import org.apache.fineract.infrastructure.businessdate.domain.BusinessDateType;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.domain.FineractPlatformTenant;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.organisation.office.domain.Office;
import org.apache.fineract.organisation.office.exception.OfficeNotFoundException;
import org.apache.fineract.organisation.teller.day.exception.TillDayStateException;
import org.apache.fineract.organisation.teller.day.service.TillDayGuard;
import org.apache.fineract.organisation.teller.exception.CashierNotFoundException;
import org.apache.fineract.organisation.teller.limit.exception.TellerCashLimitExceededException;
import org.apache.fineract.organisation.teller.limit.service.TellerCashPositionReader;
import org.apache.fineract.organisation.teller.limit.service.TellerLimitStore;
import org.apache.fineract.organisation.teller.limit.service.TellerLimitStore.Limits;
import org.apache.fineract.organisation.teller.transfer.CashTransferKind;
import org.apache.fineract.organisation.teller.transfer.CashTransferStatus;
import org.apache.fineract.organisation.teller.transfer.exception.CashTransferNotFoundException;
import org.apache.fineract.organisation.teller.transfer.exception.CashTransferStateException;
import org.apache.fineract.organisation.teller.transfer.exception.VaultCashLimitExceededException;
import org.apache.fineract.organisation.teller.transfer.service.CashTransferJournal.Line;
import org.apache.fineract.organisation.teller.transfer.service.CashTransferStore.OfficeFacts;
import org.apache.fineract.organisation.teller.transfer.service.CashTransferStore.TillFacts;
import org.apache.fineract.organisation.teller.transfer.service.CashTransferStore.TransferFacts;
import org.apache.fineract.organisation.teller.transfer.service.CashTransferStore.VaultLimit;
import org.apache.fineract.useradministration.domain.AppUser;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

/**
 * What sending, receiving and cancelling a cash transfer change, what they book and what they refuse. The requests are
 * read by the real validator; the SQL is covered by CashTransferSqlPostgreSQLTest and the ledger posting by
 * CashTransferJournalTest.
 */
class CashTransferWritePlatformServiceImplTest {

    private static final Long USER = 21L;
    private static final Long OTHER_USER = 4L;
    private static final Long STAFF = 9L;
    private static final Long BRANCH = 2L;
    private static final Long OTHER_BRANCH = 3L;
    private static final Long FROM_TILL = 15L;
    private static final Long TO_TILL = 16L;
    private static final Long FROM_TELLER = 3L;
    private static final Long TO_TELLER = 4L;
    private static final Long BANK_GL = 31L;
    private static final Long TRANSFER = 77L;
    private static final String REFERENCE = "SEAL-004417";
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 7);
    private static final LocalDate LONG_AGO = LocalDate.of(2000, 1, 1);
    private static final LocalDate FAR_AHEAD = LocalDate.of(2999, 12, 31);

    private static final String TILL_REQUEST = "{\"kind\":\"tillToTill\",\"fromCashierId\":15,\"toCashierId\":16,\"currencyCode\":\"USD\","
            + "\"amount\":1500,\"note\":\"Float\",\"locale\":\"en\"}";
    private static final String VAULT_REQUEST = "{\"kind\":\"vaultToVault\",\"fromOfficeId\":2,\"toOfficeId\":3,\"currencyCode\":\"USD\","
            + "\"amount\":20000,\"reference\":\"SEAL-004417\",\"carrier\":\"Fawcett\",\"note\":\"Month end\",\"locale\":\"en\"}";

    private Office office;
    private AppUser user;
    private CashTransferStore store;
    private TellerLimitStore tellerStore;
    private TellerCashPositionReader positionReader;
    private CashTransferJournal journal;
    private TillDayGuard tillDayGuard;
    private JsonCommand command;
    private GLAccount vaultAccount;
    private GLAccount transitAccount;
    private GLAccount bankAccount;
    private GLAccount shortageAccount;
    private GLAccount excessAccount;
    private CashTransferWritePlatformServiceImpl underTest;

    @BeforeEach
    void setUp() {
        ThreadLocalContextUtil.setTenant(new FineractPlatformTenant(1L, "default", "Default", "Africa/Harare", null));
        ThreadLocalContextUtil.setBusinessDates(
                new HashMap<>(Map.of(BusinessDateType.BUSINESS_DATE, TODAY, BusinessDateType.COB_DATE, TODAY.minusDays(1))));

        this.office = mock(Office.class);
        when(this.office.getHierarchy()).thenReturn(".2.");
        this.user = mock(AppUser.class);
        when(this.user.getOffice()).thenReturn(this.office);
        when(this.user.getId()).thenReturn(USER);
        when(this.user.getStaffId()).thenReturn(STAFF);
        final PlatformSecurityContext context = mock(PlatformSecurityContext.class);
        when(context.authenticatedUser()).thenReturn(this.user);

        this.store = mock(CashTransferStore.class);
        when(this.store.organisationCurrencies()).thenReturn(List.of("USD", "ZWG"));
        when(this.store.findTill(FROM_TILL))
                .thenReturn(Optional.of(new TillFacts(FROM_TILL, FROM_TELLER, "Till 1", STAFF, BRANCH, LONG_AGO, FAR_AHEAD)));
        when(this.store.findTill(TO_TILL))
                .thenReturn(Optional.of(new TillFacts(TO_TILL, TO_TELLER, "Till 2", 10L, BRANCH, LONG_AGO, FAR_AHEAD)));
        when(this.store.findOffice(BRANCH)).thenReturn(Optional.of(new OfficeFacts(BRANCH, "Harare Branch", ".2.")));
        when(this.store.findOffice(OTHER_BRANCH)).thenReturn(Optional.of(new OfficeFacts(OTHER_BRANCH, "Bulawayo Branch", ".3.")));
        when(this.store.insertTransfer(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), anyLong(),
                any())).thenReturn(TRANSFER);
        when(this.store.close(anyLong(), any(), any(), any(), anyLong(), any(), any())).thenReturn(1);
        when(this.store.ledgerBalance(anyLong(), anyLong(), any())).thenReturn(new BigDecimal("100000"));
        when(this.store.inTransitToVault(anyLong(), any())).thenReturn(BigDecimal.ZERO);
        when(this.store.inTransitToTill(anyLong(), any())).thenReturn(BigDecimal.ZERO);

        this.tellerStore = mock(TellerLimitStore.class);
        when(this.tellerStore.worksTill(eq(STAFF), eq(FROM_TILL), any(), any())).thenReturn(true);
        this.positionReader = mock(TellerCashPositionReader.class);
        when(this.positionReader.netCash(FROM_TILL, "USD")).thenReturn(new BigDecimal("5000"));
        when(this.positionReader.netCash(TO_TILL, "USD")).thenReturn(new BigDecimal("1000"));

        this.vaultAccount = mock(GLAccount.class);
        when(this.vaultAccount.getId()).thenReturn(101L);
        this.transitAccount = mock(GLAccount.class);
        this.bankAccount = mock(GLAccount.class);
        when(this.bankAccount.getId()).thenReturn(BANK_GL);
        this.shortageAccount = mock(GLAccount.class);
        this.excessAccount = mock(GLAccount.class);
        this.journal = mock(CashTransferJournal.class);
        when(this.journal.account(FinancialActivity.CASH_AT_MAINVAULT)).thenReturn(this.vaultAccount);
        when(this.journal.account(FinancialActivity.CASH_IN_TRANSIT)).thenReturn(this.transitAccount);
        when(this.journal.account(FinancialActivity.CASH_SHORTAGE)).thenReturn(this.shortageAccount);
        when(this.journal.account(FinancialActivity.CASH_EXCESS)).thenReturn(this.excessAccount);
        when(this.journal.bankAccount(BANK_GL)).thenReturn(this.bankAccount);

        this.command = mock(JsonCommand.class);
        this.tillDayGuard = mock(TillDayGuard.class);
        this.underTest = new CashTransferWritePlatformServiceImpl(context, this.store, this.tellerStore, this.positionReader,
                new CashTransferCommandValidator(new FromJsonHelper()), this.journal, this.tillDayGuard);
    }

    @AfterEach
    void tearDown() {
        ThreadLocalContextUtil.reset();
    }

    // ---- sending between tills -------------------------------------------------------------------------------------

    @Test
    void cashSentToAnotherTillLeavesTheSendersTillAtOnceAndBooksNothing() {
        when(this.command.json()).thenReturn(TILL_REQUEST);

        final CommandProcessingResult result = this.underTest.dispatch(CashTransferKind.ENTITY_TILL_TRANSFER, this.command);

        // both tills' rows are locked, the lower id first, before either is looked at
        final InOrder inOrder = inOrder(this.tellerStore, this.positionReader);
        inOrder.verify(this.tellerStore).lockCashier(FROM_TILL);
        inOrder.verify(this.tellerStore).lockCashier(TO_TILL);
        inOrder.verify(this.positionReader).netCash(FROM_TILL, "USD");

        verify(this.store).insertTransfer(eq(CashTransferKind.TILL_TO_TILL), eq("USD"), eq(new BigDecimal("1500")), eq(BRANCH), eq(BRANCH),
                eq(FROM_TILL), eq(TO_TILL), eq(null), eq(null), eq(null), eq("Float"), eq(TODAY), eq(USER), any());
        verify(this.store).insertCashierTransaction(eq(FROM_TILL), eq(CashTransferStore.CASHIER_TXN_CASH_OUT), eq(new BigDecimal("1500")),
                eq(TODAY), any(), eq(TRANSFER), eq("Cash transfer 77 to till Till 2"), eq("USD"));
        // both tills are the office's cash at teller: no ledger balance moves
        verifyNoInteractions(this.journal);
        assertThat(result.getResourceId()).isEqualTo(TRANSFER);
        assertThat(result.getOfficeId()).isEqualTo(BRANCH);
        assertThat(result.getChanges()).containsEntry("status", "inTransit").containsEntry("kind", "tillToTill");
    }

    @Test
    void onlyTheCashierWorkingTheSendingTillSendsFromIt() {
        when(this.command.json()).thenReturn(TILL_REQUEST);

        when(this.tellerStore.worksTill(eq(STAFF), eq(FROM_TILL), any(), any())).thenReturn(false);
        assertRefused(() -> this.underTest.dispatch(CashTransferKind.ENTITY_TILL_TRANSFER, this.command), "error.msg.cash.transfer.not.own.till");

        // a user who is not a member of staff works no till
        when(this.user.getStaffId()).thenReturn(null);
        assertRefused(() -> this.underTest.dispatch(CashTransferKind.ENTITY_TILL_TRANSFER, this.command), "error.msg.cash.transfer.not.own.till");
        verifyNothingSent();
    }

    @Test
    void aTillSendsToAnotherTillOfItsOwnOfficeThatSomeoneIsAllocatedToToday() {
        when(this.command.json()).thenReturn(TILL_REQUEST.replace("\"toCashierId\":16", "\"toCashierId\":15"));
        assertRefused(() -> this.underTest.dispatch(CashTransferKind.ENTITY_TILL_TRANSFER, this.command), "error.msg.cash.transfer.same.till");

        when(this.command.json()).thenReturn(TILL_REQUEST);
        when(this.store.findTill(TO_TILL))
                .thenReturn(Optional.of(new TillFacts(TO_TILL, TO_TELLER, "Till 2", 10L, OTHER_BRANCH, LONG_AGO, FAR_AHEAD)));
        assertRefused(() -> this.underTest.dispatch(CashTransferKind.ENTITY_TILL_TRANSFER, this.command),
                "error.msg.cash.transfer.till.other.office");

        when(this.store.findTill(TO_TILL))
                .thenReturn(Optional.of(new TillFacts(TO_TILL, TO_TELLER, "Till 2", 10L, BRANCH, LONG_AGO, LONG_AGO.plusDays(1))));
        assertRefused(() -> this.underTest.dispatch(CashTransferKind.ENTITY_TILL_TRANSFER, this.command),
                "error.msg.cash.transfer.till.not.allocated.today");

        when(this.store.findTill(TO_TILL)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> this.underTest.dispatch(CashTransferKind.ENTITY_TILL_TRANSFER, this.command))
                .isInstanceOf(CashierNotFoundException.class);
        verifyNothingSent();
    }

    @Test
    void aTillCannotSendMoreThanItHolds() {
        when(this.command.json()).thenReturn(TILL_REQUEST);
        when(this.positionReader.netCash(FROM_TILL, "USD")).thenReturn(new BigDecimal("1499.99"));

        assertThatThrownBy(() -> this.underTest.dispatch(CashTransferKind.ENTITY_TILL_TRANSFER, this.command))
                .isInstanceOfSatisfying(CashTransferStateException.class, e -> {
                    assertThat(e.getGlobalisationMessageCode()).isEqualTo("error.msg.cash.transfer.insufficient.cash");
                    assertThat(e.getMessage()).contains("The till holds 1499.99 USD").contains("1500");
                });
        verifyNothingSent();

        // exactly what it holds may go
        when(this.positionReader.netCash(FROM_TILL, "USD")).thenReturn(new BigDecimal("1500.00"));
        assertThatCode(() -> this.underTest.dispatch(CashTransferKind.ENTITY_TILL_TRANSFER, this.command)).doesNotThrowAnyException();
    }

    @Test
    void cashIsNotSentToATillItWouldTakePastItsCashLimitCountingWhatIsAlreadyOnItsWay() {
        // it holds 1,000, another 600 is on its way, and it may hold 3,100: room for 1,500 and not a cent more
        when(this.tellerStore.limitsOf(TO_TELLER, "USD")).thenReturn(Optional.of(new Limits(new BigDecimal("3100"), null)));
        when(this.store.inTransitToTill(TO_TILL, "USD")).thenReturn(new BigDecimal("600"));

        when(this.command.json()).thenReturn(TILL_REQUEST);
        assertThatCode(() -> this.underTest.dispatch(CashTransferKind.ENTITY_TILL_TRANSFER, this.command)).doesNotThrowAnyException();

        when(this.command.json()).thenReturn(TILL_REQUEST.replace("1500", "1500.01"));
        assertThatThrownBy(() -> this.underTest.dispatch(CashTransferKind.ENTITY_TILL_TRANSFER, this.command))
                .isInstanceOf(TellerCashLimitExceededException.class).hasMessageContaining("3100.01 USD");
    }

    @Test
    void eachTillsDayIsReadOnceBothTillsAreLocked() {
        when(this.command.json()).thenReturn(TILL_REQUEST);

        // each till's day is read once both tills' rows are locked
        this.underTest.dispatch(CashTransferKind.ENTITY_TILL_TRANSFER, this.command);
        final InOrder inOrder = inOrder(this.tellerStore, this.tillDayGuard, this.positionReader);
        inOrder.verify(this.tellerStore).lockCashier(FROM_TILL);
        inOrder.verify(this.tellerStore).lockCashier(TO_TILL);
        inOrder.verify(this.tillDayGuard).checkNotClosed(FROM_TILL);
        inOrder.verify(this.tillDayGuard).checkNotClosed(TO_TILL);
        inOrder.verify(this.positionReader).netCash(FROM_TILL, "USD");
    }

    @Test
    void cashIsNotSentFromATillWhoseDayIsCounted() {
        when(this.command.json()).thenReturn(TILL_REQUEST);
        doThrow(TillDayStateException.tillClosed(FROM_TILL, TODAY, "closed")).when(this.tillDayGuard).checkNotClosed(FROM_TILL);

        assertThatThrownBy(() -> this.underTest.dispatch(CashTransferKind.ENTITY_TILL_TRANSFER, this.command))
                .isInstanceOf(TillDayStateException.class);
        verifyNothingSent();
    }

    @Test
    void cashIsNotSentToATillWhoseDayIsCounted() {
        when(this.command.json()).thenReturn(TILL_REQUEST);
        doThrow(TillDayStateException.tillClosed(TO_TILL, TODAY, "awaitingAuthorisation")).when(this.tillDayGuard).checkNotClosed(TO_TILL);

        assertThatThrownBy(() -> this.underTest.dispatch(CashTransferKind.ENTITY_TILL_TRANSFER, this.command))
                .isInstanceOf(TillDayStateException.class);
        verifyNothingSent();
    }

    @Test
    void aCommandAllowedOnOneKindOfTransferDoesNothingToTheOther() {
        when(this.command.json()).thenReturn(TILL_REQUEST);
        assertRefused(() -> this.underTest.dispatch(CashTransferKind.ENTITY_VAULT_TRANSFER, this.command), "error.msg.cash.transfer.wrong.kind");

        when(this.command.json()).thenReturn(VAULT_REQUEST);
        assertRefused(() -> this.underTest.dispatch(CashTransferKind.ENTITY_TILL_TRANSFER, this.command), "error.msg.cash.transfer.wrong.kind");

        when(this.store.findFacts(TRANSFER)).thenReturn(Optional.of(vaultToVault(CashTransferStatus.IN_TRANSIT, OTHER_USER)));
        when(this.command.json()).thenReturn("{\"note\":\"x\"}");
        assertRefused(() -> this.underTest.receive(CashTransferKind.ENTITY_TILL_TRANSFER, TRANSFER, this.command),
                "error.msg.cash.transfer.wrong.kind");
        assertRefused(() -> this.underTest.cancel(CashTransferKind.ENTITY_TILL_TRANSFER, TRANSFER, this.command),
                "error.msg.cash.transfer.wrong.kind");
        verifyNothingSent();
        verify(this.store, never()).close(anyLong(), any(), any(), any(), anyLong(), any(), any());
    }

    // ---- sending from and to vaults --------------------------------------------------------------------------------

    @Test
    void cashSentFromOneVaultToAnotherIsBookedOutOfTheVaultIntoTransitInTheSendingOffice() {
        when(this.command.json()).thenReturn(VAULT_REQUEST);

        final CommandProcessingResult result = this.underTest.dispatch(CashTransferKind.ENTITY_VAULT_TRANSFER, this.command);

        // both vaults' rows are locked, the lower office id first, before the books are read
        final InOrder inOrder = inOrder(this.store);
        inOrder.verify(this.store).lockVault(BRANCH, "USD");
        inOrder.verify(this.store).lockVault(OTHER_BRANCH, "USD");
        inOrder.verify(this.store).ledgerBalance(101L, BRANCH, "USD");

        verify(this.store).insertTransfer(eq(CashTransferKind.VAULT_TO_VAULT), eq("USD"), eq(new BigDecimal("20000")), eq(BRANCH),
                eq(OTHER_BRANCH), eq(null), eq(null), eq(null), eq(REFERENCE), eq("Fawcett"), eq("Month end"), eq(TODAY), eq(USER), any());
        assertLines(posted("CT77-S", BRANCH, "Cash transfer 77 sent"), line(this.transitAccount, JournalEntryType.DEBIT, "20000"),
                line(this.vaultAccount, JournalEntryType.CREDIT, "20000"));
        verify(this.store, never()).insertCashierTransaction(anyLong(), anyInt(), any(), any(), any(), anyLong(), any(), any());
        assertThat(result.getResourceId()).isEqualTo(TRANSFER);
        assertThat(result.getOfficeId()).isEqualTo(BRANCH);
    }

    @Test
    void aVaultSendsOnlyWhatTheBooksSayItHolds() {
        when(this.command.json()).thenReturn(VAULT_REQUEST);
        when(this.store.ledgerBalance(101L, BRANCH, "USD")).thenReturn(new BigDecimal("19999.99"));

        assertThatThrownBy(() -> this.underTest.dispatch(CashTransferKind.ENTITY_VAULT_TRANSFER, this.command))
                .isInstanceOfSatisfying(CashTransferStateException.class, e -> {
                    assertThat(e.getGlobalisationMessageCode()).isEqualTo("error.msg.cash.transfer.insufficient.cash");
                    assertThat(e.getMessage()).contains("The vault holds 19999.99 USD");
                });
        verifyNothingSent();
    }

    @Test
    void theVaultTheCashLeavesMustBeAnOfficeOfTheCallers() {
        when(this.command.json()).thenReturn(VAULT_REQUEST);

        // a user of the receiving branch cannot send the other branch's cash to themselves
        when(this.office.getHierarchy()).thenReturn(".3.");
        assertThatThrownBy(() -> this.underTest.dispatch(CashTransferKind.ENTITY_VAULT_TRANSFER, this.command))
                .isInstanceOf(OfficeNotFoundException.class);

        // head office covers every branch
        when(this.office.getHierarchy()).thenReturn(".");
        assertThatCode(() -> this.underTest.dispatch(CashTransferKind.ENTITY_VAULT_TRANSFER, this.command)).doesNotThrowAnyException();

        when(this.store.findOffice(OTHER_BRANCH)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> this.underTest.dispatch(CashTransferKind.ENTITY_VAULT_TRANSFER, this.command))
                .isInstanceOf(OfficeNotFoundException.class);

        when(this.command.json()).thenReturn(VAULT_REQUEST.replace("\"toOfficeId\":3", "\"toOfficeId\":2"));
        assertRefused(() -> this.underTest.dispatch(CashTransferKind.ENTITY_VAULT_TRANSFER, this.command), "error.msg.cash.transfer.same.office");
    }

    @Test
    void cashIsNotSentToAVaultItWouldTakePastItsLimitCountingWhatIsAlreadyOnItsWay() {
        // it holds 20,000, another 15,000 is on its way, and it may hold 55,000: room for 20,000 and not a cent more
        when(this.store.vaultCashLimit(OTHER_BRANCH, "USD")).thenReturn(Optional.of(new BigDecimal("55000")));
        when(this.store.ledgerBalance(101L, OTHER_BRANCH, "USD")).thenReturn(new BigDecimal("20000"));
        when(this.store.inTransitToVault(OTHER_BRANCH, "USD")).thenReturn(new BigDecimal("15000"));

        when(this.command.json()).thenReturn(VAULT_REQUEST);
        assertThatCode(() -> this.underTest.dispatch(CashTransferKind.ENTITY_VAULT_TRANSFER, this.command)).doesNotThrowAnyException();

        when(this.command.json()).thenReturn(VAULT_REQUEST.replace("20000", "20000.01"));
        assertThatThrownBy(() -> this.underTest.dispatch(CashTransferKind.ENTITY_VAULT_TRANSFER, this.command))
                .isInstanceOf(VaultCashLimitExceededException.class).hasMessageContaining("55000.01 USD");
    }

    @Test
    void cashDrawnFromABankIsBookedOutOfTheBankAccountInTheOfficeItIsFor() {
        when(this.command.json()).thenReturn("{\"kind\":\"bankToVault\",\"toOfficeId\":2,\"bankGlAccountId\":31,\"currencyCode\":\"USD\","
                + "\"amount\":20000,\"reference\":\"SEAL-004417\",\"locale\":\"en\"}");

        final CommandProcessingResult result = this.underTest.dispatch(CashTransferKind.ENTITY_VAULT_TRANSFER, this.command);

        verify(this.store).insertTransfer(eq(CashTransferKind.BANK_TO_VAULT), eq("USD"), eq(new BigDecimal("20000")), eq(null), eq(BRANCH),
                eq(null), eq(null), eq(BANK_GL), eq(REFERENCE), eq(null), eq(null), eq(TODAY), eq(USER), any());
        assertLines(posted("CT77-S", BRANCH, "Cash transfer 77 sent"), line(this.transitAccount, JournalEntryType.DEBIT, "20000"),
                line(this.bankAccount, JournalEntryType.CREDIT, "20000"));
        // no vault's cash leaves, so none is asked whether it holds the amount
        verify(this.store, never()).ledgerBalance(anyLong(), anyLong(), any());
        assertThat(result.getOfficeId()).isEqualTo(BRANCH);

        // the vault it is for must be an office of the caller's
        when(this.office.getHierarchy()).thenReturn(".3.");
        assertThatThrownBy(() -> this.underTest.dispatch(CashTransferKind.ENTITY_VAULT_TRANSFER, this.command))
                .isInstanceOf(OfficeNotFoundException.class);
    }

    @Test
    void cashBankedIsBookedOutOfTheVaultIntoTransit() {
        when(this.command.json()).thenReturn("{\"kind\":\"vaultToBank\",\"fromOfficeId\":2,\"bankGlAccountId\":31,\"currencyCode\":\"USD\","
                + "\"amount\":20000,\"reference\":\"SEAL-004417\",\"locale\":\"en\"}");

        this.underTest.dispatch(CashTransferKind.ENTITY_VAULT_TRANSFER, this.command);

        verify(this.store).insertTransfer(eq(CashTransferKind.VAULT_TO_BANK), eq("USD"), eq(new BigDecimal("20000")), eq(BRANCH), eq(null),
                eq(null), eq(null), eq(BANK_GL), eq(REFERENCE), eq(null), eq(null), eq(TODAY), eq(USER), any());
        assertLines(posted("CT77-S", BRANCH, "Cash transfer 77 sent"), line(this.transitAccount, JournalEntryType.DEBIT, "20000"),
                line(this.vaultAccount, JournalEntryType.CREDIT, "20000"));
        verify(this.store).ledgerBalance(101L, BRANCH, "USD");
    }

    // ---- receiving -------------------------------------------------------------------------------------------------

    @Test
    void theReceivingCashierTakesTheCashIntoTheirTill() {
        when(this.store.findFacts(TRANSFER)).thenReturn(Optional.of(tillToTill(CashTransferStatus.IN_TRANSIT, OTHER_USER)));
        when(this.tellerStore.worksTill(eq(STAFF), eq(TO_TILL), any(), any())).thenReturn(true);
        when(this.command.json()).thenReturn("{}");

        final CommandProcessingResult result = this.underTest.receive(CashTransferKind.ENTITY_TILL_TRANSFER, TRANSFER, this.command);

        verify(this.store).close(eq(TRANSFER), eq(CashTransferStatus.RECEIVED), eq(new BigDecimal("1500")), eq(null), eq(USER), any(),
                eq(TODAY));
        verify(this.store).insertCashierTransaction(eq(TO_TILL), eq(CashTransferStore.CASHIER_TXN_CASH_IN), eq(new BigDecimal("1500")),
                eq(TODAY), any(), eq(TRANSFER), eq("Cash transfer 77 from till Till 1"), eq("USD"));
        verifyNoInteractions(this.journal);
        assertThat(result.getChanges()).containsEntry("status", "received");
    }

    @Test
    void cashIsNotReceivedIntoATillWhoseDayIsCounted() {
        when(this.store.findFacts(TRANSFER)).thenReturn(Optional.of(tillToTill(CashTransferStatus.IN_TRANSIT, OTHER_USER)));
        when(this.tellerStore.worksTill(eq(STAFF), eq(TO_TILL), any(), any())).thenReturn(true);
        when(this.command.json()).thenReturn("{}");
        doThrow(TillDayStateException.tillClosed(TO_TILL, TODAY, "closed")).when(this.tillDayGuard).checkNotClosed(TO_TILL);

        assertThatThrownBy(() -> this.underTest.receive(CashTransferKind.ENTITY_TILL_TRANSFER, TRANSFER, this.command))
                .isInstanceOf(TillDayStateException.class);
        // the receiving till's day is read under that till's lock
        final InOrder inOrder = inOrder(this.tellerStore, this.tillDayGuard);
        inOrder.verify(this.tellerStore).lockCashier(TO_TILL);
        inOrder.verify(this.tillDayGuard).checkNotClosed(TO_TILL);
        verifyNothingClosed();
    }

    @Test
    void takingCashBackIsNotStoppedByADay() {
        // a till cannot be counted while its transfer is in transit, so cancelling never meets a counted day
        when(this.store.findFacts(TRANSFER)).thenReturn(Optional.of(tillToTill(CashTransferStatus.IN_TRANSIT, USER)));
        when(this.command.json()).thenReturn("{\"note\":\"Sent to the wrong till\"}");

        this.underTest.cancel(CashTransferKind.ENTITY_TILL_TRANSFER, TRANSFER, this.command);

        verifyNoInteractions(this.tillDayGuard);
    }

    @Test
    void theSenderDoesNotAlsoSayTheCashArrived() {
        when(this.store.findFacts(TRANSFER)).thenReturn(Optional.of(tillToTill(CashTransferStatus.IN_TRANSIT, USER)));
        when(this.tellerStore.worksTill(eq(STAFF), eq(TO_TILL), any(), any())).thenReturn(true);
        when(this.command.json()).thenReturn("{}");

        assertRefused(() -> this.underTest.receive(CashTransferKind.ENTITY_TILL_TRANSFER, TRANSFER, this.command),
                "error.msg.cash.transfer.own.transfer");
        verifyNothingClosed();
    }

    @Test
    void onlyTheCashierWorkingTheReceivingTillReceivesAndForTheAmountSent() {
        when(this.store.findFacts(TRANSFER)).thenReturn(Optional.of(tillToTill(CashTransferStatus.IN_TRANSIT, OTHER_USER)));
        when(this.command.json()).thenReturn("{}");
        // working the sending till is not working the receiving one
        assertRefused(() -> this.underTest.receive(CashTransferKind.ENTITY_TILL_TRANSFER, TRANSFER, this.command),
                "error.msg.cash.transfer.not.own.till");

        when(this.tellerStore.worksTill(eq(STAFF), eq(TO_TILL), any(), any())).thenReturn(true);
        when(this.command.json()).thenReturn("{\"receivedAmount\":1400,\"note\":\"short\",\"locale\":\"en\"}");
        assertRefused(() -> this.underTest.receive(CashTransferKind.ENTITY_TILL_TRANSFER, TRANSFER, this.command),
                "error.msg.cash.transfer.till.amount.differs");
        verifyNothingClosed();

        // saying the amount sent is the same as saying nothing
        when(this.command.json()).thenReturn("{\"receivedAmount\":\"1,500.00\",\"locale\":\"en\"}");
        assertThatCode(() -> this.underTest.receive(CashTransferKind.ENTITY_TILL_TRANSFER, TRANSFER, this.command)).doesNotThrowAnyException();
    }

    @Test
    void cashReceivedInAVaultIsBookedOutOfTransitIntoTheVaultInTheReceivingOffice() {
        when(this.store.findFacts(TRANSFER)).thenReturn(Optional.of(vaultToVault(CashTransferStatus.IN_TRANSIT, OTHER_USER)));
        when(this.office.getHierarchy()).thenReturn(".3.");
        when(this.command.json()).thenReturn("{}");

        final CommandProcessingResult result = this.underTest.receive(CashTransferKind.ENTITY_VAULT_TRANSFER, TRANSFER, this.command);

        verify(this.store).close(eq(TRANSFER), eq(CashTransferStatus.RECEIVED), eq(new BigDecimal("20000")), eq(null), eq(USER), any(),
                eq(TODAY));
        assertLines(posted("CT77-R", OTHER_BRANCH, "Cash transfer 77 received"), line(this.vaultAccount, JournalEntryType.DEBIT, "20000"),
                line(this.transitAccount, JournalEntryType.CREDIT, "20000"));
        assertThat(result.getOfficeId()).isEqualTo(OTHER_BRANCH);
        assertThat(result.getChanges()).containsEntry("status", "received").containsEntry("receivedAmount", new BigDecimal("20000"));
    }

    @Test
    void cashThatArrivesShortIsBookedAsAShortageAndTransitIsClearedInFull() {
        when(this.store.findFacts(TRANSFER)).thenReturn(Optional.of(vaultToVault(CashTransferStatus.IN_TRANSIT, OTHER_USER)));
        when(this.office.getHierarchy()).thenReturn(".3.");
        when(this.command.json()).thenReturn("{\"receivedAmount\":19980,\"note\":\"One bundle short\",\"locale\":\"en\"}");

        this.underTest.receive(CashTransferKind.ENTITY_VAULT_TRANSFER, TRANSFER, this.command);

        verify(this.store).close(eq(TRANSFER), eq(CashTransferStatus.RECEIVED), eq(new BigDecimal("19980")), eq("One bundle short"),
                eq(USER), any(), eq(TODAY));
        assertLines(posted("CT77-R", OTHER_BRANCH, "Cash transfer 77 received"), line(this.vaultAccount, JournalEntryType.DEBIT, "19980"),
                line(this.shortageAccount, JournalEntryType.DEBIT, "20"), line(this.transitAccount, JournalEntryType.CREDIT, "20000"));
    }

    @Test
    void cashThatArrivesOverIsBookedAsAnExcess() {
        when(this.store.findFacts(TRANSFER)).thenReturn(Optional.of(vaultToVault(CashTransferStatus.IN_TRANSIT, OTHER_USER)));
        when(this.office.getHierarchy()).thenReturn(".3.");
        when(this.command.json()).thenReturn("{\"receivedAmount\":20010,\"note\":\"Ten over\",\"locale\":\"en\"}");

        this.underTest.receive(CashTransferKind.ENTITY_VAULT_TRANSFER, TRANSFER, this.command);

        assertLines(posted("CT77-R", OTHER_BRANCH, "Cash transfer 77 received"), line(this.vaultAccount, JournalEntryType.DEBIT, "20010"),
                line(this.excessAccount, JournalEntryType.CREDIT, "10"), line(this.transitAccount, JournalEntryType.CREDIT, "20000"));
    }

    @Test
    void nothingArrivingAtAllIsAShortageOfTheWholeAmount() {
        when(this.store.findFacts(TRANSFER)).thenReturn(Optional.of(vaultToVault(CashTransferStatus.IN_TRANSIT, OTHER_USER)));
        when(this.office.getHierarchy()).thenReturn(".3.");
        when(this.command.json()).thenReturn("{\"receivedAmount\":0,\"note\":\"Vehicle robbed\",\"locale\":\"en\"}");

        this.underTest.receive(CashTransferKind.ENTITY_VAULT_TRANSFER, TRANSFER, this.command);

        assertLines(posted("CT77-R", OTHER_BRANCH, "Cash transfer 77 received"), line(this.vaultAccount, JournalEntryType.DEBIT, "0"),
                line(this.shortageAccount, JournalEntryType.DEBIT, "20000"), line(this.transitAccount, JournalEntryType.CREDIT, "20000"));
    }

    @Test
    void anAmountOtherThanTheOneSentIsReceivedWithANote() {
        when(this.store.findFacts(TRANSFER)).thenReturn(Optional.of(vaultToVault(CashTransferStatus.IN_TRANSIT, OTHER_USER)));
        when(this.office.getHierarchy()).thenReturn(".3.");
        when(this.command.json()).thenReturn("{\"receivedAmount\":19980,\"locale\":\"en\"}");

        assertThatThrownBy(() -> this.underTest.receive(CashTransferKind.ENTITY_VAULT_TRANSFER, TRANSFER, this.command))
                .isInstanceOf(PlatformApiDataValidationException.class);
        verifyNothingClosed();
    }

    @Test
    void cashIsReceivedByTheOfficeItWasSentToAndSeenOnlyByItsTwoSides() {
        when(this.store.findFacts(TRANSFER)).thenReturn(Optional.of(vaultToVault(CashTransferStatus.IN_TRANSIT, OTHER_USER)));
        when(this.command.json()).thenReturn("{}");

        // the sending branch sees it and cannot say it arrived
        assertRefused(() -> this.underTest.receive(CashTransferKind.ENTITY_VAULT_TRANSFER, TRANSFER, this.command),
                "error.msg.cash.transfer.not.receiving.side");

        // a branch that is neither side does not see it at all
        when(this.office.getHierarchy()).thenReturn(".9.");
        assertThatThrownBy(() -> this.underTest.receive(CashTransferKind.ENTITY_VAULT_TRANSFER, TRANSFER, this.command))
                .isInstanceOf(CashTransferNotFoundException.class);
        assertThatThrownBy(() -> this.underTest.cancel(CashTransferKind.ENTITY_VAULT_TRANSFER, TRANSFER, this.command))
                .isInstanceOf(CashTransferNotFoundException.class);

        when(this.store.findFacts(TRANSFER)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> this.underTest.receive(CashTransferKind.ENTITY_VAULT_TRANSFER, TRANSFER, this.command))
                .isInstanceOf(CashTransferNotFoundException.class);
        verifyNothingClosed();
    }

    @Test
    void cashBankedIsConfirmedByTheOfficeThatBankedItIntoTheBankAccount() {
        when(this.store.findFacts(TRANSFER)).thenReturn(Optional.of(new TransferFacts(TRANSFER, CashTransferKind.VAULT_TO_BANK,
                CashTransferStatus.IN_TRANSIT, "USD", new BigDecimal("20000.000000"), BRANCH, ".2.", null, null, null, null, BANK_GL,
                REFERENCE, OTHER_USER)));
        when(this.command.json()).thenReturn("{}");

        final CommandProcessingResult result = this.underTest.receive(CashTransferKind.ENTITY_VAULT_TRANSFER, TRANSFER, this.command);

        assertLines(posted("CT77-R", BRANCH, "Cash transfer 77 received"), line(this.bankAccount, JournalEntryType.DEBIT, "20000"),
                line(this.transitAccount, JournalEntryType.CREDIT, "20000"));
        assertThat(result.getOfficeId()).isEqualTo(BRANCH);
    }

    @Test
    void aTransferNoLongerInTransitIsLeftAsItEnded() {
        when(this.command.json()).thenReturn("{\"note\":\"x\"}");
        when(this.store.findFacts(TRANSFER)).thenReturn(Optional.of(vaultToVault(CashTransferStatus.RECEIVED, OTHER_USER)));
        when(this.office.getHierarchy()).thenReturn(".");

        assertRefused(() -> this.underTest.receive(CashTransferKind.ENTITY_VAULT_TRANSFER, TRANSFER, this.command),
                "error.msg.cash.transfer.not.in.transit");
        assertRefused(() -> this.underTest.cancel(CashTransferKind.ENTITY_VAULT_TRANSFER, TRANSFER, this.command),
                "error.msg.cash.transfer.not.in.transit");
        verifyNothingClosed();

        // in transit when read, and ended by someone else before this request could end it: nothing is booked twice
        when(this.store.findFacts(TRANSFER)).thenReturn(Optional.of(vaultToVault(CashTransferStatus.IN_TRANSIT, OTHER_USER)),
                Optional.of(vaultToVault(CashTransferStatus.CANCELLED, OTHER_USER)));
        when(this.store.close(anyLong(), any(), any(), any(), anyLong(), any(), any())).thenReturn(0);
        assertThatThrownBy(() -> this.underTest.receive(CashTransferKind.ENTITY_VAULT_TRANSFER, TRANSFER, this.command))
                .isInstanceOfSatisfying(CashTransferStateException.class, e -> {
                    assertThat(e.getGlobalisationMessageCode()).isEqualTo("error.msg.cash.transfer.not.in.transit");
                    assertThat(e.getMessage()).contains("already cancelled");
                });
        verify(this.journal, never()).post(any(), anyLong(), any(), any(), any(), any(), any());
    }

    // ---- cancelling ------------------------------------------------------------------------------------------------

    @Test
    void theSenderTakesATillTransferBackIntoTheTillItLeft() {
        // the sender, even when no longer working the till
        when(this.store.findFacts(TRANSFER)).thenReturn(Optional.of(tillToTill(CashTransferStatus.IN_TRANSIT, USER)));
        when(this.tellerStore.worksTill(eq(STAFF), eq(FROM_TILL), any(), any())).thenReturn(false);
        when(this.command.json()).thenReturn("{\"note\":\"Wrong till\"}");

        final CommandProcessingResult result = this.underTest.cancel(CashTransferKind.ENTITY_TILL_TRANSFER, TRANSFER, this.command);

        verify(this.store).close(eq(TRANSFER), eq(CashTransferStatus.CANCELLED), eq(null), eq("Wrong till"), eq(USER), any(), eq(TODAY));
        verify(this.store).insertCashierTransaction(eq(FROM_TILL), eq(CashTransferStore.CASHIER_TXN_CASH_IN), eq(new BigDecimal("1500")),
                eq(TODAY), any(), eq(TRANSFER), eq("Cash transfer 77 cancelled"), eq("USD"));
        verifyNoInteractions(this.journal);
        assertThat(result.getChanges()).containsEntry("status", "cancelled");
    }

    @Test
    void whoeverWorksTheSendingTillMayTakeItBackAndNobodyElse() {
        when(this.store.findFacts(TRANSFER)).thenReturn(Optional.of(tillToTill(CashTransferStatus.IN_TRANSIT, OTHER_USER)));
        when(this.command.json()).thenReturn("{\"note\":\"Wrong till\"}");
        assertThatCode(() -> this.underTest.cancel(CashTransferKind.ENTITY_TILL_TRANSFER, TRANSFER, this.command)).doesNotThrowAnyException();

        when(this.tellerStore.worksTill(eq(STAFF), eq(FROM_TILL), any(), any())).thenReturn(false);
        assertRefused(() -> this.underTest.cancel(CashTransferKind.ENTITY_TILL_TRANSFER, TRANSFER, this.command),
                "error.msg.cash.transfer.not.sender");
    }

    @Test
    void takingCashBackSaysWhy() {
        when(this.store.findFacts(TRANSFER)).thenReturn(Optional.of(tillToTill(CashTransferStatus.IN_TRANSIT, USER)));
        when(this.command.json()).thenReturn("{}");

        assertThatThrownBy(() -> this.underTest.cancel(CashTransferKind.ENTITY_TILL_TRANSFER, TRANSFER, this.command))
                .isInstanceOf(PlatformApiDataValidationException.class);
        verifyNothingClosed();
    }

    @Test
    void aVaultTransferCancelledIsBookedOutOfTransitBackIntoTheVaultItLeft() {
        when(this.store.findFacts(TRANSFER)).thenReturn(Optional.of(vaultToVault(CashTransferStatus.IN_TRANSIT, USER)));
        when(this.command.json()).thenReturn("{\"note\":\"Vehicle did not come\"}");

        final CommandProcessingResult result = this.underTest.cancel(CashTransferKind.ENTITY_VAULT_TRANSFER, TRANSFER, this.command);

        verify(this.store).close(eq(TRANSFER), eq(CashTransferStatus.CANCELLED), eq(null), eq("Vehicle did not come"), eq(USER), any(),
                eq(TODAY));
        assertLines(posted("CT77-C", BRANCH, "Cash transfer 77 cancelled"), line(this.vaultAccount, JournalEntryType.DEBIT, "20000"),
                line(this.transitAccount, JournalEntryType.CREDIT, "20000"));
        assertThat(result.getOfficeId()).isEqualTo(BRANCH);

        // the receiving branch sees it and cannot take it back
        when(this.office.getHierarchy()).thenReturn(".3.");
        assertRefused(() -> this.underTest.cancel(CashTransferKind.ENTITY_VAULT_TRANSFER, TRANSFER, this.command),
                "error.msg.cash.transfer.not.sending.side");
    }

    @Test
    void cashDrawnFromABankAndCancelledGoesBackToTheBankAccount() {
        when(this.store.findFacts(TRANSFER)).thenReturn(Optional.of(new TransferFacts(TRANSFER, CashTransferKind.BANK_TO_VAULT,
                CashTransferStatus.IN_TRANSIT, "USD", new BigDecimal("20000.000000"), null, null, BRANCH, ".2.", null, null, BANK_GL,
                REFERENCE, OTHER_USER)));
        when(this.command.json()).thenReturn("{\"note\":\"Bank had no notes\"}");

        this.underTest.cancel(CashTransferKind.ENTITY_VAULT_TRANSFER, TRANSFER, this.command);

        assertLines(posted("CT77-C", BRANCH, "Cash transfer 77 cancelled"), line(this.bankAccount, JournalEntryType.DEBIT, "20000"),
                line(this.transitAccount, JournalEntryType.CREDIT, "20000"));
    }

    // ---- vault limits ----------------------------------------------------------------------------------------------

    @Test
    void theSetOfVaultLimitsReplacesWhatTheVaultHad() {
        when(this.store.vaultLimits(BRANCH)).thenReturn(List.of(new VaultLimit(BRANCH, "USD", new BigDecimal("100000.000000"), null, null),
                new VaultLimit(BRANCH, "ZWG", new BigDecimal("900000.000000"), null, null)));
        when(this.store.clearVaultLimitsExcept(eq(BRANCH), eq(List.of("USD")), any(), eq(USER))).thenReturn(1);
        when(this.command.json()).thenReturn("{\"limits\":[{\"currencyCode\":\"USD\",\"cashLimit\":250000}],\"locale\":\"en\"}");

        final CommandProcessingResult result = this.underTest.updateVaultLimits(BRANCH, this.command);

        verify(this.store).saveVaultLimit(eq(BRANCH), eq("USD"), eq(new BigDecimal("250000")), any(), eq(USER));
        assertThat(result.getResourceId()).isEqualTo(BRANCH);
        assertThat(result.getOfficeId()).isEqualTo(BRANCH);
        assertThat(result.getChanges().get("limits")).isEqualTo(List.of(Map.of("currencyCode", "USD", "cashLimit", "250000")));
        assertThat(result.getChanges().get("limitsBefore")).isEqualTo(
                List.of(Map.of("currencyCode", "USD", "cashLimit", "100000"), Map.of("currencyCode", "ZWG", "cashLimit", "900000")));
    }

    @Test
    void aVaultLimitThatIsAsItWasIsNotWrittenAgain() {
        when(this.store.vaultLimits(BRANCH)).thenReturn(List.of(new VaultLimit(BRANCH, "USD", new BigDecimal("100000.000000"), null, null)));
        when(this.command.json()).thenReturn("{\"limits\":[{\"currencyCode\":\"USD\",\"cashLimit\":\"100,000.00\"}],\"locale\":\"en\"}");

        final CommandProcessingResult result = this.underTest.updateVaultLimits(BRANCH, this.command);

        verify(this.store, never()).saveVaultLimit(anyLong(), any(), any(), any(), anyLong());
        assertThat(result.getChanges()).isNullOrEmpty();
    }

    @Test
    void aVaultOutsideTheCallersOfficesDoesNotExistForThem() {
        when(this.command.json()).thenReturn("{\"limits\":[],\"locale\":\"en\"}");

        assertThatThrownBy(() -> this.underTest.updateVaultLimits(OTHER_BRANCH, this.command)).isInstanceOf(OfficeNotFoundException.class);
        when(this.store.findOffice(9L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> this.underTest.updateVaultLimits(9L, this.command)).isInstanceOf(OfficeNotFoundException.class);
        verify(this.store, never()).clearVaultLimitsExcept(anyLong(), any(), any(), anyLong());
    }

    // ---- stand-ins -------------------------------------------------------------------------------------------------

    private static TransferFacts tillToTill(final CashTransferStatus status, final Long sentBy) {
        return new TransferFacts(TRANSFER, CashTransferKind.TILL_TO_TILL, status, "USD", new BigDecimal("1500"), BRANCH, ".2.", BRANCH,
                ".2.", FROM_TILL, TO_TILL, null, null, sentBy);
    }

    private static TransferFacts vaultToVault(final CashTransferStatus status, final Long sentBy) {
        return new TransferFacts(TRANSFER, CashTransferKind.VAULT_TO_VAULT, status, "USD", new BigDecimal("20000"), BRANCH, ".2.",
                OTHER_BRANCH, ".3.", null, null, null, REFERENCE, sentBy);
    }

    private static void assertRefused(final ThrowingCallable call, final String code) {
        assertThatThrownBy(call).isInstanceOfSatisfying(CashTransferStateException.class,
                e -> assertThat(e.getGlobalisationMessageCode()).isEqualTo(code));
    }

    private void verifyNothingSent() {
        verify(this.store, never()).insertTransfer(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(),
                anyLong(), any());
        verify(this.store, never()).insertCashierTransaction(anyLong(), anyInt(), any(), any(), any(), anyLong(), any(), any());
        verify(this.journal, never()).post(any(), anyLong(), any(), any(), any(), any(), any());
    }

    private void verifyNothingClosed() {
        verify(this.store, never()).close(anyLong(), any(), any(), any(), anyLong(), any(), any());
        verify(this.store, never()).insertCashierTransaction(anyLong(), anyInt(), any(), any(), any(), anyLong(), any(), any());
        verify(this.journal, never()).post(any(), anyLong(), any(), any(), any(), any(), any());
    }

    /** The lines of the one ledger transaction posted under that id, in that office. */
    @SuppressWarnings({ "unchecked", "rawtypes" })
    private List<Line> posted(final String transactionId, final Long officeId, final String description) {
        final ArgumentCaptor<List<Line>> lines = ArgumentCaptor.forClass((Class) List.class);
        verify(this.journal).post(eq(transactionId), eq(officeId), eq(TODAY), eq("USD"), eq(description), eq(REFERENCE), lines.capture());
        return lines.getValue();
    }

    private static Line line(final GLAccount account, final JournalEntryType type, final String amount) {
        return new Line(account, type, new BigDecimal(amount));
    }

    private static void assertLines(final List<Line> actual, final Line... expected) {
        assertThat(actual).hasSize(expected.length);
        for (int i = 0; i < expected.length; i++) {
            assertThat(actual.get(i).account()).isSameAs(expected[i].account());
            assertThat(actual.get(i).type()).isEqualTo(expected[i].type());
            assertThat(actual.get(i).amount()).isEqualByComparingTo(expected[i].amount());
        }
    }
}
