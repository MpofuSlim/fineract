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
package org.apache.fineract.portfolio.account.bulk.service;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.reflect.TypeToken;
import java.lang.reflect.Type;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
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
import org.apache.fineract.portfolio.account.PortfolioAccountType;
import org.springframework.stereotype.Component;

/**
 * What a bulk transfer accepts: one savings account, a date, a reference, and up to {@value #MAX_PAYMENTS} payments,
 * each to a savings or loan account. Dates and amounts are read with the request's dateFormat and locale, as
 * everywhere else in the API. Every problem with a request is reported together.
 */
@Component
@RequiredArgsConstructor
public class BulkTransferCommandValidator {

    public static final String FROM_ACCOUNT_ID = "fromAccountId";
    public static final String FROM_ACCOUNT_TYPE = "fromAccountType";
    public static final String TRANSFER_DATE = "transferDate";
    public static final String REFERENCE = "reference";
    public static final String DESCRIPTION = "description";
    public static final String TRANSFERS = "transfers";
    public static final String TO_ACCOUNT_TYPE = "toAccountType";
    public static final String TO_ACCOUNT_ID = "toAccountId";
    public static final String TRANSFER_AMOUNT = "transferAmount";
    public static final String TRANSFER_DESCRIPTION = "transferDescription";
    public static final String LOCALE = "locale";
    public static final String DATE_FORMAT = "dateFormat";

    /** The most payments one request may carry; a larger batch is split by whoever sends it. */
    public static final int MAX_PAYMENTS = 500;
    static final int REFERENCE_MAX_LENGTH = 50;
    static final int DESCRIPTION_MAX_LENGTH = 500;
    static final int TRANSFER_DESCRIPTION_MAX_LENGTH = 100;
    static final String RESOURCE = "bulk.transfer";

    private static final Set<String> SUPPORTED = Set.of(FROM_ACCOUNT_ID, FROM_ACCOUNT_TYPE, TRANSFER_DATE, REFERENCE, DESCRIPTION,
            TRANSFERS, LOCALE, DATE_FORMAT);
    private static final Set<String> SUPPORTED_IN_A_PAYMENT = Set.of(TO_ACCOUNT_TYPE, TO_ACCOUNT_ID, TRANSFER_AMOUNT,
            TRANSFER_DESCRIPTION);

    private final FromJsonHelper fromApiJsonHelper;

    /** One payment: its place in the request (from 1), the account it pays and how much. */
    public record Payment(int legNo, PortfolioAccountType toAccountType, Long toAccountId, BigDecimal amount, String description) {
    }

