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

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.LocalDate;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.organisation.monetary.domain.MonetaryCurrency;
import org.apache.fineract.organisation.monetary.domain.Money;
import org.apache.fineract.organisation.monetary.domain.MoneyHelper;
import org.apache.fineract.portfolio.loanaccount.domain.Loan;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepaymentScheduleInstallment;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepositoryWrapper;
import org.apache.fineract.portfolio.loanproduct.domain.LoanProduct;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;

class LoanPrepaymentPenaltyTest {

    private static final MonetaryCurrency USD = new MonetaryCurrency("USD", 2, null);
    private static final LocalDate DISBURSED = LocalDate.of(2026, 1, 1);
    private static final LocalDate MATURES = LocalDate.of(2027, 1, 1);

    private static final LocalDate BUSINESS_DATE = LocalDate.of(2026, 12, 8);

    private static MockedStatic<MoneyHelper> moneyHelperMock;
    private static MockedStatic<DateUtils> dateUtilsMock;

    @BeforeAll
    static void setUpStatics() {
        moneyHelperMock = mockStatic(MoneyHelper.class);
        moneyHelperMock.when(MoneyHelper::getRoundingMode).thenReturn(RoundingMode.HALF_EVEN);
        moneyHelperMock.when(MoneyHelper::getMathContext).thenReturn(new MathContext(12, RoundingMode.HALF_EVEN));
        dateUtilsMock = mockStatic(DateUtils.class, CALLS_REAL_METHODS);
        dateUtilsMock.when(DateUtils::getBusinessLocalDate).thenReturn(BUSINESS_DATE);
    }

    @AfterAll
    static void tearDownStatics() {
        moneyHelperMock.close();
        dateUtilsMock.close();
    }

    private static LoanProduct product(final Long chargeId, final String percentage, final Integer withinDays) {
        final LoanProduct product = mock(LoanProduct.class);
        when(product.getPrepaymentPenaltyChargeId()).thenReturn(chargeId);
        when(product.getPrepaymentPenaltyPercentage()).thenReturn(percentage == null ? null : new BigDecimal(percentage));
        when(product.getPrepaymentPenaltyWithinDays()).thenReturn(withinDays);
        return product;
    }

    @Test
    void chargesThePercentageOfThePrincipalOutstanding() {
        assertThat(LoanPrepaymentPenalty.amount(product(7L, "2.5", null), DISBURSED, MATURES, new BigDecimal("1000"),
                LocalDate.of(2026, 6, 1))).isEqualByComparingTo("25");
    }

    @Test
    void chargesNothingWithoutAChargeOrAPercentage() {
        final LocalDate foreclosed = LocalDate.of(2026, 6, 1);
        assertThat(LoanPrepaymentPenalty.amount(product(null, null, null), DISBURSED, MATURES, BigDecimal.TEN, foreclosed)).isNull();
        assertThat(LoanPrepaymentPenalty.amount(product(7L, null, null), DISBURSED, MATURES, BigDecimal.TEN, foreclosed)).isNull();
        assertThat(LoanPrepaymentPenalty.amount(null, DISBURSED, MATURES, BigDecimal.TEN, foreclosed)).isNull();
    }

    @Test
    void chargesNothingOnOrAfterMaturityOrWithNothingOutstanding() {
        final LoanProduct product = product(7L, "2", null);
        assertThat(LoanPrepaymentPenalty.amount(product, DISBURSED, MATURES, BigDecimal.TEN, MATURES)).isNull();
        assertThat(LoanPrepaymentPenalty.amount(product, DISBURSED, MATURES, BigDecimal.ZERO, LocalDate.of(2026, 6, 1))).isNull();
        assertThat(LoanPrepaymentPenalty.amount(product, null, MATURES, BigDecimal.TEN, LocalDate.of(2026, 6, 1))).isNull();
    }

    @Test
    void theWindowIncludesItsLastDayAndNothingAfter() {
        final LoanProduct product = product(7L, "2", 90);
        assertThat(LoanPrepaymentPenalty.amount(product, DISBURSED, MATURES, new BigDecimal("500"), DISBURSED.plusDays(90)))
                .isEqualByComparingTo("10");
        assertThat(LoanPrepaymentPenalty.amount(product, DISBURSED, MATURES, new BigDecimal("500"), DISBURSED.plusDays(91))).isNull();
    }

    @Test
    void roundsToTheLoanCurrency() {
        final Loan loan = loan(product(7L, "1.5", null), true);
        final Money penalty = LoanPrepaymentPenalty.forForeclosure(loan, Money.of(USD, new BigDecimal("333.33")), LocalDate.of(2026, 6, 1));
        assertThat(penalty.getAmount()).isEqualByComparingTo("5.00"); // 4.99995 rounded
    }

    @Test
    void aClosedLoanIsNotCharged() {
        final Loan loan = loan(product(7L, "1.5", null), false);
        assertThat(LoanPrepaymentPenalty.forForeclosure(loan, Money.of(USD, new BigDecimal("100")), LocalDate.of(2026, 6, 1)).isZero())
                .isTrue();
    }

