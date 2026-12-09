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

import java.math.BigDecimal;
import java.math.MathContext;
import java.time.LocalDate;
import org.apache.fineract.infrastructure.core.domain.LocalDateInterval;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.organisation.monetary.domain.Money;
import org.apache.fineract.organisation.monetary.domain.MoneyHelper;

public class EndOfDayBalance {

    private final LocalDate date;
    private final Money openingBalance;
    private final Money endOfDayBalance;
    private final int numberOfDays;
    /**
     * The most of a positive balance that earns interest on any day; null for no limit. It changes only what interest
     * is worked out on: the balance itself, and the opening and closing balances, stay what they are.
     */
    private final BigDecimal interestBalanceCap;
    /** Rates by day or balance for a positive balance; null to earn the account's own rate. */
    private final InterestRatePlan ratePlan;

    public static EndOfDayBalance from(final LocalDate date, final Money openingBalance, final Money endOfDayBalance,
            final int numberOfDays) {
        return new EndOfDayBalance(date, openingBalance, endOfDayBalance, numberOfDays);
    }

    public EndOfDayBalance(final LocalDate date, final Money openingBalance, final Money endOfDayBalance, final int numberOfDays) {
        this(date, openingBalance, endOfDayBalance, numberOfDays, null);
    }

    private EndOfDayBalance(final LocalDate date, final Money openingBalance, final Money endOfDayBalance, final int numberOfDays,
            final BigDecimal interestBalanceCap) {
        this(date, openingBalance, endOfDayBalance, numberOfDays, interestBalanceCap, null);
    }

    private EndOfDayBalance(final LocalDate date, final Money openingBalance, final Money endOfDayBalance, final int numberOfDays,
            final BigDecimal interestBalanceCap, final InterestRatePlan ratePlan) {
        this.date = date;
        this.openingBalance = openingBalance;
        this.endOfDayBalance = endOfDayBalance;
        this.numberOfDays = numberOfDays;
        this.interestBalanceCap = interestBalanceCap;
        this.ratePlan = ratePlan;
    }

    /**
     * @param cap
     *            the most of a positive balance that earns interest on any day; null for no limit
     * @return the same balance, earning interest on no more than the cap
     */
    public EndOfDayBalance withInterestBalanceCap(final BigDecimal cap) {
        return new EndOfDayBalance(this.date, this.openingBalance, this.endOfDayBalance, this.numberOfDays, cap, this.ratePlan);
    }

    /**
     * @param plan
     *            rates by day or balance; null for the account's own rate
     * @return the same balance, earning interest under the plan
     */
    public EndOfDayBalance withRatePlan(final InterestRatePlan plan) {
        return new EndOfDayBalance(this.date, this.openingBalance, this.endOfDayBalance, this.numberOfDays, this.interestBalanceCap, plan);
    }

    /** Interest under the plan on what earns of a positive balance, over this balance's days. */
    private BigDecimal planned(final BigDecimal balance, final long daysInYear, final BigDecimal interestRateAsFraction) {
        return this.ratePlan.interest(this.date, this.numberOfDays, earning(balance), daysInYear, interestRateAsFraction).setScale(9,
                MoneyHelper.getRoundingMode());
    }

    public BigDecimal getInterestBalanceCap() {
        return this.interestBalanceCap;
    }

    /**
     * What earns interest out of a balance: all of it, or no more than the cap when the balance is above it. A balance
     * below zero (an overdraft) is never capped.
     */
    BigDecimal earning(final BigDecimal balance) {
        if (this.interestBalanceCap == null || balance.compareTo(this.interestBalanceCap) <= 0) {
            return balance;
        }
        return this.interestBalanceCap;
    }

    public LocalDate date() {
        return this.date;
    }

    public Money closingBalance() {
        return this.endOfDayBalance;
    }

    public BigDecimal cumulativeBalance(final BigDecimal interestToCompound) {
        final BigDecimal daysAsBigDecimal = BigDecimal.valueOf(this.numberOfDays);
        // each day counts no more than the cap towards the average daily balance
        final BigDecimal realBalanceForInterestCalculation = earning(this.endOfDayBalance.getAmount().add(interestToCompound));
        return realBalanceForInterestCalculation.multiply(daysAsBigDecimal, MathContext.DECIMAL64).setScale(9,
                MoneyHelper.getRoundingMode());
    }

    /**
     * The whole balance over its days, cap or not: what the minimum balance for interest is checked against.
     */
    public BigDecimal uncappedCumulativeBalance(final BigDecimal interestToCompound) {
        final BigDecimal daysAsBigDecimal = BigDecimal.valueOf(this.numberOfDays);
        return this.endOfDayBalance.getAmount().add(interestToCompound).multiply(daysAsBigDecimal, MathContext.DECIMAL64).setScale(9,
                MoneyHelper.getRoundingMode());
    }

