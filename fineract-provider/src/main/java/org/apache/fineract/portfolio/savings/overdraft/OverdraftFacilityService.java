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
package org.apache.fineract.portfolio.savings.overdraft;

import static org.apache.fineract.portfolio.creditarrangement.CreditJson.fail;
import static org.apache.fineract.portfolio.creditarrangement.CreditJson.has;
import static org.apache.fineract.portfolio.creditarrangement.CreditJson.number;
import static org.apache.fineract.portfolio.creditarrangement.CreditJson.text;
import static org.apache.fineract.portfolio.creditarrangement.CreditJson.throwIf;
import static org.apache.fineract.portfolio.creditarrangement.CreditJson.upper;
import static org.apache.fineract.portfolio.creditarrangement.CreditJson.whole;

import com.google.gson.JsonElement;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResultBuilder;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.creditarrangement.CreditArrangementService;
import org.apache.fineract.portfolio.creditarrangement.CreditArrangementStore;
import org.apache.fineract.portfolio.creditarrangement.CreditJson;
import org.springframework.stereotype.Service;

/**
 * Overdraft facilities on savings accounts: a limit the account may go overdrawn to, at an overdraft rate, from a start
 * date to an expiry date, with a review date; OVERDRAFT is drawn and repaid freely, REVOLVING also owes a minimum
 * repayment after each monthly statement. Granting, adjusting, cancelling and expiring a facility set the account's own
 * overdraft settings, which is what its withdrawals are checked against. On an account linked to a credit arrangement,
 * the limit counts against the arrangement.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OverdraftFacilityService {

    static final String ACTIVE = "ACTIVE";
    static final String EXPIRED = "EXPIRED";
    static final String CANCELLED = "CANCELLED";
    private static final String RESOURCE = "savingsoverdraft";
    private static final BigDecimal MAX_AMOUNT = new BigDecimal("1E13");
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    private static final Set<String> TERMS = Set.of("facilityType", "limit", "interestRate", "startDate", "expiryDate", "reviewDate",
            "minRepaymentPercent", "minRepaymentAmount", "billingDay", "paymentDueDays", "note", "locale", "dateFormat");
    private static final Set<String> CANCEL_PARAMS = Set.of("reason");

    private final OverdraftFacilityStore store;
    private final CreditArrangementStore arrangements;
    private final CreditArrangementService arrangementService;
    private final FromJsonHelper fromJsonHelper;
    private final PlatformSecurityContext context;

    public CommandProcessingResult grant(final JsonCommand command) {
        final Long savingsId = command.getSavingsId() != null ? command.getSavingsId() : command.entityId();
        this.store.lockSavings(savingsId);
        final OverdraftFacilityStore.Account account = account(savingsId);
        if (account.status() != 300 || account.depositType() != 100) {
            throw new GeneralPlatformDomainRuleException("error.msg.savingsoverdraft.account.not.eligible", "Savings account "
                    + account.accountNo() + " is not an active savings account: an overdraft facility goes on an active savings account.",
                    savingsId);
        }
        final Optional<OverdraftFacilityStore.Facility> existing = this.store.facility(savingsId);
        if (existing.isPresent() && ACTIVE.equals(existing.get().status())) {
            throw new GeneralPlatformDomainRuleException("error.msg.savingsoverdraft.already.active",
                    "Savings account " + account.accountNo() + " already has an overdraft facility: adjust it instead.", savingsId);
        }
        final JsonElement element = CreditJson.parse(this.fromJsonHelper, command.json(), TERMS);
        final OverdraftTerms terms = terms(element, null, account);
        final String note = note(element, "note");
        if (existing.isPresent()) {
            this.store.updateTerms(savingsId, terms, me());
        } else {
            this.store.insert(savingsId, terms, me());
        }
        this.store.setAccountOverdraft(savingsId, true, terms.limit(), terms.interestRate());
        this.store.recordChange(savingsId, "status", existing.map(OverdraftFacilityStore.Facility::status).orElse(null), ACTIVE, note,
                me());
        this.store.recordChange(savingsId, "limit", null, terms.limit().stripTrailingZeros().toPlainString(), note, me());
        requireArrangementRoom(savingsId, "have an overdraft granted");
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("facilityType", terms.facilityType());
        changes.put("limit", terms.limit());
        changes.put("expiryDate", terms.expiryDate().toString());
        return result(command, account, changes);
    }

    public CommandProcessingResult adjust(final JsonCommand command) {
        final Long savingsId = command.getSavingsId() != null ? command.getSavingsId() : command.entityId();
        this.store.lockSavings(savingsId);
        final OverdraftFacilityStore.Account account = account(savingsId);
        final OverdraftFacilityStore.Facility facility = this.store.facility(savingsId).filter(f -> ACTIVE.equals(f.status()))
                .orElseThrow(() -> new GeneralPlatformDomainRuleException("error.msg.savingsoverdraft.not.active",
                        "Savings account " + account.accountNo() + " has no running overdraft facility: grant one.", savingsId));
        final JsonElement element = CreditJson.parse(this.fromJsonHelper, command.json(), TERMS);
        if (has(element, "facilityType") || has(element, "startDate")) {
            throwIf(List.of(fail(RESOURCE, has(element, "facilityType") ? "facilityType" : "startDate", "not.adjustable",
                    "Set when the facility is granted: cancel it and grant a new one to change it.", null)));
        }
        final OverdraftTerms before = OverdraftTerms.of(facility);
        final OverdraftTerms after = terms(element, before, account);
        final String note = note(element, "note");
        final Map<String, Object> changes = new LinkedHashMap<>();
        record("limit", before.limit(), after.limit(), savingsId, note, changes);
        record("interestRate", before.interestRate(), after.interestRate(), savingsId, note, changes);
        record("expiryDate", before.expiryDate(), after.expiryDate(), savingsId, note, changes);
        record("reviewDate", before.reviewDate(), after.reviewDate(), savingsId, note, changes);
        record("minRepaymentPercent", before.minRepaymentPercent(), after.minRepaymentPercent(), savingsId, note, changes);
        record("minRepaymentAmount", before.minRepaymentAmount(), after.minRepaymentAmount(), savingsId, note, changes);
        record("billingDay", before.billingDay(), after.billingDay(), savingsId, note, changes);
        record("paymentDueDays", before.paymentDueDays(), after.paymentDueDays(), savingsId, note, changes);
        this.store.updateTerms(savingsId, after, me());
        this.store.setAccountOverdraft(savingsId, true, after.limit(), after.interestRate());
        if (after.limit().compareTo(before.limit()) > 0 || after.expiryDate().isAfter(before.expiryDate())) {
            requireArrangementRoom(savingsId, "have its overdraft raised or extended");
        }
        return result(command, account, changes);
    }

    public CommandProcessingResult cancel(final JsonCommand command) {
        final Long savingsId = command.getSavingsId() != null ? command.getSavingsId() : command.entityId();
        this.store.lockSavings(savingsId);
        final OverdraftFacilityStore.Account account = account(savingsId);
        this.store.facility(savingsId).filter(f -> ACTIVE.equals(f.status()))
                .orElseThrow(() -> new GeneralPlatformDomainRuleException("error.msg.savingsoverdraft.not.active",
                        "Savings account " + account.accountNo() + " has no running overdraft facility.", savingsId));
        final JsonElement element = CreditJson.parse(this.fromJsonHelper,
                command.json() == null || command.json().isBlank() ? "{}" : command.json(), CANCEL_PARAMS);
        final String reason = note(element, "reason");
        if (reason == null) {
            throwIf(List.of(fail(RESOURCE, "reason", "required", "Say why the facility is cancelled.", null)));
        }
        final LocalDate today = DateUtils.getBusinessLocalDate();
        this.store.end(savingsId, CANCELLED, today, reason, me());
        this.store.setAccountOverdraft(savingsId, false, null, null);
        this.store.recordChange(savingsId, "status", ACTIVE, CANCELLED, reason, me());
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("status", CANCELLED);
        changes.put("overdrawn", account.balance().signum() < 0);
        return result(command, account, changes);
    }

    /** Ends every running facility whose expiry date has passed; the account may no longer go overdrawn. */
    public int expireDue(final LocalDate today) {
        int expired = 0;
        for (final Long savingsId : this.store.dueToExpire(today)) {
            this.store.lockSavings(savingsId);
            final OverdraftFacilityStore.Facility f = this.store.facility(savingsId).orElse(null);
            if (f == null || !ACTIVE.equals(f.status()) || !f.expiryDate().isBefore(today)) {
                continue;
            }
            this.store.end(savingsId, EXPIRED, f.expiryDate().plusDays(1), "Expired on " + f.expiryDate(), null);
            this.store.setAccountOverdraft(savingsId, false, null, null);
            this.store.recordChange(savingsId, "status", ACTIVE, EXPIRED, "Expired on " + f.expiryDate(), null);
            expired++;
        }
        if (expired > 0) {
            log.info("Expired {} overdraft facilities", expired);
        }
        return expired;
    }

    /**
     * Refuses a debit that leaves an account overdrawn after its facility's expiry date, before the nightly expiry has
     * taken the overdraft away.
     */
    public void requireNotOverdrawnAfterExpiry(final Long savingsId) {
        final Optional<OverdraftFacilityStore.Facility> facility = this.store.facility(savingsId);
        if (facility.isEmpty() || !ACTIVE.equals(facility.get().status())) {
            return;
        }
        final LocalDate today = DateUtils.getBusinessLocalDate();
        if (!today.isAfter(facility.get().expiryDate())) {
            return;
        }
        final OverdraftFacilityStore.Account account = account(savingsId);
        if (account.balance() != null && account.balance().signum() < 0) {
            throw new GeneralPlatformDomainRuleException(
                    "error.msg.savingsoverdraft.expired", "The overdraft facility on savings account " + account.accountNo()
                            + " expired on " + facility.get().expiryDate() + ": the account can't be left overdrawn.",
                    savingsId, facility.get().expiryDate());
        }
    }

    /** The facility, where the account stands, and every change to it. */
    public record View(OverdraftFacilityStore.Facility facility, Long savingsId, String accountNo, Long clientId, String clientName,
            String currencyCode, BigDecimal accountOverdraftLimit, BigDecimal accountOverdraftRate, Long creditArrangementId,
            OverdraftPosition.Position position, List<OverdraftFacilityStore.Change> changes) {
    }

    public Optional<View> view(final Long savingsId, final boolean withChanges) {
        final OverdraftFacilityStore.Account account = account(savingsId);
        return this.store.facility(savingsId).map(f -> view(f, account, withChanges));
    }

    public List<View> portfolio(final String status, final Long officeId, final boolean inArrearsOnly, final int limit,
            final String officePattern) {
        final List<View> views = new ArrayList<>();
        for (final OverdraftFacilityStore.Facility f : this.store.facilities(status, officeId, limit, officePattern)) {
            final View v = view(f, account(f.savingsId()), false);
            if (!inArrearsOnly || v.position().inArrears()) {
                views.add(v);
            }
        }
        return views;
    }

    private View view(final OverdraftFacilityStore.Facility f, final OverdraftFacilityStore.Account account, final boolean withChanges) {
        final OverdraftPosition.Position position = OverdraftPosition.compute(f,
                account.balance() == null ? BigDecimal.ZERO : account.balance(), this.store.movements(f.savingsId()),
                DateUtils.getBusinessLocalDate(), account.decimals());
        return new View(f, account.id(), account.accountNo(), account.clientId(), account.clientName(), account.currencyCode(),
                account.overdraftLimit(), account.overdraftRate(), this.arrangements.arrangementOfSavings(account.id()).orElse(null),
                position, withChanges ? this.store.changes(f.savingsId()) : List.of());
    }

    // ----- terms

    private OverdraftTerms terms(final JsonElement element, final OverdraftTerms base, final OverdraftFacilityStore.Account account) {
        final List<ApiParameterError> errors = new ArrayList<>();
        final LocalDate today = DateUtils.getBusinessLocalDate();
        String type = base == null ? OverdraftPosition.OVERDRAFT : base.facilityType();
        if (has(element, "facilityType")) {
            type = upper(element, "facilityType");
            if (!OverdraftPosition.OVERDRAFT.equals(type) && !OverdraftPosition.REVOLVING.equals(type)) {
                errors.add(fail(RESOURCE, "facilityType", "invalid",
                        "OVERDRAFT, or REVOLVING (a minimum repayment after each monthly " + "statement).", text(element, "facilityType")));
            }
        }
        BigDecimal limit = base == null ? null : base.limit();
        if (has(element, "limit") || base == null) {
            limit = number(element, "limit");
            if (limit == null || limit.signum() <= 0 || limit.compareTo(MAX_AMOUNT) >= 0
                    || limit.stripTrailingZeros().scale() > account.decimals()) {
                errors.add(fail(RESOURCE, "limit", "invalid", "An amount above 0 with at most " + account.decimals() + " decimals.",
                        text(element, "limit")));
            }
        }
        final BigDecimal rate = has(element, "interestRate") ? percent(element, "interestRate", true, errors)
                : base == null ? null : base.interestRate();
        LocalDate start = base == null ? today : base.startDate();
        if (has(element, "startDate")) {
            start = CreditJson.date(element, "startDate");
            if (start == null) {
                errors.add(fail(RESOURCE, "startDate", "invalid", "A date, yyyy-MM-dd (or in dateFormat).", text(element, "startDate")));
            }
        }
        LocalDate expiry = base == null ? null : base.expiryDate();
        if (has(element, "expiryDate") || base == null) {
            expiry = CreditJson.date(element, "expiryDate");
            if (expiry == null) {
                errors.add(fail(RESOURCE, "expiryDate", "invalid",
                        "The last day the account may be overdrawn, yyyy-MM-dd (or in " + "dateFormat).", text(element, "expiryDate")));
            } else if (start != null && !expiry.isAfter(start) || expiry.isBefore(today)) {
                errors.add(fail(RESOURCE, "expiryDate", "too.early", "After the start date, and not in the past.", expiry));
            }
        }
        LocalDate review = base == null ? null : base.reviewDate();
        if (has(element, "reviewDate")) {
            review = CreditJson.date(element, "reviewDate");
            if (review == null || start != null && review.isBefore(start) || expiry != null && review.isAfter(expiry)) {
                errors.add(
                        fail(RESOURCE, "reviewDate", "invalid", "A date between the start and expiry dates.", text(element, "reviewDate")));
            }
        } else if (element.isJsonObject() && element.getAsJsonObject().has("reviewDate")) {
            review = null;
        }
        BigDecimal minPercent = base == null ? null : base.minRepaymentPercent();
        BigDecimal minAmount = base == null ? null : base.minRepaymentAmount();
        Integer billingDay = base == null ? null : base.billingDay();
        Integer dueDays = base == null ? null : base.paymentDueDays();
        if (has(element, "minRepaymentPercent")) {
            minPercent = percent(element, "minRepaymentPercent", false, errors);
        }
        if (has(element, "minRepaymentAmount")) {
            minAmount = number(element, "minRepaymentAmount");
            if (minAmount == null || minAmount.signum() <= 0 || minAmount.compareTo(MAX_AMOUNT) >= 0) {
                errors.add(fail(RESOURCE, "minRepaymentAmount", "invalid", "An amount above 0.", text(element, "minRepaymentAmount")));
            }
        }
        if (has(element, "billingDay")) {
            final Long day = whole(element, "billingDay");
            billingDay = day == null ? null : day.intValue();
            if (day == null || day < 1 || day > 28) {
                errors.add(fail(RESOURCE, "billingDay", "invalid", "The day of the month statements are made, 1 to 28.",
                        text(element, "billingDay")));
            }
        }
        if (has(element, "paymentDueDays")) {
            final Long days = whole(element, "paymentDueDays");
            dueDays = days == null ? null : days.intValue();
            if (days == null || days < 1 || days > 60) {
                errors.add(fail(RESOURCE, "paymentDueDays", "invalid", "Days after a statement the minimum is due, 1 to 60.",
                        text(element, "paymentDueDays")));
            }
        }
        if (OverdraftPosition.REVOLVING.equals(type)) {
            if (minPercent == null && minAmount == null) {
                errors.add(fail(RESOURCE, "minRepaymentPercent", "required", "A revolving facility has a minimum repayment: a percent of "
                        + "what is drawn, an amount, or both (the larger is due).", null));
            }
            if (billingDay == null) {
                errors.add(fail(RESOURCE, "billingDay", "required", "The day of the month statements are made, 1 to 28.", null));
            }
            if (dueDays == null) {
                dueDays = 14;
            }
        } else {
            for (final String name : List.of("minRepaymentPercent", "minRepaymentAmount", "billingDay", "paymentDueDays")) {
                if (has(element, name)) {
                    errors.add(fail(RESOURCE, name, "not.supported", "Only a REVOLVING facility has a minimum repayment.", null));
                }
            }
            minPercent = null;
            minAmount = null;
            billingDay = null;
            dueDays = null;
        }
        throwIf(errors);
        return new OverdraftTerms(type, limit, rate, start, expiry, review, minPercent, minAmount, billingDay, dueDays);
    }

    private static BigDecimal percent(final JsonElement element, final String name, final boolean zeroAllowed,
            final List<ApiParameterError> errors) {
        final BigDecimal value = number(element, name);
        if (value == null || value.signum() < 0 || !zeroAllowed && value.signum() == 0 || value.compareTo(HUNDRED) > 0
                || value.stripTrailingZeros().scale() > 4) {
            errors.add(
                    fail(RESOURCE, name, "invalid", "A percent from " + (zeroAllowed ? "0" : "above 0") + " to 100.", text(element, name)));
            return null;
        }
        return value;
    }

    private void record(final String field, final Object before, final Object after, final Long savingsId, final String note,
            final Map<String, Object> changes) {
        if (before instanceof BigDecimal b && after instanceof BigDecimal a ? b.compareTo(a) == 0 : Objects.equals(before, after)) {
            return;
        }
        this.store.recordChange(savingsId, field, before instanceof BigDecimal b ? b.stripTrailingZeros().toPlainString() : before,
                after instanceof BigDecimal a ? a.stripTrailingZeros().toPlainString() : after, note, me());
        changes.put(field, after instanceof LocalDate d ? d.toString() : after);
    }

    private void requireArrangementRoom(final Long savingsId, final String action) {
        this.arrangements.arrangementOfSavings(savingsId)
                .ifPresent(id -> this.arrangementService.requireRoomFor(id, DateUtils.getBusinessLocalDate(), action));
    }

    private static String note(final JsonElement element, final String name) {
        final String value = text(element, name);
        if (value != null && value.length() > 500) {
            throwIf(List.of(fail(RESOURCE, name, "too.long", "At most 500 characters.", null)));
        }
        return value;
    }

    private OverdraftFacilityStore.Account account(final Long savingsId) {
        return this.store.account(savingsId).orElseThrow(() -> new GeneralPlatformDomainRuleException("error.msg.savingsaccount.id.invalid",
                "No savings account " + savingsId, savingsId));
    }

    private CommandProcessingResult result(final JsonCommand command, final OverdraftFacilityStore.Account account,
            final Map<String, Object> changes) {
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(account.id())
                .withSavingsId(account.id()).withClientId(account.clientId()).withOfficeId(account.officeId()).with(changes).build();
    }

    private Long me() {
        return this.context.authenticatedUser().getId();
    }
}
