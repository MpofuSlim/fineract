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
package org.apache.fineract.portfolio.creditarrangement;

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
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResultBuilder;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.springframework.stereotype.Service;

/**
 * Credit arrangements: a limit for a client or a group in one currency that loans and savings overdrafts draw on.
 * Submitted, then approved, rejected or withdrawn; an approved one can have its amount and expiry adjusted, accounts
 * linked and unlinked, and is closed once nothing draws on it. The limit is checked whenever usage could grow: when a
 * linked loan is approved or disbursed, when an account is linked, when an overdraft on a linked account is granted or
 * raised, and when the amount is lowered.
 */
@Service
@RequiredArgsConstructor
public class CreditArrangementService {

    static final String PENDING = "PENDING";
    static final String APPROVED = "APPROVED";
    static final String REJECTED = "REJECTED";
    static final String WITHDRAWN = "WITHDRAWN";
    static final String CLOSED = "CLOSED";
    private static final String RESOURCE = "creditarrangement";
    private static final BigDecimal MAX_AMOUNT = new BigDecimal("1E13");
    private static final Set<String> CREATE_PARAMS = Set.of("clientId", "groupId", "currencyCode", "amount", "exposureType", "startDate",
            "expiryDate", "notes", "locale", "dateFormat");
    private static final Set<String> UPDATE_PARAMS = Set.of("amount", "expiryDate", "notes", "note", "locale", "dateFormat");
    private static final Set<String> DECISION_PARAMS = Set.of("note");
    private static final Set<String> LINK_PARAMS = Set.of("loanId", "savingsId");
    private static final Set<String> UNLINK_PARAMS = Set.of("linkId");

    private final CreditArrangementStore store;
    private final FromJsonHelper fromJsonHelper;
    private final PlatformSecurityContext context;

    public CommandProcessingResult create(final JsonCommand command) {
        final JsonElement element = CreditJson.parse(this.fromJsonHelper, command.json(), CREATE_PARAMS);
        final List<ApiParameterError> errors = new ArrayList<>();
        final Long clientId = whole(element, "clientId");
        final Long groupId = whole(element, "groupId");
        Long officeId = null;
        if ((clientId == null) == (groupId == null)) {
            errors.add(fail(RESOURCE, "clientId", "one.of", "Give either clientId or groupId.", null));
        } else if (clientId != null) {
            final CreditArrangementStore.HolderFacts client = this.store.client(clientId).orElse(null);
            if (client == null || client.status() != 300) {
                errors.add(fail(RESOURCE, "clientId", "not.active", "An active client.", clientId));
            } else {
                officeId = client.officeId();
            }
        } else {
            final CreditArrangementStore.HolderFacts group = this.store.group(groupId).orElse(null);
            if (group == null || group.status() != 300) {
                errors.add(fail(RESOURCE, "groupId", "not.active", "An active group.", groupId));
            } else {
                officeId = group.officeId();
            }
        }
        final String currency = upper(element, "currencyCode");
        if (currency == null || !this.store.currencyInUse(currency)) {
            errors.add(fail(RESOURCE, "currencyCode", "not.in.use", "A currency the organisation uses.", text(element, "currencyCode")));
        }
        final BigDecimal amount = amount(element, errors);
        final String exposureType = has(element, "exposureType") ? upper(element, "exposureType") : CreditArrangementUsage.REVOLVING;
        if (!CreditArrangementUsage.REVOLVING.equals(exposureType) && !CreditArrangementUsage.FIXED.equals(exposureType)) {
            errors.add(fail(RESOURCE, "exposureType", "invalid", "REVOLVING (what is repaid can be drawn again) or FIXED (it can't).",
                    text(element, "exposureType")));
        }
        final LocalDate today = DateUtils.getBusinessLocalDate();
        final LocalDate start = has(element, "startDate") ? CreditJson.date(element, "startDate") : today;
        if (start == null) {
            errors.add(fail(RESOURCE, "startDate", "invalid", "A date, yyyy-MM-dd (or in dateFormat).", text(element, "startDate")));
        }
        final LocalDate expiry = CreditJson.date(element, "expiryDate");
        if (expiry == null) {
            errors.add(fail(RESOURCE, "expiryDate", "invalid", "The last day accounts can draw on it, yyyy-MM-dd (or in dateFormat).",
                    text(element, "expiryDate")));
        } else if (start != null && !expiry.isAfter(start) || expiry.isBefore(today)) {
            errors.add(fail(RESOURCE, "expiryDate", "too.early", "After the start date, and not in the past.", expiry));
        }
        final String notes = notes(element, "notes", errors);
        throwIf(errors);
        final Long id = this.store.insert(clientId, groupId, currency, amount, exposureType, start, expiry, notes, me());
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("status", PENDING);
        changes.put("currencyCode", currency);
        changes.put("amount", amount);
        changes.put("exposureType", exposureType);
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(id).withClientId(clientId)
                .withGroupId(groupId).withOfficeId(officeId).with(changes).build();
    }