    public BigDecimal calculateInterestOnBalance(final BigDecimal interestToCompound, final BigDecimal interestRateAsFraction,
            final long daysInYear, final BigDecimal minBalanceForInterestCalculation, final BigDecimal overdraftInterestRateAsFraction,
            final BigDecimal minOverdraftForInterestCalculation) {

        BigDecimal interest = BigDecimal.ZERO.setScale(9, MoneyHelper.getRoundingMode());
        final BigDecimal realBalanceForInterestCalculation = this.endOfDayBalance.getAmount().add(interestToCompound);
        if (realBalanceForInterestCalculation.compareTo(BigDecimal.ZERO) >= 0) {
            // the minimum is met by the whole balance; interest is paid on no more than the cap
            if (realBalanceForInterestCalculation.compareTo(minBalanceForInterestCalculation) >= 0 && this.ratePlan != null) {
                interest = planned(realBalanceForInterestCalculation, daysInYear, interestRateAsFraction);
            } else if (realBalanceForInterestCalculation.compareTo(minBalanceForInterestCalculation) >= 0) {
                final BigDecimal multiplicand = BigDecimal.ONE.divide(BigDecimal.valueOf(daysInYear), MathContext.DECIMAL64);
                final BigDecimal dailyInterestRate = interestRateAsFraction.multiply(multiplicand, MathContext.DECIMAL64);
                final BigDecimal periodicInterestRate = dailyInterestRate.multiply(BigDecimal.valueOf(this.numberOfDays),
                        MathContext.DECIMAL64);
                interest = earning(realBalanceForInterestCalculation).multiply(periodicInterestRate, MathContext.DECIMAL64).setScale(9,
                        MoneyHelper.getRoundingMode());
            }
        } else {
            if (realBalanceForInterestCalculation.compareTo(minOverdraftForInterestCalculation.negate()) < 0) {
                final BigDecimal multiplicand = BigDecimal.ONE.divide(BigDecimal.valueOf(daysInYear), MathContext.DECIMAL64);
                final BigDecimal dailyInterestRate = overdraftInterestRateAsFraction.multiply(multiplicand, MathContext.DECIMAL64);
                final BigDecimal periodicInterestRate = dailyInterestRate.multiply(BigDecimal.valueOf(this.numberOfDays),
                        MathContext.DECIMAL64);
                interest = realBalanceForInterestCalculation.multiply(periodicInterestRate, MathContext.DECIMAL64).setScale(9,
                        MoneyHelper.getRoundingMode());
            }
        }
        return interest;
    }

    /**
     * Future Value (FV) = PV x (1+r)^n
     *
     * Interest = FV - PV PV = Principal or the Account Balance r = rate per compounding period (so for daily, r =
     * nominalInterestRateAsFraction x 1/365 n = number of periods rate is compounded
     */
    public BigDecimal calculateInterestOnBalanceAndInterest(final BigDecimal interestToCompound, final BigDecimal interestRateAsFraction,
            final long daysInYear, final BigDecimal minBalanceForInterestCalculation, final BigDecimal overdraftInterestRateAsFraction,
            final BigDecimal minOverdraftForInterestCalculation) {
        final BigDecimal multiplicand = BigDecimal.ONE.divide(BigDecimal.valueOf(daysInYear), MathContext.DECIMAL64);

        final BigDecimal presentValue = this.endOfDayBalance.getAmount().add(interestToCompound);
        BigDecimal futureValue = presentValue.setScale(9, MoneyHelper.getRoundingMode());

        if (presentValue.compareTo(BigDecimal.ZERO) >= 0) {
            if (presentValue.compareTo(minBalanceForInterestCalculation) >= 0 && this.ratePlan != null) {
                // under a plan the rate can change from day to day: simple interest over the run of days
                futureValue = presentValue.add(planned(presentValue, daysInYear, interestRateAsFraction));
            } else if (presentValue.compareTo(minBalanceForInterestCalculation) >= 0) {
                final BigDecimal r = interestRateAsFraction.multiply(multiplicand);

                final BigDecimal interestRateForCompoundingPeriodPlusOne = BigDecimal.ONE.add(r);

                final double interestRateForCompoundingPeriodPowered = Math.pow(interestRateForCompoundingPeriodPlusOne.doubleValue(),
                        Integer.valueOf(this.numberOfDays).doubleValue());
                futureValue = presentValue.multiply(BigDecimal.valueOf(interestRateForCompoundingPeriodPowered), MathContext.DECIMAL64)
                        .setScale(9, MoneyHelper.getRoundingMode());
                if (this.interestBalanceCap != null && futureValue.compareTo(this.interestBalanceCap) > 0) {
                    futureValue = grownWithinTheCap(presentValue, r, interestRateForCompoundingPeriodPlusOne);
                }
            }
        } else {
            if (presentValue.compareTo(minOverdraftForInterestCalculation.negate()) < 0) {
                final BigDecimal r = overdraftInterestRateAsFraction.multiply(multiplicand);

                final BigDecimal interestRateForCompoundingPeriodPlusOne = BigDecimal.ONE.add(r);

                final double interestRateForCompoundingPeriodPowered = Math.pow(interestRateForCompoundingPeriodPlusOne.doubleValue(),
                        Integer.valueOf(this.numberOfDays).doubleValue());
                futureValue = presentValue.multiply(BigDecimal.valueOf(interestRateForCompoundingPeriodPowered), MathContext.DECIMAL64)
                        .setScale(9, MoneyHelper.getRoundingMode());
            }
        }

        return futureValue.subtract(presentValue);
    }

