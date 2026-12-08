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
package org.apache.fineract.portfolio.savings.domain.interest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.List;
import org.apache.fineract.infrastructure.core.domain.LocalDateInterval;
import org.apache.fineract.organisation.monetary.domain.MonetaryCurrency;
import org.apache.fineract.organisation.monetary.domain.Money;
import org.apache.fineract.organisation.monetary.domain.MoneyHelper;
import org.apache.fineract.portfolio.savings.SavingsCompoundingInterestPeriodType;
import org.apache.fineract.portfolio.savings.SavingsInterestCalculationType;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;

/**
 * The maximum interest-earning balance: a positive balance earns interest on no more than the cap, the minimum is still
 * met by the whole balance, and an overdraft is never capped.
 */
class InterestBalanceCapTest {

    private static final MonetaryCurrency USD = new MonetaryCurrency("USD", 2, null);
    private static final BigDecimal RATE = new BigDecimal("0.1");
    private static final BigDecimal OVERDRAFT_RATE = new BigDecimal("0.2");
    private static final BigDecimal CAP = new BigDecimal("1000");
    private static final LocalDate JAN_1 = LocalDate.of(2026, 1, 1);
    private static final double DELTA = 0.000001;

    private static MockedStatic<MoneyHelper> moneyHelper;

    @BeforeAll
    static void roundHalfEven() {
        moneyHelper = Mockito.mockStatic(MoneyHelper.class);
        moneyHelper.when(MoneyHelper::getRoundingMode).thenReturn(RoundingMode.HALF_EVEN);
        moneyHelper.when(MoneyHelper::getMathContext).thenReturn(new MathContext(12, RoundingMode.HALF_EVEN));
    }

    @AfterAll
    static void close() {
        moneyHelper.close();
    }

    private static Money usd(final String amount) {
        return Money.of(USD, new BigDecimal(amount));
    }

    /** A balance held for 31 days. */
    private static EndOfDayBalance held(final String amount) {
        return EndOfDayBalance.from(JAN_1, usd(amount), usd(amount), 31);
    }

    private static BigDecimal simple(final EndOfDayBalance balance, final String minimum) {
        return balance.calculateInterestOnBalance(BigDecimal.ZERO, RATE, 365, new BigDecimal(minimum), OVERDRAFT_RATE, BigDecimal.ZERO);
    }

    @Test
    void withoutACap_theWholeBalanceEarns() {
        assertEquals(5000 * 0.1 * 31 / 365, simple(held("5000"), "0").doubleValue(), DELTA);
        assertNull(held("5000").getInterestBalanceCap());
    }

    @Test
    void aBalanceAboveTheCap_earnsOnTheCapOnly() {
        assertEquals(1000 * 0.1 * 31 / 365, simple(held("5000").withInterestBalanceCap(CAP), "0").doubleValue(), DELTA);
    }

    @Test
    void aBalanceBelowTheCap_earnsOnAllOfIt() {
        assertEquals(800 * 0.1 * 31 / 365, simple(held("800").withInterestBalanceCap(CAP), "0").doubleValue(), DELTA);
    }

    @Test
    void theMinimumIsStillMetByTheBalance() {
        // below the minimum: nothing, cap or not
        assertEquals(0, simple(held("400").withInterestBalanceCap(CAP), "500").signum());
        // above both: the cap applies
        assertEquals(1000 * 0.1 * 31 / 365, simple(held("5000").withInterestBalanceCap(CAP), "500").doubleValue(), DELTA);
    }

    @Test
    void anOverdraftIsNeverCapped() {
        final BigDecimal uncapped = simple(held("-5000"), "0");
        final BigDecimal capped = simple(held("-5000").withInterestBalanceCap(CAP), "0");
        assertEquals(-5000 * 0.2 * 31 / 365, uncapped.doubleValue(), DELTA);
        assertEquals(0, uncapped.compareTo(capped));
    }

    @Test
    void compounding_aboveTheCap_earnsTheCapsInterestEachDay() {
        // the interest a day earns sits above the cap, so it earns nothing the next day
        final BigDecimal interest = held("5000").withInterestBalanceCap(CAP).calculateInterestOnBalanceAndInterest(BigDecimal.ZERO, RATE,
                365, BigDecimal.ZERO, OVERDRAFT_RATE, BigDecimal.ZERO);
        assertEquals(1000 * 0.1 / 365 * 31, interest.doubleValue(), DELTA);
    }

