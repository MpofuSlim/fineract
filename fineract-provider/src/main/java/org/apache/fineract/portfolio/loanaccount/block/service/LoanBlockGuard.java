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

import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.event.business.domain.loan.LoanBusinessEvent;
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
import org.springframework.stereotype.Component;

/**
 * Refuses money movements on a blocked loan.
 *
 * The loan module announces each movement before it makes it (a "pre" business event), from the one place every route
 * to that movement passes through: the API, a transfer from a savings account, a standing instruction, a collection
 * sheet, a bulk import. Listening there covers all of them without a line changed in the loan module, which is what
 * keeps this fork mergeable with upstream. A listener that throws stops the movement and rolls its transaction back.
 *
 * Debits (money out): disbursement of any kind, a refund to the client, a refund of an overpayment. Credits (money in):
 * every kind of repayment, a charge payment, a recovery payment, a foreclosure. Entries that move no money are not
 * blocked: waivers, write-off, charge-off, rescheduling and accruals go on, as they must on a frozen account.
 */
@Component
@RequiredArgsConstructor
public class LoanBlockGuard {

    private final BusinessEventNotifierService businessEventNotifierService;
    private final LoanBlockStore store;

    @PostConstruct
    public void registerListeners() {
        debit(LoanDisbursalBusinessEvent.class);
        debit(LoanRefundPreBusinessEvent.class);
        debit(LoanCreditBalanceRefundPreBusinessEvent.class);

        credit(LoanTransactionMakeRepaymentPreBusinessEvent.class);
        credit(LoanTransactionRecoveryPaymentPreBusinessEvent.class);
        credit(LoanTransactionDownPaymentPreBusinessEvent.class);
        credit(LoanTransactionMerchantIssuedRefundPreBusinessEvent.class);
        credit(LoanTransactionPayoutRefundPreBusinessEvent.class);
        credit(LoanTransactionGoodwillCreditPreBusinessEvent.class);
        credit(LoanTransactionInterestPaymentWaiverPreBusinessEvent.class);
        credit(LoanTransactionInterestRefundPreBusinessEvent.class);
        credit(LoanChargePaymentPreBusinessEvent.class);
        credit(LoanForeClosurePreBusinessEvent.class);
    }

    private <T extends LoanBusinessEvent> void debit(final Class<T> eventType) {
        this.businessEventNotifierService.addPreBusinessEventListener(eventType,
                event -> refuseIfBlocked(event.get(), LoanBlockSide.DEBIT));
    }

    private <T extends LoanBusinessEvent> void credit(final Class<T> eventType) {
        this.businessEventNotifierService.addPreBusinessEventListener(eventType,
                event -> refuseIfBlocked(event.get(), LoanBlockSide.CREDIT));
    }

    void refuseIfBlocked(final Loan loan, final LoanBlockSide side) {
        // a loan with no id is not saved yet, so it cannot have been blocked
        if (loan == null || loan.getId() == null || !this.store.isBlocked(loan.getId(), side)) {
            return;
        }
        if (side == LoanBlockSide.DEBIT) {
            throw new LoanDebitsBlockedException(loan.getId());
        }
        throw new LoanCreditsBlockedException(loan.getId());
    }
}
