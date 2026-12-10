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
package org.apache.fineract.portfolio.loanaccount.cardrepayment;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.reflect.TypeToken;
import java.lang.reflect.Type;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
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
import org.apache.fineract.portfolio.loanaccount.cardrepayment.CardLoanRepaymentStore.LoanFacts;
import org.apache.fineract.portfolio.loanaccount.cardrepayment.CardLoanRepaymentStore.Repayment;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransactionType;
import org.apache.fineract.portfolio.loanaccount.service.LoanWritePlatformService;
import org.springframework.stereotype.Service;

/**
 * A card payment that the card processor has settled, posted as a repayment on a loan (row 224). The processor's
 * reference makes it once only: the same reference sent again for the same loan and amount answers the first posting,
 * and for anything else is refused. The repayment is an ordinary Fineract repayment (schedule, accounting, events),
 * carrying the reference as its receipt number and its external id. A chargeback reverses it.
 */
@Service
@RequiredArgsConstructor
public class CardLoanRepaymentService {

    private static final Type MAP = new TypeToken<Map<String, Object>>() {}.getType();
    private static final Set<String> POST = Set.of("loanId", "amount", "processorReference", "transactionDate", "paymentTypeId", "cardRef",
            "note", "locale", "dateFormat");
    private static final Set<String> REVERSE = Set.of("reason");
    private static final Pattern REFERENCE = Pattern.compile("^[A-Za-z0-9._:-]{1,50}$");
    private static final int ACTIVE = 300;
    private static final String ISO = "yyyy-MM-dd";

    private final CardLoanRepaymentStore store;
    private final LoanWritePlatformService loanWrites;
    private final OfficeScope officeScope;
    private final PlatformSecurityContext context;
    private final FromJsonHelper fromJsonHelper;

    public static final class CardLoanRepaymentNotFoundException extends AbstractPlatformResourceNotFoundException {

        public CardLoanRepaymentNotFoundException(final Long id) {
            super("error.msg.cardloanrepayment.id.invalid", "Card loan repayment " + id + " does not exist", id);
        }
    }

    public List<Repayment> list(final Long loanId, final String status, final String reference) {
        this.context.authenticatedUser().validateHasReadPermission("CARDLOANREPAYMENT");
        return this.store.list(loanId, status, reference, this.officeScope.pattern());
    }

    public Repayment one(final Long id) {
        this.context.authenticatedUser().validateHasReadPermission("CARDLOANREPAYMENT");
        return visible(id);
    }

