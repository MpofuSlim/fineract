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
package org.apache.fineract.portfolio.loanproduct.service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.infrastructure.core.data.DataValidatorBuilder;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.portfolio.charge.domain.Charge;
import org.apache.fineract.portfolio.charge.domain.ChargeCalculationType;
import org.apache.fineract.portfolio.charge.domain.ChargeRepositoryWrapper;
import org.apache.fineract.portfolio.charge.domain.ChargeTimeType;
import org.apache.fineract.portfolio.loanproduct.LoanProductConstants;
import org.apache.fineract.portfolio.loanproduct.domain.LoanProduct;
import org.springframework.stereotype.Component;

/**
 * A loan product's prepayment penalty (BR comparison row 202): the penalty charge, the percentage of the principal
 * outstanding it is charged at, and optionally how many days after disbursement it applies. Set on create and update,
 * and checked against the product as it will be saved.
 */
@Component
@RequiredArgsConstructor
public class LoanProductPrepaymentPenalty {

    private final ChargeRepositoryWrapper chargeRepository;

    /**
     * Sets the penalty values the command sends, then checks the product's penalty as a whole.
     *
     * @return the values that changed
     */
    public Map<String, Object> apply(final LoanProduct product, final JsonCommand command) {
        final Map<String, Object> changes = new LinkedHashMap<>();
        final String chargeParam = LoanProductConstants.PREPAYMENT_PENALTY_CHARGE_ID;
        if (command.parameterExists(chargeParam)
                && command.isChangeInLongParameterNamed(chargeParam, product.getPrepaymentPenaltyChargeId())) {
            final Long newValue = command.longValueOfParameterNamed(chargeParam);
            product.setPrepaymentPenaltyChargeId(newValue);
            changes.put(chargeParam, newValue);
        }
        final String percentageParam = LoanProductConstants.PREPAYMENT_PENALTY_PERCENTAGE;
        if (command.parameterExists(percentageParam)
                && command.isChangeInBigDecimalParameterNamed(percentageParam, product.getPrepaymentPenaltyPercentage())) {
            final BigDecimal newValue = command.bigDecimalValueOfParameterNamed(percentageParam);
            product.setPrepaymentPenaltyPercentage(newValue);
            changes.put(percentageParam, newValue);
        }
        final String daysParam = LoanProductConstants.PREPAYMENT_PENALTY_WITHIN_DAYS;
        if (command.parameterExists(daysParam)
                && command.isChangeInIntegerParameterNamed(daysParam, product.getPrepaymentPenaltyWithinDays())) {
            final Integer newValue = command.integerValueOfParameterNamed(daysParam);
            product.setPrepaymentPenaltyWithinDays(newValue);
            changes.put(daysParam, newValue);
        }
        validate(product);
        return changes;
    }

    private void validate(final LoanProduct product) {
        final List<ApiParameterError> errors = new ArrayList<>();
        final DataValidatorBuilder validator = new DataValidatorBuilder(errors).resource("loanproduct");
        final Long chargeId = product.getPrepaymentPenaltyChargeId();
        final BigDecimal percentage = product.getPrepaymentPenaltyPercentage();
        if (chargeId != null && percentage == null) {
            validator.reset().parameter(LoanProductConstants.PREPAYMENT_PENALTY_PERCENTAGE).value(null).notNull();
        } else if (chargeId == null && percentage != null) {
            validator.reset().parameter(LoanProductConstants.PREPAYMENT_PENALTY_CHARGE_ID).value(null).notNull();
        }
        if (product.getPrepaymentPenaltyWithinDays() != null && chargeId == null) {
            validator.reset().parameter(LoanProductConstants.PREPAYMENT_PENALTY_CHARGE_ID).value(null).notNull();
        }
        if (chargeId != null) {
            final Charge charge = this.chargeRepository.findOneWithNotFoundDetection(chargeId);
            if (!isSuitable(charge, product.getCurrency().getCode())) {
                validator.reset().parameter(LoanProductConstants.PREPAYMENT_PENALTY_CHARGE_ID).value(chargeId)
                        .failWithCode("not.an.active.flat.specified.due.date.loan.penalty.in.the.product.currency");
            }
        }
        if (!errors.isEmpty()) {
            throw new PlatformApiDataValidationException(errors);
        }
    }

    /**
     * The penalty is added to the loan as this charge with an amount worked out here, so the charge must take an
     * amount: an active loan penalty, due on a specified date, flat, in the product's currency.
     */
    static boolean isSuitable(final Charge charge, final String currencyCode) {
        return charge.isActive() && charge.isLoanCharge() && charge.isPenalty()
                && ChargeTimeType.SPECIFIED_DUE_DATE.getValue().equals(charge.getChargeTimeType())
                && ChargeCalculationType.FLAT.getValue().equals(charge.getChargeCalculation())
                && Objects.equals(charge.getCurrencyCode(), currencyCode);
    }
}