    public record BulkTransferRequest(Long fromAccountId, LocalDate transferDate, Locale locale, DateTimeFormatter formatter,
            String reference, String description, List<Payment> payments) {

        public BigDecimal total() {
            return this.payments.stream().map(Payment::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
        }
    }

    public BulkTransferRequest validate(final String json) {
        if (StringUtils.isBlank(json)) {
            throw new InvalidJsonException();
        }
        final Type typeOfMap = new TypeToken<Map<String, Object>>() {}.getType();
        this.fromApiJsonHelper.checkForUnsupportedParameters(typeOfMap, json, SUPPORTED);
        final JsonElement element = this.fromApiJsonHelper.parse(json);
        final JsonObject object = element.getAsJsonObject();

        final List<ApiParameterError> errors = new ArrayList<>();
        final DataValidatorBuilder validator = new DataValidatorBuilder(errors).resource(RESOURCE);

        final Long fromAccountId = this.fromApiJsonHelper.extractLongNamed(FROM_ACCOUNT_ID, element);
        validator.reset().parameter(FROM_ACCOUNT_ID).value(fromAccountId).notNull().longGreaterThanZero();
        final Integer fromAccountType = this.fromApiJsonHelper.extractIntegerSansLocaleNamed(FROM_ACCOUNT_TYPE, element);
        if (fromAccountType != null && !PortfolioAccountType.SAVINGS.getValue().equals(fromAccountType)) {
            validator.reset().parameter(FROM_ACCOUNT_TYPE).value(fromAccountType).failWithCode("must.be.a.savings.account");
        }
        final String reference = StringUtils.trimToNull(this.fromApiJsonHelper.extractStringNamed(REFERENCE, element));
        validator.reset().parameter(REFERENCE).value(reference).notBlank().notExceedingLengthOf(REFERENCE_MAX_LENGTH);
        final String description = StringUtils.trimToNull(this.fromApiJsonHelper.extractStringNamed(DESCRIPTION, element));
        validator.reset().parameter(DESCRIPTION).value(description).ignoreIfNull().notExceedingLengthOf(DESCRIPTION_MAX_LENGTH);

        // the date and the amounts are read in the request's format and locale, so those come first
        final String dateFormat = StringUtils.trimToNull(this.fromApiJsonHelper.extractStringNamed(DATE_FORMAT, element));
        final String localeCode = StringUtils.trimToNull(this.fromApiJsonHelper.extractStringNamed(LOCALE, element));
        validator.reset().parameter(DATE_FORMAT).value(dateFormat).notBlank();
        validator.reset().parameter(LOCALE).value(localeCode).notBlank();
        if (dateFormat == null || localeCode == null) {
            throwIfAny(errors);
        }
        final Locale locale = this.fromApiJsonHelper.extractLocaleParameter(object);
        final LocalDate transferDate = this.fromApiJsonHelper.extractLocalDateNamed(TRANSFER_DATE, element);
        validator.reset().parameter(TRANSFER_DATE).value(transferDate).notNull();

        final List<Payment> payments = payments(object, fromAccountId, locale, validator);
        throwIfAny(errors);
        return new BulkTransferRequest(fromAccountId, transferDate, locale, DateTimeFormatter.ofPattern(dateFormat).withLocale(locale),
                reference, description, payments);
    }

    private List<Payment> payments(final JsonObject object, final Long fromAccountId, final Locale locale,
            final DataValidatorBuilder validator) {
        if (!object.has(TRANSFERS) || !object.get(TRANSFERS).isJsonArray()) {
            validator.reset().parameter(TRANSFERS).value(null).notNull();
            return List.of();
        }
        final JsonArray array = object.getAsJsonArray(TRANSFERS);
        if (array.isEmpty()) {
            validator.reset().parameter(TRANSFERS).failWithCode("cannot.be.empty");
            return List.of();
        }
        if (array.size() > MAX_PAYMENTS) {
            validator.reset().parameter(TRANSFERS).failWithCode("has.more.than.the.maximum.of.payments", MAX_PAYMENTS, array.size());
            return List.of();
        }

        final List<Payment> payments = new ArrayList<>(array.size());
        final Set<String> accounts = new HashSet<>();
        for (int i = 0; i < array.size(); i++) {
            final int legNo = i + 1;
            if (!array.get(i).isJsonObject()) {
                validator.reset().parameter(TRANSFERS).parameterAtIndexArray(TO_ACCOUNT_ID, legNo).value(null).notNull();
                continue;
            }
            final JsonObject one = array.get(i).getAsJsonObject();
            for (final String name : one.keySet()) {
                if (!SUPPORTED_IN_A_PAYMENT.contains(name)) {
                    validator.reset().parameter(TRANSFERS).parameterAtIndexArray(name, legNo).failWithCode("is.not.supported", name, legNo);
                }
            }
            final Integer typeId = this.fromApiJsonHelper.extractIntegerSansLocaleNamed(TO_ACCOUNT_TYPE, one);
            final Long toAccountId = this.fromApiJsonHelper.extractLongNamed(TO_ACCOUNT_ID, one);
            final BigDecimal amount = this.fromApiJsonHelper.extractBigDecimalNamed(TRANSFER_AMOUNT, one, locale);
            final String paymentDescription = StringUtils.trimToNull(this.fromApiJsonHelper.extractStringNamed(TRANSFER_DESCRIPTION, one));

            validator.reset().parameter(TRANSFERS).parameterAtIndexArray(TO_ACCOUNT_TYPE, legNo).value(typeId).notNull();
            final PortfolioAccountType type = typeId == null ? null : PortfolioAccountType.fromInt(typeId);
            if (typeId != null && type != PortfolioAccountType.SAVINGS && type != PortfolioAccountType.LOAN) {
                validator.reset().parameter(TRANSFERS).parameterAtIndexArray(TO_ACCOUNT_TYPE, legNo)
                        .failWithCode("must.be.a.loan.or.savings.account", typeId, legNo);
            }
            validator.reset().parameter(TRANSFERS).parameterAtIndexArray(TO_ACCOUNT_ID, legNo).value(toAccountId).notNull()
                    .longGreaterThanZero();
            validator.reset().parameter(TRANSFERS).parameterAtIndexArray(TRANSFER_AMOUNT, legNo).value(amount).notNull().positiveAmount();
            validator.reset().parameter(TRANSFERS).parameterAtIndexArray(TRANSFER_DESCRIPTION, legNo).value(paymentDescription)
                    .ignoreIfNull().notExceedingLengthOf(TRANSFER_DESCRIPTION_MAX_LENGTH);

            if ((type == PortfolioAccountType.SAVINGS || type == PortfolioAccountType.LOAN) && toAccountId != null) {
                if (type == PortfolioAccountType.SAVINGS && toAccountId.equals(fromAccountId)) {
                    validator.reset().parameter(TRANSFERS).parameterAtIndexArray(TO_ACCOUNT_ID, legNo)
                            .failWithCode("cannot.be.the.paying.account", toAccountId, legNo);
                } else if (!accounts.add(type.getValue() + ":" + toAccountId)) {
                    // one payment per account: a list that names an account twice is more often a mistake than a wish
                    validator.reset().parameter(TRANSFERS).parameterAtIndexArray(TO_ACCOUNT_ID, legNo).failWithCode("is.repeated",
                            toAccountId, legNo);
                }
                if (amount != null && amount.signum() > 0) {
                    payments.add(new Payment(legNo, type, toAccountId, amount, paymentDescription));
                }
            }
        }
        return payments;
    }

    private static void throwIfAny(final List<ApiParameterError> errors) {
        if (!errors.isEmpty()) {
            throw new PlatformApiDataValidationException("validation.msg.validation.errors.exist", "Validation errors exist.", errors);
        }
    }
}