    public CommandProcessingResult update(final JsonCommand command) {
        final CreditArrangementStore.Arrangement a = locked(command.entityId());
        requireStatus(a, "have its terms adjusted", PENDING, APPROVED);
        final JsonElement element = CreditJson.parse(this.fromJsonHelper, command.json(), UPDATE_PARAMS);
        final List<ApiParameterError> errors = new ArrayList<>();
        final BigDecimal amount = has(element, "amount") ? amount(element, errors) : a.amount();
        LocalDate expiry = a.expiryDate();
        if (has(element, "expiryDate")) {
            expiry = CreditJson.date(element, "expiryDate");
            if (expiry == null) {
                errors.add(fail(RESOURCE, "expiryDate", "invalid", "A date, yyyy-MM-dd (or in dateFormat).", text(element, "expiryDate")));
            } else if (!expiry.isAfter(a.startDate()) || expiry.isBefore(DateUtils.getBusinessLocalDate())) {
                errors.add(fail(RESOURCE, "expiryDate", "too.early", "After the start date, and not in the past.", expiry));
            }
        }
        final String notes = has(element, "notes") ? notes(element, "notes", errors) : a.notes();
        final String note = notes(element, "note", errors);
        throwIf(errors);
        if (APPROVED.equals(a.status()) && amount.compareTo(a.amount()) < 0) {
            final BigDecimal used = usage(a).used();
            if (used.compareTo(amount) > 0) {
                throw new GeneralPlatformDomainRuleException("error.msg.creditarrangement.amount.below.usage",
                        "Its accounts already use " + used.toPlainString() + " " + a.currencyCode() + ": the amount can't go below that.",
                        used, amount);
            }
        }
        final Map<String, Object> changes = new LinkedHashMap<>();
        if (amount.compareTo(a.amount()) != 0) {
            this.store.recordChange(a.id(), "amount", plain(a.amount()), plain(amount), note, me());
            changes.put("amount", amount);
        }
        if (!expiry.equals(a.expiryDate())) {
            this.store.recordChange(a.id(), "expiryDate", a.expiryDate(), expiry, note, me());
            changes.put("expiryDate", expiry.toString());
        }
        if (!Objects.equals(notes, a.notes())) {
            changes.put("notes", notes);
        }
        this.store.updateTerms(a.id(), amount, expiry, notes);
        return result(command, a, changes);
    }

    public CommandProcessingResult approve(final JsonCommand command) {
        final CreditArrangementStore.Arrangement a = locked(command.entityId());
        requireStatus(a, "be approved", PENDING);
        final String note = decisionNote(command, false);
        if (a.expiryDate().isBefore(DateUtils.getBusinessLocalDate())) {
            throw new GeneralPlatformDomainRuleException("error.msg.creditarrangement.expired",
                    "It expired on " + a.expiryDate() + " before it was approved: adjust the expiry date first.", a.expiryDate());
        }
        this.store.decide(a.id(), APPROVED, note, me());
        this.store.recordChange(a.id(), "status", PENDING, APPROVED, note, me());
        return result(command, a, Map.of("status", APPROVED));
    }

    public CommandProcessingResult reject(final JsonCommand command) {
        return decline(command, REJECTED, true);
    }

    public CommandProcessingResult withdraw(final JsonCommand command) {
        return decline(command, WITHDRAWN, false);
    }

    private CommandProcessingResult decline(final JsonCommand command, final String status, final boolean noteRequired) {
        final CreditArrangementStore.Arrangement a = locked(command.entityId());
        requireStatus(a, REJECTED.equals(status) ? "be rejected" : "be withdrawn", PENDING);
        final String note = decisionNote(command, noteRequired);
        if (this.store.linkedAccounts(a.id()).stream().anyMatch(CreditArrangementUsage::drawing)) {
            throw new GeneralPlatformDomainRuleException("error.msg.creditarrangement.accounts.drawing",
                    "Accounts linked to it draw on it: " + "unlink them first.");
        }
        this.store.decide(a.id(), status, note, me());
        this.store.recordChange(a.id(), "status", PENDING, status, note, me());
        return result(command, a, Map.of("status", status));
    }

