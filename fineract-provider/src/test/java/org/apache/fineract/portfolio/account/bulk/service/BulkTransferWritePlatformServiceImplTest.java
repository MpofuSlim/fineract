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
package org.apache.fineract.portfolio.account.bulk.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.domain.FineractPlatformTenant;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.organisation.office.domain.Office;
import org.apache.fineract.portfolio.account.PortfolioAccountType;
import org.apache.fineract.portfolio.account.bulk.exception.BulkTransferException;
import org.apache.fineract.portfolio.account.bulk.service.BulkTransferStore.SourceFacts;
import org.apache.fineract.portfolio.account.bulk.service.BulkTransferStore.TargetFacts;
import org.apache.fineract.portfolio.account.data.AccountTransferDTO;
import org.apache.fineract.portfolio.account.domain.AccountTransferType;
import org.apache.fineract.portfolio.account.service.AccountTransfersWritePlatformService;
import org.apache.fineract.portfolio.savings.exception.SavingsAccountNotFoundException;
import org.apache.fineract.useradministration.domain.AppUser;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.dao.DataIntegrityViolationException;

/**
 * What a bulk transfer checks before money moves, how it pays each payment, and that a refusal of any payment stops all
 * of them. The request is read by the real validator; the SQL is covered by BulkTransferSqlPostgreSQLTest.
 */
class BulkTransferWritePlatformServiceImplTest {

    private static final Long PAYER = 12L;
    private static final Long CLIENT = 5L;
    private static final Long BRANCH = 2L;
    private static final Long USER = 21L;
    private static final Long BATCH = 17L;
    private static final LocalDate TRANSFER_DATE = LocalDate.of(2026, 12, 7);

    private static final String REQUEST = "{\"fromAccountId\":12,\"transferDate\":\"07 December 2026\",\"dateFormat\":\"dd MMMM yyyy\","
            + "\"locale\":\"en\",\"reference\":\"PAYROLL-2026-12\",\"description\":\"Staff salaries\",\"transfers\":["
            + "{\"toAccountType\":2,\"toAccountId\":88,\"transferAmount\":1200,\"transferDescription\":\"December salary\"},"
            + "{\"toAccountType\":1,\"toAccountId\":91,\"transferAmount\":150},"
            + "{\"toAccountType\":2,\"toAccountId\":89,\"transferAmount\":0.5}]}";

    private Office office;
    private BulkTransferStore store;
    private AccountTransfersWritePlatformService accountTransfers;
    private JsonCommand command;
    private BulkTransferWritePlatformServiceImpl underTest;

    @BeforeEach
    void setUp() {
        ThreadLocalContextUtil.setTenant(new FineractPlatformTenant(1L, "default", "Default", "Africa/Harare", null));
        this.office = mock(Office.class);
        when(this.office.getHierarchy()).thenReturn(".2.");
        final AppUser user = mock(AppUser.class);
        when(user.getOffice()).thenReturn(this.office);
        when(user.getId()).thenReturn(USER);
        final PlatformSecurityContext context = mock(PlatformSecurityContext.class);
        when(context.authenticatedUser()).thenReturn(user);

        this.store = mock(BulkTransferStore.class);
        when(this.store.lockSavingsAccount(PAYER)).thenReturn(true);
        when(this.store.findSource(PAYER)).thenReturn(Optional.of(new SourceFacts(PAYER, "000000012", "USD", CLIENT, BRANCH, ".2.")));
        when(this.store.findByReference(eq(PAYER), any())).thenReturn(Optional.empty());
        when(this.store.findTarget(PortfolioAccountType.SAVINGS, 88L))
                .thenReturn(Optional.of(new TargetFacts(88L, "000000088", "USD", 6L)));
        when(this.store.findTarget(PortfolioAccountType.SAVINGS, 89L))
                .thenReturn(Optional.of(new TargetFacts(89L, "000000089", "USD", 7L)));
        when(this.store.findTarget(PortfolioAccountType.LOAN, 91L)).thenReturn(Optional.of(new TargetFacts(91L, "000000091", "USD", 8L)));
        when(this.store.insertBatch(any(), any(), anyLong(), anyLong(), any(), any(), anyInt(), any(), anyLong(), any())).thenReturn(BATCH);

        this.accountTransfers = mock(AccountTransfersWritePlatformService.class);
        when(this.accountTransfers.transferFunds(any())).thenReturn(301L, 302L, 303L);

        this.command = mock(JsonCommand.class);
        when(this.command.json()).thenReturn(REQUEST);
        this.underTest = new BulkTransferWritePlatformServiceImpl(context, this.store,
                new BulkTransferCommandValidator(new FromJsonHelper()), this.accountTransfers);
    }

    @AfterEach
    void tearDown() {
        ThreadLocalContextUtil.reset();
    }

