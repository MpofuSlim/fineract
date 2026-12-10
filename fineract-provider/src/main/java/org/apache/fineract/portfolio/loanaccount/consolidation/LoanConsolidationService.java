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

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.reflect.TypeToken;
import java.lang.reflect.Type;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResultBuilder;
import org.apache.fineract.infrastructure.core.domain.ExternalId;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.infrastructure.core.service.ExternalIdFactory;
import org.apache.fineract.infrastructure.security.service.OfficeScope;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.account.PortfolioAccountType;
import org.apache.fineract.portfolio.account.data.AccountTransferDTO;
import org.apache.fineract.portfolio.account.domain.AccountTransferDetailRepository;
import org.apache.fineract.portfolio.account.domain.AccountTransferDetails;
import org.apache.fineract.portfolio.account.domain.AccountTransferTransaction;
import org.apache.fineract.portfolio.account.service.AccountTransfersWritePlatformService;
import org.apache.fineract.portfolio.loanaccount.consolidation.LoanConsolidationStore.ConsolidationData;
import org.apache.fineract.portfolio.loanaccount.consolidation.LoanConsolidationStore.ItemData;
import org.apache.fineract.portfolio.loanaccount.consolidation.LoanConsolidationStore.LoanFacts;
import org.apache.fineract.portfolio.loanaccount.domain.Loan;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepositoryWrapper;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransaction;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransactionType;
import org.apache.fineract.portfolio.loanaccount.service.LoanReadPlatformService;
import org.apache.fineract.portfolio.loanaccount.service.adjustment.LoanAdjustmentParameter;
import org.apache.fineract.portfolio.loanaccount.service.adjustment.LoanAdjustmentService;
import org.apache.fineract.useradministration.domain.AppUser;
import org.springframework.stereotype.Service;

/**
 * Merging two or more of a client's active loans into one new loan (row 218).
 *
 * <p>
 * A loan officer creates the new loan the ordinary way, for at least what the old loans owe, and asks for the merge.
 * The credit committee decides: someone other than who asked approves it with the committee's reference, or rejects it.
 * On the new loan's disbursement, each old loan is paid off in full from the new loan (a loan-to-loan transfer, as
 * Fineract's own top-up does for one loan), and only what is left over is paid out. The new loan cannot be disbursed
 * while its merge waits for the committee. Undoing the disbursement reverses those transfers, reopening the old loans,
 * and the merge goes back to approved.
 */
@Service
@RequiredArgsConstructor
public class LoanConsolidationService {

    private static final Type MAP = new TypeToken<Map<String, Object>>() {}.getType();
    private static final Set<String> REQUEST_PARAMS = Set.of("newLoanId", "loanIds", "note");
    private static final Set<String> APPROVE_PARAMS = Set.of("committeeReference", "note");
    private static final Set<String> REJECT_PARAMS = Set.of("note");
    private static final int SUBMITTED = 100;
    private static final int APPROVED_LOAN = 200;
    private static final int ACTIVE = 300;
    private static final int MAX_LOANS = 20;

    private final LoanConsolidationStore store;
    private final LoanReadPlatformService loanReadPlatformService;
    private final LoanRepositoryWrapper loanRepositoryWrapper;
    private final AccountTransfersWritePlatformService accountTransfersWritePlatformService;
    private final AccountTransferDetailRepository transferDetails;
    private final LoanAdjustmentService loanAdjustmentService;
    private final ExternalIdFactory externalIdFactory;
    private final OfficeScope officeScope;
    private final PlatformSecurityContext context;
    private final FromJsonHelper fromJsonHelper;

    public List<ConsolidationData> list(final String status, final Long clientId) {
        this.context.authenticatedUser().validateHasReadPermission("LOANCONSOLIDATION");
        return this.store.list(status, clientId, this.officeScope.pattern());
    }

    public ConsolidationData one(final Long id) {
        this.context.authenticatedUser().validateHasReadPermission("LOANCONSOLIDATION");
        return this.store.one(id, this.officeScope.pattern()).orElseThrow(() -> new LoanConsolidationNotFoundException(id));
    }

