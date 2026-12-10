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
package org.apache.fineract.portfolio.loanaccount.consolidation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.google.gson.JsonParser;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.domain.ExternalId;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.infrastructure.core.service.ExternalIdFactory;
import org.apache.fineract.infrastructure.security.service.OfficeScope;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.account.data.AccountTransferDTO;
import org.apache.fineract.portfolio.account.domain.AccountTransferDetailRepository;
import org.apache.fineract.portfolio.account.domain.AccountTransferDetails;
import org.apache.fineract.portfolio.account.domain.AccountTransferTransaction;
import org.apache.fineract.portfolio.account.service.AccountTransfersWritePlatformService;
import org.apache.fineract.portfolio.loanaccount.consolidation.LoanConsolidationStore.ConsolidationData;
import org.apache.fineract.portfolio.loanaccount.consolidation.LoanConsolidationStore.ItemData;
import org.apache.fineract.portfolio.loanaccount.consolidation.LoanConsolidationStore.LoanFacts;
import org.apache.fineract.portfolio.loanaccount.data.LoanTransactionData;
import org.apache.fineract.portfolio.loanaccount.domain.Loan;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepositoryWrapper;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransaction;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransactionType;
import org.apache.fineract.portfolio.loanaccount.service.LoanReadPlatformService;
import org.apache.fineract.portfolio.loanaccount.service.adjustment.LoanAdjustmentParameter;
import org.apache.fineract.portfolio.loanaccount.service.adjustment.LoanAdjustmentService;
import org.apache.fineract.useradministration.domain.AppUser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;

class LoanConsolidationServiceTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 10);
    private static final String DATES = ",\"locale\":\"en\",\"dateFormat\":\"yyyy-MM-dd\"}";

    private final LoanConsolidationStore store = mock(LoanConsolidationStore.class);
    private final LoanReadPlatformService loanReads = mock(LoanReadPlatformService.class);
    private final LoanRepositoryWrapper loans = mock(LoanRepositoryWrapper.class);
    private final AccountTransfersWritePlatformService transfers = mock(AccountTransfersWritePlatformService.class);
    private final ExternalIdFactory externalIds = mock(ExternalIdFactory.class);
    private final OfficeScope officeScope = mock(OfficeScope.class);
    private final PlatformSecurityContext context = mock(PlatformSecurityContext.class);
    private final FromJsonHelper json = new FromJsonHelper();
    private final AccountTransferDetailRepository transferDetails = mock(AccountTransferDetailRepository.class);
    private final LoanAdjustmentService adjustments = mock(LoanAdjustmentService.class);
    private final LoanConsolidationService service = new LoanConsolidationService(store, loanReads, loans, transfers, transferDetails,
            adjustments, externalIds, officeScope, context, json);

    private MockedStatic<DateUtils> dateUtils;
    private final AppUser user = mock(AppUser.class);

    @BeforeEach
    void setUp() {
        dateUtils = mockStatic(DateUtils.class, CALLS_REAL_METHODS);
        dateUtils.when(DateUtils::getBusinessLocalDate).thenReturn(TODAY);
        dateUtils.when(DateUtils::getLocalDateTimeOfTenant).thenReturn(TODAY.atTime(9, 0));
        when(context.authenticatedUser()).thenReturn(user);
        when(user.getId()).thenReturn(7L);
        when(officeScope.sees(anyLong())).thenReturn(true);
        when(externalIds.create()).thenReturn(ExternalId.generate());
        when(store.openFor(anyLong())).thenReturn(Optional.empty());
        loan(50L, 3L, 100, "USD", "5000", false); // the new loan, submitted
        loan(11L, 3L, 300, "USD", "2000", false);
        loan(12L, 3L, 300, "USD", "1500", false);
        owes(11L, "1800.50");
        owes(12L, "1200");
    }

    @AfterEach
    void tearDown() {
        dateUtils.close();
    }

    private void loan(final long id, final long clientId, final int status, final String currency, final String principal,
            final boolean topup) {
        when(store.loan(id)).thenReturn(Optional.of(new LoanFacts(id, "00000" + id, clientId, null, 1L, status, currency,
                new BigDecimal(principal), topup)));
    }

    private void owes(final long id, final String amount) {
        final LoanTransactionData data = mock(LoanTransactionData.class);
        when(data.getAmount()).thenReturn(new BigDecimal(amount));
        when(loanReads.retrieveLoanPrePaymentTemplate(eq(LoanTransactionType.REPAYMENT), eq(id), any(LocalDate.class))).thenReturn(data);
    }

    private static JsonCommand command(final Long id, final String body) {
        return JsonCommand.from(body, JsonParser.parseString(body), new FromJsonHelper(), "LOANCONSOLIDATION", id, null, null, null, null,
                null, null, null, null, null, null, null, null);
    }

    private static ConsolidationData merge(final String status, final Long requestedBy, final List<ItemData> items) {
        return new ConsolidationData(90L, 3L, "Tariro Moyo", 1L, 50L, "000050", "USD", new BigDecimal("3000.50"), status, null, requestedBy,
                "loanofficer", LocalDateTime.of(2026, 12, 9, 10, 0), null, null, null, null, null, null, items);
    }

    @Test
    void request_recordsWhatEachLoanOwesAndWhatIsLeftToPayOut() {
        when(store.insert(eq(3L), eq(1L), eq(50L), eq("USD"), any(), any(), eq(7L), any())).thenReturn(90L);

        final CommandProcessingResult result = service.request(command(null, "{\"newLoanId\":50,\"loanIds\":[11,12],\"note\":\"one\"}"));

        assertThat(result.getResourceId()).isEqualTo(90L);
        assertThat(result.getChanges()).containsEntry("totalOutstanding", new BigDecimal("3000.50"))
                .containsEntry("toBePaidOut", new BigDecimal("1999.50"));
        verify(store).insertItem(90L, 11L, new BigDecimal("1800.50"));
        verify(store).insertItem(90L, 12L, new BigDecimal("1200"));
    }

    @Test
    void request_needsAtLeastTwoLoansEachOnce() {
        assertThatThrownBy(() -> service.request(command(null, "{\"newLoanId\":50,\"loanIds\":[11]}")))
                .isInstanceOf(PlatformApiDataValidationException.class);
        assertThatThrownBy(() -> service.request(command(null, "{\"newLoanId\":50,\"loanIds\":[11,11]}")))
                .isInstanceOf(PlatformApiDataValidationException.class);
        verify(store, never()).insert(any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void request_refusesAnotherClientsLoanAnInactiveOneAndAnotherCurrency() {
        loan(13L, 4L, 300, "USD", "100", false);
        loan(14L, 3L, 600, "USD", "100", false);
        loan(15L, 3L, 300, "ZWG", "100", false);
        for (final long id : new long[] { 13L, 14L, 15L }) {
            assertThatThrownBy(() -> service.request(command(null, "{\"newLoanId\":50,\"loanIds\":[11," + id + "]}")))
                    .isInstanceOf(GeneralPlatformDomainRuleException.class);
        }
        verify(store, never()).insert(any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void request_refusesANewLoanThatDoesNotCoverWhatIsOwed() {
        loan(50L, 3L, 200, "USD", "3000", false);

        assertThatThrownBy(() -> service.request(command(null, "{\"newLoanId\":50,\"loanIds\":[11,12]}")))
                .isInstanceOf(GeneralPlatformDomainRuleException.class).hasMessageContaining("3000.5");
    }

    @Test
    void request_refusesADisbursedNewLoanATopupAndALoanAlreadyInAMerge() {
        loan(50L, 3L, 300, "USD", "5000", false);
        assertThatThrownBy(() -> service.request(command(null, "{\"newLoanId\":50,\"loanIds\":[11,12]}")))
                .isInstanceOf(GeneralPlatformDomainRuleException.class);
        loan(50L, 3L, 100, "USD", "5000", true);
        assertThatThrownBy(() -> service.request(command(null, "{\"newLoanId\":50,\"loanIds\":[11,12]}")))
                .isInstanceOf(GeneralPlatformDomainRuleException.class);
        loan(50L, 3L, 100, "USD", "5000", false);
        when(store.openFor(12L)).thenReturn(Optional.of(88L));
        assertThatThrownBy(() -> service.request(command(null, "{\"newLoanId\":50,\"loanIds\":[11,12]}")))
                .isInstanceOf(GeneralPlatformDomainRuleException.class).hasMessageContaining("88");
    }

    @Test
    void approve_isRefusedToWhoAskedAndNeedsTheCommitteeReference() {
        when(officeScope.pattern()).thenReturn(".%");
        when(store.one(90L, ".%")).thenReturn(Optional.of(merge("PENDING", 7L, List.of())));
        when(store.lock(90L)).thenReturn(Optional.of(merge("PENDING", 7L, List.of())));

        assertThatThrownBy(() -> service.approve(command(90L, "{\"note\":\"ok\"}"))).isInstanceOf(PlatformApiDataValidationException.class);
        assertThatThrownBy(() -> service.approve(command(90L, "{\"committeeReference\":\"CC-12/2026\"}")))
                .isInstanceOf(GeneralPlatformDomainRuleException.class);
        verify(store, never()).decide(anyLong(), anyString(), any(), any(), any(), any());
    }

    @Test
    void approve_byAnotherUserRecordsTheReference() {
        when(officeScope.pattern()).thenReturn(".%");
        final List<ItemData> items = List.of(new ItemData(11L, "000011", new BigDecimal("1800.50"), null, null));
        when(store.one(90L, ".%")).thenReturn(Optional.of(merge("PENDING", 8L, items)));
        when(store.lock(90L)).thenReturn(Optional.of(merge("PENDING", 8L, items)));

        service.approve(command(90L, "{\"committeeReference\":\"CC-12/2026\"}"));

        verify(store).decide(eq(90L), eq("APPROVED"), eq("CC-12/2026"), eq(7L), any(), any());
    }

    @Test
    void disbursement_isRefusedWhileTheMergeWaitsForTheCommittee() {
        final Loan newLoan = newLoan();
        when(store.lockForNewLoan(50L, "PENDING")).thenReturn(Optional.of(merge("PENDING", 8L, List.of())));

        assertThatThrownBy(() -> service.closeOnDisbursement(newLoan, command(50L, "{\"x\":1" + DATES), TODAY, new BigDecimal("5000")))
                .isInstanceOf(GeneralPlatformDomainRuleException.class).hasMessageContaining("credit committee");
        verify(transfers, never()).repayLoanWithTopup(any());
    }

    @Test
    void disbursement_ofALoanInNoMergeChangesNothing() {
        final Loan newLoan = newLoan();
        when(store.lockForNewLoan(eq(50L), anyString())).thenReturn(Optional.empty());

        assertThat(service.closeOnDisbursement(newLoan, command(50L, "{\"x\":1" + DATES), TODAY, new BigDecimal("5000")))
                .isEqualByComparingTo("0");
        verify(transfers, never()).repayLoanWithTopup(any());
    }

    @Test
    void disbursement_paysEachLoanOffInFullAndReturnsTheTotal() {
        final Loan newLoan = newLoan();
        final List<ItemData> items = List.of(new ItemData(11L, "000011", new BigDecimal("1800.50"), null, null),
                new ItemData(12L, "000012", new BigDecimal("1200"), null, null));
        when(store.lockForNewLoan(50L, "PENDING")).thenReturn(Optional.empty());
        when(store.lockForNewLoan(50L, "APPROVED")).thenReturn(Optional.of(merge("APPROVED", 8L, items)));
        oldLoan(11L);
        oldLoan(12L);
        final AccountTransferDetails details = mock(AccountTransferDetails.class);
        when(details.getId()).thenReturn(400L);
        when(transfers.repayLoanWithTopup(any())).thenReturn(details);

        final BigDecimal closed = service.closeOnDisbursement(newLoan, command(50L, "{\"x\":1" + DATES), TODAY, new BigDecimal("5000"));

        assertThat(closed).isEqualByComparingTo("3000.50");
        final ArgumentCaptor<AccountTransferDTO> sent = ArgumentCaptor.forClass(AccountTransferDTO.class);
        verify(transfers, times(2)).repayLoanWithTopup(sent.capture());
        assertThat(sent.getAllValues()).extracting(AccountTransferDTO::getToAccountId).containsExactly(11L, 12L);
        assertThat(sent.getAllValues()).extracting(AccountTransferDTO::getFromAccountId).containsOnly(50L);
        assertThat(sent.getAllValues().get(0).getTransactionAmount()).isEqualByComparingTo("1800.50");
        verify(store).itemClosed(90L, 11L, new BigDecimal("1800.50"), 400L);
        verify(store).executed(eq(90L), eq(new BigDecimal("3000.50")), any());
    }

    @Test
    void disbursement_isRefusedWhenTheLoansNowOweMoreThanIsPaidOut() {
        final Loan newLoan = newLoan();
        final List<ItemData> items = List.of(new ItemData(11L, "000011", new BigDecimal("1800.50"), null, null),
                new ItemData(12L, "000012", new BigDecimal("1200"), null, null));
        when(store.lockForNewLoan(50L, "PENDING")).thenReturn(Optional.empty());
        when(store.lockForNewLoan(50L, "APPROVED")).thenReturn(Optional.of(merge("APPROVED", 8L, items)));
        oldLoan(11L);
        oldLoan(12L);

        assertThatThrownBy(() -> service.closeOnDisbursement(newLoan, command(50L, "{\"x\":1" + DATES), TODAY, new BigDecimal("3000")))
                .isInstanceOf(GeneralPlatformDomainRuleException.class);
        verify(transfers, never()).repayLoanWithTopup(any());
        verify(store, never()).executed(anyLong(), any(), any());
    }

    @Test
    void undoingTheDisbursementApprovesTheMergeAgain() {
        when(store.lockForNewLoan(50L, "EXECUTED")).thenReturn(Optional.of(merge("EXECUTED", 8L, List.of())));

        service.undoDisbursal(50L);

        verify(store).undone(90L);
    }

    @Test
    void undoingTheDisbursementUndoesEachPayoffAsARepaymentAndMarksTheTransferReversed() {
        final List<ItemData> items = List.of(new ItemData(11L, "000011", new BigDecimal("1800.50"), new BigDecimal("1800.50"), 400L));
        when(store.lockForNewLoan(50L, "EXECUTED")).thenReturn(Optional.of(merge("EXECUTED", 8L, items)));
        final Loan old = mock(Loan.class);
        final LoanTransaction repayment = mock(LoanTransaction.class);
        when(repayment.getLoan()).thenReturn(old);
        when(repayment.getTransactionDate()).thenReturn(TODAY);
        when(repayment.isReversed()).thenReturn(false);
        final AccountTransferTransaction transfer = mock(AccountTransferTransaction.class);
        when(transfer.isReversed()).thenReturn(false);
        when(transfer.getToLoanTransaction()).thenReturn(repayment);
        final AccountTransferDetails details = mock(AccountTransferDetails.class);
        when(details.getAccountTransferTransactions()).thenReturn(List.of(transfer));
        when(transferDetails.findById(400L)).thenReturn(Optional.of(details));

        service.undoDisbursal(50L);

        final ArgumentCaptor<LoanAdjustmentParameter> undone = ArgumentCaptor.forClass(LoanAdjustmentParameter.class);
        verify(adjustments).adjustLoanTransaction(eq(old), eq(repayment), undone.capture(), any(), any());
        assertThat(undone.getValue().getTransactionAmount()).isEqualByComparingTo("0");
        verify(transfer).reverse();
        verify(transferDetails).saveAndFlush(details);
        verify(store).undone(90L);
    }

    private static Loan newLoan() {
        final Loan loan = mock(Loan.class);
        when(loan.getId()).thenReturn(50L);
        when(loan.getClientId()).thenReturn(3L);
        return loan;
    }

    private void oldLoan(final long id) {
        final Loan loan = mock(Loan.class);
        when(loan.isOpen()).thenReturn(true);
        when(loan.getLastUserTransactionDate()).thenReturn(TODAY.minusDays(5));
        when(loans.findNonClosedLoanThatBelongsToClient(id, 3L)).thenReturn(loan);
    }
}
