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
package org.apache.fineract.portfolio.loanaccount.service;

import java.math.BigDecimal;
import java.util.HashMap;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.service.ExternalIdFactory;
import org.apache.fineract.portfolio.account.domain.AccountTransferDetailRepository;
import org.apache.fineract.portfolio.account.domain.AccountTransferDetails;
import org.apache.fineract.portfolio.account.domain.AccountTransferTransaction;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransaction;
import org.apache.fineract.portfolio.loanaccount.service.adjustment.LoanAdjustmentParameter;
import org.apache.fineract.portfolio.loanaccount.service.adjustment.LoanAdjustmentService;
import org.springframework.stereotype.Component;

/**
 * Undoes a loan paid off from another loan: a top-up's payoff of the loan it closed, or a loan merge's payoffs. The
 * payoff is a repayment on the old loan made by loan-to-loan transfer. It is undone the way any repayment is undone:
 * the old loan is recomputed and reopened with its balance, schedule and arrears as before, and its journal is
 * reversed. The transfer is then marked reversed. Fineract's own reversal of a transfer only flags the repayment as
 * reversed, which would leave the old loan closed with nothing paying it off.
 */
@Component
@RequiredArgsConstructor
public class LoanPayoffReversal {

    private final AccountTransferDetailRepository transferDetails;
    private final LoanAdjustmentService loanAdjustmentService;
    private final ExternalIdFactory externalIdFactory;

    /**
     * Undoes the payoffs a loan-to-loan transfer made, and marks it reversed. Returns how many repayments it undid:
     * none when the transfer is unknown or reversed already.
     */
    public int undo(final Long accountTransferDetailsId, final String note) {
        if (accountTransferDetailsId == null) {
            return 0;
        }
        final AccountTransferDetails details = this.transferDetails.findById(accountTransferDetailsId).orElse(null);
        if (details == null) {
            return 0;
        }
        int undone = 0;
        for (final AccountTransferTransaction transfer : details.getAccountTransferTransactions()) {
            if (transfer.isReversed()) {
                continue;
            }
            final LoanTransaction repayment = transfer.getToLoanTransaction();
            if (repayment != null && !repayment.isReversed()) {
                final LoanAdjustmentParameter parameter = LoanAdjustmentParameter.builder().transactionAmount(BigDecimal.ZERO)
                        .paymentDetail(null).transactionDate(repayment.getTransactionDate()).txnExternalId(repayment.getExternalId())
                        .reversalTxnExternalId(this.externalIdFactory.create()).noteText(note).build();
                this.loanAdjustmentService.adjustLoanTransaction(repayment.getLoan(), repayment, parameter, null, new HashMap<>());
                undone++;
            }
            transfer.reverse();
        }
        this.transferDetails.saveAndFlush(details);
        return undone;
    }
}
