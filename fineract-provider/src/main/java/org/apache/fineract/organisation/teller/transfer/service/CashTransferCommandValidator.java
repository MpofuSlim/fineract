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

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.reflect.TypeToken;
import java.lang.reflect.Type;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.infrastructure.core.data.DataValidatorBuilder;
import org.apache.fineract.infrastructure.core.exception.InvalidJsonException;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.organisation.teller.transfer.CashTransferKind;
import org.springframework.stereotype.Component;

/**
 * What the cash transfer and vault limit commands accept. Amounts are read with the request's locale, as everywhere
 * else in the API.
 */
@Component
@RequiredArgsConstructor
public class CashTransferCommandValidator {

    public static final String KIND = "kind";
    public static final String FROM_CASHIER_ID = "fromCashierId";
    public static final String TO_CASHIER_ID = "toCashierId";
    public static final String FROM_OFFICE_ID = "fromOfficeId";
    public static final String TO_OFFICE_ID = "toOfficeId";
    public static final String BANK_GL_ACCOUNT_ID = "bankGlAccountId";
    public static final String CURRENCY_CODE = "currencyCode";
    public static final String AMOUNT = "amount";
    public static final String RECEIVED_AMOUNT = "receivedAmount";
    public static final String REFERENCE = "reference";
    public static final String CARRIER = "carrier";
    public static final String NOTE = "note";
    public static final String LIMITS = "limits";
    public static final String CASH_LIMIT = "cashLimit";
    public static final String LOCALE = "locale";

    static final int NOTE_MAX_LENGTH = 500;
    static final int REFERENCE_MAX_LENGTH = 100;
    static final String RESOURCE = "cash.transfer";
    static final String VAULT_RESOURCE = "vault";

    private static final Set<String> DISPATCH_PARAMETERS = Set.of(KIND, FROM_CASHIER_ID, TO_CASHIER_ID, FROM_OFFICE_ID, TO_OFFICE_ID,
            BANK_GL_ACCOUNT_ID, CURRENCY_CODE, AMOUNT, REFERENCE, CARRIER, NOTE, LOCALE);

    private final FromJsonHelper fromApiJsonHelper;

    /** A transfer as asked for. The ids a kind does not use are null. */
    public record DispatchRequest(CashTransferKind kind, Long fromCashierId, Long toCashierId, Long fromOfficeId, Long toOfficeId,
            Long bankGlAccountId, String currencyCode, BigDecimal amount, String reference, String carrier, String note) {
    }

    /** What the receiver says arrived; the amount is null when they say nothing other than that it did. */
    public record ReceiveRequest(BigDecimal receivedAmount, String note) {
    }

    /** One currency's vault limit as asked for. */
    public record VaultLimitRequest(String currencyCode, BigDecimal cashLimit) {
    }

    /**
     * The kind a request to send cash names, read before anything else: it decides which permission the command needs.
     */
    public CashTransferKind kindOf(final String json) {
        final JsonElement element = parse(json, DISPATCH_PARAMETERS);
        final String code = StringUtils.trimToNull(this.fromApiJsonHelper.extractStringNamed(KIND, element));
        final List<ApiParameterError> errors = new ArrayList<>();
        new DataValidatorBuilder(errors).resource(RESOURCE).parameter(KIND).value(code).notBlank()
                .isOneOfTheseStringValues((Object[]) CashTransferKind.codes());
        throwIfAny(errors);
        return CashTransferKind.fromCode(code);
    }

