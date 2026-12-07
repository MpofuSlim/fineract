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
package org.apache.fineract.organisation.teller.limit.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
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
import java.util.Optional;
import org.apache.fineract.commands.service.SynchronousCommandProcessingService;
import org.apache.fineract.infrastructure.core.domain.FineractPlatformTenant;
import org.apache.fineract.infrastructure.core.domain.FineractRequestContextHolder;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.apache.fineract.infrastructure.event.business.service.BusinessEventNotifierService;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.organisation.teller.day.exception.TillDayStateException;
import org.apache.fineract.organisation.teller.day.service.TillDayGuard;
import org.apache.fineract.organisation.teller.limit.TellerLimitTransactionType;
import org.apache.fineract.organisation.teller.limit.exception.TellerCashLimitExceededException;
import org.apache.fineract.organisation.teller.limit.exception.TellerTransactionLimitExceededException;
import org.apache.fineract.organisation.teller.limit.service.TellerLimitStore.CashierFacts;
import org.apache.fineract.organisation.teller.limit.service.TellerLimitStore.CommandFacts;
import org.apache.fineract.organisation.teller.limit.service.TellerLimitStore.Limits;
import org.apache.fineract.organisation.teller.transfer.exception.CashTransferStateException;
import org.apache.fineract.organisation.teller.transfer.service.CashTransferStore;
import org.apache.fineract.organisation.teller.transfer.service.VaultCashGuard;
import org.apache.fineract.portfolio.paymentdetail.domain.PaymentDetail;
import org.apache.fineract.portfolio.paymenttype.domain.PaymentType;
import org.apache.fineract.useradministration.domain.AppUser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * When a cash transaction needs an approval and when it does not, when an allocation is refused, and what the till's
 * day stops. The SQL behind the store is covered by TellerLimitSqlPostgreSQLTest.
 */
class TellerLimitGuardTest {

    private static final Long STAFF = 9L;
    private static final Long CASHIER = 15L;
    private static final Long TELLER = 3L;
    private static final Long ACCOUNT = 12L;
    private static final Long COMMAND = 77L;
    private static final BigDecimal LIMIT = new BigDecimal("2000");

    private MockHttpServletRequest request;
    private AppUser user;
    private PlatformSecurityContext context;
    private TellerLimitStore store;
    private TellerCashPositionReader positionReader;
    private CashTransferStore transferStore;
    private VaultCashGuard vaultCashGuard;
    private TillDayGuard tillDayGuard;
    private TellerLimitGuard underTest;

    @BeforeEach
    void setUp() {
        ThreadLocalContextUtil.setTenant(new FineractPlatformTenant(1L, "default", "Default", "Africa/Harare", null));
        this.request = new MockHttpServletRequest();
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(this.request));
        this.request.setAttribute(SynchronousCommandProcessingService.COMMAND_SOURCE_ID, COMMAND);

        this.user = mock(AppUser.class);
        when(this.user.getStaffId()).thenReturn(STAFF);
        this.context = mock(PlatformSecurityContext.class);
        when(this.context.getAuthenticatedUserIfPresent()).thenReturn(this.user);

        this.store = mock(TellerLimitStore.class);
        when(this.store.workingTill(eq(STAFF), any(), any())).thenReturn(Optional.of(new CashierFacts(CASHIER, TELLER, STAFF, 2L)));
        when(this.store.limitsOf(TELLER, "USD")).thenReturn(Optional.of(new Limits(new BigDecimal("50000"), LIMIT)));
        when(this.store.useApproval(anyLong(), any(), anyLong(), any(), any(), any())).thenReturn(Optional.empty());
        when(this.store.findCommand(COMMAND)).thenReturn(Optional.of(new CommandFacts("SAVINGSACCOUNT", "WITHDRAWAL")));
        when(this.store.lockCashier(CASHIER)).thenReturn(Optional.of(new CashierFacts(CASHIER, TELLER, STAFF, 2L)));