    @Test
    void eachPaymentIsAnAccountTransferAndTheBatchRecordsWhichWasWhich() {
        final CommandProcessingResult result = this.underTest.create(this.command);

        // the paying account's lock comes before the reference is checked, and both before any money moves
        final InOrder inOrder = inOrder(this.store, this.accountTransfers);
        inOrder.verify(this.store).lockSavingsAccount(PAYER);
        inOrder.verify(this.store).findByReference(PAYER, "PAYROLL-2026-12");
        inOrder.verify(this.store).insertBatch(eq("PAYROLL-2026-12"), eq("Staff salaries"), eq(PAYER), eq(BRANCH), eq("USD"),
                eq(new BigDecimal("1350.5")), eq(3), eq(TRANSFER_DATE), eq(USER), any());
        inOrder.verify(this.accountTransfers).transferFunds(any());
        inOrder.verify(this.store).insertItem(BATCH, 1, PortfolioAccountType.SAVINGS, 88L, new BigDecimal("1200"), "December salary", 301L);

        final ArgumentCaptor<AccountTransferDTO> transfers = ArgumentCaptor.forClass(AccountTransferDTO.class);
        verify(this.accountTransfers, times(3)).transferFunds(transfers.capture());
        final AccountTransferDTO salary = transfers.getAllValues().get(0);
        assertThat(salary.getFromAccountType()).isEqualTo(PortfolioAccountType.SAVINGS);
        assertThat(salary.getFromAccountId()).isEqualTo(PAYER);
        assertThat(salary.getToAccountType()).isEqualTo(PortfolioAccountType.SAVINGS);
        assertThat(salary.getToAccountId()).isEqualTo(88L);
        assertThat(salary.getTransactionAmount()).isEqualByComparingTo("1200");
        assertThat(salary.getTransactionDate()).isEqualTo(TRANSFER_DATE);
        assertThat(salary.getTransferType()).isEqualTo(AccountTransferType.ACCOUNT_TRANSFER.getValue());
        assertThat(salary.getDescription()).isEqualTo("PAYROLL-2026-12: December salary");
        // a loan is paid as a repayment
        final AccountTransferDTO loan = transfers.getAllValues().get(1);
        assertThat(loan.getToAccountType()).isEqualTo(PortfolioAccountType.LOAN);
        assertThat(loan.getTransferType()).isEqualTo(AccountTransferType.LOAN_REPAYMENT.getValue());
        assertThat(loan.getDescription()).isEqualTo("Bulk transfer PAYROLL-2026-12");

        verify(this.store).insertItem(BATCH, 2, PortfolioAccountType.LOAN, 91L, new BigDecimal("150"), null, 302L);
        verify(this.store).insertItem(BATCH, 3, PortfolioAccountType.SAVINGS, 89L, new BigDecimal("0.5"), null, 303L);
        assertThat(result.getResourceId()).isEqualTo(BATCH);
        assertThat(result.getSavingsId()).isEqualTo(PAYER);
        assertThat(result.getClientId()).isEqualTo(CLIENT);
        assertThat(result.getOfficeId()).isEqualTo(BRANCH);
        assertThat(result.getChanges()).containsEntry("reference", "PAYROLL-2026-12").containsEntry("transferCount", 3)
                .containsEntry("totalAmount", "1350.5").containsEntry("currencyCode", "USD");
    }

    @Test
    void aPaymentTheAccountRulesRefuseIsNamedAndNoPaymentAfterItIsMade() {
        when(this.accountTransfers.transferFunds(any())).thenReturn(301L).thenThrow(
                new GeneralPlatformDomainRuleException("error.msg.loan.transaction.cannot.be.before.disbursement.date", "Not disbursed yet"));

        assertThatThrownBy(() -> this.underTest.create(this.command)).isInstanceOfSatisfying(BulkTransferException.class, e -> {
            assertThat(e.getGlobalisationMessageCode()).isEqualTo("error.msg.bulk.transfer.payment.refused");
            assertThat(e.getDefaultUserMessageArgs()).containsExactly(2, 1, 91L,
                    "error.msg.loan.transaction.cannot.be.before.disbursement.date", "Not disbursed yet");
            assertThat(e.getDefaultUserMessage()).startsWith("Payment 2 to loan account 91 was refused: Not disbursed yet");
            assertThat(e.getCause()).isInstanceOf(GeneralPlatformDomainRuleException.class);
        });
        // the first payment's records stand only until the transaction rolls back; the third is never attempted
        verify(this.accountTransfers, times(2)).transferFunds(any());
        verify(this.store, times(1)).insertItem(anyLong(), anyInt(), any(), anyLong(), any(), any(), anyLong());
    }