    public CommandProcessingResult close(final JsonCommand command) {
        final CreditArrangementStore.Arrangement a = locked(command.entityId());
        requireStatus(a, "be closed", APPROVED);
        final String note = decisionNote(command, false);
        final List<String> drawing = this.store.linkedAccounts(a.id()).stream().filter(CreditArrangementUsage::drawing)
                .map(CreditArrangementStore.LinkedAccount::accountNo).toList();
        if (!drawing.isEmpty()) {
            throw new GeneralPlatformDomainRuleException("error.msg.creditarrangement.accounts.drawing",
                    "Accounts " + String.join(", ", drawing) + " still draw on it: close them, or remove the overdraft, first.", drawing);
        }
        this.store.close(a.id(), note, me());
        this.store.recordChange(a.id(), "status", APPROVED, CLOSED, note, me());
        return result(command, a, Map.of("status", CLOSED));
    }

    public CommandProcessingResult link(final JsonCommand command) {
        final CreditArrangementStore.Arrangement a = locked(command.entityId());
        requireStatus(a, "have accounts linked", APPROVED);
        requireOpenOn(a, DateUtils.getBusinessLocalDate(), "have accounts linked");
        final JsonElement element = CreditJson.parse(this.fromJsonHelper, command.json(), LINK_PARAMS);
        final Long loanId = whole(element, "loanId");
        final Long savingsId = whole(element, "savingsId");
        if ((loanId == null) == (savingsId == null)) {
            throwIf(List.of(fail(RESOURCE, "loanId", "one.of", "Give either loanId or savingsId.", null)));
        }
        final CreditArrangementStore.AccountFacts account = (loanId != null ? this.store.loan(loanId) : this.store.savings(savingsId))
                .orElseThrow(() -> new CreditArrangementNotFoundException(loanId != null ? "loan" : "savingsaccount",
                        loanId != null ? loanId : savingsId));
        if (!heldBy(a, account)) {
            throw new GeneralPlatformDomainRuleException("error.msg.creditarrangement.account.other.holder", "Account "
                    + account.accountNo() + " is not " + (a.clientId() != null ? "the client's" : "the group's or a member's") + ".",
                    account.id());
        }
        if (!a.currencyCode().equals(account.currencyCode())) {
            throw new GeneralPlatformDomainRuleException("error.msg.creditarrangement.account.currency", "Account " + account.accountNo()
                    + " is in " + account.currencyCode() + "; the arrangement is in " + a.currencyCode() + ".", account.id());
        }
        if (account.status() > 300) {
            throw new GeneralPlatformDomainRuleException("error.msg.creditarrangement.account.closed",
                    "Account " + account.accountNo() + " is closed, rejected or withdrawn.", account.id());
        }
        final boolean linked = (loanId != null ? this.store.arrangementOfLoan(loanId) : this.store.arrangementOfSavings(savingsId))
                .isPresent();
        if (linked) {
            throw new GeneralPlatformDomainRuleException("error.msg.creditarrangement.account.already.linked",
                    "Account " + account.accountNo() + " already draws on a credit arrangement.", account.id());
        }
        final Long linkId = this.store.insertLink(a.id(), loanId, savingsId, me());
        requireWithinAmount(a);
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("linkId", linkId);
        changes.put(loanId != null ? "loanId" : "savingsId", account.id());
        return result(command, a, changes);
    }

    public CommandProcessingResult unlink(final JsonCommand command) {
        final CreditArrangementStore.Arrangement a = locked(command.entityId());
        final JsonElement element = CreditJson.parse(this.fromJsonHelper, command.json(), UNLINK_PARAMS);
        final Long linkId = whole(element, "linkId");
        final CreditArrangementStore.LinkedAccount link = (linkId == null ? null : this.store.link(linkId).orElse(null));
        if (link == null || !this.store.linkedAccounts(a.id()).stream().anyMatch(l -> l.linkId().equals(linkId))) {
            throw new CreditArrangementNotFoundException("creditarrangementaccount", linkId);
        }
        if (!CreditArrangementUsage.unlinkable(a.exposureType(), link)) {
            throw new GeneralPlatformDomainRuleException("error.msg.creditarrangement.account.still.used",
                    "Account " + link.accountNo() + (CreditArrangementUsage.drawing(link) ? " still draws on it."
                            : " was disbursed under this fixed arrangement: what it used stays used."),
                    link.linkId());
        }
        this.store.deleteLink(link.linkId());
        return result(command, a, Map.of("linkId", link.linkId()));
    }

