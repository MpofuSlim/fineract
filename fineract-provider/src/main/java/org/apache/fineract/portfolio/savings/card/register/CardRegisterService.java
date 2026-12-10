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
package org.apache.fineract.portfolio.savings.card.register;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.reflect.TypeToken;
import java.lang.reflect.Type;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResultBuilder;
import org.apache.fineract.infrastructure.core.exception.AbstractPlatformResourceNotFoundException;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.infrastructure.security.service.OfficeScope;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.savings.card.register.CardRegisterStore.Card;
import org.springframework.stereotype.Service;

/**
 * The card register (row 87): the cards on a savings account, block and unblock, lost or stolen, and replacement by a
 * new card on the same account, which stays open. Issuing and personalising the plastic stays with the card processor;
 * this is the bank's record of which card is on which account and whether it may be used. Card authorizations on a card
 * the register knows are declined while it is not active.
 */
@Service
@RequiredArgsConstructor
public class CardRegisterService {

    private static final Type MAP = new TypeToken<Map<String, Object>>() {}.getType();
    private static final Set<String> REGISTER = Set.of("savingsId", "cardRef", "maskedPan", "cardType", "holderName", "expiryMonth",
            "note");
    private static final Set<String> REASON = Set.of("reason");
    private static final Set<String> LOST = Set.of("reason", "lostOrStolen");
    private static final Set<String> REPLACE = Set.of("cardRef", "maskedPan", "expiryMonth", "holderName", "reason");
    private static final int ACTIVE_ACCOUNT = 300;
    private static final int SAVINGS_DEPOSIT = 100;

    private final CardRegisterStore store;
    private final OfficeScope officeScope;
    private final PlatformSecurityContext context;
    private final FromJsonHelper fromJsonHelper;

    /** A card as a reader sees it: the expiry as yyyy-MM, and EXPIRED for an active card past it. */
    public record CardView(Long id, Long savingsId, String accountNo, Long clientId, String clientName, Long officeId, String cardRef,
            String maskedPan, String cardType, String holderName, String expiryMonth, String status, String statusReason,
            Long replacesCardId, Long replacedByCardId, String issuedBy, LocalDateTime issuedAt, LocalDateTime statusChangedAt,
            List<CardRegisterStore.Event> events) {
    }

    public static final class CardNotFoundException extends AbstractPlatformResourceNotFoundException {

        public CardNotFoundException(final Long id) {
            super("error.msg.card.id.invalid", "Card " + id + " does not exist", id);
        }
    }

    public List<CardView> list(final Long savingsId, final Long clientId, final String status) {
        this.context.authenticatedUser().validateHasReadPermission("CARD");
        final LocalDate today = DateUtils.getBusinessLocalDate();
        return this.store.list(savingsId, clientId, status, this.officeScope.pattern()).stream().map(c -> view(c, null, today)).toList();
    }

    public CardView one(final Long id) {
        this.context.authenticatedUser().validateHasReadPermission("CARD");
        final Card card = visible(id);
        return view(card, this.store.events(id), DateUtils.getBusinessLocalDate());
    }

