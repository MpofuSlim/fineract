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

import jakarta.annotation.PostConstruct;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.commands.service.SynchronousCommandProcessingService;
import org.apache.fineract.infrastructure.core.domain.FineractRequestContextHolder;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.infrastructure.event.business.domain.loan.transaction.LoanDisbursalTransactionBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.loan.transaction.LoanTransactionMakeRepaymentPostBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.savings.transaction.SavingsDepositBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.savings.transaction.SavingsWithdrawalBusinessEvent;
import org.apache.fineract.infrastructure.event.business.service.BusinessEventNotifierService;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.organisation.teller.limit.TellerLimitTransactionType;
import org.apache.fineract.organisation.teller.limit.exception.TellerCashLimitExceededException;
import org.apache.fineract.organisation.teller.limit.exception.TellerTransactionLimitExceededException;
import org.apache.fineract.organisation.teller.limit.service.TellerLimitStore.CashierFacts;
import org.apache.fineract.organisation.teller.limit.service.TellerLimitStore.CommandFacts;
import org.apache.fineract.organisation.teller.limit.service.TellerLimitStore.Limits;
import org.apache.fineract.organisation.teller.transfer.service.CashTransferStore;
import org.apache.fineract.organisation.teller.transfer.service.VaultCashGuard;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransaction;
import org.apache.fineract.portfolio.paymentdetail.domain.PaymentDetail;
import org.apache.fineract.portfolio.savings.domain.SavingsAccountTransaction;
import org.apache.fineract.useradministration.domain.AppUser;
import org.springframework.stereotype.Component;

/**
 * Holds a till to its limits.
 *
 * The transaction limit: a cash deposit, withdrawal, loan repayment or loan disbursement posted by a cashier working a
 * till, for more than the till's transaction limit in that currency, goes through only if someone else approved exactly
 * that transaction first. Each of the four announces itself as a business event from the one place every route to it
 * passes through, inside its own transaction, so a refusal here rolls the whole transaction back and nothing is posted.
 * Listening there needs no change to the savings or loan modules.
 *
 * What counts as cash is what the till summary counts: a transaction paid with a cash payment type. A transaction that
 * names no payment type counts too when it is one of the four plain teller actions, so leaving the payment type out is
 * not a way round the limit; a transfer between accounts, which also names none, does not.
 *
 * The cash limit: cash the bank moves into a till, from the vault or from another till, is refused when it would take
 * the till past its cash limit. Cash customers hand in is never refused on that account; the position shows the excess,
 * to be settled to the vault.
 */
@Component
@RequiredArgsConstructor
public class TellerLimitGuard {

    private static final Set<String> SAVINGS_ENTITIES = Set.of("SAVINGSACCOUNT", "FIXEDDEPOSITACCOUNT", "RECURRINGDEPOSITACCOUNT");
    private static final Set<String> SAVINGS_ACTIONS = Set.of("DEPOSIT", "WITHDRAWAL");
    private static final Set<String> LOAN_ACTIONS = Set.of("REPAYMENT", "DISBURSE");

    private final BusinessEventNotifierService businessEventNotifierService;
    private final PlatformSecurityContext context;
    private final FineractRequestContextHolder requestContext;
    private final TellerLimitStore store;
    private final TellerCashPositionReader positionReader;
    private final TellerLimitApprovalValidity validity;
    private final CashTransferStore transferStore;
    private final VaultCashGuard vaultCashGuard;

    @PostConstruct
    public void registerListeners() {
        this.businessEventNotifierService.addPostBusinessEventListener(SavingsDepositBusinessEvent.class,
                event -> onSavingsTransaction(TellerLimitTransactionType.SAVINGS_DEPOSIT, event.get()));
        this.businessEventNotifierService.addPostBusinessEventListener(SavingsWithdrawalBusinessEvent.class,
                event -> onSavingsTransaction(TellerLimitTransactionType.SAVINGS_WITHDRAWAL, event.get()));
        this.businessEventNotifierService.addPostBusinessEventListener(LoanTransactionMakeRepaymentPostBusinessEvent.class,
                event -> onLoanTransaction(TellerLimitTransactionType.LOAN_REPAYMENT, event.get()));
        this.businessEventNotifierService.addPostBusinessEventListener(LoanDisbursalTransactionBusinessEvent.class,
                event -> onLoanTransaction(TellerLimitTransactionType.LOAN_DISBURSEMENT, event.get()));
    }

    private void onSavingsTransaction(final TellerLimitTransactionType type, final SavingsAccountTransaction transaction) {
        if (transaction == null || transaction.getSavingsAccount() == null) {
            return;
        }
        checkTransactionLimit(type, transaction.getSavingsAccount().getId(), transaction.getSavingsAccount().getCurrency().getCode(),
                transaction.getAmount(), transaction.getPaymentDetail());
    }

