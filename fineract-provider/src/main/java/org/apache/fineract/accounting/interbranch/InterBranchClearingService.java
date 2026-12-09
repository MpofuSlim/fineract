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
package org.apache.fineract.accounting.interbranch;

import com.google.gson.JsonElement;
import com.google.gson.reflect.TypeToken;
import java.lang.reflect.Type;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.accounting.common.AccountingConstants.FinancialActivity;
import org.apache.fineract.accounting.glaccount.domain.GLAccount;
import org.apache.fineract.accounting.glaccount.domain.GLAccountRepositoryWrapper;
import org.apache.fineract.accounting.interbranch.InterBranchClearingStore.PendingItem;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResultBuilder;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.infrastructure.security.service.OfficeScope;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.organisation.teller.transfer.service.CashTransferJournal;
import org.apache.fineract.organisation.teller.transfer.service.CashTransferJournal.Line;
import org.springframework.stereotype.Service;

/**
 * Inter-branch clearing (row 34). Pending postings are grouped by the office that handled the cash, the office holding
 * the account, the currency and the fund source account. A run posts each group as two balanced ledger transactions,
 * dated the run's date:
 * <ul>
 * <li>in the account's office, the cash leaves the fund source account and becomes owed by the cash office (debit the
 * clearing account, credit the fund source account, for cash taken in; the reverse for cash paid out);</li>
 * <li>in the cash office, the cash arrives in the fund source account and is owed to the account's office (debit the
 * fund source account, credit the clearing account; the reverse for cash paid out).</li>
 * </ul>
 * Across the bank the clearing account nets to zero, and each office's cash account shows the cash it really holds. A
 * user runs clearing for the postings whose two offices are both theirs or under theirs: head office clears the bank.
 */
@Service
@RequiredArgsConstructor
public class InterBranchClearingService {

    static final String DATE = "clearingDate";
    private static final Set<String> RUN_PARAMS = Set.of(DATE, "locale", "dateFormat");

    /** One group of pending postings: what a run posts as one line. */
    public record PendingGroup(Long cashOfficeId, String cashOfficeName, Long accountOfficeId, String accountOfficeName,
            String currencyCode, Long glAccountId, String glCode, String glName, BigDecimal amount, List<PendingItem> items) {
    }

    public record PendingData(LocalDate upTo, List<PendingGroup> groups) {
    }

    private final InterBranchClearingStore store;
    private final CashTransferJournal journal;
    private final GLAccountRepositoryWrapper glAccountRepositoryWrapper;
    private final OfficeScope officeScope;
    private final PlatformSecurityContext context;
    private final FromJsonHelper fromJsonHelper;

    /** What a run on this date would clear that touches the user's offices (either side). */
    public PendingData pending(final LocalDate upTo) {
        this.context.authenticatedUser().validateHasReadPermission("INTERBRANCHCLEARING");
        final LocalDate date = upTo == null ? DateUtils.getBusinessLocalDate() : upTo;
        final List<PendingItem> visible = this.store.pending(date).stream()
                .filter(item -> this.officeScope.sees(item.cashOfficeId()) || this.officeScope.sees(item.accountOfficeId())).toList();
        return new PendingData(date, group(visible));
    }