    public CommandProcessingResult register(final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), REGISTER);
        final JsonObject o = command.parsedJson().getAsJsonObject();
        final List<ApiParameterError> errors = new ArrayList<>();
        final Long savingsId = whole(o, "savingsId");
        if (savingsId == null) {
            errors.add(error("savingsId", "required", "savingsId: the savings account the card draws on.", null));
        }
        final String type = text(o, "cardType") == null ? "DEBIT" : text(o, "cardType").toUpperCase(Locale.ROOT);
        if (!CardRules.TYPES.contains(type)) {
            errors.add(error("cardType", "invalid", "cardType: DEBIT or PREPAID.", type));
        }
        final NewDetails details = details(o, errors);
        if (!errors.isEmpty()) {
            throw new PlatformApiDataValidationException(errors);
        }
        final CardRegisterStore.Account account = this.store.account(savingsId).orElse(null);
        if (account == null || !this.officeScope.sees(account.officeId())) {
            throw new GeneralPlatformDomainRuleException("error.msg.saving.account.id.invalid",
                    "Savings account with identifier " + savingsId + " does not exist", savingsId);
        }
        usable(account);
        refTaken(details.cardRef());
        final Long by = this.context.authenticatedUser().getId();
        final Long id = this.store.insert(new CardRegisterStore.NewCard(savingsId, details.cardRef(), details.maskedPan(), type,
                details.holderName(), details.expiry(), null), by);
        this.store.event(id, "ISSUED", null, CardRules.ACTIVE, text(o, "note"), null, by);
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("status", CardRules.ACTIVE);
        changes.put("cardRef", details.cardRef());
        return result(command, id, account.officeId(), account.clientId(), savingsId, changes);
    }

    /** block, unblock, reportlost, replace or close. */
    public CommandProcessingResult command(final String action, final JsonCommand command) {
        final String a = action.toLowerCase(Locale.ROOT);
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(),
                "replace".equals(a) ? REPLACE : "reportlost".equals(a) ? LOST : REASON);
        final JsonObject o = command.parsedJson().getAsJsonObject();
        final String reason = text(o, "reason");
        final List<ApiParameterError> errors = new ArrayList<>();
        if (reason != null && reason.length() > 500) {
            errors.add(error("reason", "too.long", "reason: at most 500 characters.", null));
        }
        if (reason == null && !"unblock".equals(a)) {
            errors.add(error("reason", "required", "reason: why, at most 500 characters.", null));
        }
        String lostOrStolen = null;
        if ("reportlost".equals(a)) {
            lostOrStolen = text(o, "lostOrStolen") == null ? CardRules.LOST : text(o, "lostOrStolen").toUpperCase(Locale.ROOT);
            if (!CardRules.LOST.equals(lostOrStolen) && !CardRules.STOLEN.equals(lostOrStolen)) {
                errors.add(error("lostOrStolen", "invalid", "lostOrStolen: LOST or STOLEN.", lostOrStolen));
            }
        }
        final NewDetails replacement = "replace".equals(a) ? details(o, errors) : null;
        if (!errors.isEmpty()) {
            throw new PlatformApiDataValidationException(errors);
        }
        visible(command.entityId());
        this.store.lock(command.entityId());
        final Card card = this.store.one(command.entityId()).orElseThrow(() -> new CardNotFoundException(command.entityId()));
        final String problem = CardRules.transitionProblem(a, card.status(), card.replacedByCardId() != null);
        if (problem != null) {
            throw new GeneralPlatformDomainRuleException("error.msg.card.status", problem, card.id(), card.status());
        }
        final Long by = this.context.authenticatedUser().getId();
        final Map<String, Object> changes = new LinkedHashMap<>();
        switch (a) {
            case "block" -> move(card, CardRules.BLOCKED, "BLOCKED", reason, by, changes);
            case "unblock" -> move(card, CardRules.ACTIVE, "UNBLOCKED", reason, by, changes);
            case "close" -> move(card, CardRules.CLOSED, "CLOSED", reason, by, changes);
            case "reportlost" -> move(card, lostOrStolen, "REPORTED_" + lostOrStolen, reason, by, changes);
            case "replace" -> {
                usable(this.store.account(card.savingsId()).orElseThrow());
                refTaken(replacement.cardRef());
                final Long newId = this.store.insert(new CardRegisterStore.NewCard(card.savingsId(), replacement.cardRef(),
                        replacement.maskedPan(), card.cardType(),
                        replacement.holderName() != null ? replacement.holderName() : card.holderName(), replacement.expiry(), card.id()),
                        by);
                this.store.event(newId, "ISSUED", null, CardRules.ACTIVE, reason, card.id(), by);
                final boolean stillUsable = CardRules.ACTIVE.equals(card.status()) || CardRules.BLOCKED.equals(card.status());
                if (stillUsable) {
                    this.store.setStatus(card.id(), CardRules.REPLACED, reason, by);
                }
                this.store.setReplacedBy(card.id(), newId);
                this.store.event(card.id(), "REPLACED", card.status(), stillUsable ? CardRules.REPLACED : card.status(), reason, newId, by);
                changes.put("status", stillUsable ? CardRules.REPLACED : card.status());
                changes.put("newCardId", newId);
                changes.put("newCardRef", replacement.cardRef());
            }
            default -> throw new IllegalArgumentException(action);
        }
        return result(command, card.id(), card.officeId(), card.clientId(), card.savingsId(), changes);
    }

    /**
     * Why a card authorization is declined because of its card, or null to decide on the account as before. Read inside
     * the authorization's transaction, after the account is locked.
     */
    public String declineFor(final Long savingsId, final String cardRef) {
        if (cardRef == null) {
            return null;
        }
        return this.store.byRef(cardRef)
                .map(c -> CardRules.decline(c.status(), c.savingsId(), c.expiry(), savingsId, DateUtils.getBusinessLocalDate()))
                .orElse(null);
    }

    private void move(final Card card, final String to, final String event, final String reason, final Long by,
            final Map<String, Object> changes) {
        this.store.setStatus(card.id(), to, reason, by);
        this.store.event(card.id(), event, card.status(), to, reason, null, by);
        changes.put("status", to);
    }

    private record NewDetails(String cardRef, String maskedPan, String holderName, YearMonth expiry) {
    }

    private static NewDetails details(final JsonObject o, final List<ApiParameterError> errors) {
        final String cardRef = text(o, "cardRef");
        if (!CardRules.validCardRef(cardRef)) {
            errors.add(error("cardRef", cardRef == null ? "required" : "invalid",
                    "cardRef: the processor's token for the card, 1 to 64 letters, digits, '.', '_', ':' or '-'. Never the card number.",
                    null));
        } else if (cardRef.chars().allMatch(Character::isDigit) && cardRef.length() >= 12) {
            errors.add(error("cardRef", "looks.like.pan", "cardRef: this looks like a card number; send the processor's token instead.",
                    null));
        }
        final String maskedPan = text(o, "maskedPan");
        final String panProblem = CardRules.maskedPanProblem(maskedPan);
        if (panProblem != null) {
            errors.add(error("maskedPan", "invalid", panProblem, null));
        }
        final YearMonth expiry = CardRules.expiry(text(o, "expiryMonth"));
        if (expiry == null) {
            errors.add(error("expiryMonth", text(o, "expiryMonth") == null ? "required" : "invalid", "expiryMonth: yyyy-MM, e.g. 2029-12.",
                    null));
        } else if (CardRules.expired(expiry, DateUtils.getBusinessLocalDate())) {
            errors.add(error("expiryMonth", "past", "expiryMonth: the card has expired already.", expiry.toString()));
        }
        final String holderName = text(o, "holderName");
        if (holderName != null && holderName.length() > 100) {
            errors.add(error("holderName", "too.long", "holderName: at most 100 characters.", null));
        }
        return new NewDetails(cardRef, CardRules.normalisedPan(maskedPan), holderName, expiry);
    }

    private static void usable(final CardRegisterStore.Account account) {
        if (account.status() != ACTIVE_ACCOUNT || account.depositType() != SAVINGS_DEPOSIT) {
            throw new GeneralPlatformDomainRuleException("error.msg.card.account.not.active",
                    "Account " + account.accountNo() + " is not an active savings account: a card can only draw on one.", account.id());
        }
    }

    private void refTaken(final String cardRef) {
        if (this.store.refTaken(cardRef)) {
            throw new GeneralPlatformDomainRuleException("error.msg.card.ref.taken", "Card " + cardRef + " is in the register already.",
                    cardRef);
        }
    }

    private Card visible(final Long id) {
        final Card card = this.store.one(id).orElse(null);
        if (card == null || !this.officeScope.sees(card.officeId())) {
            throw new CardNotFoundException(id);
        }
        return card;
    }

    private static CardView view(final Card c, final List<CardRegisterStore.Event> events, final LocalDate today) {
        return new CardView(c.id(), c.savingsId(), c.accountNo(), c.clientId(), c.clientName(), c.officeId(), c.cardRef(), c.maskedPan(),
                c.cardType(), c.holderName(), c.expiry() == null ? null : c.expiry().toString(),
                CardRules.effectiveStatus(c.status(), c.expiry(), today), c.statusReason(), c.replacesCardId(), c.replacedByCardId(),
                c.issuedBy(), c.issuedAt(), c.statusChangedAt(), events);
    }

    private static CommandProcessingResult result(final JsonCommand command, final Long id, final Long officeId, final Long clientId,
            final Long savingsId, final Map<String, Object> changes) {
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(id).withOfficeId(officeId)
                .withClientId(clientId).withSavingsId(savingsId).with(changes).build();
    }

    private static ApiParameterError error(final String parameter, final String reason, final String message, final Object value) {
        return ApiParameterError.parameterError("validation.msg.card." + parameter + "." + reason, message, parameter, value);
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
}