    /**
     * @param allowedCurrencies
     *            the currencies the organisation works in
     */
    public DispatchRequest validateDispatch(final String json, final List<String> allowedCurrencies) {
        final CashTransferKind kind = kindOf(json);
        final JsonElement element = this.fromApiJsonHelper.parse(json);

        final Long fromCashierId = this.fromApiJsonHelper.extractLongNamed(FROM_CASHIER_ID, element);
        final Long toCashierId = this.fromApiJsonHelper.extractLongNamed(TO_CASHIER_ID, element);
        final Long fromOfficeId = this.fromApiJsonHelper.extractLongNamed(FROM_OFFICE_ID, element);
        final Long toOfficeId = this.fromApiJsonHelper.extractLongNamed(TO_OFFICE_ID, element);
        final Long bankGlAccountId = this.fromApiJsonHelper.extractLongNamed(BANK_GL_ACCOUNT_ID, element);
        final String currencyCode = StringUtils.trimToNull(this.fromApiJsonHelper.extractStringNamed(CURRENCY_CODE, element));
        final BigDecimal amount = this.fromApiJsonHelper.extractBigDecimalWithLocaleNamed(AMOUNT, element);
        final String reference = StringUtils.trimToNull(this.fromApiJsonHelper.extractStringNamed(REFERENCE, element));
        final String carrier = StringUtils.trimToNull(this.fromApiJsonHelper.extractStringNamed(CARRIER, element));
        final String note = StringUtils.trimToNull(this.fromApiJsonHelper.extractStringNamed(NOTE, element));

        final List<ApiParameterError> errors = new ArrayList<>();
        final DataValidatorBuilder validator = new DataValidatorBuilder(errors).resource(RESOURCE);

        // each kind names its two sides, and nothing of the sides it does not have
        side(validator, element, FROM_CASHIER_ID, fromCashierId, kind.isTill(), kind);
        side(validator, element, TO_CASHIER_ID, toCashierId, kind.isTill(), kind);
        side(validator, element, FROM_OFFICE_ID, fromOfficeId, kind.leavesVault(), kind);
        side(validator, element, TO_OFFICE_ID, toOfficeId, kind.entersVault(), kind);
        side(validator, element, BANK_GL_ACCOUNT_ID, bankGlAccountId, kind.hasBankAccount(), kind);

        validator.reset().parameter(CURRENCY_CODE).value(currencyCode).notBlank();
        if (currencyCode != null && !allowedCurrencies.contains(currencyCode)) {
            validator.reset().parameter(CURRENCY_CODE).failWithCode("is.not.a.currency.in.use", currencyCode);
        }
        validator.reset().parameter(AMOUNT).value(amount).notNull().positiveAmount();
        validator.reset().parameter(REFERENCE).value(reference).ignoreIfNull().notExceedingLengthOf(REFERENCE_MAX_LENGTH);
        validator.reset().parameter(CARRIER).value(carrier).ignoreIfNull().notExceedingLengthOf(REFERENCE_MAX_LENGTH);
        validator.reset().parameter(NOTE).value(note).ignoreIfNull().notExceedingLengthOf(NOTE_MAX_LENGTH);
        throwIfAny(errors);
        return new DispatchRequest(kind, fromCashierId, toCashierId, fromOfficeId, toOfficeId, bankGlAccountId, currencyCode, amount,
                reference, carrier, note);
    }

    private void side(final DataValidatorBuilder validator, final JsonElement element, final String name, final Long value,
            final boolean used, final CashTransferKind kind) {
        if (used) {
            validator.reset().parameter(name).value(value).notNull().longGreaterThanZero();
        } else if (this.fromApiJsonHelper.parameterExists(name, element)) {
            validator.reset().parameter(name).failWithCode("is.not.supported.for.this.kind", kind.getCode());
        }
    }

    public ReceiveRequest validateReceive(final String json) {
        final JsonElement element = parse(StringUtils.isBlank(json) ? "{}" : json, Set.of(RECEIVED_AMOUNT, NOTE, LOCALE));
        final BigDecimal receivedAmount = this.fromApiJsonHelper.parameterExists(RECEIVED_AMOUNT, element)
                ? this.fromApiJsonHelper.extractBigDecimalWithLocaleNamed(RECEIVED_AMOUNT, element)
                : null;
        final String note = StringUtils.trimToNull(this.fromApiJsonHelper.extractStringNamed(NOTE, element));

        final List<ApiParameterError> errors = new ArrayList<>();
        final DataValidatorBuilder validator = new DataValidatorBuilder(errors).resource(RESOURCE);
        validator.reset().parameter(RECEIVED_AMOUNT).value(receivedAmount).ignoreIfNull().zeroOrPositiveAmount();
        validator.reset().parameter(NOTE).value(note).ignoreIfNull().notExceedingLengthOf(NOTE_MAX_LENGTH);
        throwIfAny(errors);
        return new ReceiveRequest(receivedAmount, note);
    }

    /**
     * Taking cash back says why.
     *
     * @return the note, trimmed
     */
    public String validateCancel(final String json) {
        final JsonElement element = parse(StringUtils.isBlank(json) ? "{}" : json, Set.of(NOTE, LOCALE));
        final String note = StringUtils.trimToNull(this.fromApiJsonHelper.extractStringNamed(NOTE, element));
        final List<ApiParameterError> errors = new ArrayList<>();
        new DataValidatorBuilder(errors).resource(RESOURCE).parameter(NOTE).value(note).notBlank()
                .notExceedingLengthOf(NOTE_MAX_LENGTH);
        throwIfAny(errors);
        return note;
    }