    @Test
    void aRefusalCarriedAsAValidationErrorIsNamedByItsFirstError() {
        final ApiParameterError first = ApiParameterError.parameterError(
                "validation.msg.savingsaccount.transaction.insufficient.account.balance", "Insufficient account balance.", "amount");
        when(this.accountTransfers.transferFunds(any())).thenThrow(new PlatformApiDataValidationException(
                "validation.msg.validation.errors.exist", "Validation errors exist.", List.of(first)));

        assertThatThrownBy(() -> this.underTest.create(this.command)).isInstanceOfSatisfying(BulkTransferException.class,
                e -> assertThat(e.getDefaultUserMessageArgs()).containsExactly(1, 2, 88L,
                        "validation.msg.savingsaccount.transaction.insufficient.account.balance", "Insufficient account balance."));
    }

    @Test
    void aFaultThatIsNotARefusalPassesAsItIs() {
        when(this.accountTransfers.transferFunds(any())).thenThrow(new DataIntegrityViolationException("duplicate key"));

        assertThatThrownBy(() -> this.underTest.create(this.command)).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void theSameBatchIsNotPaidTwice() {
        when(this.store.findByReference(PAYER, "PAYROLL-2026-12")).thenReturn(Optional.of(16L));

        assertRefused(() -> this.underTest.create(this.command), "error.msg.bulk.transfer.reference.already.used");
        verifyNothingMoved();
    }

    @Test
    void everyAccountPaidIsCheckedBeforeAnyMoneyMoves() {
        when(this.store.findTarget(PortfolioAccountType.SAVINGS, 89L)).thenReturn(Optional.empty());
        assertRefused(() -> this.underTest.create(this.command), "error.msg.bulk.transfer.account.not.found");

        when(this.store.findTarget(PortfolioAccountType.SAVINGS, 89L)).thenReturn(Optional.of(new TargetFacts(89L, "000000089", "ZWG", 7L)));
        assertThatThrownBy(() -> this.underTest.create(this.command)).isInstanceOfSatisfying(BulkTransferException.class, e -> {
            assertThat(e.getGlobalisationMessageCode()).isEqualTo("error.msg.bulk.transfer.currency.differs");
            assertThat(e.getDefaultUserMessageArgs()).containsExactly(3, 2, 89L, "ZWG", "USD");
        });

        // a group's account cannot be paid by account transfer
        when(this.store.findTarget(PortfolioAccountType.SAVINGS, 89L)).thenReturn(Optional.of(new TargetFacts(89L, "000000089", "USD", null)));
        assertRefused(() -> this.underTest.create(this.command), "error.msg.bulk.transfer.account.has.no.client");
        verifyNothingMoved();
    }

    @Test
    void thePayingAccountIsTheCallersOfficesAndHeldByAClient() {
        when(this.store.lockSavingsAccount(PAYER)).thenReturn(false);
        assertThatThrownBy(() -> this.underTest.create(this.command)).isInstanceOf(SavingsAccountNotFoundException.class);

        when(this.store.lockSavingsAccount(PAYER)).thenReturn(true);
        when(this.office.getHierarchy()).thenReturn(".3.");
        assertThatThrownBy(() -> this.underTest.create(this.command)).isInstanceOf(SavingsAccountNotFoundException.class);

        when(this.office.getHierarchy()).thenReturn(".");
        when(this.store.findSource(PAYER)).thenReturn(Optional.of(new SourceFacts(PAYER, "000000012", "USD", null, BRANCH, ".2.")));
        assertRefused(() -> this.underTest.create(this.command), "error.msg.bulk.transfer.paying.account.has.no.client");
        verifyNothingMoved();
    }

    @Test
    void eachTransferSaysWhichBatchItBelongsToInWhatItCanHold() {
        assertThat(BulkTransferWritePlatformServiceImpl.describe("PAYROLL-2026-12", null)).isEqualTo("Bulk transfer PAYROLL-2026-12");
        assertThat(BulkTransferWritePlatformServiceImpl.describe("PAYROLL-2026-12", "December salary"))
                .isEqualTo("PAYROLL-2026-12: December salary");
        assertThat(BulkTransferWritePlatformServiceImpl.describe("R".repeat(50), "x".repeat(100))).hasSize(100);
    }

    // ---- stand-ins -------------------------------------------------------------------------------------------------

    private void verifyNothingMoved() {
        verify(this.store, never()).insertBatch(any(), any(), anyLong(), anyLong(), any(), any(), anyInt(), any(), anyLong(), any());
        verify(this.accountTransfers, never()).transferFunds(any());
    }

    private static void assertRefused(final ThrowingCallable call, final String code) {
        assertThatThrownBy(call).isInstanceOfSatisfying(BulkTransferException.class,
                e -> assertThat(e.getGlobalisationMessageCode()).isEqualTo(code));
    }
}