    public CommandProcessingResult run(final JsonCommand command) {
        final LocalDate businessDate = DateUtils.getBusinessLocalDate();
        LocalDate date = businessDate;
        if (command.json() != null && !command.json().isBlank()) {
            final Type typeOfMap = new TypeToken<Map<String, Object>>() {}.getType();
            this.fromJsonHelper.checkForUnsupportedParameters(typeOfMap, command.json(), RUN_PARAMS);
            final JsonElement element = this.fromJsonHelper.parse(command.json());
            final LocalDate given = this.fromJsonHelper.extractLocalDateNamed(DATE, element);
            if (given != null) {
                date = given;
            }
        }
        if (date.isAfter(businessDate)) {
            final String message = "clearingDate cannot be after the business date " + businessDate + ".";
            throw new PlatformApiDataValidationException(List.of(ApiParameterError
                    .parameterError("validation.msg.interbranchclearing.clearingDate.in.the.future", message, message, DATE, date)));
        }
        final Long clearingAccountId = this.store.clearingAccount(FinancialActivity.INTER_BRANCH_CLEARING.getValue())
                .orElseThrow(() -> new GeneralPlatformDomainRuleException("error.msg.interbranch.clearing.account.not.mapped",
                        "No ledger account is mapped to the financial activity 'interBranchClearing' (POST /financialactivityaccounts).",
                        FinancialActivity.INTER_BRANCH_CLEARING.getValue()));
        final GLAccount clearingAccount = this.journal.account(FinancialActivity.INTER_BRANCH_CLEARING);
        this.store.lock(clearingAccountId);

        final List<PendingItem> items = this.store.pending(date).stream()
                .filter(item -> this.officeScope.sees(item.cashOfficeId()) && this.officeScope.sees(item.accountOfficeId())).toList();
        if (items.isEmpty()) {
            throw new GeneralPlatformDomainRuleException("error.msg.interbranch.nothing.to.clear",
                    "No cash posting up to " + date + " was handled in one office for an account of another, so there is nothing to clear.",
                    date);
        }
        final Long clearingId = this.store.insertClearing(date, this.context.authenticatedUser().getId());
        int lineNo = 0;
        for (final PendingGroup group : group(items)) {
            lineNo++;
            String cashTransactionId = null;
            String accountTransactionId = null;
            if (group.amount().signum() != 0) {
                final GLAccount fundSource = this.glAccountRepositoryWrapper.findOneWithNotFoundDetection(group.glAccountId());
                final BigDecimal amount = group.amount().abs();
                final boolean cameIn = group.amount().signum() > 0;
                final String reference = "IBC" + clearingId;
                final String description = "Inter-branch clearing " + date + ": cash " + (cameIn ? "taken in" : "paid out") + " at "
                        + group.cashOfficeName() + " for accounts of " + group.accountOfficeName();
                cashTransactionId = reference + "-" + lineNo + "C";
                accountTransactionId = reference + "-" + lineNo + "A";
                this.journal.post(cashTransactionId, group.cashOfficeId(), date, group.currencyCode(), description, reference,
                        cameIn ? List.of(Line.debit(fundSource, amount), Line.credit(clearingAccount, amount))
                                : List.of(Line.credit(fundSource, amount), Line.debit(clearingAccount, amount)));
                this.journal.post(accountTransactionId, group.accountOfficeId(), date, group.currencyCode(), description, reference,
                        cameIn ? List.of(Line.credit(fundSource, amount), Line.debit(clearingAccount, amount))
                                : List.of(Line.debit(fundSource, amount), Line.credit(clearingAccount, amount)));
            }
            final Long lineId = this.store.insertLine(clearingId, group.cashOfficeId(), group.accountOfficeId(), group.currencyCode(),
                    group.glAccountId(), group.amount(), cashTransactionId, accountTransactionId);
            for (final PendingItem item : group.items()) {
                this.store.insertItem(clearingId, lineId, item);
            }
        }
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put(DATE, date.toString());
        changes.put("lines", lineNo);
        changes.put("items", items.size());
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(clearingId).with(changes).build();
    }

    /** Groups by cash office, account office, currency and fund source account, in the order first seen. */
    static List<PendingGroup> group(final List<PendingItem> items) {
        final Map<String, List<PendingItem>> groups = new LinkedHashMap<>();
        for (final PendingItem item : items) {
            groups.computeIfAbsent(
                    item.cashOfficeId() + "|" + item.accountOfficeId() + "|" + item.currencyCode() + "|" + item.glAccountId(),
                    key -> new ArrayList<>()).add(item);
        }
        final List<PendingGroup> result = new ArrayList<>();
        for (final List<PendingItem> members : groups.values()) {
            final PendingItem first = members.get(0);
            final BigDecimal total = members.stream().map(PendingItem::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
            result.add(new PendingGroup(first.cashOfficeId(), first.cashOfficeName(), first.accountOfficeId(), first.accountOfficeName(),
                    first.currencyCode(), first.glAccountId(), first.glCode(), first.glName(), total, members));
        }
        return result;
    }
}