    /** Cash that arrived short or over is received with a note saying what was found. */
    public static PlatformApiDataValidationException noteRequiredForDifference() {
        final List<ApiParameterError> errors = new ArrayList<>();
        new DataValidatorBuilder(errors).resource(RESOURCE).parameter(NOTE).failWithCode("is.required.when.the.amount.differs");
        return new PlatformApiDataValidationException("validation.msg.validation.errors.exist", "Validation errors exist.", errors);
    }

    /**
     * The whole set of a vault's limits: a currency left out has its limit removed, and an empty list removes them all.
     *
     * @param allowedCurrencies
     *            the currencies the organisation works in
     */
    public List<VaultLimitRequest> validateVaultLimits(final String json, final List<String> allowedCurrencies) {
        final JsonElement element = parse(json, Set.of(LIMITS, LOCALE));
        final List<ApiParameterError> errors = new ArrayList<>();
        final DataValidatorBuilder validator = new DataValidatorBuilder(errors).resource(VAULT_RESOURCE);
        final List<VaultLimitRequest> limits = new ArrayList<>();

        if (!this.fromApiJsonHelper.parameterExists(LIMITS, element) || !element.getAsJsonObject().get(LIMITS).isJsonArray()) {
            validator.reset().parameter(LIMITS).value(null).notNull();
            throwIfAny(errors);
        }
        final Locale locale = this.fromApiJsonHelper.extractLocaleParameter(element.getAsJsonObject());
        final JsonArray array = this.fromApiJsonHelper.extractJsonArrayNamed(LIMITS, element);
        final Set<String> seen = new HashSet<>();
        for (int i = 0; i < array.size(); i++) {
            if (!array.get(i).isJsonObject()) {
                validator.reset().parameter(LIMITS).parameterAtIndexArray(CURRENCY_CODE, i + 1).value(null).notNull();
                continue;
            }
            final JsonObject one = array.get(i).getAsJsonObject();
            for (final String name : one.keySet()) {
                if (!Set.of(CURRENCY_CODE, CASH_LIMIT).contains(name)) {
                    validator.reset().parameter(LIMITS).parameterAtIndexArray(name, i + 1).failWithCode("is.not.supported");
                }
            }
            final String currencyCode = StringUtils.trimToNull(this.fromApiJsonHelper.extractStringNamed(CURRENCY_CODE, one));
            final BigDecimal cashLimit = one.has(CASH_LIMIT) && !one.get(CASH_LIMIT).isJsonNull()
                    ? this.fromApiJsonHelper.extractBigDecimalNamed(CASH_LIMIT, one, locale)
                    : null;

            validator.reset().parameter(LIMITS).parameterAtIndexArray(CURRENCY_CODE, i + 1).value(currencyCode).notBlank();
            if (currencyCode != null) {
                if (!allowedCurrencies.contains(currencyCode)) {
                    validator.reset().parameter(LIMITS).parameterAtIndexArray(CURRENCY_CODE, i + 1).failWithCode("is.not.a.currency.in.use",
                            currencyCode);
                } else if (!seen.add(currencyCode)) {
                    validator.reset().parameter(LIMITS).parameterAtIndexArray(CURRENCY_CODE, i + 1).failWithCode("is.repeated",
                            currencyCode);
                }
            }
            // a row with no limit says nothing; leaving the currency out is how its limit is removed
            validator.reset().parameter(LIMITS).parameterAtIndexArray(CASH_LIMIT, i + 1).value(cashLimit).notNull().positiveAmount();
            limits.add(new VaultLimitRequest(currencyCode, cashLimit));
        }
        throwIfAny(errors);
        return limits;
    }

    private JsonElement parse(final String json, final Set<String> supported) {
        if (StringUtils.isBlank(json)) {
            throw new InvalidJsonException();
        }
        final Type typeOfMap = new TypeToken<Map<String, Object>>() {}.getType();
        this.fromApiJsonHelper.checkForUnsupportedParameters(typeOfMap, json, supported);
        return this.fromApiJsonHelper.parse(json);
    }

    private static void throwIfAny(final List<ApiParameterError> errors) {
        if (!errors.isEmpty()) {
            throw new PlatformApiDataValidationException("validation.msg.validation.errors.exist", "Validation errors exist.", errors);
        }
    }
}
