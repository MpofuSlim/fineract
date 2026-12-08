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
package org.apache.fineract.portfolio.savings.mandate.service;

import com.google.gson.JsonElement;
import com.google.gson.reflect.TypeToken;
import java.lang.reflect.Type;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResultBuilder;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.exception.InvalidJsonException;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.client.exception.ClientNotFoundException;
import org.apache.fineract.portfolio.savings.exception.SavingsAccountNotFoundException;
import org.apache.fineract.portfolio.savings.mandate.data.SavingsAccountPartyData;
import org.apache.fineract.portfolio.savings.mandate.domain.MandateRule;
import org.apache.fineract.portfolio.savings.mandate.domain.MandateRule.Mandate;
import org.apache.fineract.portfolio.savings.mandate.domain.MandateRule.Party;
import org.apache.fineract.portfolio.savings.mandate.domain.MandateRule.Role;
import org.apache.fineract.portfolio.savings.mandate.domain.MandateRule.Rule;
import org.apache.fineract.portfolio.savings.mandate.exception.SavingsAccountPartyNotFoundException;
import org.apache.fineract.portfolio.savings.mandate.service.SavingsMandateStore.AccountFacts;
import org.apache.fineract.portfolio.savings.mandate.service.SavingsMandateStore.ClientFacts;
import org.apache.fineract.portfolio.savings.mandate.service.SavingsMandateStore.MandateRow;
import org.apache.fineract.portfolio.savings.mandate.service.SavingsMandateStore.NewParty;
import org.springframework.stereotype.Service;

/**
 * Puts people on a savings account and takes them off, sets how many must sign, and changes a client's specimen
 * signature (rows 50, 52, 67, 86). Every change to an account locks its row first, so two changes to one account queue.
 * Who a party is (the client, the role, whom an attorney signs for) is fixed when it is added: to change it, revoke the
 * party and add a new one, so the history says who could sign when.
 */
@Service
@RequiredArgsConstructor
public class SavingsMandateWriteService {

    static final String CLIENT_ID = "clientId";
    static final String ROLE = "role";
    static final String FOR_CLIENT_ID = "forClientId";
    static final String MAX_AMOUNT = "maxAmount";
    static final String VALID_FROM = "validFrom";
    static final String VALID_TO = "validTo";
    static final String DOCUMENT_REFERENCE = "documentReference";
    static final String REVOKE_REASON = "revokeReason";
    static final String RULE = "rule";
    static final String REQUIRED_COUNT = "requiredCount";
    static final String ABOVE_AMOUNT = "aboveAmount";
    static final String DOCUMENT_ID = "documentId";
    static final String NONE = "NONE";
    /** Client status: active. */
    static final int CLIENT_ACTIVE = 300;
    /** Savings statuses that end an account: withdrawn by the applicant, rejected, closed, closed early. */
    static final Set<Integer> ENDED = Set.of(400, 500, 600, 700);

    private static final Set<String> ADD_PARAMS = Set.of(CLIENT_ID, ROLE, FOR_CLIENT_ID, MAX_AMOUNT, VALID_FROM, VALID_TO,
            DOCUMENT_REFERENCE, "locale", "dateFormat");
    private static final Set<String> UPDATE_PARAMS = Set.of(MAX_AMOUNT, VALID_FROM, VALID_TO, DOCUMENT_REFERENCE, "locale", "dateFormat");
    private static final Set<String> REVOKE_PARAMS = Set.of(REVOKE_REASON);
    private static final Set<String> MANDATE_PARAMS = Set.of(RULE, REQUIRED_COUNT, ABOVE_AMOUNT, "locale");
    private static final Set<String> SIGNATURE_PARAMS = Set.of(DOCUMENT_ID);

    private final SavingsMandateStore store;
    private final FromJsonHelper fromJsonHelper;
    private final PlatformSecurityContext context;

    // ----- parties