        this.positionReader = mock(TellerCashPositionReader.class);
        final TellerLimitApprovalValidity validity = mock(TellerLimitApprovalValidity.class);
        when(validity.minutes()).thenReturn(30L);
        this.transferStore = mock(CashTransferStore.class);
        when(this.transferStore.inTransitToTill(anyLong(), any())).thenReturn(BigDecimal.ZERO);
        this.vaultCashGuard = mock(VaultCashGuard.class);
        this.tillDayGuard = mock(TillDayGuard.class);
        when(this.tillDayGuard.refusalOfCustomerCash(CASHIER)).thenReturn(Optional.empty());
        this.underTest = new TellerLimitGuard(mock(BusinessEventNotifierService.class), this.context, new FineractRequestContextHolder(),
                this.store, this.positionReader, validity, this.transferStore, this.vaultCashGuard, this.tillDayGuard);
    }

    @AfterEach
    void tearDown() {
        RequestContextHolder.resetRequestAttributes();
        ThreadLocalContextUtil.reset();
    }

    // ---- the transaction limit -------------------------------------------------------------------------------------

    @Test
    void aCashTransactionWithinTheLimitGoesThroughAndLooksForNoApproval() {
        assertThatCode(() -> withdraw("2000", cash())).doesNotThrowAnyException();
        assertThatCode(() -> withdraw("150.25", cash())).doesNotThrowAnyException();

        verify(this.store, never()).useApproval(anyLong(), any(), anyLong(), any(), any(), any());
    }

    @Test
    void aCashTransactionAboveTheLimitIsRefusedWithoutAnApproval() {
        assertThatThrownBy(() -> withdraw("2000.01", cash())).isInstanceOf(TellerTransactionLimitExceededException.class)
                .hasMessageContaining("2000.01 USD").hasMessageContaining("limit of 2000");
    }

    @Test
    void anApprovalForExactlyThatTransactionLetsItThroughAndIsUsedUp() {
        when(this.store.useApproval(eq(CASHIER), eq(TellerLimitTransactionType.SAVINGS_WITHDRAWAL), eq(ACCOUNT),
                eq(new BigDecimal("5000")), any(), any())).thenReturn(Optional.of(41L));

        assertThatCode(() -> withdraw("5000", cash())).doesNotThrowAnyException();
        // an approval for another amount, account or kind of transaction covers nothing
        assertThatThrownBy(() -> withdraw("5000.50", cash())).isInstanceOf(TellerTransactionLimitExceededException.class);
        assertThatThrownBy(() -> this.underTest.checkTransactionLimit(TellerLimitTransactionType.SAVINGS_WITHDRAWAL, 13L, "USD",
                new BigDecimal("5000"), cash())).isInstanceOf(TellerTransactionLimitExceededException.class);
        assertThatThrownBy(() -> this.underTest.checkTransactionLimit(TellerLimitTransactionType.SAVINGS_DEPOSIT, ACCOUNT, "USD",
                new BigDecimal("5000"), cash())).isInstanceOf(TellerTransactionLimitExceededException.class);
    }

    @Test
    void aTransactionPaidOtherThanInCashIsNotTheTillsBusiness() {
        assertThatCode(() -> withdraw("90000", paidBy(false))).doesNotThrowAnyException();

        verify(this.store, never()).workingTill(any(), any(), any());
    }

    @Test
    void leavingThePaymentTypeOutOfATellerTransactionIsNoWayRoundTheLimit() {
        for (final CommandFacts teller : new CommandFacts[] { new CommandFacts("SAVINGSACCOUNT", "DEPOSIT"),
                new CommandFacts("SAVINGSACCOUNT", "WITHDRAWAL"), new CommandFacts("FIXEDDEPOSITACCOUNT", "DEPOSIT"),
                new CommandFacts("RECURRINGDEPOSITACCOUNT", "DEPOSIT"), new CommandFacts("LOAN", "REPAYMENT"),
                new CommandFacts("LOAN", "DISBURSE") }) {
            when(this.store.findCommand(COMMAND)).thenReturn(Optional.of(teller));
            assertThatThrownBy(() -> withdraw("5000", null)).as("%s", teller).isInstanceOf(TellerTransactionLimitExceededException.class);
        }
    }

    @Test
    void aTransferBetweenAccountsNamesNoPaymentTypeAndIsNotCash() {
        for (final CommandFacts transfer : new CommandFacts[] { new CommandFacts("ACCOUNTTRANSFER", "CREATE"),
                new CommandFacts("LOAN", "DISBURSETOSAVINGS"), new CommandFacts("FIXEDDEPOSITACCOUNT", "CLOSE"),
                new CommandFacts("STANDINGINSTRUCTION", "CREATE") }) {
            when(this.store.findCommand(COMMAND)).thenReturn(Optional.of(transfer));
            assertThatCode(() -> withdraw("5000", null)).as("%s", transfer).doesNotThrowAnyException();
        }
        // paid in cash, the same commands are cash and the limit applies
        when(this.store.findCommand(COMMAND)).thenReturn(Optional.of(new CommandFacts("FIXEDDEPOSITACCOUNT", "CLOSE")));
        assertThatThrownBy(() -> withdraw("5000", cash())).isInstanceOf(TellerTransactionLimitExceededException.class);
    }

    @Test
    void withNoCommandToAskTheLimitErrsOnTheSideOfAnApproval() {
        this.request.removeAttribute(SynchronousCommandProcessingService.COMMAND_SOURCE_ID);

        assertThatThrownBy(() -> withdraw("5000", null)).isInstanceOf(TellerTransactionLimitExceededException.class);
    }

    @Test
    void someoneWhoWorksNoTillIsNotLimited() {
        // not a member of staff
        when(this.user.getStaffId()).thenReturn(null);
        assertThatCode(() -> withdraw("90000", cash())).doesNotThrowAnyException();
        // a scheduled job: nobody signed in
        when(this.context.getAuthenticatedUserIfPresent()).thenReturn(null);
        assertThatCode(() -> withdraw("90000", cash())).doesNotThrowAnyException();
        verifyNoInteractions(this.store);

        // a member of staff not allocated to a till now
        when(this.context.getAuthenticatedUserIfPresent()).thenReturn(this.user);
        when(this.user.getStaffId()).thenReturn(STAFF);
        when(this.store.workingTill(eq(STAFF), any(), any())).thenReturn(Optional.empty());
        assertThatCode(() -> withdraw("90000", cash())).doesNotThrowAnyException();
    }

    @Test
    void aTillWithNoTransactionLimitInThatCurrencyIsNotLimited() {
        when(this.store.limitsOf(TELLER, "ZWG")).thenReturn(Optional.empty());
        assertThatCode(() -> this.underTest.checkTransactionLimit(TellerLimitTransactionType.SAVINGS_DEPOSIT, ACCOUNT, "ZWG",
                new BigDecimal("900000"), cash())).doesNotThrowAnyException();

        // a cash limit alone says nothing about one transaction
        when(this.store.limitsOf(TELLER, "USD")).thenReturn(Optional.of(new Limits(new BigDecimal("50000"), null)));
        assertThatCode(() -> withdraw("90000", cash())).doesNotThrowAnyException();
    }

    // ---- the cash limit --------------------------------------------------------------------------------------------

    @Test
    void anAllocationThatKeepsTheTillWithinItsCashLimitGoesThrough() {
        when(this.positionReader.netCash(CASHIER, "USD")).thenReturn(new BigDecimal("30000"));

        assertThatCode(() -> this.underTest.checkAllocation(CASHIER, "USD", new BigDecimal("20000"))).doesNotThrowAnyException();
    }

    @Test
    void anAllocationThatWouldTakeTheTillPastItsCashLimitIsRefused() {
        when(this.positionReader.netCash(CASHIER, "USD")).thenReturn(new BigDecimal("30000"));

        assertThatThrownBy(() -> this.underTest.checkAllocation(CASHIER, "USD", new BigDecimal("20000.01")))
                .isInstanceOf(TellerCashLimitExceededException.class).hasMessageContaining("50000.01 USD")
                .hasMessageContaining("limit of 50000");
    }

    @Test
    void anAllocationIsNotLimitedWhereThereIsNoCashLimit() {
        when(this.store.limitsOf(TELLER, "USD")).thenReturn(Optional.of(new Limits(null, LIMIT)));
        assertThatCode(() -> this.underTest.checkAllocation(CASHIER, "USD", new BigDecimal("900000"))).doesNotThrowAnyException();

        when(this.store.lockCashier(99L)).thenReturn(Optional.empty());
        assertThatCode(() -> this.underTest.checkAllocation(99L, "USD", new BigDecimal("900000"))).doesNotThrowAnyException();
        // a request with its currency or amount missing is the allocation's own validation to refuse
        assertThatCode(() -> this.underTest.checkAllocation(CASHIER, null, new BigDecimal("1"))).doesNotThrowAnyException();
        assertThatCode(() -> this.underTest.checkAllocation(CASHIER, "USD", null)).doesNotThrowAnyException();
        verifyNoInteractions(this.positionReader);
    }

    @Test
    void cashAnotherTillHasSentAndThisOneHasNotYetReceivedCountsTowardsItsCashLimit() {
        when(this.positionReader.netCash(CASHIER, "USD")).thenReturn(new BigDecimal("30000"));
        when(this.transferStore.inTransitToTill(CASHIER, "USD")).thenReturn(new BigDecimal("15000"));

        assertThatCode(() -> this.underTest.checkAllocation(CASHIER, "USD", new BigDecimal("5000"))).doesNotThrowAnyException();
        assertThatThrownBy(() -> this.underTest.checkAllocation(CASHIER, "USD", new BigDecimal("5000.01")))
                .isInstanceOf(TellerCashLimitExceededException.class).hasMessageContaining("50000.01 USD");
    }

    @Test
    void theVaultIsAskedWhetherItCoversTheAllocationAfterTheTillsOwnLimit() {
        when(this.positionReader.netCash(CASHIER, "USD")).thenReturn(new BigDecimal("30000"));

        this.underTest.checkAllocation(CASHIER, "USD", new BigDecimal("1000"));
        // the till's office is the vault's
        verify(this.vaultCashGuard).checkVaultCoversAllocation(2L, "USD", new BigDecimal("1000"));

        // a till with no cash limit is still an allocation out of the vault
        when(this.store.limitsOf(TELLER, "USD")).thenReturn(Optional.empty());
        this.underTest.checkAllocation(CASHIER, "USD", new BigDecimal("700"));
        verify(this.vaultCashGuard).checkVaultCoversAllocation(2L, "USD", new BigDecimal("700"));
    }

    @Test
    void anAllocationTheVaultCannotCoverIsRefused() {
        when(this.positionReader.netCash(CASHIER, "USD")).thenReturn(BigDecimal.ZERO);
        doThrow(CashTransferStateException.insufficientCash("vault", "USD", new BigDecimal("400"), new BigDecimal("1000")))
                .when(this.vaultCashGuard).checkVaultCoversAllocation(2L, "USD", new BigDecimal("1000"));

        assertThatThrownBy(() -> this.underTest.checkAllocation(CASHIER, "USD", new BigDecimal("1000")))
                .isInstanceOf(CashTransferStateException.class).hasMessageContaining("The vault holds 400 USD");
    }

    @Test
    void anAllocationRefusedOnTheTillsLimitNeverReachesTheVault() {
        when(this.positionReader.netCash(CASHIER, "USD")).thenReturn(new BigDecimal("50000"));

        assertThatThrownBy(() -> this.underTest.checkAllocation(CASHIER, "USD", new BigDecimal("1")))
                .isInstanceOf(TellerCashLimitExceededException.class);
        verifyNoInteractions(this.vaultCashGuard);
    }

    // ---- the till's day ---------------------------------------------------------------------------------------------

    @Test
    void aCashTransactionOnATillWhoseDayIsCountedIsRefusedWhateverItsAmount() {
        when(this.tillDayGuard.refusalOfCustomerCash(CASHIER)).thenReturn(Optional.of(counted()));

        assertThatThrownBy(() -> withdraw("10", cash())).isInstanceOfSatisfying(TillDayStateException.class,
                e -> assertThat(e.getGlobalisationMessageCode()).isEqualTo("error.msg.till.day.till.closed"));
        verify(this.store, never()).useApproval(anyLong(), any(), anyLong(), any(), any(), any());
    }

    @Test
    void theDaysRefusalComesBeforeTheLimitAndUsesUpNoApproval() {
        when(this.tillDayGuard.refusalOfCustomerCash(CASHIER)).thenReturn(Optional.of(counted()));
        when(this.store.useApproval(eq(CASHIER), any(), eq(ACCOUNT), any(), any(), any())).thenReturn(Optional.of(41L));

        assertThatThrownBy(() -> withdraw("5000", cash())).isInstanceOf(TillDayStateException.class);
        verify(this.store, never()).useApproval(anyLong(), any(), anyLong(), any(), any(), any());
    }

    @Test
    void leavingThePaymentTypeOutOfATellerTransactionIsNoWayRoundTheDay() {
        when(this.tillDayGuard.refusalOfCustomerCash(CASHIER)).thenReturn(Optional.of(counted()));

        assertThatThrownBy(() -> withdraw("10", null)).isInstanceOf(TillDayStateException.class);
    }

    @Test
    void whatIsNotCashIsNotStoppedByTheTillsDay() {
        when(this.tillDayGuard.refusalOfCustomerCash(CASHIER)).thenReturn(Optional.of(counted()));

        // a transfer between accounts names no payment type and is not cash
        when(this.store.findCommand(COMMAND)).thenReturn(Optional.of(new CommandFacts("ACCOUNTTRANSFER", "CREATE")));
        assertThatCode(() -> withdraw("10", null)).doesNotThrowAnyException();
        assertThatCode(() -> withdraw("90000", null)).doesNotThrowAnyException();
        // and a transaction paid other than in cash never asks about the day at all
        assertThatCode(() -> withdraw("10", paidBy(false))).doesNotThrowAnyException();
    }

    @Test
    void someoneWhoWorksNoTillIsNotAskedAboutADay() {
        when(this.store.workingTill(eq(STAFF), any(), any())).thenReturn(Optional.empty());

        assertThatCode(() -> withdraw("10", cash())).doesNotThrowAnyException();
        verifyNoInteractions(this.tillDayGuard);
    }

    @Test
    void anAllocationIsRefusedOnceTheTillsDayIsCountedAndTheDayIsReadUnderTheTillsLock() {
        doThrow(counted()).when(this.tillDayGuard).checkNotClosed(CASHIER);

        assertThatThrownBy(() -> this.underTest.checkAllocation(CASHIER, "USD", new BigDecimal("1")))
                .isInstanceOf(TillDayStateException.class);
        final InOrder inOrder = inOrder(this.store, this.tillDayGuard);
        inOrder.verify(this.store).lockCashier(CASHIER);
        inOrder.verify(this.tillDayGuard).checkNotClosed(CASHIER);
        verifyNoInteractions(this.positionReader, this.vaultCashGuard);
    }

    @Test
    void aSettlementIsRefusedOnceTheTillsDayIsCountedAndTheDayIsReadUnderTheTillsLock() {
        assertThatCode(() -> this.underTest.checkSettlement(CASHIER)).doesNotThrowAnyException();
        final InOrder inOrder = inOrder(this.store, this.tillDayGuard);
        inOrder.verify(this.store).lockCashier(CASHIER);
        inOrder.verify(this.tillDayGuard).checkNotClosed(CASHIER);

        doThrow(counted()).when(this.tillDayGuard).checkNotClosed(CASHIER);
        assertThatThrownBy(() -> this.underTest.checkSettlement(CASHIER)).isInstanceOf(TillDayStateException.class);
    }

    @Test
    void aSettlementOfATillThatDoesNotExistIsLeftToTheSettlementToRefuse() {
        when(this.store.lockCashier(404L)).thenReturn(Optional.empty());

        assertThatCode(() -> this.underTest.checkSettlement(404L)).doesNotThrowAnyException();
        assertThatCode(() -> this.underTest.checkSettlement(null)).doesNotThrowAnyException();
        verifyNoInteractions(this.tillDayGuard);
    }

    // ---- stand-ins -------------------------------------------------------------------------------------------------

    private static TillDayStateException counted() {
        return TillDayStateException.tillClosed(CASHIER, LocalDate.of(2026, 12, 7), "closed");
    }

    private void withdraw(final String amount, final PaymentDetail paymentDetail) {
        this.underTest.checkTransactionLimit(TellerLimitTransactionType.SAVINGS_WITHDRAWAL, ACCOUNT, "USD", new BigDecimal(amount),
                paymentDetail);
    }

    private static PaymentDetail cash() {
        return paidBy(true);
    }

    private static PaymentDetail paidBy(final boolean cash) {
        final PaymentType type = mock(PaymentType.class);
        when(type.getIsCashPayment()).thenReturn(cash);
        final PaymentDetail detail = mock(PaymentDetail.class);
        when(detail.getPaymentType()).thenReturn(type);
        return detail;
    }
}
