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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.google.gson.JsonParser;
import java.math.BigDecimal;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.organisation.monetary.domain.MonetaryCurrency;
import org.apache.fineract.portfolio.charge.domain.Charge;
import org.apache.fineract.portfolio.charge.domain.ChargeCalculationType;
import org.apache.fineract.portfolio.charge.domain.ChargeRepositoryWrapper;
import org.apache.fineract.portfolio.charge.domain.ChargeTimeType;
import org.apache.fineract.portfolio.loanproduct.domain.LoanProduct;
import org.junit.jupiter.api.Test;

class LoanProductPrepaymentPenaltyTest {

    private static Charge charge(final boolean active, final boolean loan, final boolean penalty, final ChargeTimeType time,
            final ChargeCalculationType calculation, final String currency) {
        final Charge charge = mock(Charge.class);
        when(charge.isActive()).thenReturn(active);
        when(charge.isLoanCharge()).thenReturn(loan);
        when(charge.isPenalty()).thenReturn(penalty);
        when(charge.getChargeTimeType()).thenReturn(time.getValue());
        when(charge.getChargeCalculation()).thenReturn(calculation.getValue());
        when(charge.getCurrencyCode()).thenReturn(currency);
        return charge;
    }

    private static Charge suitable() {
        return charge(true, true, true, ChargeTimeType.SPECIFIED_DUE_DATE, ChargeCalculationType.FLAT, "USD");
    }

    @Test
    void onlyAnActiveFlatSpecifiedDueDateLoanPenaltyInTheProductCurrencyIsSuitable() {
        assertThat(LoanProductPrepaymentPenalty.isSuitable(suitable(), "USD")).isTrue();
        assertThat(LoanProductPrepaymentPenalty.isSuitable(suitable(), "ZWG")).isFalse();
        assertThat(LoanProductPrepaymentPenalty
                .isSuitable(charge(false, true, true, ChargeTimeType.SPECIFIED_DUE_DATE, ChargeCalculationType.FLAT, "USD"), "USD"))
                .isFalse();
        assertThat(LoanProductPrepaymentPenalty
                .isSuitable(charge(true, true, false, ChargeTimeType.SPECIFIED_DUE_DATE, ChargeCalculationType.FLAT, "USD"), "USD"))
                .isFalse();
        assertThat(LoanProductPrepaymentPenalty
                .isSuitable(charge(true, false, true, ChargeTimeType.SPECIFIED_DUE_DATE, ChargeCalculationType.FLAT, "USD"), "USD"))
                .isFalse();
        assertThat(LoanProductPrepaymentPenalty
                .isSuitable(charge(true, true, true, ChargeTimeType.DISBURSEMENT, ChargeCalculationType.FLAT, "USD"), "USD")).isFalse();
        assertThat(LoanProductPrepaymentPenalty.isSuitable(
                charge(true, true, true, ChargeTimeType.SPECIFIED_DUE_DATE, ChargeCalculationType.PERCENT_OF_AMOUNT, "USD"), "USD"))
                .isFalse();
    }

    private static LoanProduct product(final Long chargeId, final String percentage, final Integer withinDays) {
        final LoanProduct product = mock(LoanProduct.class);
        when(product.getPrepaymentPenaltyChargeId()).thenReturn(chargeId);
        when(product.getPrepaymentPenaltyPercentage()).thenReturn(percentage == null ? null : new BigDecimal(percentage));
        when(product.getPrepaymentPenaltyWithinDays()).thenReturn(withinDays);
        when(product.getCurrency()).thenReturn(new MonetaryCurrency("USD", 2, null));
        return product;
    }

    private static JsonCommand noChanges() {
        return new JsonCommand(1L, JsonParser.parseString("{}"), new FromJsonHelper());
    }

    @Test
    void theChargeAndThePercentageComeTogether() {
        final ChargeRepositoryWrapper charges = mock(ChargeRepositoryWrapper.class);
        final Charge suitable = suitable();
        when(charges.findOneWithNotFoundDetection(7L)).thenReturn(suitable);
        final LoanProductPrepaymentPenalty rules = new LoanProductPrepaymentPenalty(charges);

        assertThatThrownBy(() -> rules.apply(product(7L, null, null), noChanges())).isInstanceOf(PlatformApiDataValidationException.class);
        assertThatThrownBy(() -> rules.apply(product(null, "2", null), noChanges())).isInstanceOf(PlatformApiDataValidationException.class);
        assertThatThrownBy(() -> rules.apply(product(null, null, 30), noChanges())).isInstanceOf(PlatformApiDataValidationException.class);
        assertThatCode(() -> rules.apply(product(7L, "2", 30), noChanges())).doesNotThrowAnyException();
        assertThatCode(() -> rules.apply(product(null, null, null), noChanges())).doesNotThrowAnyException();
    }

    @Test
    void anUnsuitableChargeIsRefused() {
        final ChargeRepositoryWrapper charges = mock(ChargeRepositoryWrapper.class);
        final Charge otherCurrency = charge(true, true, true, ChargeTimeType.SPECIFIED_DUE_DATE, ChargeCalculationType.FLAT, "ZWG");
        when(charges.findOneWithNotFoundDetection(7L)).thenReturn(otherCurrency);

        assertThatThrownBy(() -> new LoanProductPrepaymentPenalty(charges).apply(product(7L, "2", null), noChanges()))
                .isInstanceOf(PlatformApiDataValidationException.class);
    }
}