    /**
     * The balance after compounding day by day when it is, or grows, above the cap. Each day earns on no more than the
     * cap, so the balance compounds until it reaches the cap and then grows by the cap's daily interest each day after:
     * interest above the cap earns nothing.
     */
    private BigDecimal grownWithinTheCap(final BigDecimal presentValue, final BigDecimal dailyRate, final BigDecimal onePlusDailyRate) {
        long daysCompounding = 0;
        if (presentValue.compareTo(this.interestBalanceCap) < 0 && presentValue.signum() > 0 && dailyRate.signum() > 0) {
            // the days it takes to grow to the cap
            final double daysToTheCap = Math.ceil(Math.log(this.interestBalanceCap.doubleValue() / presentValue.doubleValue())
                    / Math.log(onePlusDailyRate.doubleValue()));
            daysCompounding = (long) Math.min(this.numberOfDays, daysToTheCap);
        }
        final BigDecimal compounded = presentValue.multiply(BigDecimal.valueOf(Math.pow(onePlusDailyRate.doubleValue(), daysCompounding)),
                MathContext.DECIMAL64);
        final BigDecimal atTheCap = this.interestBalanceCap.multiply(dailyRate, MathContext.DECIMAL64)
                .multiply(BigDecimal.valueOf(this.numberOfDays - daysCompounding), MathContext.DECIMAL64);
        return compounded.add(atTheCap).setScale(9, MoneyHelper.getRoundingMode());
    }

    /**
     * @param compoundingPeriodInterval
     * @param upToInterestCalculationDate
     *            : For calculating maturity details in advance upToInterestCalculationDate will be maturity date else
     *            it will be DateUtils.getLocalDateOfTenant().
     * @return
     */
    public EndOfDayBalance upTo(final LocalDateInterval compoundingPeriodInterval, final LocalDate upToInterestCalculationDate) {
        Money startingBalance = this.openingBalance;
        LocalDate balanceStartDate = this.date;

        LocalDate oldBalanceEndDate = this.date.plusDays(this.numberOfDays - 1);

        int daysOfBalance = this.numberOfDays;

        if (DateUtils.isBefore(this.date, compoundingPeriodInterval.startDate())) {
            balanceStartDate = compoundingPeriodInterval.startDate();
            startingBalance = this.endOfDayBalance;
            final LocalDateInterval balancePeriodInterval = LocalDateInterval.create(balanceStartDate, oldBalanceEndDate);
            daysOfBalance = balancePeriodInterval.daysInPeriodInclusiveOfEndDate();
        }

        LocalDate balanceEndDate = balanceStartDate.plusDays(daysOfBalance - 1);
        if (DateUtils.isAfter(balanceEndDate, compoundingPeriodInterval.endDate())) {
            balanceEndDate = compoundingPeriodInterval.endDate();
            final LocalDateInterval balancePeriodInterval = LocalDateInterval.create(balanceStartDate, balanceEndDate);
            daysOfBalance = balancePeriodInterval.daysInPeriodInclusiveOfEndDate();
        }
        if (DateUtils.isAfter(balanceEndDate, upToInterestCalculationDate)) {
            balanceEndDate = upToInterestCalculationDate;
            final LocalDateInterval balancePeriodInterval = LocalDateInterval.create(balanceStartDate, balanceEndDate);
            daysOfBalance = balancePeriodInterval.daysInPeriodInclusiveOfEndDate();
        }

        return new EndOfDayBalance(balanceStartDate, startingBalance, this.endOfDayBalance, daysOfBalance, this.interestBalanceCap,
                this.ratePlan);
    }

    public boolean contains(final LocalDateInterval compoundingPeriodInterval) {
        final LocalDate balanceUpToDate = this.date.plusDays(this.numberOfDays - 1);

        final LocalDateInterval balanceInterval = LocalDateInterval.create(this.date, balanceUpToDate);
        return balanceInterval.containsPortionOf(compoundingPeriodInterval);
    }

    public Integer getNumberOfDays() {
        return Integer.valueOf(this.numberOfDays);
    }
}