    @Test
    void compounding_growsUpToTheCap_thenEarnsTheCapsInterest() {
        // 990 at 0.1% a day: 1000.94 after 11 days, past the cap; then 20 days at 1.00 a day
        final BigDecimal rate = new BigDecimal("0.365");
        final BigDecimal interest = held("990").withInterestBalanceCap(CAP).calculateInterestOnBalanceAndInterest(BigDecimal.ZERO, rate,
                365, BigDecimal.ZERO, OVERDRAFT_RATE, BigDecimal.ZERO);
        assertEquals(990 * Math.pow(1.001, 11) - 990 + 20 * 1000 * 0.001, interest.doubleValue(), DELTA);
    }

    @Test
    void compounding_belowTheCapThroughout_isUnchanged() {
        final BigDecimal capped = held("500").withInterestBalanceCap(CAP).calculateInterestOnBalanceAndInterest(BigDecimal.ZERO, RATE, 365,
                BigDecimal.ZERO, OVERDRAFT_RATE, BigDecimal.ZERO);
        final BigDecimal uncapped = held("500").calculateInterestOnBalanceAndInterest(BigDecimal.ZERO, RATE, 365, BigDecimal.ZERO,
                OVERDRAFT_RATE, BigDecimal.ZERO);
        assertEquals(0, capped.compareTo(uncapped));
    }

    @Test
    void compoundingWithoutACap_isUnchanged() {
        final BigDecimal interest = held("5000").calculateInterestOnBalanceAndInterest(BigDecimal.ZERO, RATE, 365, BigDecimal.ZERO,
                OVERDRAFT_RATE, BigDecimal.ZERO);
        assertEquals(5000 * (Math.pow(1 + 0.1 / 365, 31) - 1), interest.doubleValue(), DELTA);
    }

    @Test
    void eachDayCountsNoMoreThanTheCapTowardsTheAverage() {
        final EndOfDayBalance balance = held("5000").withInterestBalanceCap(CAP);
        assertEquals(0, balance.cumulativeBalance(BigDecimal.ZERO).compareTo(new BigDecimal("31000")));
        assertEquals(0, balance.uncappedCumulativeBalance(BigDecimal.ZERO).compareTo(new BigDecimal("155000")));
    }

    @Test
    void theCapStaysOnTheShareOfABalanceInAPeriod() {
        final EndOfDayBalance share = held("5000").withInterestBalanceCap(CAP)
                .upTo(LocalDateInterval.create(JAN_1.plusDays(10), JAN_1.plusDays(20)), JAN_1.plusDays(30));
        assertEquals(0, CAP.compareTo(share.getInterestBalanceCap()));
        assertEquals(11, share.getNumberOfDays());
    }

    @Test
    void theAverageDailyBalanceMeetsTheMinimumOnTheWholeBalance_andEarnsOnTheCappedOne() {
        // 5,000 for one day, then nothing for thirty: a whole average of 161.29, above the minimum of 100; capped at
        // 1,000 the average is 32.26, which is what earns
        final List<EndOfDayBalance> balances = List.of(EndOfDayBalance.from(JAN_1, usd("0"), usd("5000"), 1),
                EndOfDayBalance.from(JAN_1.plusDays(1), usd("5000"), usd("0"), 30));
        final LocalDateInterval january = LocalDateInterval.create(JAN_1, JAN_1.plusDays(30));

        final BigDecimal capped = MonthlyCompoundingPeriod.create(january, PostingPeriod.capped(balances, CAP), JAN_1.plusDays(30))
                .calculateInterest(SavingsCompoundingInterestPeriodType.MONTHLY, SavingsInterestCalculationType.AVERAGE_DAILY_BALANCE,
                        BigDecimal.ZERO, RATE, 365, new BigDecimal("100"), OVERDRAFT_RATE, BigDecimal.ZERO);
        assertEquals(1000 * 0.1 / 365, capped.doubleValue(), DELTA);

        final BigDecimal uncapped = MonthlyCompoundingPeriod.create(january, balances, JAN_1.plusDays(30)).calculateInterest(
                SavingsCompoundingInterestPeriodType.MONTHLY, SavingsInterestCalculationType.AVERAGE_DAILY_BALANCE, BigDecimal.ZERO, RATE,
                365, new BigDecimal("100"), OVERDRAFT_RATE, BigDecimal.ZERO);
        assertEquals(5000 * 0.1 / 365, uncapped.doubleValue(), DELTA);
    }

    @Test
    void cappingLeavesTheBalancesThemselvesAlone() {
        final List<EndOfDayBalance> balances = List.of(held("5000"));
        assertSame(balances, PostingPeriod.capped(balances, null));
        final EndOfDayBalance capped = PostingPeriod.capped(balances, CAP).get(0);
        assertEquals(0, capped.closingBalance().getAmount().compareTo(new BigDecimal("5000")));
        assertEquals(0, CAP.compareTo(capped.getInterestBalanceCap()));
    }
}