    public CommandProcessingResult addParty(final Long accountId, final JsonCommand command) {
        final JsonElement element = parse(command.json(), ADD_PARAMS);
        final Long clientId = this.fromJsonHelper.extractLongNamed(CLIENT_ID, element);
        final String roleText = trim(this.fromJsonHelper.extractStringNamed(ROLE, element));
        final Long forClientId = this.fromJsonHelper.extractLongNamed(FOR_CLIENT_ID, element);
        final BigDecimal maxAmount = this.fromJsonHelper.extractBigDecimalWithLocaleNamed(MAX_AMOUNT, element);
        final LocalDate validFrom = this.fromJsonHelper.extractLocalDateNamed(VALID_FROM, element);
        final LocalDate validTo = this.fromJsonHelper.extractLocalDateNamed(VALID_TO, element);
        final String documentReference = trim(this.fromJsonHelper.extractStringNamed(DOCUMENT_REFERENCE, element));

        final List<ApiParameterError> errors = new ArrayList<>();
        if (clientId == null) {
            errors.add(fail("party", CLIENT_ID, "cannot.be.blank", "clientId is required.", null));
        }
        final Role role = role(roleText, errors);
        if (role != null) {
            checkTerms(role, forClientId, maxAmount, validFrom, validTo, documentReference, errors);
        }
        throwIf(errors);

        final AccountFacts account = lockedAccount(accountId);
        final ClientFacts client = this.store.client(clientId).orElseThrow(() -> new ClientNotFoundException(clientId));
        if (client.status() != CLIENT_ACTIVE) {
            errors.add(fail("party", CLIENT_ID, "client.not.active", client.displayName() + " is not an active client.", clientId));
        }
        if (Objects.equals(clientId, account.clientId())) {
            errors.add(fail("party", CLIENT_ID, "already.the.holder", client.displayName() + " is the account's own client.", clientId));
        }
        if (role != Role.MANDATE && !client.person()) {
            errors.add(fail("party", CLIENT_ID, "must.be.a.person",
                    "A " + words(role) + " signs, so must be a person; " + client.displayName() + " is not.", clientId));
        }
        if (role == Role.JOINT_HOLDER && !account.primaryIsPerson()) {
            errors.add(fail("party", ROLE, "joint.holder.needs.a.personal.account",
                    "Only an account of a person can have a joint holder; add signatories to a company's or a group's account.", roleText));
        }
        final List<SavingsAccountPartyData> current = this.store.parties(accountId, false, today());
        if (current.stream().anyMatch(p -> p.clientId().equals(clientId) && p.role().equals(role.name()))) {
            errors.add(fail("party", CLIENT_ID, "already.on.account",
                    client.displayName() + " is already a " + words(role) + " on this account.", clientId));
        }
        if (role == Role.ATTORNEY) {
            final Mandate mandate = mandateOrDefault(account);
            if (Objects.equals(forClientId, clientId)
                    || !MandateRule.holders(mandate, this.store.activeParties(accountId), today()).contains(forClientId)) {
                errors.add(fail("party", FOR_CLIENT_ID, "not.a.holder",
                        "An attorney signs for a holder of the account who can sign today; client " + forClientId + " is not one.",
                        forClientId));
            }
        }
        throwIf(errors);

        final LocalDate today = today();
        final Long partyId = this.store.insertParty(
                new NewParty(accountId, clientId, role, forClientId, maxAmount, validFrom, validTo, documentReference, userId(), today));
        if (this.store.mandate(accountId).isEmpty()) {
            // an account with someone on it besides its client is governed from now on: debits must say who signed
            this.store.saveMandate(accountId, Rule.ANY_ONE, null, null, userId(), today);
        }
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put(CLIENT_ID, clientId);
        changes.put(ROLE, role.name());
        putIfSet(changes, FOR_CLIENT_ID, forClientId);
        putIfSet(changes, MAX_AMOUNT, maxAmount);
        putIfSet(changes, VALID_FROM, validFrom);
        putIfSet(changes, VALID_TO, validTo);
        putIfSet(changes, DOCUMENT_REFERENCE, documentReference);
        return result(command, partyId, account, changes);
    }