    // ----- checks other features call

    /**
     * Refuses when the arrangement an account draws on can't take what it now uses: not approved, not open on the date,
     * or used beyond its amount. Called inside the transaction that grew the usage, so a refusal undoes it.
     *
     * @param action
     *            what grew the usage, for the refusal
     */
    public void requireRoomFor(final Long arrangementId, final LocalDate on, final String action) {
        this.store.lock(arrangementId);
        final CreditArrangementStore.Arrangement a = this.store.arrangement(arrangementId)
                .orElseThrow(() -> new CreditArrangementNotFoundException(RESOURCE, arrangementId));
        if (!APPROVED.equals(a.status())) {
            throw new CreditArrangementStateException(a, "It is " + a.status() + ": accounts can't " + action + " under it.");
        }
        requireOpenOn(a, on, action);
        requireWithinAmount(a);
    }

    public CreditArrangementUsage.Usage usage(final CreditArrangementStore.Arrangement a) {
        return CreditArrangementUsage.of(a.exposureType(), this.store.linkedAccounts(a.id()));
    }

    private void requireWithinAmount(final CreditArrangementStore.Arrangement a) {
        final BigDecimal used = usage(a).used();
        if (used.compareTo(a.amount()) > 0) {
            throw new CreditArrangementExceededException(a, used);
        }
    }

    private static void requireOpenOn(final CreditArrangementStore.Arrangement a, final LocalDate on, final String action) {
        if (on.isAfter(a.expiryDate())) {
            throw new CreditArrangementStateException(a, "It expired on " + a.expiryDate() + ": accounts can't " + action + " under it.");
        }
        if (on.isBefore(a.startDate())) {
            throw new CreditArrangementStateException(a, "It starts on " + a.startDate() + ": accounts can't " + action + " under it yet.");
        }
    }

    private boolean heldBy(final CreditArrangementStore.Arrangement a, final CreditArrangementStore.AccountFacts account) {
        if (a.clientId() != null) {
            return a.clientId().equals(account.clientId());
        }
        return a.groupId().equals(account.groupId()) || account.clientId() != null && this.store.memberOf(account.clientId(), a.groupId());
    }

    private CreditArrangementStore.Arrangement locked(final Long id) {
        this.store.lock(id);
        return this.store.arrangement(id).orElseThrow(() -> new CreditArrangementNotFoundException(RESOURCE, id));
    }

    private static void requireStatus(final CreditArrangementStore.Arrangement a, final String action, final String... allowed) {
        for (final String status : allowed) {
            if (status.equals(a.status())) {
                return;
            }
        }
        throw new CreditArrangementStateException(a, "It is " + a.status() + ": it can't " + action + ".");
    }

    private String decisionNote(final JsonCommand command, final boolean required) {
        final String json = command.json() == null || command.json().isBlank() ? "{}" : command.json();
        final JsonElement element = CreditJson.parse(this.fromJsonHelper, json, DECISION_PARAMS);
        final List<ApiParameterError> errors = new ArrayList<>();
        final String note = notes(element, "note", errors);
        if (required && note == null) {
            errors.add(fail(RESOURCE, "note", "required", "Say why.", null));
        }
        throwIf(errors);
        return note;
    }

    private static String notes(final JsonElement element, final String name, final List<ApiParameterError> errors) {
        final String value = text(element, name);
        if (value != null && value.length() > 500) {
            errors.add(fail(RESOURCE, name, "too.long", "At most 500 characters.", null));
            return null;
        }
        return value;
    }

    private static BigDecimal amount(final JsonElement element, final List<ApiParameterError> errors) {
        final BigDecimal value = number(element, "amount");
        if (value == null || value.signum() <= 0 || value.compareTo(MAX_AMOUNT) >= 0 || value.stripTrailingZeros().scale() > 6) {
            errors.add(fail(RESOURCE, "amount", "invalid", "An amount above 0.", text(element, "amount")));
            return null;
        }
        return value;
    }

    private CommandProcessingResult result(final JsonCommand command, final CreditArrangementStore.Arrangement a,
            final Map<String, Object> changes) {
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(a.id()).withClientId(a.clientId())
                .withGroupId(a.groupId()).withOfficeId(a.officeId()).with(changes).build();
    }

    /** An amount as people write it: 2000, not 2000.000000. */
    static String plain(final BigDecimal value) {
        return value == null ? null : value.stripTrailingZeros().toPlainString();
    }

    private Long me() {
        return this.context.authenticatedUser().getId();
    }
}
