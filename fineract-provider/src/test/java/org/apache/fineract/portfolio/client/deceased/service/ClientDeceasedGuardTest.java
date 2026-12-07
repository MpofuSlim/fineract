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
package org.apache.fineract.portfolio.client.deceased.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.HashMap;
import java.util.Map;
import org.apache.fineract.infrastructure.event.business.BusinessEventListener;
import org.apache.fineract.infrastructure.event.business.domain.BusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.deposit.FixedDepositAccountCreateBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.deposit.RecurringDepositAccountCreateBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.loan.LoanApprovedBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.loan.LoanCreatedBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.loan.LoanDisbursalBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.savings.SavingsActivateBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.savings.SavingsApproveBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.savings.SavingsCreateBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.share.ShareAccountApproveBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.share.ShareAccountCreateBusinessEvent;
import org.apache.fineract.infrastructure.event.business.service.BusinessEventNotifierService;
import org.apache.fineract.portfolio.client.deceased.exception.ClientDeceasedException;
import org.apache.fineract.portfolio.loanaccount.domain.Loan;
import org.apache.fineract.portfolio.savings.domain.FixedDepositAccount;
import org.apache.fineract.portfolio.savings.domain.SavingsAccount;
import org.apache.fineract.portfolio.shareaccounts.domain.ShareAccount;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

class ClientDeceasedGuardTest {

    private static final Long CLIENT = 12L;

    private final Map<Class<?>, BusinessEventListener<?>> before = new HashMap<>();
    private final Map<Class<?>, BusinessEventListener<?>> after = new HashMap<>();
    private ClientDeceasedStore store;
    private ClientDeceasedGuard underTest;

    @BeforeEach
    @SuppressWarnings({ "unchecked", "rawtypes" })
    void setUp() {
        final BusinessEventNotifierService notifier = mock(BusinessEventNotifierService.class);
        doAnswer(invocation -> {
            this.before.put(invocation.getArgument(0), invocation.getArgument(1));
            return null;
        }).when(notifier).addPreBusinessEventListener(any(Class.class), any(BusinessEventListener.class));
        doAnswer(invocation -> {
            this.after.put(invocation.getArgument(0), invocation.getArgument(1));
            return null;
        }).when(notifier).addPostBusinessEventListener(any(Class.class), any(BusinessEventListener.class));

        this.store = mock(ClientDeceasedStore.class);
        this.underTest = new ClientDeceasedGuard(notifier, this.store);
        this.underTest.registerListeners();
    }

    @Test
    void everyStepThatStartsNewBusinessIsListenedTo() {
        // disbursal is announced before the money moves, so it is stopped there
        assertThat(this.before.keySet()).containsExactlyInAnyOrder(LoanDisbursalBusinessEvent.class);
        assertThat(this.after.keySet()).containsExactlyInAnyOrder(LoanCreatedBusinessEvent.class, LoanApprovedBusinessEvent.class,
                SavingsCreateBusinessEvent.class, SavingsApproveBusinessEvent.class, SavingsActivateBusinessEvent.class,
                FixedDepositAccountCreateBusinessEvent.class, RecurringDepositAccountCreateBusinessEvent.class,
                ShareAccountCreateBusinessEvent.class, ShareAccountApproveBusinessEvent.class);
    }

    @Test
    void aLoanStepForADeceasedClientIsRefused() {
        when(this.store.isDeceased(CLIENT)).thenReturn(true);
        final Loan loan = mock(Loan.class);
        when(loan.getClientId()).thenReturn(CLIENT);

        assertRefused(() -> fire(this.after, new LoanCreatedBusinessEvent(loan)));
        assertRefused(() -> fire(this.after, new LoanApprovedBusinessEvent(loan)));
        assertRefused(() -> fire(this.before, new LoanDisbursalBusinessEvent(loan)));
    }

    @Test
    void aSavingsOrDepositStepForADeceasedClientIsRefused() {
        when(this.store.isDeceased(CLIENT)).thenReturn(true);
        final SavingsAccount savings = mock(SavingsAccount.class);
        when(savings.clientId()).thenReturn(CLIENT);
        final FixedDepositAccount fixedDeposit = mock(FixedDepositAccount.class);
        when(fixedDeposit.clientId()).thenReturn(CLIENT);

        assertRefused(() -> fire(this.after, new SavingsCreateBusinessEvent(savings)));
        assertRefused(() -> fire(this.after, new SavingsApproveBusinessEvent(savings)));
        assertRefused(() -> fire(this.after, new SavingsActivateBusinessEvent(savings)));
        assertRefused(() -> fire(this.after, new FixedDepositAccountCreateBusinessEvent(fixedDeposit)));
    }

    @Test
    void aShareStepForADeceasedClientIsRefused() {
        when(this.store.isDeceased(CLIENT)).thenReturn(true);
        final ShareAccount shares = mock(ShareAccount.class);
        when(shares.getClientId()).thenReturn(CLIENT);

        assertRefused(() -> fire(this.after, new ShareAccountCreateBusinessEvent(shares)));
        assertRefused(() -> fire(this.after, new ShareAccountApproveBusinessEvent(shares)));
    }

    @Test
    void aStepForALivingClientGoesOn() {
        when(this.store.isDeceased(CLIENT)).thenReturn(false);
        final Loan loan = mock(Loan.class);
        when(loan.getClientId()).thenReturn(CLIENT);

        assertThatCode(() -> fire(this.after, new LoanCreatedBusinessEvent(loan))).doesNotThrowAnyException();
    }

    @Test
    void theClientIsLockedBeforeTheFlagIsRead() {
        this.underTest.refuseIfDeceased(CLIENT);

        // the other way round, a flag committed between the read and the lock would be missed
        final InOrder order = inOrder(this.store);
        order.verify(this.store).lockClientForNewBusiness(CLIENT);
        order.verify(this.store).isDeceased(CLIENT);
    }

    @Test
    void aGroupsAccountHasNoClientAndIsNotChecked() {
        final Loan groupLoan = mock(Loan.class);
        when(groupLoan.getClientId()).thenReturn(null);

        assertThatCode(() -> fire(this.after, new LoanCreatedBusinessEvent(groupLoan))).doesNotThrowAnyException();
        verifyNoInteractions(this.store);
    }

    private void assertRefused(final ThrowingCallable step) {
        assertThatThrownBy(step).isInstanceOfSatisfying(ClientDeceasedException.class,
                e -> assertThat(e.getGlobalisationMessageCode()).isEqualTo("error.msg.client.deceased"));
    }

    @SuppressWarnings({ "unchecked", "rawtypes" })
    private static void fire(final Map<Class<?>, BusinessEventListener<?>> listeners, final BusinessEvent<?> event) {
        ((BusinessEventListener) listeners.get(event.getClass())).onBusinessEvent(event);
    }
}