    @Test
    void addsThePenaltyChargeDueOnTheForeclosureDate() {
        final LoanRepositoryWrapper loans = mock(LoanRepositoryWrapper.class);
        final LoanBalanceService balances = mock(LoanBalanceService.class);
        final LoanChargeWritePlatformService charges = mock(LoanChargeWritePlatformService.class);
        final Loan loan = loan(product(7L, "2", 365), true);
        when(loans.findOneWithNotFoundDetection(5L, true)).thenReturn(loan);
        final LoanRepaymentScheduleInstallment detail = mock(LoanRepaymentScheduleInstallment.class);
        final Money principal = Money.of(USD, new BigDecimal("800"));
        when(detail.getPrincipalOutstanding(USD)).thenReturn(principal);
        when(balances.fetchLoanForeclosureDetail(any(), any())).thenReturn(detail);

        final BigDecimal added = new LoanPrepaymentPenalty(loans, balances, charges).chargeBeforeForeclosure(5L, foreclosure("2026-06-01"));

        assertThat(added).isEqualByComparingTo("16");
        final ArgumentCaptor<JsonCommand> sent = ArgumentCaptor.forClass(JsonCommand.class);
        verify(charges).addLoanCharge(eq(5L), sent.capture());
        final JsonObject body = JsonParser.parseString(sent.getValue().json()).getAsJsonObject();
        assertThat(body.get("chargeId").getAsLong()).isEqualTo(7L);
        assertThat(new BigDecimal(body.get("amount").getAsString())).isEqualByComparingTo("16");
        assertThat(body.get("dueDate").getAsString()).isEqualTo("2026-06-01");
        assertThat(body.get("dateFormat").getAsString()).isEqualTo("yyyy-MM-dd");
    }

    @Test
    void addsNothingOutsideTheWindow() {
        final LoanRepositoryWrapper loans = mock(LoanRepositoryWrapper.class);
        final LoanBalanceService balances = mock(LoanBalanceService.class);
        final LoanChargeWritePlatformService charges = mock(LoanChargeWritePlatformService.class);
        final Loan loan = loan(product(7L, "2", 30), true);
        when(loans.findOneWithNotFoundDetection(5L, true)).thenReturn(loan);
        final LoanRepaymentScheduleInstallment detail = mock(LoanRepaymentScheduleInstallment.class);
        final Money principal = Money.of(USD, new BigDecimal("800"));
        when(detail.getPrincipalOutstanding(USD)).thenReturn(principal);
        when(balances.fetchLoanForeclosureDetail(any(), any())).thenReturn(detail);

        assertThat(new LoanPrepaymentPenalty(loans, balances, charges).chargeBeforeForeclosure(5L, foreclosure("2026-06-01"))).isNull();
        verify(charges, never()).addLoanCharge(anyLong(), any());
    }

    @Test
    void aForeclosureThatWillBeRefusedGetsNoPenaltyFirst() {
        final LoanRepositoryWrapper loans = mock(LoanRepositoryWrapper.class);
        final LoanBalanceService balances = mock(LoanBalanceService.class);
        final LoanChargeWritePlatformService charges = mock(LoanChargeWritePlatformService.class);
        final Loan loan = loan(product(7L, "2", null), true);
        when(loans.findOneWithNotFoundDetection(5L, true)).thenReturn(loan);
        final LoanPrepaymentPenalty penalty = new LoanPrepaymentPenalty(loans, balances, charges);

        assertThat(penalty.chargeBeforeForeclosure(5L, foreclosure("2026-12-09"))).isNull(); // after the business date
        when(loan.getLastUserTransactionDate()).thenReturn(LocalDate.of(2026, 7, 1));
        assertThat(penalty.chargeBeforeForeclosure(5L, foreclosure("2026-06-01"))).isNull(); // before the last
                                                                                             // transaction
        verify(charges, never()).addLoanCharge(anyLong(), any());
    }

    @Test
    void aProductWithoutAPenaltyIsNeverAskedForABalance() {
        final LoanRepositoryWrapper loans = mock(LoanRepositoryWrapper.class);
        final LoanBalanceService balances = mock(LoanBalanceService.class);
        final LoanChargeWritePlatformService charges = mock(LoanChargeWritePlatformService.class);
        final Loan loan = loan(product(null, null, null), true);
        when(loans.findOneWithNotFoundDetection(5L, true)).thenReturn(loan);

        assertThat(new LoanPrepaymentPenalty(loans, balances, charges).chargeBeforeForeclosure(5L, foreclosure("2026-06-01"))).isNull();
        verify(balances, never()).fetchLoanForeclosureDetail(any(), any());
        verify(charges, never()).addLoanCharge(anyLong(), any());
    }

    private static Loan loan(final LoanProduct product, final boolean open) {
        final Loan loan = mock(Loan.class);
        when(loan.getCurrency()).thenReturn(USD);
        when(loan.isOpen()).thenReturn(open);
        when(loan.getLoanProduct()).thenReturn(product);
        when(loan.getDisbursementDate()).thenReturn(DISBURSED);
        when(loan.getMaturityDate()).thenReturn(MATURES);
        return loan;
    }

    private static JsonCommand foreclosure(final String date) {
        final String json = "{\"transactionDate\":\"" + date + "\",\"dateFormat\":\"yyyy-MM-dd\",\"locale\":\"en\"}";
        return new JsonCommand(5L, JsonParser.parseString(json), new FromJsonHelper());
    }
}
