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
package org.apache.fineract.organisation.teller.day.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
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
import org.apache.fineract.organisation.teller.day.TillDayCommandType;
import org.apache.fineract.organisation.teller.day.TillDayStatus;
import org.apache.fineract.organisation.teller.day.exception.TillDayNotFoundException;
import org.apache.fineract.organisation.teller.day.exception.TillDayStateException;
import org.apache.fineract.organisation.teller.day.service.TillDayStore.BalanceFacts;
import org.apache.fineract.organisation.teller.day.service.TillDayStore.DayFacts;
import org.apache.fineract.organisation.teller.exception.CashierNotFoundException;
import org.apache.fineract.organisation.teller.limit.service.TellerCashPositionReader;
import org.apache.fineract.organisation.teller.limit.service.TellerLimitStore;
import org.apache.fineract.organisation.teller.transfer.service.CashTransferJournal;
import org.apache.fineract.organisation.teller.transfer.service.CashTransferJournal.Line;
import org.apache.fineract.organisation.teller.transfer.service.CashTransferStore;
import org.apache.fineract.organisation.teller.transfer.service.CashTransferStore.TillFacts;
import org.apache.fineract.useradministration.domain.AppUser;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

/**
 * What opening a till's day, counting its cash and deciding on a difference change, book and refuse. Requests are read
 * by the real validator; the SQL is covered by TillDaySqlPostgreSQLTest and the ledger posting by
 * CashTransferJournalTest.
 */
class TillDayWritePlatformServiceImplTest {

