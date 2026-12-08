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
package org.apache.fineract.organisation.teller.transfer.service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.accounting.common.AccountingConstants.FinancialActivity;
import org.apache.fineract.accounting.glaccount.domain.GLAccount;
import org.apache.fineract.accounting.glaccount.domain.GLAccountRepositoryWrapper;
import org.apache.fineract.accounting.glaccount.domain.GLAccountType;
import org.apache.fineract.accounting.journalentry.domain.JournalEntry;
import org.apache.fineract.accounting.journalentry.domain.JournalEntryRepository;
import org.apache.fineract.accounting.journalentry.domain.JournalEntryType;
import org.apache.fineract.organisation.office.domain.Office;
import org.apache.fineract.organisation.office.domain.OfficeRepositoryWrapper;
import org.apache.fineract.organisation.teller.transfer.exception.CashTransferStateException;
import org.springframework.stereotype.Component;

/**
 * Books a step of a cash transfer in the ledger. Each step is one balanced transaction in one office, so every office's
 * books balance on their own; the cash-in-transit account carries the amount between the two steps.
 */
@Component
@RequiredArgsConstructor
public class CashTransferJournal {

    private final CashTransferStore store;
    private final OfficeRepositoryWrapper officeRepositoryWrapper;
    private final GLAccountRepositoryWrapper glAccountRepositoryWrapper;
    private final JournalEntryRepository journalEntryRepository;

    /** One side of a ledger transaction. */
    public record Line(GLAccount account, JournalEntryType type, BigDecimal amount) {

        public static Line debit(final GLAccount account, final BigDecimal amount) {
            return new Line(account, JournalEntryType.DEBIT, amount);
        }

        public static Line credit(final GLAccount account, final BigDecimal amount) {
            return new Line(account, JournalEntryType.CREDIT, amount);
        }
    }

    /**
     * @return the ledger account mapped to a financial activity, fit to be posted to
     */
    public GLAccount account(final FinancialActivity activity) {
        final Long glAccountId = this.store.financialActivityAccount(activity.getValue())
                .orElseThrow(() -> CashTransferStateException.accountNotMapped(activity.getCode()));
        return usable(this.glAccountRepositoryWrapper.findOneWithNotFoundDetection(glAccountId));
    }

    /**
     * @return the ledger account of a bank account: an asset account fit to be posted to, and not one of the cash
     *         accounts a transfer moves cash between
     */
    public GLAccount bankAccount(final Long glAccountId) {
        final GLAccount account = usable(this.glAccountRepositoryWrapper.findOneWithNotFoundDetection(glAccountId));
        if (!GLAccountType.ASSET.getValue().equals(account.getType())) {
            throw CashTransferStateException.accountNotUsable(glAccountId, "a bank account is an asset account");
        }
        for (final FinancialActivity activity : List.of(FinancialActivity.CASH_AT_MAINVAULT, FinancialActivity.CASH_AT_TELLER,
                FinancialActivity.CASH_IN_TRANSIT)) {
            if (this.store.financialActivityAccount(activity.getValue()).filter(glAccountId::equals).isPresent()) {
                throw CashTransferStateException.accountNotUsable(glAccountId, "it is the account of " + activity.getCode());
            }
        }
        return account;
    }

    private static GLAccount usable(final GLAccount account) {
        if (account.isDisabled()) {
            throw CashTransferStateException.accountNotUsable(account.getId(), "it is disabled");
        }
        if (!account.isDetailAccount()) {
            throw CashTransferStateException.accountNotUsable(account.getId(), "it is a header account");
        }
        account.requireOnBalanceSheet("a cash transfer");
        return account;
    }

    /**
     * Writes one balanced ledger transaction in one office. Refused when the office's books are closed for the date.
     * Lines of zero are left out.
     */
    public void post(final String transactionId, final Long officeId, final LocalDate date, final String currencyCode,
            final String description, final String reference, final List<Line> lines) {
        this.store.latestClosure(officeId).filter(closedUpTo -> !closedUpTo.isBefore(date)).ifPresent(closedUpTo -> {
            throw CashTransferStateException.accountingClosed(officeId, closedUpTo);
        });
        BigDecimal balance = BigDecimal.ZERO;
        for (final Line line : lines) {
            balance = line.type() == JournalEntryType.DEBIT ? balance.add(line.amount()) : balance.subtract(line.amount());
        }
        if (balance.signum() != 0) {
            throw new IllegalStateException("Ledger transaction " + transactionId + " does not balance: off by " + balance);
        }
        final Office office = this.officeRepositoryWrapper.findOneWithNotFoundDetection(officeId);
        for (final Line line : lines) {
            if (line.amount().signum() == 0) {
                continue;
            }
            this.journalEntryRepository.saveAndFlush(JournalEntry.createNew(office, null, line.account(), currencyCode, transactionId,
                    false, date, line.type(), line.amount(), description, null, null, reference, null, null, null, null));
        }
    }
}
