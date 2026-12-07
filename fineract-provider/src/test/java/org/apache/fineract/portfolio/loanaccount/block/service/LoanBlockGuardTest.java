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
package org.apache.fineract.portfolio.loanaccount.block.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.apache.fineract.infrastructure.event.business.BusinessEventListener;
import org.apache.fineract.infrastructure.event.business.domain.BusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.loan.LoanDisbursalBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.loan.transaction.LoanChargePaymentPreBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.loan.transaction.LoanCreditBalanceRefundPreBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.loan.transaction.LoanForeClosurePreBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.loan.transaction.LoanRefundPreBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.loan.transaction.LoanTransactionDownPaymentPreBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.loan.transaction.LoanTransactionGoodwillCreditPreBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.loan.transaction.LoanTransactionInterestPaymentWaiverPreBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.loan.transaction.LoanTransactionInterestRefundPreBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.loan.transaction.LoanTransactionMakeRepaymentPreBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.loan.transaction.LoanTransactionMerchantIssuedRefundPreBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.loan.transaction.LoanTransactionPayoutRefundPreBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.loan.transaction.LoanTransactionRecoveryPaymentPreBusinessEvent;
import org.apache.fineract.infrastructure.event.business.service.BusinessEventNotifierService;
import org.apache.fineract.portfolio.loanaccount.block.LoanBlockSide;
import org.apache.fineract.portfolio.loanaccount.block.exception.LoanCreditsBlockedException;
import org.apache.fineract.portfolio.loanaccount.block.exception.LoanDebitsBlockedException;
import org.apache.fineract.portfolio.loanaccount.domain.Loan;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class LoanBlockGuardTest {

    private static final Long LOAN = 31L;

    private final Map<Class<?>, BusinessEventListener<?>> listeners = new HashMap<>();
    private LoanBlockStore store;
    private Loan loan;
    private LoanBlockGuard underTest;

    @BeforeEach
    @SuppressWarnings({ "unchecked", "rawtypes" })
    void setUp() {
        final BusinessEventNotifierService notifier = mock(BusinessEventNotifierService.class);
        doAnswer(invocation -> {
            this.listeners.put(invocation.getArgument(0), invocation.getArgument(1));
            return null;
        }).when(notifier).addPreBusinessEventListener(any(Class.class), any(BusinessEventListener.class));

        this.store = mock(LoanBlockStore.class);
        this.loan = mock(Loan.class);
        when(this.loan.getId()).thenReturn(LOAN);

        this.underTest = new LoanBlockGuard(notifier, this.store);
        this.underTest.registerListeners();
    }

    @Test
    void everyMoneyOutEventIsGuardedAsADebit() {
        when(this.store.isBlocked(LOAN, LoanBlockSide.DEBIT)).thenReturn(true);

        for (final BusinessEvent<?> event : List.<BusinessEvent<?>>of(new LoanDisbursalBusinessEvent(this.loan),
                new LoanRefundPreBusinessEvent(this.loan), new LoanCreditBalanceRefundPreBusinessEvent(this.loan))) {
            assertThatThrownBy(() -> fire(event)).as(event.getType()).isInstanceOf(LoanDebitsBlockedException.class);
        }
        verify(this.store, never()).isBlocked(anyLong(), eq(LoanBlockSide.CREDIT));
    }

    @Test
    void everyMoneyInEventIsGuardedAsACredit() {
        when(this.store.isBlocked(LOAN, LoanBlockSide.CREDIT)).thenReturn(true);

        for (final BusinessEvent<?> event : List.<BusinessEvent<?>>of(new LoanTransactionMakeRepaymentPreBusinessEvent(this.loan),
                new LoanTransactionRecoveryPaymentPreBusinessEvent(this.loan), new LoanTransactionDownPaymentPreBusinessEvent(this.loan),
                new LoanTransactionMerchantIssuedRefundPreBusinessEvent(this.loan),
                new LoanTransactionPayoutRefundPreBusinessEvent(this.loan), new LoanTransactionGoodwillCreditPreBusinessEvent(this.loan),
                new LoanTransactionInterestPaymentWaiverPreBusinessEvent(this.loan),
                new LoanTransactionInterestRefundPreBusinessEvent(this.loan), new LoanChargePaymentPreBusinessEvent(this.loan),
                new LoanForeClosurePreBusinessEvent(this.loan))) {
            assertThatThrownBy(() -> fire(event)).as(event.getType()).isInstanceOf(LoanCreditsBlockedException.class);
        }
        verify(this.store, never()).isBlocked(anyLong(), eq(LoanBlockSide.DEBIT));
    }

    @Test
    void thirteenEventsAreGuardedAndNoOthers() {
        assertThat(this.listeners).hasSize(13);
    }

    @Test
    void aLoanThatIsNotBlockedGoesThrough() {
        assertThatCode(() -> fire(new LoanDisbursalBusinessEvent(this.loan))).doesNotThrowAnyException();
        assertThatCode(() -> fire(new LoanTransactionMakeRepaymentPreBusinessEvent(this.loan))).doesNotThrowAnyException();
    }

    @Test
    void aDebitBlockDoesNotStopARepayment() {
        when(this.store.isBlocked(LOAN, LoanBlockSide.DEBIT)).thenReturn(true);

        assertThatCode(() -> fire(new LoanTransactionMakeRepaymentPreBusinessEvent(this.loan))).doesNotThrowAnyException();
    }

    @Test
    void aLoanNotSavedYetIsNotLookedUp() {
        when(this.loan.getId()).thenReturn(null);

        assertThatCode(() -> fire(new LoanDisbursalBusinessEvent(this.loan))).doesNotThrowAnyException();
        verify(this.store, never()).isBlocked(any(), any());
    }

    @Test
    void theRefusalNamesTheLoanAndCarriesAStableCode() {
        when(this.store.isBlocked(LOAN, LoanBlockSide.DEBIT)).thenReturn(true);

        assertThatThrownBy(() -> fire(new LoanDisbursalBusinessEvent(this.loan))).isInstanceOfSatisfying(LoanDebitsBlockedException.class,
                e -> {
                    assertThat(e.getGlobalisationMessageCode()).isEqualTo("error.msg.loan.account.debit.transaction.not.allowed");
                    assertThat(e.getDefaultUserMessage()).contains("loan 31").contains("blocked for debits");
                });
    }

    @SuppressWarnings({ "unchecked", "rawtypes" })
    private void fire(final BusinessEvent<?> event) {
        final BusinessEventListener listener = this.listeners.get(event.getClass());
        assertThat(listener).as("a listener for " + event.getClass().getSimpleName()).isNotNull();
        listener.onBusinessEvent(event);
    }
}
