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

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.apache.fineract.infrastructure.core.domain.ExternalId;
import org.apache.fineract.infrastructure.core.service.ExternalIdFactory;
import org.apache.fineract.portfolio.account.domain.AccountTransferDetailRepository;
import org.apache.fineract.portfolio.account.domain.AccountTransferDetails;
import org.apache.fineract.portfolio.account.domain.AccountTransferTransaction;
import org.apache.fineract.portfolio.loanaccount.domain.Loan;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransaction;
import org.apache.fineract.portfolio.loanaccount.service.adjustment.LoanAdjustmentParameter;
import org.apache.fineract.portfolio.loanaccount.service.adjustment.LoanAdjustmentService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class LoanPayoffReversalTest {

    private final AccountTransferDetailRepository transferDetails = mock(AccountTransferDetailRepository.class);
    private final LoanAdjustmentService adjustments = mock(LoanAdjustmentService.class);
    private final ExternalIdFactory externalIds = mock(ExternalIdFactory.class);
    private final LoanPayoffReversal reversal = new LoanPayoffReversal(transferDetails, adjustments, externalIds);

    @Test
    void thePayoffIsUndoneAsARepaymentIsAndTheTransferMarkedReversed() {
        when(externalIds.create()).thenReturn(ExternalId.generate());
        final Loan old = mock(Loan.class);
        final LoanTransaction repayment = mock(LoanTransaction.class);
        when(repayment.getLoan()).thenReturn(old);
        when(repayment.getTransactionDate()).thenReturn(LocalDate.of(2026, 12, 10));
        final AccountTransferTransaction transfer = mock(AccountTransferTransaction.class);
        when(transfer.getToLoanTransaction()).thenReturn(repayment);
        final AccountTransferDetails details = mock(AccountTransferDetails.class);
        when(details.getAccountTransferTransactions()).thenReturn(List.of(transfer));
        when(transferDetails.findById(400L)).thenReturn(Optional.of(details));

        assertThat(reversal.undo(400L, "Top-up loan 000050 disbursement undone")).isEqualTo(1);

        final ArgumentCaptor<LoanAdjustmentParameter> undone = ArgumentCaptor.forClass(LoanAdjustmentParameter.class);
        verify(adjustments).adjustLoanTransaction(eq(old), eq(repayment), undone.capture(), any(), any());
        assertThat(undone.getValue().getTransactionAmount()).isEqualByComparingTo("0");
        assertThat(undone.getValue().getTransactionDate()).isEqualTo(LocalDate.of(2026, 12, 10));
        assertThat(undone.getValue().getNoteText()).isEqualTo("Top-up loan 000050 disbursement undone");
        verify(transfer).reverse();
        verify(transferDetails).saveAndFlush(details);
    }

    @Test
    void aTransferReversedAlreadyIsLeftAlone() {
        final AccountTransferTransaction transfer = mock(AccountTransferTransaction.class);
        when(transfer.isReversed()).thenReturn(true);
        final AccountTransferDetails details = mock(AccountTransferDetails.class);
        when(details.getAccountTransferTransactions()).thenReturn(List.of(transfer));
        when(transferDetails.findById(400L)).thenReturn(Optional.of(details));

        assertThat(reversal.undo(400L, "note")).isZero();

        verify(adjustments, never()).adjustLoanTransaction(any(), any(), any(), any(), any());
        verify(transfer, never()).reverse();
    }

    @Test
    void anUnknownTransferUndoesNothing() {
        when(transferDetails.findById(401L)).thenReturn(Optional.empty());

        assertThat(reversal.undo(401L, "note")).isZero();
        assertThat(reversal.undo(null, "note")).isZero();

        verify(adjustments, never()).adjustLoanTransaction(any(), any(), any(), any(), any());
    }
}