    public CommandProcessingResult post(final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), POST);
        final JsonObject o = command.parsedJson().getAsJsonObject();
        final List<ApiParameterError> errors = new ArrayList<>();
        final Long loanId = whole(o, "loanId");
        if (loanId == null) {
            errors.add(error("loanId", "required", "loanId: the loan the card payment repays.", null));
        }
        final String reference = text(o, "processorReference");
        if (reference == null || !REFERENCE.matcher(reference).matches()) {
            errors.add(error("processorReference", reference == null ? "required" : "invalid",
                    "processorReference: the card processor's reference for the settled payment, 1 to 50 letters, digits, '.', '_', ':' "
                            + "or '-'. It makes the posting once only.",
                    null));
        }
        final BigDecimal amount = decimal(o, "amount");
        if (amount == null || amount.signum() <= 0) {
            errors.add(
                    error("amount", amount == null ? "required" : "not.positive", "amount: what the processor settled, above zero.", null));
        }
        final Long paymentTypeId = whole(o, "paymentTypeId");
        if (paymentTypeId == null) {
            errors.add(error("paymentTypeId", "required", "paymentTypeId: the payment type card payments are recorded under.", null));
        }
        final String cardRef = text(o, "cardRef");
        if (cardRef != null && cardRef.length() > 64) {
            errors.add(error("cardRef", "too.long", "cardRef: the processor's card token, at most 64 characters.", null));
        }
        final String note = text(o, "note");
        if (note != null && note.length() > 500) {
            errors.add(error("note", "too.long", "note: at most 500 characters.", null));
        }
        if (!errors.isEmpty()) {
            throw new PlatformApiDataValidationException(errors);
        }
        final LocalDate date = o.has("transactionDate") && !o.get("transactionDate").isJsonNull()
                ? command.localDateValueOfParameterNamed("transactionDate")
                : DateUtils.getBusinessLocalDate();
        final LoanFacts loan = this.store.loan(loanId).orElse(null);
        if (loan == null || !this.officeScope.sees(loan.officeId())) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.id.invalid", "Loan with identifier " + loanId + " does not exist",
                    loanId);
        }
        this.store.lockLoan(loanId);
        final Repayment existing = this.store.byReference(reference).orElse(null);
        if (existing != null) {
            if (!existing.loanId().equals(loanId) || existing.amount().compareTo(amount) != 0) {
                throw new GeneralPlatformDomainRuleException("error.msg.cardloanrepayment.reference.taken",
                        "Processor reference " + reference + " is another payment's: a different loan or amount needs its own reference.",
                        reference);
            }
            final Map<String, Object> changes = new LinkedHashMap<>();
            changes.put("status", existing.status());
            changes.put("loanTransactionId", existing.loanTransactionId());
            changes.put("replayed", true);
            return result(command, existing.id(), loan, existing.loanTransactionId(), changes);
        }
        if (loan.status() != ACTIVE) {
            throw new GeneralPlatformDomainRuleException("error.msg.cardloanrepayment.loan.not.active",
                    "Loan " + loan.accountNo() + " is not active: a card payment can only repay an active loan.", loanId);
        }
        final JsonObject body = new JsonObject();
        body.addProperty("transactionDate", date.toString());
        body.addProperty("transactionAmount", amount);
        body.addProperty("paymentTypeId", paymentTypeId);
        body.addProperty("receiptNumber", reference);
        body.addProperty("externalId", "card:" + reference);
        body.addProperty("note", note != null ? note : "Card payment " + reference);
        body.addProperty("locale", "en");
        body.addProperty("dateFormat", ISO);
        final String json = body.toString();
        final JsonCommand repayment = JsonCommand.from(json, JsonParser.parseString(json), this.fromJsonHelper, "LOAN", loanId, null, null,
                loan.clientId(), loanId, null, null, null, null, null, null, null, null);
        final CommandProcessingResult posted = this.loanWrites.makeLoanRepayment(LoanTransactionType.REPAYMENT, loanId, repayment, false);
        final Long transactionId = posted.getResourceId();
        final Long id = this.store.insert(reference, loan, amount, date, cardRef, paymentTypeId, transactionId, note,
                this.context.authenticatedUser().getId());
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("status", CardLoanRepaymentStore.POSTED);
        changes.put("loanTransactionId", transactionId);
        changes.put("amount", amount);
        return result(command, id, loan, transactionId, changes);
    }

    /** A chargeback: the repayment is undone, as an undo of any repayment is. */
    public CommandProcessingResult reverse(final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), REVERSE);
        final String reason = text(command.parsedJson().getAsJsonObject(), "reason");
        if (reason == null || reason.length() > 500) {
            throw new PlatformApiDataValidationException(List.of(error("reason", reason == null ? "required" : "too.long",
                    "reason: why the payment is reversed (a chargeback), at most 500 characters.", null)));
        }
        visible(command.entityId());
        this.store.lock(command.entityId());
        final Repayment r = this.store.one(command.entityId())
                .orElseThrow(() -> new CardLoanRepaymentNotFoundException(command.entityId()));
        if (!CardLoanRepaymentStore.POSTED.equals(r.status())) {
            throw new GeneralPlatformDomainRuleException("error.msg.cardloanrepayment.status", "This card payment is reversed already.",
                    r.id());
        }
        final JsonObject body = new JsonObject();
        body.addProperty("transactionDate", r.transactionDate().toString());
        body.addProperty("transactionAmount", 0);
        body.addProperty("note", "Card payment " + r.processorReference() + " reversed: " + reason);
        body.addProperty("locale", "en");
        body.addProperty("dateFormat", ISO);
        final String json = body.toString();
        // Fineract reads the transaction to undo from the command's entity id, as on POST
        // /loans/{loanId}/transactions/{id}
        final JsonCommand undo = JsonCommand.from(json, JsonParser.parseString(json), this.fromJsonHelper, "LOAN", r.loanTransactionId(),
                null, null, r.clientId(), r.loanId(), null, String.valueOf(r.loanTransactionId()), null, null, null, null, null, null);
        this.loanWrites.adjustLoanTransaction(r.loanId(), r.loanTransactionId(), undo);
        this.store.reversed(r.id(), reason, this.context.authenticatedUser().getId());
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("status", CardLoanRepaymentStore.REVERSED);
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(r.id()).withOfficeId(r.officeId())
                .withClientId(r.clientId()).withLoanId(r.loanId()).with(changes).build();
    }

    private Repayment visible(final Long id) {
        final Repayment r = this.store.one(id).orElse(null);
        if (r == null || !this.officeScope.sees(r.officeId())) {
            throw new CardLoanRepaymentNotFoundException(id);
        }
        return r;
    }

    private static CommandProcessingResult result(final JsonCommand command, final Long id, final LoanFacts loan, final Long transactionId,
            final Map<String, Object> changes) {
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(id).withSubEntityId(transactionId)
                .withOfficeId(loan.officeId()).withClientId(loan.clientId()).withLoanId(loan.id()).with(changes).build();
    }

    private static ApiParameterError error(final String parameter, final String reason, final String message, final Object value) {
        return ApiParameterError.parameterError("validation.msg.cardloanrepayment." + parameter + "." + reason, message, parameter, value);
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

    private static BigDecimal decimal(final JsonObject o, final String name) {
        final JsonElement e = o.get(name);
        if (e == null || e.isJsonNull() || !e.isJsonPrimitive()) {
            return null;
        }
        try {
            return new BigDecimal(e.getAsString().trim());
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
