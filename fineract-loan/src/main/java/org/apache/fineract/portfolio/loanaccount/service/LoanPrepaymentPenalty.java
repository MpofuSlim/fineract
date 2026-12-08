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
package org.apache.fineract.portfolio.loanaccount.service;

import com.google.gson.JsonObject;
import java.math.BigDecimal;
import java.math.MathContext;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.organisation.monetary.domain.MonetaryCurrency;
import org.apache.fineract.organisation.monetary.domain.Money;
import org.apache.fineract.portfolio.loanaccount.api.LoanApiConstants;
import org.apache.fineract.portfolio.loanaccount.domain.Loan;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepositoryWrapper;
import org.apache.fineract.portfolio.loanproduct.domain.LoanProduct;
import org.springframework.stereotype.Component;

/**
 * The prepayment penalty a loan product charges when a loan is foreclosed early (BR comparison row 202).
 *
 * <p>
 * It applies when the product names a penalty charge and a percentage, the loan is active and disbursed, the
 * foreclosure date is before the loan's maturity, and, when the product sets a window, the foreclosure date is no more
 * than that many days after disbursement. The amount is the percentage of the principal outstanding at the foreclosure
 * date (the same principal the foreclosure preview shows), rounded to the loan's currency.
 *
 * <p>
 * The penalty is added to the loan as the product's charge, due on the foreclosure date, inside the foreclosure
 * command's transaction, so the foreclosure collects it and a refused foreclosure leaves no charge behind.
 */
@Component
@RequiredArgsConstructor
public class LoanPrepaymentPenalty {

    private static final String DATE_FORMAT = "yyyy-MM-dd";
    private static final String LOCALE = "en";
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    private final LoanRepositoryWrapper loanRepository;
    private final LoanBalanceService loanBalanceService;
    private final LoanChargeWritePlatformService loanChargeWritePlatformService;

    /**
     * The unrounded penalty for a foreclosure on {@code foreclosedOn}, or null when none applies.
     */
    public static BigDecimal amount(final LoanProduct product, final LocalDate disbursedOn, final LocalDate maturesOn,
            final BigDecimal principalOutstanding, final LocalDate foreclosedOn) {
        if (product == null || product.getPrepaymentPenaltyChargeId() == null || product.getPrepaymentPenaltyPercentage() == null
                || disbursedOn == null || foreclosedOn == null || principalOutstanding == null || principalOutstanding.signum() <= 0) {
            return null;
        }
        if (maturesOn != null && !DateUtils.isBefore(foreclosedOn, maturesOn)) {
            return null;
        }
        final Integer withinDays = product.getPrepaymentPenaltyWithinDays();
        if (withinDays != null && DateUtils.isAfter(foreclosedOn, disbursedOn.plusDays(withinDays))) {
            return null;
        }
        return principalOutstanding.multiply(product.getPrepaymentPenaltyPercentage(), MathContext.DECIMAL64).divide(HUNDRED,
                MathContext.DECIMAL64);
    }

    /**
     * The penalty a foreclosure of this loan on {@code foreclosedOn} would charge, rounded to the loan's currency, or
     * zero when none applies.
     */
    public static Money forForeclosure(final Loan loan, final Money principalOutstanding, final LocalDate foreclosedOn) {
        final MonetaryCurrency currency = loan.getCurrency();
        if (!loan.isOpen()) {
            return Money.zero(currency);
        }
        final BigDecimal raw = amount(loan.getLoanProduct(), loan.getDisbursementDate(), loan.getMaturityDate(),
                principalOutstanding == null ? null : principalOutstanding.getAmount(), foreclosedOn);
        return raw == null ? Money.zero(currency) : Money.of(currency, raw);
    }

    /**
     * Adds the penalty to the loan before it is foreclosed. Called by the foreclosure command handler, inside the
     * command's transaction.
     *
     * @return the penalty added, or null when none applies
     */
    public BigDecimal chargeBeforeForeclosure(final Long loanId, final JsonCommand command) {
        if (loanId == null || !command.parameterExists(LoanApiConstants.transactionDateParamName)) {
            return null; // the foreclosure refuses the command itself
        }
        final LocalDate foreclosedOn = command.localDateValueOfParameterNamed(LoanApiConstants.transactionDateParamName);
        final Loan loan = this.loanRepository.findOneWithNotFoundDetection(loanId, true);
        final LoanProduct product = loan.getLoanProduct();
        if (foreclosedOn == null || product == null || product.getPrepaymentPenaltyChargeId() == null || !loan.isOpen()) {
            return null;
        }
        if (foreclosureWillBeRefused(loan, foreclosedOn)) {
            return null; // the foreclosure refuses it in its own words, and no charge is added first
        }
        final Money principal = this.loanBalanceService.fetchLoanForeclosureDetail(loan, foreclosedOn)
                .getPrincipalOutstanding(loan.getCurrency());
        final Money penalty = forForeclosure(loan, principal, foreclosedOn);
        if (!penalty.isGreaterThanZero()) {
            return null;
        }
        final JsonObject charge = new JsonObject();
        charge.addProperty("chargeId", product.getPrepaymentPenaltyChargeId());
        charge.addProperty("amount", penalty.getAmount().toPlainString());
        charge.addProperty("dueDate", foreclosedOn.format(DateTimeFormatter.ofPattern(DATE_FORMAT)));
        charge.addProperty("dateFormat", DATE_FORMAT);
        charge.addProperty("locale", LOCALE);
        this.loanChargeWritePlatformService.addLoanCharge(loanId, JsonCommand.fromExistingCommand(command, charge));
        return penalty.getAmount();
    }

    /**
     * The checks the foreclosure itself makes first (LoanForeclosureValidator). A foreclosure they refuse gets no
     * penalty added, so the caller sees the foreclosure's refusal rather than one from adding a charge.
     */
    static boolean foreclosureWillBeRefused(final Loan loan, final LocalDate foreclosedOn) {
        return loan.isInterestBearingAndInterestRecalculationEnabled() || DateUtils.isDateInTheFuture(foreclosedOn)
                || DateUtils.isBefore(foreclosedOn, loan.getLastUserTransactionDate());
    }
}
