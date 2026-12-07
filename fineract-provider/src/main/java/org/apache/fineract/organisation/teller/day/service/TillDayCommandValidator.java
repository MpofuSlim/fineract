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
package org.apache.fineract.organisation.teller.day.service;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.reflect.TypeToken;
import java.lang.reflect.Type;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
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
import org.apache.fineract.organisation.teller.day.TillDayCommandType;
import org.springframework.stereotype.Component;

/**
 * What the till day commands accept. Amounts are read with the request's locale, as everywhere else in the API.
 */
@Component
@RequiredArgsConstructor
public class TillDayCommandValidator {

    public static final String CASHIER_ID = "cashierId";
    public static final String DECLARED = "declared";
    public static final String CURRENCY_CODE = "currencyCode";
    public static final String AMOUNT = "amount";
    public static final String NOTE = "note";
    public static final String LOCALE = "locale";

    static final int NOTE_MAX_LENGTH = 500;
    static final String RESOURCE = "till.day";

    private final FromJsonHelper fromApiJsonHelper;

    /** Which till allocation's day to open, and anything the cashier has to say. */
    public record OpenRequest(Long cashierId, String note) {
    }

    /** What the cashier counted, by currency in the order given, and anything they have to say. */
    public record CloseRequest(Map<String, BigDecimal> declared, String note) {
    }

    public OpenRequest validateOpen(final String json) {
        final JsonElement element = parse(json, Set.of(CASHIER_ID, NOTE, LOCALE));
        final Long cashierId = this.fromApiJsonHelper.extractLongNamed(CASHIER_ID, element);
        final String note = StringUtils.trimToNull(this.fromApiJsonHelper.extractStringNamed(NOTE, element));

        final List<ApiParameterError> errors = new ArrayList<>();
        final DataValidatorBuilder validator = new DataValidatorBuilder(errors).resource(RESOURCE);
        validator.reset().parameter(CASHIER_ID).value(cashierId).notNull().longGreaterThanZero();
        validator.reset().parameter(NOTE).value(note).ignoreIfNull().notExceedingLengthOf(NOTE_MAX_LENGTH);
        throwIfAny(errors);
        return new OpenRequest(cashierId, note);
    }

    /**
     * The count: one entry per currency, each naming a currency the organisation works in once and an amount of zero or
     * more.
     *
     * @param allowedCurrencies
     *            the currencies the organisation works in
     */
    public CloseRequest validateClose(final String json, final List<String> allowedCurrencies) {
        final JsonElement element = parse(json, Set.of(DECLARED, NOTE, LOCALE));
        final String note = StringUtils.trimToNull(this.fromApiJsonHelper.extractStringNamed(NOTE, element));
        final List<ApiParameterError> errors = new ArrayList<>();
        final DataValidatorBuilder validator = new DataValidatorBuilder(errors).resource(RESOURCE);
        final Map<String, BigDecimal> declared = new LinkedHashMap<>();

        if (!this.fromApiJsonHelper.parameterExists(DECLARED, element) || !element.getAsJsonObject().get(DECLARED).isJsonArray()) {
            validator.reset().parameter(DECLARED).value(null).notNull();
            throwIfAny(errors);
        }
        final Locale locale = this.fromApiJsonHelper.extractLocaleParameter(element.getAsJsonObject());
        final JsonArray array = this.fromApiJsonHelper.extractJsonArrayNamed(DECLARED, element);
        for (int i = 0; i < array.size(); i++) {
            if (!array.get(i).isJsonObject()) {
                validator.reset().parameter(DECLARED).parameterAtIndexArray(CURRENCY_CODE, i + 1).value(null).notNull();
                continue;
            }
            final JsonObject one = array.get(i).getAsJsonObject();
            for (final String name : one.keySet()) {
                if (!Set.of(CURRENCY_CODE, AMOUNT).contains(name)) {
                    validator.reset().parameter(DECLARED).parameterAtIndexArray(name, i + 1).failWithCode("is.not.supported", name);
                }
            }
            final String currencyCode = StringUtils.trimToNull(this.fromApiJsonHelper.extractStringNamed(CURRENCY_CODE, one));
            final BigDecimal amount = one.has(AMOUNT) && !one.get(AMOUNT).isJsonNull()
                    ? this.fromApiJsonHelper.extractBigDecimalNamed(AMOUNT, one, locale)
                    : null;

            validator.reset().parameter(DECLARED).parameterAtIndexArray(CURRENCY_CODE, i + 1).value(currencyCode).notBlank();
            if (currencyCode != null) {
                if (!allowedCurrencies.contains(currencyCode)) {
                    validator.reset().parameter(DECLARED).parameterAtIndexArray(CURRENCY_CODE, i + 1)
                            .failWithCode("is.not.a.currency.in.use", currencyCode);
                } else if (declared.containsKey(currencyCode)) {
                    validator.reset().parameter(DECLARED).parameterAtIndexArray(CURRENCY_CODE, i + 1).failWithCode("is.repeated",
                            currencyCode);
                }
            }
            validator.reset().parameter(DECLARED).parameterAtIndexArray(AMOUNT, i + 1).value(amount).notNull().zeroOrPositiveAmount();
            if (currencyCode != null && amount != null) {
                declared.put(currencyCode, amount);
            }
        }
        validator.reset().parameter(NOTE).value(note).ignoreIfNull().notExceedingLengthOf(NOTE_MAX_LENGTH);
        throwIfAny(errors);
        return new CloseRequest(declared, note);
    }

    /**
     * A decision on a difference carries one thing: why. Optional when authorising, required when sending the count
     * back, because the cashier is owed the reason they are counting again.
     *
     * @return the note, trimmed, or null when there is none
     */
    public String validateDecision(final TillDayCommandType type, final String json) {
        final JsonElement element = parse(StringUtils.isBlank(json) ? "{}" : json, Set.of(NOTE, LOCALE));
        final String note = StringUtils.trimToNull(this.fromApiJsonHelper.extractStringNamed(NOTE, element));
        final List<ApiParameterError> errors = new ArrayList<>();
        final DataValidatorBuilder validator = new DataValidatorBuilder(errors).resource(RESOURCE);
        if (type == TillDayCommandType.REJECT) {
            validator.reset().parameter(NOTE).value(note).notBlank();
        }
        validator.reset().parameter(NOTE).value(note).ignoreIfNull().notExceedingLengthOf(NOTE_MAX_LENGTH);
        throwIfAny(errors);
        return note;
    }

    /** A currency the till holds cash in was left out of the count. */
    public static PlatformApiDataValidationException currencyNotCounted(final String currencyCode) {
        final List<ApiParameterError> errors = new ArrayList<>();
        new DataValidatorBuilder(errors).resource(RESOURCE).parameter(DECLARED).failWithCode("is.missing.a.currency.the.till.holds",
                currencyCode);
        return new PlatformApiDataValidationException("validation.msg.validation.errors.exist", "Validation errors exist.", errors);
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