    public CommandProcessingResult updateParty(final Long accountId, final Long partyId, final JsonCommand command) {
        final JsonElement element = parse(command.json(), UPDATE_PARAMS);
        final AccountFacts account = lockedAccount(accountId);
        final SavingsAccountPartyData party = activeParty(accountId, partyId);
        final Role role = Role.valueOf(party.role());
        final BigDecimal maxAmount = has(element, MAX_AMOUNT) ? this.fromJsonHelper.extractBigDecimalWithLocaleNamed(MAX_AMOUNT, element)
                : party.maxAmount();
        final LocalDate validFrom = has(element, VALID_FROM) ? this.fromJsonHelper.extractLocalDateNamed(VALID_FROM, element)
                : party.validFrom();
        final LocalDate validTo = has(element, VALID_TO) ? this.fromJsonHelper.extractLocalDateNamed(VALID_TO, element) : party.validTo();
        final String documentReference = has(element, DOCUMENT_REFERENCE)
                ? trim(this.fromJsonHelper.extractStringNamed(DOCUMENT_REFERENCE, element))
                : party.documentReference();
        final List<ApiParameterError> errors = new ArrayList<>();
        checkTerms(role, party.forClientId(), maxAmount, validFrom, validTo, documentReference, errors);
        throwIf(errors);
        this.store.updateParty(partyId, maxAmount, validFrom, validTo, documentReference);
        final Map<String, Object> changes = new LinkedHashMap<>();
        putIfChanged(changes, MAX_AMOUNT, party.maxAmount(), maxAmount);
        putIfChanged(changes, VALID_FROM, party.validFrom(), validFrom);
        putIfChanged(changes, VALID_TO, party.validTo(), validTo);
        putIfChanged(changes, DOCUMENT_REFERENCE, party.documentReference(), documentReference);
        return result(command, partyId, account, changes);
    }

    public CommandProcessingResult revokeParty(final Long accountId, final Long partyId, final JsonCommand command) {
        final JsonElement element = parse(command.json(), REVOKE_PARAMS);
        final String reason = trim(this.fromJsonHelper.extractStringNamed(REVOKE_REASON, element));
        final List<ApiParameterError> errors = new ArrayList<>();
        requireText(errors, "party", REVOKE_REASON, reason, 500);
        throwIf(errors);
        final AccountFacts account = lockedAccount(accountId);
        final SavingsAccountPartyData party = this.store.party(accountId, partyId, today())
                .orElseThrow(() -> new SavingsAccountPartyNotFoundException(accountId, partyId));
        if (!party.active()) {
            throw new GeneralPlatformDomainRuleException("error.msg.savingsaccount.party.already.revoked",
                    party.clientName() + " was already taken off this account.", partyId);
        }
        if (Role.valueOf(party.role()).holds()) {
            requireStillSatisfiable(account, partyId, party, "Taking " + party.clientName() + " off");
        }
        final LocalDate today = today();
        this.store.revokeParty(partyId, userId(), today, reason);
        final List<Long> attorneys = new ArrayList<>();
        if (Role.valueOf(party.role()).holds() && this.store.parties(accountId, false, today).stream()
                .noneMatch(p -> p.clientId().equals(party.clientId()) && Role.valueOf(p.role()).holds())) {
            // their attorneys sign for no one now
            for (final Long attorney : this.store.activeAttorneysFor(accountId, party.clientId())) {
                this.store.revokeParty(attorney, userId(), today,
                        abbreviate("Revoked with " + party.clientName() + " (party " + partyId + "): " + reason, 500));
                attorneys.add(attorney);
            }
        }
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("active", false);
        changes.put(REVOKE_REASON, reason);
        if (!attorneys.isEmpty()) {
            changes.put("attorneysRevoked", attorneys);
        }
        return result(command, partyId, account, changes);
    }

    // ----- the mandate

