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

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.portfolio.loanaccount.api.LoanApiConstants;
import org.apache.fineract.portfolio.loanproduct.code.data.LoanProductCodeData;
import org.apache.fineract.portfolio.loanproduct.code.service.LoanProductCodeStore.LoanTerms;
import org.springframework.stereotype.Component;

/**
 * Applies a loan code to a loan application (BR comparison row 175). Runs right after the application is saved, in the
 * same transaction, so it compares the terms the loan really has (a term the request left out came from the product)
 * and a refusal rolls the whole application back.
 *
 * <ul>
 * <li>On submit, a {@code loanProductCodeId} must be an active code of the loan's product, and the loan's terms must be
 * the ones the code fixes.</li>
 * <li>On modify, a {@code loanProductCodeId} replaces the code (null removes it). Without one, a code the loan already
 * has must still fit the changed terms, so a code never describes a loan it no longer matches.</li>
 * </ul>
 */
@Component
@RequiredArgsConstructor
public class LoanProductCodeLoanRules {

    static final String PARAM = LoanApiConstants.loanProductCodeIdParameterName;

    private final LoanProductCodeStore store;

    public void applyOnSubmit(final Long loanId, final JsonCommand command) {
        if (loanId == null || !command.parameterExists(PARAM)) {
            return;
        }
        final Long codeId = command.longValueOfParameterNamed(PARAM);
        if (codeId == null) {
            return;
        }
        final LoanTerms terms = this.store.loanTerms(loanId).orElseThrow();
        name(terms, codeId, null);
    }

    public void applyOnModify(final Long loanId, final JsonCommand command) {
        if (loanId == null) {
            return;
        }
        final LoanTerms terms = this.store.loanTerms(loanId).orElseThrow();
        final Optional<LoanProductCodeData> current = this.store.findForLoan(loanId);
        if (command.parameterExists(PARAM)) {
            final Long codeId = command.longValueOfParameterNamed(PARAM);
            if (codeId == null) {
                this.store.setLoanCode(loanId, null);
            } else {
                name(terms, codeId, current.orElse(null));
            }
            return;
        }
        current.ifPresent(code -> {
            if (!code.productId().equals(terms.productId())) {
                throw refusal(PARAM, "validation.msg.loan.loanProductCodeId.not.a.code.of.the.product", "The loan's code " + code.code()
                        + " belongs to another product. Name a code of the new product, " + "or send loanProductCodeId null to remove it.",
                        code.id());
            }
            final List<ApiParameterError> errors = termErrors(terms, code);
            if (!errors.isEmpty()) {
                throw new PlatformApiDataValidationException(errors);
            }
        });
    }

    private void name(final LoanTerms terms, final Long codeId, final LoanProductCodeData current) {
        final LoanProductCodeData code = this.store.findOne(terms.productId(), codeId)
                .orElseThrow(() -> refusal(PARAM, "validation.msg.loan.loanProductCodeId.not.a.code.of.the.product",
                        "Loan code " + codeId + " is not a code of the loan's product.", codeId));
        // A code switched off takes no new loans; a loan that already has it may keep it.
        final boolean alreadyNamed = current != null && current.id().equals(code.id());
        if (!code.active() && !alreadyNamed) {
            throw refusal(PARAM, "validation.msg.loan.loanProductCodeId.inactive",
                    "Loan code " + code.code() + " is switched off and takes no new loans.", codeId);
        }
        final List<ApiParameterError> errors = termErrors(terms, code);
        if (!errors.isEmpty()) {
            throw new PlatformApiDataValidationException(errors);
        }
        this.store.setLoanCode(terms.loanId(), code.id());
    }

    /** Every term of the loan that the code fixes differently, keyed by the loan application's own parameter. */
    static List<ApiParameterError> termErrors(final LoanTerms terms, final LoanProductCodeData code) {
        final List<ApiParameterError> errors = new ArrayList<>();
        if (code.interestRatePerPeriod() != null
                && (terms.interestRatePerPeriod() == null || code.interestRatePerPeriod().compareTo(terms.interestRatePerPeriod()) != 0)) {
            errors.add(error(LoanApiConstants.interestRatePerPeriodParameterName, "not.the.code.rate",
                    "Loan code " + code.code() + " fixes the interest rate at "
                            + code.interestRatePerPeriod().stripTrailingZeros().toPlainString() + " per period; the loan has "
                            + plain(terms.interestRatePerPeriod()) + ".",
                    code.interestRatePerPeriod()));
        }
        if (code.numberOfRepayments() != null && !code.numberOfRepayments().equals(terms.numberOfRepayments())) {
            errors.add(error(LoanApiConstants.numberOfRepaymentsParameterName, "not.the.code.number.of.repayments",
                    "Loan code " + code.code() + " fixes the number of repayments at " + code.numberOfRepayments() + "; the loan has "
                            + terms.numberOfRepayments() + ".",
                    code.numberOfRepayments()));
        }
        final BigDecimal principal = terms.principal();
        if (principal != null && code.minPrincipal() != null && principal.compareTo(code.minPrincipal()) < 0) {
            errors.add(error(
                    LoanApiConstants.principalParamName, "below.the.code.minimum", "Loan code " + code.code()
                            + " takes a principal of at least " + plain(code.minPrincipal()) + "; the loan has " + plain(principal) + ".",
                    code.minPrincipal()));
        }
        if (principal != null && code.maxPrincipal() != null && principal.compareTo(code.maxPrincipal()) > 0) {
            errors.add(error(
                    LoanApiConstants.principalParamName, "above.the.code.maximum", "Loan code " + code.code()
                            + " takes a principal of at most " + plain(code.maxPrincipal()) + "; the loan has " + plain(principal) + ".",
                    code.maxPrincipal()));
        }
        return errors;
    }

    private static String plain(final BigDecimal value) {
        return value == null ? "none" : value.stripTrailingZeros().toPlainString();
    }

    private static ApiParameterError error(final String parameter, final String reason, final String message, final Object arg) {
        return ApiParameterError.parameterError("validation.msg.loan." + parameter + "." + reason, message, message, parameter, arg);
    }

    private static PlatformApiDataValidationException refusal(final String parameter, final String code, final String message,
            final Object arg) {
        return new PlatformApiDataValidationException(List.of(ApiParameterError.parameterError(code, message, message, parameter, arg)));
    }
}
