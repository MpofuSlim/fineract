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
package org.apache.fineract.portfolio.loanproduct.code.service;

import com.google.gson.JsonElement;
import com.google.gson.reflect.TypeToken;
import java.lang.reflect.Type;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResultBuilder;
import org.apache.fineract.infrastructure.core.data.DataValidatorBuilder;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.exception.InvalidJsonException;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.portfolio.loanproduct.code.data.LoanProductCodeData;
import org.apache.fineract.portfolio.loanproduct.code.exception.LoanProductCodeNotFoundException;
import org.apache.fineract.portfolio.loanproduct.code.service.LoanProductCodeStore.ProductRanges;
import org.apache.fineract.portfolio.loanproduct.exception.LoanProductNotFoundException;
import org.springframework.stereotype.Service;

/**
 * Creates, changes and deletes the loan codes of a product (row 175). A code fixes some of a product's terms (a rate
 * per period, a number of repayments, a principal range), each inside the product's own range. A code that loans name
 * cannot be deleted, only switched off ({@code active: false}); a switched-off code takes no new loans.
 */
@Service
@RequiredArgsConstructor
public class LoanProductCodeWriteService {

    static final String CODE = "code";
    static final String NAME = "name";
    static final String RATE = "interestRatePerPeriod";
    static final String REPAYMENTS = "numberOfRepayments";
    static final String MIN_PRINCIPAL = "minPrincipal";
    static final String MAX_PRINCIPAL = "maxPrincipal";
    static final String ACTIVE = "active";
    private static final Set<String> SUPPORTED = Set.of(CODE, NAME, RATE, REPAYMENTS, MIN_PRINCIPAL, MAX_PRINCIPAL, ACTIVE, "locale");
    private static final Pattern CODE_PATTERN = Pattern.compile("[A-Za-z0-9_-]{1,20}");
    private static final String RESOURCE = "loanproduct.code";

    private final LoanProductCodeStore store;
    private final FromJsonHelper fromJsonHelper;

    /** What a request asks for, after parsing: a term the request did not name stays as it was. */
    record Terms(String code, String name, BigDecimal rate, Integer repayments, BigDecimal minPrincipal, BigDecimal maxPrincipal,
            boolean active) {
    }

    public CommandProcessingResult create(final Long productId, final JsonCommand command) {
        final ProductRanges ranges = this.store.productRanges(productId).orElseThrow(() -> new LoanProductNotFoundException(productId));
        final JsonElement element = parse(command.json());
        final Terms terms = read(element, new Terms(null, null, null, null, null, null, true));
        validate(productId, null, terms, ranges);
        final Long codeId = this.store.insert(productId, terms.code(), terms.name(), terms.rate(), terms.repayments(), terms.minPrincipal(),
                terms.maxPrincipal(), terms.active());
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(codeId).withSubEntityId(productId)
                .build();
    }

    public CommandProcessingResult update(final Long productId, final Long codeId, final JsonCommand command) {
        final ProductRanges ranges = this.store.productRanges(productId).orElseThrow(() -> new LoanProductNotFoundException(productId));
        final LoanProductCodeData current = this.store.findOne(productId, codeId)
                .orElseThrow(() -> new LoanProductCodeNotFoundException(productId, codeId));
        final JsonElement element = parse(command.json());
        final Terms before = new Terms(current.code(), current.name(), current.interestRatePerPeriod(), current.numberOfRepayments(),
                current.minPrincipal(), current.maxPrincipal(), current.active());
        final Terms after = read(element, before);
        if (current.loanCount() > 0 && !sameTerms(before, after)) {
            // Loans were made on these terms; changing them would make the code describe loans it no longer matches.
            throw new GeneralPlatformDomainRuleException("error.msg.loanproduct.code.terms.in.use",
                    "Loan code " + current.code() + " is named by " + current.loanCount() + " loan(s); its terms cannot change. "
                            + "Switch it off and create a new code.",
                    codeId, current.loanCount());
        }
        validate(productId, codeId, after, ranges);
        this.store.update(codeId, after.code(), after.name(), after.rate(), after.repayments(), after.minPrincipal(), after.maxPrincipal(),
                after.active());
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(codeId).withSubEntityId(productId)
                .with(changes(before, after)).build();
    }

