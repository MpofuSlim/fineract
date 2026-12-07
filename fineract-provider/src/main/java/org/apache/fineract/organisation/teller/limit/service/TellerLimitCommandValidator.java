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
import org.apache.fineract.organisation.teller.limit.TellerLimitApprovalCommandType;
import org.apache.fineract.organisation.teller.limit.TellerLimitTransactionType;
import org.springframework.stereotype.Component;

/**
 * What the limit commands accept. Amounts are read with the request's locale, as everywhere else in the API.
 */
@Component
@RequiredArgsConstructor
public class TellerLimitCommandValidator {

    public static final String LIMITS = "limits";
    public static final String CURRENCY_CODE = "currencyCode";
    public static final String CASH_LIMIT = "cashLimit";
    public static final String TRANSACTION_LIMIT = "transactionLimit";
    public static final String TRANSACTION_TYPE = "transactionType";
    public static final String ACCOUNT_ID = "accountId";
    public static final String AMOUNT = "amount";
    public static final String NOTE = "note";
    public static final String LOCALE = "locale";
    static final int NOTE_MAX_LENGTH = 500;
    static final String RESOURCE = "teller.limit";

    private final FromJsonHelper fromApiJsonHelper;

    /** One currency's limits as asked for; either limit may be null, never both. */
    public record LimitRequest(String currencyCode, BigDecimal cashLimit, BigDecimal transactionLimit) {
    }

    /** A request for approval: what is to be posted, on which account, for how much, and why. */
    public record ApprovalRequest(TellerLimitTransactionType type, Long accountId, BigDecimal amount, String note) {
    }

    /**
     * The whole set of a till's limits: a currency left out has its limits removed, and an empty list removes them all.
     *
     * @param allowedCurrencies
     *            the currencies the organisation works in
     */
    public List<LimitRequest> validateLimits(final String json, final List<String> allowedCurrencies) {
        final JsonElement element = parse(json, Set.of(LIMITS, LOCALE));
        final List<ApiParameterError> errors = new ArrayList<>();
        final DataValidatorBuilder validator = new DataValidatorBuilder(errors).resource(RESOURCE);

        final List<LimitRequest> limits = new ArrayList<>();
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
                if (!Set.of(CURRENCY_CODE, CASH_LIMIT, TRANSACTION_LIMIT).contains(name)) {
                    validator.reset().parameter(LIMITS).parameterAtIndexArray(name, i + 1).failWithCode("is.not.supported");
                }
            }
            final String currencyCode = StringUtils.trimToNull(this.fromApiJsonHelper.extractStringNamed(CURRENCY_CODE, one));
            final BigDecimal cashLimit = amount(CASH_LIMIT, one, locale);
            final BigDecimal transactionLimit = amount(TRANSACTION_LIMIT, one, locale);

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
            if (cashLimit == null && transactionLimit == null) {
                // a row with neither limit says nothing; leaving the currency out is how its limits are removed
                validator.reset().parameter(LIMITS).parameterAtIndexArray(CASH_LIMIT, i + 1)
                        .failWithCode("or.transactionLimit.is.required");
            }
            validator.reset().parameter(LIMITS).parameterAtIndexArray(CASH_LIMIT, i + 1).value(cashLimit).ignoreIfNull().positiveAmount();
            validator.reset().parameter(LIMITS).parameterAtIndexArray(TRANSACTION_LIMIT, i + 1).value(transactionLimit).ignoreIfNull()
                    .positiveAmount();
            limits.add(new LimitRequest(currencyCode, cashLimit, transactionLimit));
        }
        throwIfAny(errors);
        return limits;
    }

    public ApprovalRequest validateRequest(final String json) {
        final JsonElement element = parse(json, Set.of(TRANSACTION_TYPE, ACCOUNT_ID, AMOUNT, NOTE, LOCALE));
        final String typeCode = StringUtils.trimToNull(this.fromApiJsonHelper.extractStringNamed(TRANSACTION_TYPE, element));
        final Long accountId = this.fromApiJsonHelper.extractLongNamed(ACCOUNT_ID, element);
        final BigDecimal amount = this.fromApiJsonHelper.extractBigDecimalWithLocaleNamed(AMOUNT, element);
        final String note = StringUtils.trimToNull(this.fromApiJsonHelper.extractStringNamed(NOTE, element));

        final List<ApiParameterError> errors = new ArrayList<>();
        final DataValidatorBuilder validator = new DataValidatorBuilder(errors).resource(RESOURCE + ".approval");
        validator.reset().parameter(TRANSACTION_TYPE).value(typeCode).notBlank()
                .isOneOfTheseStringValues(TellerLimitTransactionType.codes());
        validator.reset().parameter(ACCOUNT_ID).value(accountId).notNull().longGreaterThanZero();
        validator.reset().parameter(AMOUNT).value(amount).notNull().positiveAmount();
        validator.reset().parameter(NOTE).value(note).notBlank().notExceedingLengthOf(NOTE_MAX_LENGTH);
        throwIfAny(errors);
        return new ApprovalRequest(TellerLimitTransactionType.fromCode(typeCode), accountId, amount, note);
    }

    /**
     * A decision carries one thing: why. Optional when approving, required when rejecting, because the cashier is owed
     * the reason a customer is kept waiting.
     *
     * @return the note, trimmed, or null when there is none
     */
    public String validateDecision(final TellerLimitApprovalCommandType type, final String json) {
        final JsonElement element = parse(StringUtils.isBlank(json) ? "{}" : json, Set.of(NOTE));
        final String note = StringUtils.trimToNull(this.fromApiJsonHelper.extractStringNamed(NOTE, element));

        final List<ApiParameterError> errors = new ArrayList<>();
        final DataValidatorBuilder validator = new DataValidatorBuilder(errors).resource(RESOURCE + ".approval");
        if (type == TellerLimitApprovalCommandType.REJECT) {
            validator.reset().parameter(NOTE).value(note).notBlank();
        }
        validator.reset().parameter(NOTE).value(note).ignoreIfNull().notExceedingLengthOf(NOTE_MAX_LENGTH);
        throwIfAny(errors);
        return note;
    }

    /** An account id that names no account of the kind the transaction is on. */
    public static PlatformApiDataValidationException accountNotFound(final Long accountId) {
        final List<ApiParameterError> errors = new ArrayList<>();
        new DataValidatorBuilder(errors).resource(RESOURCE + ".approval").parameter(ACCOUNT_ID).failWithCode("does.not.exist", accountId);
        return new PlatformApiDataValidationException("validation.msg.validation.errors.exist", "Validation errors exist.", errors);
    }

    private BigDecimal amount(final String name, final JsonObject object, final Locale locale) {
        if (!object.has(name) || object.get(name).isJsonNull()) {
            return null;
        }
        return this.fromApiJsonHelper.extractBigDecimalNamed(name, object, locale);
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