    private static final Long CASHIER = 15L;
    private static final Long TELLER = 3L;
    private static final Long STAFF = 9L;
    private static final Long OTHER_STAFF = 12L;
    private static final Long BRANCH = 2L;
    private static final Long DAY = 41L;
    private static final Long USER = 21L;
    private static final Long CHIEF = 4L;
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 7);

    private static final String COUNT = "{\"declared\":[{\"currencyCode\":\"USD\",\"amount\":12460},"
            + "{\"currencyCode\":\"ZWG\",\"amount\":5000}],\"note\":\"Counted twice\",\"locale\":\"en\"}";

    private Office office;
    private AppUser user;
    private TillDayStore store;
    private TellerLimitStore tellerStore;
    private CashTransferStore transferStore;
    private TellerCashPositionReader positionReader;
    private CashTransferJournal journal;
    private JsonCommand command;
    private GLAccount tellerCash;
    private GLAccount shortage;
    private GLAccount excess;
    private TillDayWritePlatformServiceImpl underTest;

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
        when(this.user.hasNotPermissionForAnyOf("ALL_FUNCTIONS", "AUTHORISE_TILLDAY")).thenReturn(true);
        final PlatformSecurityContext context = mock(PlatformSecurityContext.class);
        when(context.authenticatedUser()).thenReturn(this.user);

        this.store = mock(TillDayStore.class);
        when(this.store.findDayOn(eq(CASHIER), any())).thenReturn(Optional.empty());
        when(this.store.unclosedDayOfStaff(STAFF)).thenReturn(Optional.empty());
        when(this.store.insertDay(anyLong(), anyLong(), anyLong(), anyLong(), any(), anyLong(), any(), any())).thenReturn(DAY);
        when(this.store.findDay(DAY)).thenReturn(Optional.of(day(TillDayStatus.OPEN, null)));
        when(this.store.endCount(eq(DAY), any(), anyLong(), any(), any())).thenReturn(1);
        when(this.store.decide(eq(DAY), any(), anyLong(), any(), any())).thenReturn(1);
        when(this.store.balances(DAY)).thenReturn(List.of());

        this.tellerStore = mock(TellerLimitStore.class);
        when(this.tellerStore.worksTill(eq(STAFF), eq(CASHIER), any(), any())).thenReturn(true);
        this.transferStore = mock(CashTransferStore.class);
        when(this.transferStore.organisationCurrencies()).thenReturn(List.of("USD", "ZWG"));
        when(this.transferStore.findTill(CASHIER))
                .thenReturn(Optional.of(new TillFacts(CASHIER, TELLER, "Till 1", STAFF, BRANCH, TODAY, TODAY.plusDays(30))));
        this.positionReader = mock(TellerCashPositionReader.class);
        when(this.positionReader.netCash(CASHIER, "USD")).thenReturn(new BigDecimal("12460"));
        when(this.positionReader.netCash(CASHIER, "ZWG")).thenReturn(new BigDecimal("5000"));

        this.tellerCash = mock(GLAccount.class);
        this.shortage = mock(GLAccount.class);
        this.excess = mock(GLAccount.class);
        this.journal = mock(CashTransferJournal.class);
        when(this.journal.account(FinancialActivity.CASH_AT_TELLER)).thenReturn(this.tellerCash);
        when(this.journal.account(FinancialActivity.CASH_SHORTAGE)).thenReturn(this.shortage);
        when(this.journal.account(FinancialActivity.CASH_EXCESS)).thenReturn(this.excess);

        this.command = mock(JsonCommand.class);
        this.underTest = new TillDayWritePlatformServiceImpl(context, this.store, this.tellerStore, this.transferStore, this.positionReader,
                this.journal, new TillDayCommandValidator(new FromJsonHelper()));
    }

    @AfterEach
    void tearDown() {
        ThreadLocalContextUtil.reset();
    }

    // ---- opening ---------------------------------------------------------------------------------------------------

    @Test
    void theCashierOpensTheDayOfTheTillTheyWorkAndWhatItHoldsIsItsOpeningCash() {
        when(this.command.json()).thenReturn("{\"cashierId\":15,\"note\":\"Float from the vault\"}");
        when(this.positionReader.netCash(CASHIER, "USD")).thenReturn(new BigDecimal("10000.000000"));
        when(this.positionReader.netCash(CASHIER, "ZWG")).thenReturn(BigDecimal.ZERO);

        final CommandProcessingResult result = this.underTest.open(this.command);

        // the till's lock is held before anything about its days is read
        final InOrder inOrder = inOrder(this.tellerStore, this.store);
        inOrder.verify(this.tellerStore).lockCashier(CASHIER);
        inOrder.verify(this.store).findDayOn(CASHIER, TODAY);
        inOrder.verify(this.store).unclosedDayOfStaff(STAFF);
        inOrder.verify(this.store).insertDay(eq(CASHIER), eq(TELLER), eq(BRANCH), eq(STAFF), eq(TODAY), eq(USER), any(),
                eq("Float from the vault"));
        verify(this.store).insertOpening(DAY, "USD", new BigDecimal("10000.000000"));
        verify(this.store).insertOpening(DAY, "ZWG", BigDecimal.ZERO);
        assertThat(result.getResourceId()).isEqualTo(DAY);
        assertThat(result.getSubResourceId()).isEqualTo(CASHIER);
        assertThat(result.getOfficeId()).isEqualTo(BRANCH);
        assertThat(result.getChanges()).containsEntry("status", "open").containsEntry("businessDate", "2026-12-07")
                .containsEntry("openingCash", Map.of("USD", "10000", "ZWG", "0"));
    }

    @Test
    void aDayIsOpenedOnlyByTheCashierWorkingTheTill() {
        when(this.command.json()).thenReturn("{\"cashierId\":15}");
        when(this.tellerStore.worksTill(eq(STAFF), eq(CASHIER), any(), any())).thenReturn(false);
        assertRefused(() -> this.underTest.open(this.command), "error.msg.till.day.not.own.till");

        // a user who is no member of staff works no till
        when(this.user.getStaffId()).thenReturn(null);
        assertRefused(() -> this.underTest.open(this.command), "error.msg.till.day.not.own.till");
        verifyNothingOpened();

        when(this.command.json()).thenReturn("{\"cashierId\":404}");
        assertThatThrownBy(() -> this.underTest.open(this.command)).isInstanceOf(CashierNotFoundException.class);
    }

    @Test
    void aTillHasOneDayADate() {
        when(this.command.json()).thenReturn("{\"cashierId\":15}");
        when(this.store.findDayOn(CASHIER, TODAY)).thenReturn(Optional.of(day(TillDayStatus.CLOSED, USER)));

        assertRefused(() -> this.underTest.open(this.command), "error.msg.till.day.already.exists");
        verifyNothingOpened();
    }

    @Test
    void theDayBeforeIsFinishedBeforeTheNextStartsOnWhicheverTill() {
        when(this.command.json()).thenReturn("{\"cashierId\":15}");
        when(this.store.unclosedDayOfStaff(STAFF)).thenReturn(Optional.of(
                new DayFacts(40L, 14L, 2L, BRANCH, ".2.", STAFF, TODAY.minusDays(1), TillDayStatus.AWAITING_AUTHORISATION, USER, USER)));

        assertRefused(() -> this.underTest.open(this.command), "error.msg.till.day.previous.not.closed");
        verifyNothingOpened();
    }

    // ---- counting --------------------------------------------------------------------------------------------------

    @Test
    void aCountThatAgreesWithTheTillClosesTheDay() {
        when(this.command.json()).thenReturn(COUNT);

        final CommandProcessingResult result = this.underTest.close(DAY, this.command);

        // the till's lock first; what it should hold is read under it
        final InOrder inOrder = inOrder(this.tellerStore, this.positionReader, this.store);
        inOrder.verify(this.tellerStore).lockCashier(CASHIER);
        inOrder.verify(this.positionReader).netCash(CASHIER, "USD");
        inOrder.verify(this.store).saveCount(DAY, "USD", new BigDecimal("12460"), new BigDecimal("12460"), new BigDecimal("0"));
        inOrder.verify(this.store).endCount(eq(DAY), eq(TillDayStatus.CLOSED), eq(USER), any(), eq("Counted twice"));
        assertThat(result.getChanges()).containsEntry("status", "closed").doesNotContainKey("differences");
    }

    @Test
    void aCountThatDoesNotAgreeWaitsForAuthorisationAndSaysByHowMuch() {
        when(this.command.json()).thenReturn(COUNT);
        when(this.positionReader.netCash(CASHIER, "USD")).thenReturn(new BigDecimal("12480.000000"));
        when(this.positionReader.netCash(CASHIER, "ZWG")).thenReturn(new BigDecimal("4990.000000"));

        final CommandProcessingResult result = this.underTest.close(DAY, this.command);

        verify(this.store).saveCount(DAY, "USD", new BigDecimal("12480.000000"), new BigDecimal("12460"), new BigDecimal("-20.000000"));
        verify(this.store).saveCount(DAY, "ZWG", new BigDecimal("4990.000000"), new BigDecimal("5000"), new BigDecimal("10.000000"));
        verify(this.store).endCount(eq(DAY), eq(TillDayStatus.AWAITING_AUTHORISATION), eq(USER), any(), eq("Counted twice"));
        assertThat(result.getChanges()).containsEntry("status", "awaitingAuthorisation").containsEntry("differences",
                Map.of("USD", "-20", "ZWG", "10"));
    }

    @Test
    void aCurrencyTheTillHoldsCashInIsCountedAndOneItHoldsNothingInMayBeLeftOut() {
        when(this.command.json()).thenReturn("{\"declared\":[{\"currencyCode\":\"USD\",\"amount\":12460}],\"locale\":\"en\"}");
        assertThatThrownBy(() -> this.underTest.close(DAY, this.command)).isInstanceOf(PlatformApiDataValidationException.class);
        verify(this.store, never()).endCount(anyLong(), any(), anyLong(), any(), any());

        when(this.positionReader.netCash(CASHIER, "ZWG")).thenReturn(new BigDecimal("0.000000"));
        this.underTest.close(DAY, this.command);
        verify(this.store).saveCount(DAY, "ZWG", new BigDecimal("0.000000"), BigDecimal.ZERO, new BigDecimal("0.000000"));
        verify(this.store).endCount(eq(DAY), eq(TillDayStatus.CLOSED), eq(USER), any(), eq(null));
    }

    @Test
    void aCurrencyTheDayWasOpenedInIsCountedEvenWhenTheOrganisationNoLongerWorksInIt() {
        when(this.command.json()).thenReturn(COUNT);
        when(this.store.balances(DAY)).thenReturn(List.of(new BalanceFacts("EUR", new BigDecimal("100"), null, null, null)));
        when(this.positionReader.netCash(CASHIER, "EUR")).thenReturn(BigDecimal.ZERO);

        this.underTest.close(DAY, this.command);

        verify(this.store).saveCount(DAY, "EUR", BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO);
    }

    @Test
    void theDayIsNotCountedWhileTheTillHasBusinessUnfinished() {
        when(this.command.json()).thenReturn(COUNT);
        when(this.transferStore.countInTransitOfTill(CASHIER)).thenReturn(1);
        assertRefused(() -> this.underTest.close(DAY, this.command), "error.msg.till.day.unfinished.business");

        when(this.transferStore.countInTransitOfTill(CASHIER)).thenReturn(0);
        when(this.tellerStore.countWaitingApprovals(CASHIER)).thenReturn(2);
        assertRefused(() -> this.underTest.close(DAY, this.command), "error.msg.till.day.unfinished.business");

        when(this.tellerStore.countWaitingApprovals(CASHIER)).thenReturn(0);
        when(this.store.countCommandsAwaitingApproval(STAFF)).thenReturn(3);
        assertRefused(() -> this.underTest.close(DAY, this.command), "error.msg.till.day.unfinished.business");

        verify(this.store, never()).saveCount(anyLong(), any(), any(), any(), any());
        verify(this.store, never()).endCount(anyLong(), any(), anyLong(), any(), any());
        // what is unfinished is read under the till's lock
        final InOrder inOrder = inOrder(this.tellerStore, this.transferStore);
        inOrder.verify(this.tellerStore).lockCashier(CASHIER);
        inOrder.verify(this.transferStore).countInTransitOfTill(CASHIER);
    }

    @Test
    void theCashierWorkingTheTillCountsItOrSomeoneWhoMayAuthoriseOnTheirBehalf() {
        when(this.command.json()).thenReturn(COUNT);
        when(this.tellerStore.worksTill(eq(STAFF), eq(CASHIER), any(), any())).thenReturn(false);
        assertRefused(() -> this.underTest.close(DAY, this.command), "error.msg.till.day.close.not.allowed");
        verify(this.store, never()).endCount(anyLong(), any(), anyLong(), any(), any());

        when(this.user.hasNotPermissionForAnyOf("ALL_FUNCTIONS", "AUTHORISE_TILLDAY")).thenReturn(false);
        this.underTest.close(DAY, this.command);
        verify(this.store).endCount(eq(DAY), eq(TillDayStatus.CLOSED), eq(USER), any(), any());
    }

    @Test
    void onlyAnOpenDayIsCountedAndOnlyOnce() {
        when(this.command.json()).thenReturn(COUNT);
        when(this.store.findDay(DAY)).thenReturn(Optional.of(day(TillDayStatus.AWAITING_AUTHORISATION, USER)));
        assertRefused(() -> this.underTest.close(DAY, this.command), "error.msg.till.day.not.open");

        // someone else's count landed between the read and the write
        when(this.store.findDay(DAY)).thenReturn(Optional.of(day(TillDayStatus.OPEN, null)),
                Optional.of(day(TillDayStatus.CLOSED, CHIEF)));
        when(this.store.endCount(eq(DAY), any(), anyLong(), any(), any())).thenReturn(0);
        assertThatThrownBy(() -> this.underTest.close(DAY, this.command)).isInstanceOfSatisfying(TillDayStateException.class,
                e -> assertThat(e.getDefaultUserMessageArgs()).contains("closed"));
    }

    @Test
    void aDayInAnOfficeThatIsNotTheCallersDoesNotExistForThem() {
        when(this.command.json()).thenReturn(COUNT);
        when(this.office.getHierarchy()).thenReturn(".3.");
        assertThatThrownBy(() -> this.underTest.close(DAY, this.command)).isInstanceOf(TillDayNotFoundException.class);

        when(this.store.findDay(DAY)).thenReturn(Optional.empty());
        when(this.office.getHierarchy()).thenReturn(".");
        assertThatThrownBy(() -> this.underTest.close(DAY, this.command)).isInstanceOf(TillDayNotFoundException.class);
    }

    // ---- deciding --------------------------------------------------------------------------------------------------

    @Test
    void anAuthorisedShortageIsBookedOutOfTheTellersCashAndTheTillHoldsWhatWasCounted() {
        decidingAsTheChief();
        when(this.store.balances(DAY)).thenReturn(List.of(
                new BalanceFacts("USD", new BigDecimal("10000"), new BigDecimal("12480"), new BigDecimal("12460"), new BigDecimal("-20")),
                new BalanceFacts("ZWG", new BigDecimal("0"), new BigDecimal("5000"), new BigDecimal("5000"), new BigDecimal("0"))));
        when(this.command.json()).thenReturn("{\"note\":\"Counted again with the cashier\"}");

        final CommandProcessingResult result = this.underTest.decide(TillDayCommandType.AUTHORISE, DAY, this.command);

        verify(this.store).decide(eq(DAY), eq(TillDayStatus.CLOSED), eq(CHIEF), any(), eq("Counted again with the cashier"));
        assertThat(posted("TD41-USD", "Till day 41 cash shortage")).containsExactly(
                new Line(this.shortage, JournalEntryType.DEBIT, new BigDecimal("20")),
                new Line(this.tellerCash, JournalEntryType.CREDIT, new BigDecimal("20")));
        verify(this.store).insertCashierTransaction(eq(CASHIER), eq(TillDayStore.CASHIER_TXN_CASH_OUT), eq(new BigDecimal("20")), eq(TODAY),
                any(), eq(DAY), eq("Till day 41 cash shortage"), eq("USD"));
        // a currency that agreed books nothing
        verify(this.journal, never()).post(eq("TD41-ZWG"), anyLong(), any(), any(), any(), any(), any());
        assertThat(result.getChanges()).containsEntry("status", "closed").containsEntry("booked", Map.of("USD", "-20"));
    }

    @Test
    void anAuthorisedExcessIsBookedIntoTheTellersCash() {
        decidingAsTheChief();
        when(this.store.balances(DAY)).thenReturn(List.of(
                new BalanceFacts("ZWG", new BigDecimal("0"), new BigDecimal("4990"), new BigDecimal("5000"), new BigDecimal("10.000000"))));
        when(this.command.json()).thenReturn("{}");

        this.underTest.decide(TillDayCommandType.AUTHORISE, DAY, this.command);

        final ArgumentCaptor<List<Line>> lines = linesCaptor();
        verify(this.journal).post(eq("TD41-ZWG"), eq(BRANCH), eq(TODAY), eq("ZWG"), eq("Till day 41 cash excess"), eq(null),
                lines.capture());
        assertThat(lines.getValue()).containsExactly(new Line(this.tellerCash, JournalEntryType.DEBIT, new BigDecimal("10.000000")),
                new Line(this.excess, JournalEntryType.CREDIT, new BigDecimal("10.000000")));
        verify(this.store).insertCashierTransaction(eq(CASHIER), eq(TillDayStore.CASHIER_TXN_CASH_IN), eq(new BigDecimal("10.000000")),
                eq(TODAY), any(), eq(DAY), eq("Till day 41 cash excess"), eq("ZWG"));
    }

    @Test
    void aCountSentBackOpensTheDayAgainAndBooksNothing() {
        decidingAsTheChief();
        when(this.command.json()).thenReturn("{\"note\":\"Count the 20s again\"}");

        final CommandProcessingResult result = this.underTest.decide(TillDayCommandType.REJECT, DAY, this.command);

        verify(this.store).decide(eq(DAY), eq(TillDayStatus.OPEN), eq(CHIEF), any(), eq("Count the 20s again"));
        verify(this.store).clearCount(DAY);
        verify(this.journal, never()).post(any(), anyLong(), any(), any(), any(), any(), any());
        verify(this.store, never()).insertCashierTransaction(anyLong(), anyInt(), any(), any(), any(), anyLong(), any(), any());
        assertThat(result.getChanges()).containsEntry("status", "open");

        // the cashier is owed the reason
        when(this.command.json()).thenReturn("{}");
        assertThatThrownBy(() -> this.underTest.decide(TillDayCommandType.REJECT, DAY, this.command))
                .isInstanceOf(PlatformApiDataValidationException.class);
    }

    @Test
    void neitherThePersonWhoCountedNorTheTillsCashierDecides() {
        when(this.store.findDay(DAY)).thenReturn(Optional.of(day(TillDayStatus.AWAITING_AUTHORISATION, USER)));
        when(this.command.json()).thenReturn("{}");
        // the person who counted
        when(this.user.getStaffId()).thenReturn(OTHER_STAFF);
        assertRefused(() -> this.underTest.decide(TillDayCommandType.AUTHORISE, DAY, this.command), "error.msg.till.day.own.count");

        // the cashier whose till it is, when someone else counted on their behalf
        when(this.user.getId()).thenReturn(CHIEF + 100);
        when(this.user.getStaffId()).thenReturn(STAFF);
        assertRefused(() -> this.underTest.decide(TillDayCommandType.AUTHORISE, DAY, this.command), "error.msg.till.day.own.count");
        verify(this.store, never()).decide(anyLong(), any(), anyLong(), any(), any());
    }

    @Test
    void onlyADayWaitingForADecisionIsDecidedAndOnlyOnce() {
        decidingAsTheChief();
        when(this.command.json()).thenReturn("{}");
        when(this.store.findDay(DAY)).thenReturn(Optional.of(day(TillDayStatus.OPEN, null)));
        assertRefused(() -> this.underTest.decide(TillDayCommandType.AUTHORISE, DAY, this.command),
                "error.msg.till.day.not.awaiting.authorisation");

        // someone else decided between the read and the write: nothing is booked twice
        when(this.store.findDay(DAY)).thenReturn(Optional.of(day(TillDayStatus.AWAITING_AUTHORISATION, USER)));
        when(this.store.balances(DAY)).thenReturn(List.of(
                new BalanceFacts("USD", new BigDecimal("10000"), new BigDecimal("12480"), new BigDecimal("12460"), new BigDecimal("-20"))));
        when(this.store.decide(eq(DAY), any(), anyLong(), any(), any())).thenReturn(0);
        assertRefused(() -> this.underTest.decide(TillDayCommandType.AUTHORISE, DAY, this.command),
                "error.msg.till.day.not.awaiting.authorisation");
        verify(this.journal, never()).post(any(), anyLong(), any(), any(), any(), any(), any());
    }

    // ---- stand-ins -------------------------------------------------------------------------------------------------

    private void decidingAsTheChief() {
        when(this.user.getId()).thenReturn(CHIEF);
        when(this.user.getStaffId()).thenReturn(OTHER_STAFF);
        when(this.store.findDay(DAY)).thenReturn(Optional.of(day(TillDayStatus.AWAITING_AUTHORISATION, USER)));
    }

    private static DayFacts day(final TillDayStatus status, final Long closedBy) {
        return new DayFacts(DAY, CASHIER, TELLER, BRANCH, ".2.", STAFF, TODAY, status, USER, closedBy);
    }

    private void verifyNothingOpened() {
        verify(this.store, never()).insertDay(anyLong(), anyLong(), anyLong(), anyLong(), any(), anyLong(), any(), any());
        verify(this.store, never()).insertOpening(anyLong(), any(), any());
    }

    private List<Line> posted(final String transactionId, final String description) {
        final ArgumentCaptor<List<Line>> lines = linesCaptor();
        verify(this.journal).post(eq(transactionId), eq(BRANCH), eq(TODAY), eq("USD"), eq(description), eq(null), lines.capture());
        return lines.getValue();
    }

    @SuppressWarnings({ "unchecked", "rawtypes" })
    private static ArgumentCaptor<List<Line>> linesCaptor() {
        return ArgumentCaptor.forClass((Class) List.class);
    }

    private static void assertRefused(final ThrowingCallable call, final String code) {
        assertThatThrownBy(call).isInstanceOfSatisfying(TillDayStateException.class,
                e -> assertThat(e.getGlobalisationMessageCode()).isEqualTo(code));
    }
}