    public CommandProcessingResult setMandate(final Long accountId, final JsonCommand command) {
        final JsonElement element = parse(command.json(), MANDATE_PARAMS);
        final String ruleText = trim(this.fromJsonHelper.extractStringNamed(RULE, element));
        final Integer requiredCount = this.fromJsonHelper.extractIntegerWithLocaleNamed(REQUIRED_COUNT, element);
        final BigDecimal aboveAmount = this.fromJsonHelper.extractBigDecimalWithLocaleNamed(ABOVE_AMOUNT, element);
        final List<ApiParameterError> errors = new ArrayList<>();
        Rule rule = null;
        final boolean none = NONE.equalsIgnoreCase(ruleText);
        if (ruleText == null) {
            errors.add(fail("mandate", RULE, "cannot.be.blank", "rule is required: ANY_ONE, ANY_N, ALL or NONE.", null));
        } else if (!none) {
            try {
                rule = Rule.valueOf(ruleText.toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                errors.add(fail("mandate", RULE, "invalid", "rule must be ANY_ONE, ANY_N, ALL or NONE.", ruleText));
            }
        }
        if (rule == Rule.ANY_N && (requiredCount == null || requiredCount < 2)) {
            errors.add(fail("mandate", REQUIRED_COUNT, "invalid", "ANY_N needs requiredCount, 2 or more.", requiredCount));
        }
        if (rule != Rule.ANY_N && requiredCount != null) {
            errors.add(fail("mandate", REQUIRED_COUNT, "not.supported", "requiredCount goes with ANY_N only.", requiredCount));
        }
        if (aboveAmount != null && (rule == null || rule == Rule.ANY_ONE)) {
            errors.add(fail("mandate", ABOVE_AMOUNT, "not.supported", "aboveAmount goes with ANY_N or ALL only.", aboveAmount));
        } else if (aboveAmount != null && aboveAmount.signum() <= 0) {
            errors.add(fail("mandate", ABOVE_AMOUNT, "not.greater.than.zero", "aboveAmount must be more than zero.", aboveAmount));
        }
        throwIf(errors);

        final AccountFacts account = lockedAccount(accountId);
        final List<Party> parties = this.store.activeParties(accountId);
        final Map<String, Object> changes = new LinkedHashMap<>();
        if (none) {
            if (!parties.isEmpty()) {
                throw new GeneralPlatformDomainRuleException("error.msg.savingsaccount.mandate.parties.remain",
                        "Take everyone else off the account first: an account with joint holders, signatories, attorneys or mandate "
                                + "holders always needs a mandate.",
                        accountId);
            }
            this.store.deleteMandate(accountId);
            changes.put(RULE, NONE);
            return result(command, accountId, account, changes);
        }
        final int holders = MandateRule
                .holders(new Mandate(rule, requiredCount, aboveAmount, account.clientId(), account.primaryIsPerson()), parties, today())
                .size();
        if (holders == 0) {
            errors.add(fail("mandate", RULE, "no.one.can.sign", "No one can sign for this account yet: add a signatory first.", ruleText));
        } else if (rule == Rule.ANY_N && requiredCount > holders) {
            errors.add(fail("mandate", REQUIRED_COUNT, "more.than.can.sign",
                    "Only " + holders + " can sign for this account today; requiredCount cannot be more.", requiredCount));
        }
        throwIf(errors);
        this.store.saveMandate(accountId, rule, requiredCount, aboveAmount, userId(), today());
        changes.put(RULE, rule.name());
        putIfSet(changes, REQUIRED_COUNT, requiredCount);
        putIfSet(changes, ABOVE_AMOUNT, aboveAmount);
        return result(command, accountId, account, changes);
    }

    // ----- specimen signatures

    public CommandProcessingResult setSignature(final Long clientId, final JsonCommand command) {
        final JsonElement element = parse(command.json(), SIGNATURE_PARAMS);
        final Long documentLong = this.fromJsonHelper.extractLongNamed(DOCUMENT_ID, element);
        final List<ApiParameterError> errors = new ArrayList<>();
        if (documentLong == null || documentLong < 1 || documentLong > Integer.MAX_VALUE) {
            errors.add(fail("signature", DOCUMENT_ID, "cannot.be.blank", "documentId is required: one of the client's documents.", null));
        }
        throwIf(errors);
        final Integer documentId = documentLong.intValue();
        final ClientFacts client = visibleClient(clientId);
        this.store.lockClient(clientId);
        if (!this.store.isDocumentOfClient(documentId, clientId)) {
            errors.add(fail("signature", DOCUMENT_ID, "not.of.client",
                    "Document " + documentId + " is not one of " + client.displayName() + "'s documents.", documentId));
        }
        throwIf(errors);
        final Map<String, Object> changes = new LinkedHashMap<>();
        if (!Objects.equals(this.store.activeSignatureDocument(clientId).orElse(null), documentId)) {
            this.store.replaceSignature(clientId, documentId, userId(), today());
            changes.put(DOCUMENT_ID, documentId);
        }
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(clientId).withClientId(clientId)
                .withOfficeId(client.officeId()).with(changes).build();
    }

    // ----- checks shared with the read side

    /** The account, if the user's office can see it; else not found. */
    public AccountFacts visibleAccount(final Long accountId) {
        final AccountFacts account = this.store.account(accountId).orElseThrow(() -> new SavingsAccountNotFoundException(accountId));
        if (!this.store.officeWithin(account.officeId(), hierarchy())) {
            throw new SavingsAccountNotFoundException(accountId);
        }
        return account;
    }

    public ClientFacts visibleClient(final Long clientId) {
        final ClientFacts client = this.store.client(clientId).orElseThrow(() -> new ClientNotFoundException(clientId));
        if (!this.store.officeWithin(client.officeId(), hierarchy())) {
            throw new ClientNotFoundException(clientId);
        }
        return client;
    }

    /** The mandate set on the account, or the one it would have: any one of its holders. */
    Mandate mandateOrDefault(final AccountFacts account) {
        return this.store.mandate(account.id()).map(MandateRow::mandate)
                .orElse(new Mandate(Rule.ANY_ONE, null, null, account.clientId(), account.primaryIsPerson()));
    }

    // ----- helpers

    private AccountFacts lockedAccount(final Long accountId) {
        final AccountFacts account = visibleAccount(accountId);
        this.store.lockAccount(accountId);
        if (account.depositType() != SavingsMandateStore.DEPOSIT_TYPE_SAVINGS) {
            throw new GeneralPlatformDomainRuleException("error.msg.savingsaccount.mandate.not.a.savings.account",
                    "Joint holders, signatories and mandates are for savings accounts; account " + accountId
                            + " is a fixed or recurring deposit.",
                    accountId);
        }
        if (ENDED.contains(account.status())) {
            throw new GeneralPlatformDomainRuleException("error.msg.savingsaccount.mandate.account.ended",
                    "Savings account " + accountId + " is closed, withdrawn or rejected.", accountId);
        }
        return account;
    }

    private SavingsAccountPartyData activeParty(final Long accountId, final Long partyId) {
        final SavingsAccountPartyData party = this.store.party(accountId, partyId, today())
                .orElseThrow(() -> new SavingsAccountPartyNotFoundException(accountId, partyId));
        if (!party.active()) {
            throw new GeneralPlatformDomainRuleException("error.msg.savingsaccount.party.revoked",
                    party.clientName() + " was taken off this account and can no longer change.", partyId);
        }
        return party;
    }

    /**
     * Refuses a change that would leave the mandate unmet: fewer people able to sign than it needs, or no one at all.
     * The change is judged as if the party were already gone, with today's dates.
     */
    private void requireStillSatisfiable(final AccountFacts account, final Long partyId, final SavingsAccountPartyData party,
            final String change) {
        final MandateRow row = this.store.mandate(account.id()).orElse(null);
        if (row == null) {
            return;
        }
        final List<Party> remaining = new ArrayList<>();
        final List<SavingsAccountPartyData> active = this.store.parties(account.id(), false, today());
        for (final SavingsAccountPartyData p : active) {
            if (!p.id().equals(partyId)) {
                remaining.add(new Party(p.clientId(), Role.valueOf(p.role()), p.forClientId(), p.maxAmount(), p.validFrom(), p.validTo()));
            }
        }
        if (!SavingsMandateStore.satisfiable(row.mandate(), remaining, today())) {
            final int left = MandateRule.holders(row.mandate(), remaining, today()).size();
            final String message = left == 0 ? change + " would leave no one who can sign for this account: add another signatory first."
                    : change + " would leave " + left + " people who can sign, and the mandate needs " + row.mandate().requiredCount()
                            + ": change the mandate first.";
            throw new GeneralPlatformDomainRuleException("error.msg.savingsaccount.mandate.would.be.unmet", message, account.id(),
                    party.clientId());
        }
    }

    private static void checkTerms(final Role role, final Long forClientId, final BigDecimal maxAmount, final LocalDate validFrom,
            final LocalDate validTo, final String documentReference, final List<ApiParameterError> errors) {
        if (role == Role.ATTORNEY && forClientId == null) {
            errors.add(fail("party", FOR_CLIENT_ID, "cannot.be.blank", "An attorney signs for a holder: forClientId is required.", null));
        }
        if (role != Role.ATTORNEY && forClientId != null) {
            errors.add(fail("party", FOR_CLIENT_ID, "not.supported", "forClientId goes with an ATTORNEY only.", forClientId));
        }
        if (role == Role.MANDATE && maxAmount == null) {
            errors.add(fail("party", MAX_AMOUNT, "cannot.be.blank",
                    "A mandate holder transacts alone up to a limit: maxAmount is required.", null));
        }
        if (role.holds() && maxAmount != null) {
            errors.add(fail("party", MAX_AMOUNT, "not.supported", "maxAmount goes with an ATTORNEY or a MANDATE only.", maxAmount));
        } else if (maxAmount != null && maxAmount.signum() <= 0) {
            errors.add(fail("party", MAX_AMOUNT, "not.greater.than.zero", "maxAmount must be more than zero.", maxAmount));
        }
        if (validFrom != null && validTo != null && validTo.isBefore(validFrom)) {
            errors.add(fail("party", VALID_TO, "before.validFrom", "validTo cannot be before validFrom.", validTo));
        }
        if (validTo != null && validTo.isBefore(today())) {
            errors.add(fail("party", VALID_TO, "in.the.past", "validTo cannot be in the past.", validTo));
        }
        if ((role == Role.ATTORNEY || role == Role.MANDATE) && documentReference == null) {
            errors.add(fail("party", DOCUMENT_REFERENCE, "cannot.be.blank",
                    "An attorney or a mandate holder needs the reference of the signed power of attorney or mandate (documentReference).",
                    null));
        }
        if (documentReference != null && documentReference.length() > 100) {
            errors.add(fail("party", DOCUMENT_REFERENCE, "exceeds.max.length", "documentReference is at most 100 characters.",
                    documentReference));
        }
    }

    private static Role role(final String text, final List<ApiParameterError> errors) {
        if (text == null) {
            errors.add(fail("party", ROLE, "cannot.be.blank", "role is required: JOINT_HOLDER, SIGNATORY, ATTORNEY or MANDATE.", null));
            return null;
        }
        try {
            return Role.valueOf(text.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            errors.add(fail("party", ROLE, "invalid", "role must be JOINT_HOLDER, SIGNATORY, ATTORNEY or MANDATE.", text));
            return null;
        }
    }

    static String words(final Role role) {
        return switch (role) {
            case JOINT_HOLDER -> "joint holder";
            case SIGNATORY -> "signatory";
            case ATTORNEY -> "attorney";
            case MANDATE -> "mandate holder";
        };
    }

    private CommandProcessingResult result(final JsonCommand command, final Long entityId, final AccountFacts account,
            final Map<String, Object> changes) {
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(entityId).withSavingsId(account.id())
                .withClientId(account.clientId()).withGroupId(account.groupId()).withOfficeId(account.officeId()).with(changes).build();
    }

    private JsonElement parse(final String json, final Set<String> supported) {
        if (json == null || json.isBlank()) {
            throw new InvalidJsonException();
        }
        final Type typeOfMap = new TypeToken<Map<String, Object>>() {}.getType();
        this.fromJsonHelper.checkForUnsupportedParameters(typeOfMap, json, supported);
        return this.fromJsonHelper.parse(json);
    }

    private Long userId() {
        return this.context.authenticatedUser().getId();
    }

    private String hierarchy() {
        return this.context.authenticatedUser().getOffice().getHierarchy();
    }

    private static LocalDate today() {
        return DateUtils.getBusinessLocalDate();
    }

    private static void throwIf(final List<ApiParameterError> errors) {
        if (!errors.isEmpty()) {
            throw new PlatformApiDataValidationException(errors);
        }
    }

    private static void requireText(final List<ApiParameterError> errors, final String resource, final String parameter, final String value,
            final int max) {
        if (value == null) {
            errors.add(fail(resource, parameter, "cannot.be.blank", parameter + " is required.", null));
        } else if (value.length() > max) {
            errors.add(fail(resource, parameter, "exceeds.max.length", parameter + " is at most " + max + " characters.", value));
        }
    }

    private static ApiParameterError fail(final String resource, final String parameter, final String reason, final String message,
            final Object value) {
        return ApiParameterError.parameterError("validation.msg.savingsaccount." + resource + "." + parameter + "." + reason, message,
                message, parameter, value);
    }

    private static void putIfSet(final Map<String, Object> changes, final String name, final Object value) {
        if (value != null) {
            changes.put(name, value);
        }
    }

    private static void putIfChanged(final Map<String, Object> changes, final String name, final Object before, final Object after) {
        if (!Objects.equals(before, after)) {
            changes.put(name, after);
        }
    }

    private static boolean has(final JsonElement element, final String name) {
        return element.isJsonObject() && element.getAsJsonObject().has(name);
    }

    private static String trim(final String value) {
        if (value == null) {
            return null;
        }
        final String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String abbreviate(final String value, final int max) {
        return value.length() <= max ? value : value.substring(0, max);
    }
}