    public CommandProcessingResult request(final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), REQUEST_PARAMS);
        final JsonObject o = command.parsedJson().getAsJsonObject();
        final List<ApiParameterError> errors = new ArrayList<>();
        final Long newLoanId = whole(o, "newLoanId");
        final String note = text(o, "note");
        if (newLoanId == null) {
            errors.add(error("newLoanId", "required", "newLoanId: the new loan the others are merged into, not yet disbursed.", null));
        }
        final Set<Long> loanIds = new LinkedHashSet<>();
        if (!o.has("loanIds") || !o.get("loanIds").isJsonArray()) {
            errors.add(error("loanIds", "required", "loanIds: the loans paid off by the new one, at least two.", null));
        } else {
            final JsonArray array = o.getAsJsonArray("loanIds");
            for (final JsonElement e : array) {
                final Long id = e.isJsonPrimitive() && e.getAsJsonPrimitive().isNumber() ? e.getAsLong() : null;
                if (id == null || id <= 0 || !loanIds.add(id)) {
                    errors.add(error("loanIds", "invalid", "loanIds: loan ids, each once.", e.toString()));
                    break;
                }
            }
            if (loanIds.size() < 2 || loanIds.size() > MAX_LOANS) {
                errors.add(error("loanIds", "count", "loanIds: two to " + MAX_LOANS + " loans are merged at once.", loanIds.size()));
            }
        }
        if (note != null && note.length() > 500) {
            errors.add(error("note", "too.long", "note: at most 500 characters.", null));
        }
        if (!errors.isEmpty()) {
            throw new PlatformApiDataValidationException(errors);
        }
        final LoanFacts newLoan = visibleLoan(newLoanId);
        if (newLoan.clientId() == null) {
            throw rule("individual", "Only a client's own loans are merged, not a group's.", newLoanId);
        }
        if (newLoan.status() != SUBMITTED && newLoan.status() != APPROVED_LOAN) {
            throw rule("new.loan.status", "The new loan must be submitted or approved and not yet disbursed.", newLoanId);
        }
        if (newLoan.topup()) {
            throw rule("new.loan.topup", "The new loan is a top-up already: it closes its own loan.", newLoanId);
        }
        refuseIfInAnotherMerge(newLoanId);
        BigDecimal total = BigDecimal.ZERO;
        final Map<Long, BigDecimal> outstanding = new LinkedHashMap<>();
        final LocalDate today = DateUtils.getBusinessLocalDate();
        for (final Long id : loanIds) {
            if (id.equals(newLoanId)) {
                throw rule("same.loan", "The new loan cannot be one of those it pays off.", id);
            }
            final LoanFacts old = visibleLoan(id);
            if (!newLoan.clientId().equals(old.clientId())) {
                throw rule("other.client", "Loan " + old.accountNo() + " is another client's.", id);
            }
            if (old.status() != ACTIVE) {
                throw rule("not.active", "Loan " + old.accountNo() + " is not active: only active loans are merged.", id);
            }
            if (!newLoan.currencyCode().equals(old.currencyCode())) {
                throw rule("currency",
                        "Loan " + old.accountNo() + " is in " + old.currencyCode() + ", the new loan in " + newLoan.currencyCode() + ".",
                        id);
            }
            refuseIfInAnotherMerge(id);
            final BigDecimal owed = owed(id, today);
            outstanding.put(id, owed);
            total = total.add(owed);
        }
        if (newLoan.principal() == null || newLoan.principal().compareTo(total) < 0) {
            throw rule("principal.too.small",
                    "The loans owe " + total.stripTrailingZeros().toPlainString() + " today; the new loan's principal " + "of "
                            + (newLoan.principal() == null ? "0" : newLoan.principal().stripTrailingZeros().toPlainString())
                            + " must at least cover it.",
                    total);
        }
        refuseWithoutAssetTransferAccount(newLoanId);
        final AppUser user = this.context.authenticatedUser();
        final Long id = this.store.insert(newLoan.clientId(), newLoan.officeId(), newLoanId, newLoan.currencyCode(), total, note,
                user.getId(), now());
        outstanding.forEach((loanId, owed) -> this.store.insertItem(id, loanId, owed));
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("status", LoanConsolidationStore.PENDING);
        changes.put("totalOutstanding", total);
        changes.put("newLoanPrincipal", newLoan.principal());
        changes.put("toBePaidOut", newLoan.principal().subtract(total));
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(id).withOfficeId(newLoan.officeId())
                .withClientId(newLoan.clientId()).withLoanId(newLoanId).with(changes).build();
    }

    /** The credit committee's approval: someone other than who asked, with the committee's reference. */
    public CommandProcessingResult approve(final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), APPROVE_PARAMS);
        final JsonObject o = command.parsedJson().getAsJsonObject();
        final String reference = text(o, "committeeReference");
        final String note = text(o, "note");
        final List<ApiParameterError> errors = new ArrayList<>();
        if (reference == null || reference.length() > 100) {
            errors.add(error("committeeReference", reference == null ? "required" : "too.long",
                    "committeeReference: the credit committee's minute or resolution, at most 100 characters.", null));
        }
        if (note != null && note.length() > 500) {
            errors.add(error("note", "too.long", "note: at most 500 characters.", null));
        }
        if (!errors.isEmpty()) {
            throw new PlatformApiDataValidationException(errors);
        }
        final AppUser user = this.context.authenticatedUser();
        final ConsolidationData c = locked(command.entityId(), LoanConsolidationStore.PENDING);
        if (user.getId().equals(c.requestedById())) {
            throw rule("approve.own", "A merge is approved by someone other than who asked for it.", c.id());
        }
        for (final ItemData item : c.items()) {
            final LoanFacts old = this.store.loan(item.loanId()).orElseThrow();
            if (old.status() != ACTIVE) {
                throw rule("not.active", "Loan " + old.accountNo() + " is no longer active.", old.id());
            }
        }
        this.store.decide(c.id(), LoanConsolidationStore.APPROVED, reference, user.getId(), now(), note);
        return result(command, c, LoanConsolidationStore.APPROVED);
    }

    /** Turns the merge down, or withdraws it, before the new loan is disbursed. */
    public CommandProcessingResult reject(final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), REJECT_PARAMS);
        final String note = text(command.parsedJson().getAsJsonObject(), "note");
        if (note == null || note.length() > 500) {
            throw new PlatformApiDataValidationException(
                    List.of(error("note", note == null ? "required" : "too.long", "note: why, at most 500 characters.", null)));
        }
        final AppUser user = this.context.authenticatedUser();
        final ConsolidationData c = locked(command.entityId(), LoanConsolidationStore.PENDING, LoanConsolidationStore.APPROVED);
        this.store.decide(c.id(), LoanConsolidationStore.REJECTED, c.committeeReference(), user.getId(), now(), note);
        return result(command, c, LoanConsolidationStore.REJECTED);
    }

    /**
     * Called as a new loan is disbursed: pays off the loans an approved merge names, each in full as of the
     * disbursement date, from the new loan, and returns how much that took (nothing when the loan is in no merge).
     * Refused while the merge waits for the committee, when an old loan is no longer active, or when the loans owe more
     * than is disbursed.
     */
    public BigDecimal closeOnDisbursement(final Loan newLoan, final JsonCommand command, final LocalDate date, final BigDecimal disbursed) {
        if (this.store.lockForNewLoan(newLoan.getId(), LoanConsolidationStore.PENDING).isPresent()) {
            throw rule("awaiting.committee",
                    "The loans this one pays off wait for the credit committee: approve or reject the merge " + "first.", newLoan.getId());
        }
        final ConsolidationData c = this.store.lockForNewLoan(newLoan.getId(), LoanConsolidationStore.APPROVED).orElse(null);
        if (c == null) {
            return BigDecimal.ZERO;
        }
        refuseWithoutAssetTransferAccount(newLoan.getId());
        final Map<ItemData, BigDecimal> owed = new LinkedHashMap<>();
        BigDecimal total = BigDecimal.ZERO;
        for (final ItemData item : c.items()) {
            final Loan old = this.loanRepositoryWrapper.findNonClosedLoanThatBelongsToClient(item.loanId(), newLoan.getClientId());
            if (old == null || !old.isOpen()) {
                throw rule("not.active", "Loan " + item.accountNo() + " is no longer active: reject the merge and ask again.",
                        item.loanId());
            }
            if (DateUtils.isBefore(date, old.getLastUserTransactionDate())) {
                throw rule("date", "Loan " + item.accountNo() + " has a transaction on " + old.getLastUserTransactionDate()
                        + ", after this disbursement.", item.loanId());
            }
            final BigDecimal amount = owed(item.loanId(), date);
            owed.put(item, amount);
            total = total.add(amount);
        }
        if (total.compareTo(disbursed) > 0) {
            throw rule("disbursement.too.small", "The loans owe " + total.stripTrailingZeros().toPlainString() + "; the disbursement of "
                    + disbursed.stripTrailingZeros().toPlainString() + " does not cover them.", total);
        }
        final Locale locale = command.extractLocale();
        final DateTimeFormatter fmt = DateTimeFormatter.ofPattern(command.dateFormat()).withLocale(locale);
        for (final Map.Entry<ItemData, BigDecimal> e : owed.entrySet()) {
            final ExternalId externalId = this.externalIdFactory.create();
            final AccountTransferDTO transfer = new AccountTransferDTO(date, e.getValue(), PortfolioAccountType.LOAN,
                    PortfolioAccountType.LOAN, newLoan.getId(), e.getKey().loanId(), "Loan consolidation " + c.id(), locale, fmt,
                    LoanTransactionType.DISBURSEMENT.getValue(), LoanTransactionType.REPAYMENT.getValue(), externalId, newLoan, null);
            final AccountTransferDetails details = this.accountTransfersWritePlatformService.repayLoanWithTopup(transfer);
            this.store.itemClosed(c.id(), e.getKey().loanId(), e.getValue(), details.getId());
        }
        this.store.executed(c.id(), total, now());
        return total;
    }

    /**
     * Called as a new loan's disbursement is undone, before Fineract reverses the loan's transfers: each old loan's
     * payoff is undone as a repayment is (recomputed, reopened, its journal reversed), and the transfer marked
     * reversed, so the merge is approved again. Fineract's own reversal of a transfer only flags the repayment, which
     * would leave the old loan closed with nothing paying it off.
     */
    public void undoDisbursal(final Long newLoanId) {
        final ConsolidationData c = this.store.lockForNewLoan(newLoanId, LoanConsolidationStore.EXECUTED).orElse(null);
        if (c == null) {
            return;
        }
        for (final ItemData item : c.items()) {
            if (item.accountTransferId() == null) {
                continue;
            }
            final AccountTransferDetails details = this.transferDetails.findById(item.accountTransferId()).orElse(null);
            if (details == null) {
                continue;
            }
            for (final AccountTransferTransaction transfer : details.getAccountTransferTransactions()) {
                if (transfer.isReversed()) {
                    continue;
                }
                final LoanTransaction repayment = transfer.getToLoanTransaction();
                if (repayment != null && !repayment.isReversed()) {
                    final LoanAdjustmentParameter parameter = LoanAdjustmentParameter.builder().transactionAmount(BigDecimal.ZERO)
                            .paymentDetail(null).transactionDate(repayment.getTransactionDate()).txnExternalId(repayment.getExternalId())
                            .reversalTxnExternalId(this.externalIdFactory.create()).noteText("Loan consolidation " + c.id() + " undone")
                            .build();
                    this.loanAdjustmentService.adjustLoanTransaction(repayment.getLoan(), repayment, parameter, null, new HashMap<>());
                }
                transfer.reverse();
            }
            this.transferDetails.saveAndFlush(details);
        }
        this.store.undone(c.id());
    }

    private BigDecimal owed(final Long loanId, final LocalDate date) {
        return this.loanReadPlatformService.retrieveLoanPrePaymentTemplate(LoanTransactionType.REPAYMENT, loanId, date).getAmount();
    }

    private void refuseIfInAnotherMerge(final Long loanId) {
        this.store.openFor(loanId).ifPresent(other -> {
            throw rule("in.merge", "Loan " + loanId + " is in merge " + other + " already.", loanId, other);
        });
    }

    private void refuseWithoutAssetTransferAccount(final Long newLoanId) {
        if (this.store.assetTransferAccountMissing(newLoanId)) {
            throw rule("asset.transfer.account", "The new loan pays the others off by loan-to-loan transfer, which posts through the "
                    + "Asset Transfer financial activity: map it to a ledger account first (Accounting, Financial Activity Mappings).",
                    newLoanId);
        }
    }

    private LoanFacts visibleLoan(final Long id) {
        final LoanFacts loan = this.store.loan(id).orElse(null);
        if (loan == null || !this.officeScope.sees(loan.officeId())) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.id.invalid", "Loan with identifier " + id + " does not exist", id);
        }
        return loan;
    }

    private ConsolidationData locked(final Long id, final String... statuses) {
        this.store.one(id, this.officeScope.pattern()).orElseThrow(() -> new LoanConsolidationNotFoundException(id));
        final ConsolidationData c = this.store.lock(id).orElseThrow(() -> new LoanConsolidationNotFoundException(id));
        if (!List.of(statuses).contains(c.status())) {
            throw rule("status", "This merge is " + c.status().toLowerCase(Locale.ROOT) + ".", c.id(), c.status());
        }
        return c;
    }

    private static CommandProcessingResult result(final JsonCommand command, final ConsolidationData c, final String status) {
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("status", status);
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(c.id()).withOfficeId(c.officeId())
                .withClientId(c.clientId()).withLoanId(c.newLoanId()).with(changes).build();
    }

    private static GeneralPlatformDomainRuleException rule(final String code, final String message, final Object... args) {
        return new GeneralPlatformDomainRuleException("error.msg.loanconsolidation." + code, message, args);
    }

    private static ApiParameterError error(final String parameter, final String reason, final String message, final Object value) {
        return ApiParameterError.parameterError("validation.msg.loanconsolidation." + parameter + "." + reason, message, parameter, value);
    }

    private static Long whole(final JsonObject o, final String name) {
        final JsonElement e = o.get(name);
        if (e == null || e.isJsonNull() || !e.isJsonPrimitive()) {
            return null;
        }
        try {
            return Long.valueOf(e.getAsString().trim());
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static String text(final JsonObject o, final String name) {
        final JsonElement e = o.get(name);
        if (e == null || e.isJsonNull() || !e.isJsonPrimitive()) {
            return null;
        }
        final String value = e.getAsString().trim();
        return value.isEmpty() ? null : value;
    }

    private static LocalDateTime now() {
        return DateUtils.getLocalDateTimeOfTenant();
    }
}