    public CommandProcessingResult delete(final Long productId, final Long codeId, final JsonCommand command) {
        final LoanProductCodeData current = this.store.findOne(productId, codeId)
                .orElseThrow(() -> new LoanProductCodeNotFoundException(productId, codeId));
        if (current.loanCount() > 0) {
            throw new GeneralPlatformDomainRuleException("error.msg.loanproduct.code.in.use", "Loan code " + current.code()
                    + " is named by " + current.loanCount() + " loan(s) and cannot be deleted. " + "Switch it off instead.", codeId,
                    current.loanCount());
        }
        this.store.delete(codeId);
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(codeId).withSubEntityId(productId)
                .build();
    }

    private JsonElement parse(final String json) {
        if (json == null || json.isBlank()) {
            throw new InvalidJsonException();
        }
        final Type typeOfMap = new TypeToken<Map<String, Object>>() {}.getType();
        this.fromJsonHelper.checkForUnsupportedParameters(typeOfMap, json, SUPPORTED);
        return this.fromJsonHelper.parse(json);
    }

    /** The request laid over the current terms: a parameter that is present replaces the term, null included. */
    private Terms read(final JsonElement element, final Terms current) {
        final String code = has(element, CODE) ? trim(this.fromJsonHelper.extractStringNamed(CODE, element)) : current.code();
        final String name = has(element, NAME) ? trim(this.fromJsonHelper.extractStringNamed(NAME, element)) : current.name();
        final BigDecimal rate = has(element, RATE) ? this.fromJsonHelper.extractBigDecimalWithLocaleNamed(RATE, element) : current.rate();
        final Integer repayments = has(element, REPAYMENTS) ? this.fromJsonHelper.extractIntegerWithLocaleNamed(REPAYMENTS, element)
                : current.repayments();
        final BigDecimal minPrincipal = has(element, MIN_PRINCIPAL)
                ? this.fromJsonHelper.extractBigDecimalWithLocaleNamed(MIN_PRINCIPAL, element)
                : current.minPrincipal();
        final BigDecimal maxPrincipal = has(element, MAX_PRINCIPAL)
                ? this.fromJsonHelper.extractBigDecimalWithLocaleNamed(MAX_PRINCIPAL, element)
                : current.maxPrincipal();
        final Boolean active = has(element, ACTIVE) ? this.fromJsonHelper.extractBooleanNamed(ACTIVE, element) : null;
        return new Terms(code, name, rate, repayments, minPrincipal, maxPrincipal, active == null ? current.active() : active);
    }

    void validate(final Long productId, final Long codeId, final Terms terms, final ProductRanges ranges) {
        final List<ApiParameterError> errors = new ArrayList<>();
        final DataValidatorBuilder v = new DataValidatorBuilder(errors).resource(RESOURCE);
        v.reset().parameter(CODE).value(terms.code()).notBlank();
        if (terms.code() != null && !terms.code().isBlank() && !CODE_PATTERN.matcher(terms.code()).matches()) {
            errors.add(fail(CODE, "invalid", "A code is 1 to 20 letters, digits, - or _.", terms.code()));
        }
        v.reset().parameter(NAME).value(terms.name()).notBlank().notExceedingLengthOf(100);
        if (terms.rate() != null) {
            v.reset().parameter(RATE).value(terms.rate()).zeroOrPositiveAmount();
            outside(errors, RATE, terms.rate(), ranges.minInterestRate(), ranges.maxInterestRate());
        }
        if (terms.repayments() != null) {
            v.reset().parameter(REPAYMENTS).value(terms.repayments()).integerGreaterThanZero();
            outside(errors, REPAYMENTS, BigDecimal.valueOf(terms.repayments()), toDecimal(ranges.minRepayments()),
                    toDecimal(ranges.maxRepayments()));
        }
        if (terms.minPrincipal() != null) {
            v.reset().parameter(MIN_PRINCIPAL).value(terms.minPrincipal()).positiveAmount();
            outside(errors, MIN_PRINCIPAL, terms.minPrincipal(), ranges.minPrincipal(), ranges.maxPrincipal());
        }
        if (terms.maxPrincipal() != null) {
            v.reset().parameter(MAX_PRINCIPAL).value(terms.maxPrincipal()).positiveAmount();
            outside(errors, MAX_PRINCIPAL, terms.maxPrincipal(), ranges.minPrincipal(), ranges.maxPrincipal());
        }
        if (terms.minPrincipal() != null && terms.maxPrincipal() != null && terms.minPrincipal().compareTo(terms.maxPrincipal()) > 0) {
            errors.add(fail(MIN_PRINCIPAL, "greater.than.maxPrincipal", "minPrincipal cannot be more than maxPrincipal.",
                    terms.minPrincipal()));
        }
        if (errors.isEmpty() && this.store.codeTaken(productId, terms.code(), codeId)) {
            errors.add(fail(CODE, "already.used.on.the.product", "The product already has a code " + terms.code() + ".", terms.code()));
        }
        if (!errors.isEmpty()) {
            throw new PlatformApiDataValidationException(errors);
        }
    }