    private void onLoanTransaction(final TellerLimitTransactionType type, final LoanTransaction transaction) {
        if (transaction == null || transaction.getLoan() == null) {
            return;
        }
        checkTransactionLimit(type, transaction.getLoan().getId(), transaction.getLoan().getCurrencyCode(), transaction.getAmount(),
                transaction.getPaymentDetail());
    }

    /**
     * Refuses the transaction when it is cash, posted by a cashier working a till, above that till's transaction limit,
     * and not covered by an approval. An approval that covers it is used up.
     */
    void checkTransactionLimit(final TellerLimitTransactionType type, final Long accountId, final String currencyCode,
            final BigDecimal amount, final PaymentDetail paymentDetail) {
        final AppUser user = this.context.getAuthenticatedUserIfPresent();
        if (user == null || user.getStaffId() == null || amount == null) {
            // a job, or a user who is no member of staff and so works no till
            return;
        }
        final Boolean cashPaymentType = cashPaymentType(paymentDetail);
        if (Boolean.FALSE.equals(cashPaymentType)) {
            return;
        }
        final OffsetDateTime tenantNow = DateUtils.getOffsetDateTimeOfTenant(ChronoUnit.SECONDS);
        final Optional<CashierFacts> till = this.store.workingTill(user.getStaffId(), tenantNow.toLocalDate(), tenantNow.toLocalTime());
        if (till.isEmpty()) {
            return;
        }
        final BigDecimal limit = this.store.limitsOf(till.get().tellerId(), currencyCode).map(Limits::transactionLimit).orElse(null);
        if (limit == null || amount.compareTo(limit) <= 0) {
            return;
        }
        if (cashPaymentType == null && !isPlainTellerAction()) {
            // no payment type, and not a deposit, withdrawal, repayment or disbursement command: a transfer
            return;
        }
        final OffsetDateTime now = DateUtils.getAuditOffsetDateTime();
        final Optional<Long> approval = this.store.useApproval(till.get().cashierId(), type, accountId, amount,
                now.minusMinutes(this.validity.minutes()), now);
        if (approval.isEmpty()) {
            throw new TellerTransactionLimitExceededException(till.get().tellerId(), till.get().cashierId(), currencyCode, amount, limit);
        }
    }

    /**
     * What an allocation of cash from the vault to a till must pass. It is refused when it would take the till past its
     * cash limit, counting cash other tills have sent it that it has not yet received; and, where the bank asks for
     * that check, when the vault's books do not hold the amount. Takes the allocation's row lock first, so two
     * movements of cash into one till are checked one after the other.
     */
    public void checkAllocation(final Long cashierId, final String currencyCode, final BigDecimal amount) {
        if (cashierId == null || currencyCode == null || amount == null) {
            // the allocation's own validation refuses a request with these missing
            return;
        }
        final Optional<CashierFacts> cashier = this.store.lockCashier(cashierId);
        if (cashier.isEmpty()) {
            return;
        }
        final BigDecimal limit = this.store.limitsOf(cashier.get().tellerId(), currencyCode).map(Limits::cashLimit).orElse(null);
        if (limit != null) {
            final BigDecimal wouldHold = this.positionReader.netCash(cashierId, currencyCode)
                    .add(this.transferStore.inTransitToTill(cashierId, currencyCode)).add(amount);
            if (wouldHold.compareTo(limit) > 0) {
                throw new TellerCashLimitExceededException(cashier.get().tellerId(), currencyCode, wouldHold, limit);
            }
        }
        this.vaultCashGuard.checkVaultCoversAllocation(cashier.get().officeId(), currencyCode, amount);
    }

    /**
     * @return true for a cash payment type, false for one that is not cash, null when the transaction names none
     */
    private static Boolean cashPaymentType(final PaymentDetail paymentDetail) {
        if (paymentDetail == null || paymentDetail.getPaymentType() == null) {
            return null;
        }
        return Boolean.TRUE.equals(paymentDetail.getPaymentType().getIsCashPayment());
    }

    /**
     * Whether the command being processed is a deposit or withdrawal on a savings-type account, or a repayment or
     * disbursement on a loan. A transaction posted with no command to ask (inside a batch run as one transaction) is
     * taken to be one: the limit errs on the side of asking for an approval.
     */
    private boolean isPlainTellerAction() {
        final Object commandId = this.requestContext.getAttribute(SynchronousCommandProcessingService.COMMAND_SOURCE_ID);
        if (!(commandId instanceof Long id)) {
            return true;
        }
        final Optional<CommandFacts> command = this.store.findCommand(id);
        if (command.isEmpty()) {
            return true;
        }
        final String entity = command.get().entityName();
        final String action = command.get().actionName();
        return (SAVINGS_ENTITIES.contains(entity) && SAVINGS_ACTIONS.contains(action))
                || ("LOAN".equals(entity) && LOAN_ACTIONS.contains(action));
    }
}