    /** A term outside the product's own range is refused: a code narrows the product, it never widens it. */
    private static void outside(final List<ApiParameterError> errors, final String parameter, final BigDecimal value, final BigDecimal min,
            final BigDecimal max) {
        if ((min != null && value.compareTo(min) < 0) || (max != null && value.compareTo(max) > 0)) {
            errors.add(fail(parameter, "outside.the.product.range",
                    parameter + " " + value.stripTrailingZeros().toPlainString() + " is outside the product's range ("
                            + (min == null ? "no minimum" : min.stripTrailingZeros().toPlainString()) + " to "
                            + (max == null ? "no maximum" : max.stripTrailingZeros().toPlainString()) + ").",
                    value));
        }
    }

    /**
     * A refusal with a message a person can read, keyed
     * validation.msg.loanproduct.code.&lt;parameter&gt;.&lt;reason&gt;.
     */
    private static ApiParameterError fail(final String parameter, final String reason, final String message, final Object value) {
        return ApiParameterError.parameterError("validation.msg." + RESOURCE + "." + parameter + "." + reason, message, message, parameter,
                value);
    }

    private static boolean sameTerms(final Terms a, final Terms b) {
        return same(a.rate(), b.rate()) && Objects.equals(a.repayments(), b.repayments()) && same(a.minPrincipal(), b.minPrincipal())
                && same(a.maxPrincipal(), b.maxPrincipal());
    }

    private static Map<String, Object> changes(final Terms before, final Terms after) {
        final Map<String, Object> changes = new LinkedHashMap<>();
        if (!Objects.equals(before.code(), after.code())) {
            changes.put(CODE, after.code());
        }
        if (!Objects.equals(before.name(), after.name())) {
            changes.put(NAME, after.name());
        }
        if (!same(before.rate(), after.rate())) {
            changes.put(RATE, after.rate());
        }
        if (!Objects.equals(before.repayments(), after.repayments())) {
            changes.put(REPAYMENTS, after.repayments());
        }
        if (!same(before.minPrincipal(), after.minPrincipal())) {
            changes.put(MIN_PRINCIPAL, after.minPrincipal());
        }
        if (!same(before.maxPrincipal(), after.maxPrincipal())) {
            changes.put(MAX_PRINCIPAL, after.maxPrincipal());
        }
        if (before.active() != after.active()) {
            changes.put(ACTIVE, after.active());
        }
        return changes;
    }

    private static boolean same(final BigDecimal a, final BigDecimal b) {
        return a == null ? b == null : b != null && a.compareTo(b) == 0;
    }

    private static boolean has(final JsonElement element, final String name) {
        return element.isJsonObject() && element.getAsJsonObject().has(name);
    }

    private static String trim(final String value) {
        return value == null ? null : value.trim();
    }

    private static BigDecimal toDecimal(final Integer value) {
        return value == null ? null : BigDecimal.valueOf(value);
    }
}
