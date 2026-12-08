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
package org.apache.fineract.portfolio.savings.overdraft;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.TreeSet;

/**
 * Where an account with an overdraft facility stands on a day: how much it has drawn and may still draw, how long it
 * has been overdrawn, how long it has been over what it may draw (after the facility ends, that is nothing), and for a
 * revolving facility, the minimum repayment of the latest monthly statement and whether it was paid in time.
 *
 * <p>
 * Balances are the end-of-day balance of each day, read from the running balance of the day's last transaction. Days
 * over the limit are measured against the facility's current limit.
 */
public final class OverdraftPosition {

    public static final String OVERDRAFT = "OVERDRAFT";
    public static final String REVOLVING = "REVOLVING";
    private static final int DEPOSIT = 1;

    private OverdraftPosition() {}

    public record Movement(LocalDate date, int type, BigDecimal amount, BigDecimal runningBalance) {
    }

    /**
     * The latest monthly statement of a revolving facility.
     *
     * @param drawnAtStatement
     *            what was overdrawn at the end of the statement date
     * @param minimumDue
     *            the larger of the minimum amount and the minimum percent of what was drawn, never more than was drawn
     * @param paidSinceStatement
     *            deposits after the statement date
     */
    public record Statement(LocalDate statementDate, BigDecimal drawnAtStatement, BigDecimal minimumDue, LocalDate dueDate,
            BigDecimal paidSinceStatement, BigDecimal shortfall, boolean pastDue, long daysPastDue) {
    }

    /**
     * @param allowedLimit
     *            what the account may draw today: the limit while the facility runs, nothing once it has ended
     * @param daysOverdrawn
     *            days since the balance last went below zero and stayed there; 0 when it isn't overdrawn
     * @param daysOverLimit
     *            days since what is drawn last went over what may be drawn and stayed there
     * @param daysInArrears
     *            the larger of daysOverLimit and the statement's days past due
     */
    public record Position(LocalDate asOf, BigDecimal balance, BigDecimal allowedLimit, BigDecimal drawn, BigDecimal available,
            BigDecimal overLimit, boolean ended, long daysOverdrawn, long daysOverLimit, long daysInArrears, boolean inArrears,
            Statement statement) {
    }

    public static Position compute(final OverdraftFacilityStore.Facility f, final BigDecimal balance, final List<Movement> movements,
            final LocalDate today, final int decimals) {
        final BigDecimal allowed = allowedOn(f, today);
        final BigDecimal drawn = balance.negate().max(BigDecimal.ZERO);
        final BigDecimal available = allowed.subtract(drawn).max(BigDecimal.ZERO);
        final BigDecimal overLimit = drawn.subtract(allowed).max(BigDecimal.ZERO);
        final long daysOverdrawn = drawn.signum() > 0 ? since(movements, today, (d, eod) -> eod.signum() < 0, f) : 0;
        final long daysOverLimit = overLimit.signum() > 0
                ? since(movements, today, (d, eod) -> eod.negate().compareTo(allowedOn(f, d)) > 0, f)
                : 0;
        final Statement statement = REVOLVING.equals(f.facilityType()) ? statement(f, movements, today, decimals) : null;
        final long daysPastDue = statement == null ? 0 : statement.daysPastDue();
        final long daysInArrears = Math.max(daysOverLimit, daysPastDue);
        final boolean inArrears = overLimit.signum() > 0 || statement != null && statement.pastDue();
        final boolean ended = !"ACTIVE".equals(f.status()) || today.isAfter(f.expiryDate());
        return new Position(today, balance, allowed, drawn, available, overLimit, ended, daysOverdrawn, daysOverLimit, daysInArrears,
                inArrears, statement);
    }

    /**
     * What may be drawn on a day: the limit from the start date to the expiry date, while the facility hadn't ended.
     */
    static BigDecimal allowedOn(final OverdraftFacilityStore.Facility f, final LocalDate day) {
        if (day.isBefore(f.startDate()) || day.isAfter(f.expiryDate())) {
            return BigDecimal.ZERO;
        }
        if (f.endedOn() != null && !"ACTIVE".equals(f.status()) && !day.isBefore(f.endedOn())) {
            return BigDecimal.ZERO;
        }
        return f.limit();
    }

    interface DayTest {

        boolean holds(LocalDate day, BigDecimal endOfDayBalance);
    }

    /**
     * Days since a condition on the end-of-day balance last became true and stayed true up to today. Only the days a
     * balance or the allowed limit changes are looked at: between them nothing does.
     */
    static long since(final List<Movement> movements, final LocalDate today, final DayTest test, final OverdraftFacilityStore.Facility f) {
        final TreeSet<LocalDate> days = new TreeSet<>();
        movements.forEach(m -> days.add(m.date()));
        days.add(f.startDate());
        days.add(f.expiryDate().plusDays(1));
        if (f.endedOn() != null) {
            days.add(f.endedOn());
        }
        days.add(today);
        LocalDate trueSince = null;
        for (final LocalDate day : days) {
            if (day.isAfter(today)) {
                break;
            }
            if (test.holds(day, endOfDay(movements, day))) {
                if (trueSince == null) {
                    trueSince = day;
                }
            } else {
                trueSince = null;
            }
        }
        return trueSince == null ? 0 : ChronoUnit.DAYS.between(trueSince, today);
    }

    /** The balance at the end of a day: after its last transaction, or the last one before it. */
    static BigDecimal endOfDay(final List<Movement> movements, final LocalDate day) {
        BigDecimal balance = BigDecimal.ZERO;
        for (final Movement m : movements) {
            if (m.date().isAfter(day)) {
                break;
            }
            if (m.runningBalance() != null) {
                balance = m.runningBalance();
            }
        }
        return balance;
    }

    static Statement statement(final OverdraftFacilityStore.Facility f, final List<Movement> movements, final LocalDate today,
            final int decimals) {
        if (f.billingDay() == null) {
            return null;
        }
        LocalDate date = onBillingDay(YearMonth.from(today), f.billingDay());
        if (date.isAfter(today)) {
            date = onBillingDay(YearMonth.from(today).minusMonths(1), f.billingDay());
        }
        if (!date.isAfter(f.startDate())) {
            return null;
        }
        final LocalDate statementDate = date;
        final BigDecimal drawn = endOfDay(movements, statementDate).negate().max(BigDecimal.ZERO);
        BigDecimal minimum = BigDecimal.ZERO;
        if (drawn.signum() > 0) {
            final BigDecimal byPercent = f.minRepaymentPercent() == null ? BigDecimal.ZERO
                    : drawn.multiply(f.minRepaymentPercent()).divide(BigDecimal.valueOf(100), decimals, RoundingMode.UP);
            final BigDecimal byAmount = f.minRepaymentAmount() == null ? BigDecimal.ZERO : f.minRepaymentAmount();
            minimum = byPercent.max(byAmount).min(drawn);
        }
        final BigDecimal paid = movements.stream()
                .filter(m -> m.type() == DEPOSIT && m.date().isAfter(statementDate) && !m.date().isAfter(today)).map(Movement::amount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        final LocalDate due = statementDate.plusDays(f.paymentDueDays() == null ? 14 : f.paymentDueDays());
        final BigDecimal shortfall = minimum.subtract(paid).max(BigDecimal.ZERO);
        final boolean pastDue = shortfall.signum() > 0 && today.isAfter(due);
        return new Statement(statementDate, drawn, minimum, due, paid, shortfall, pastDue,
                pastDue ? ChronoUnit.DAYS.between(due, today) : 0);
    }

    private static LocalDate onBillingDay(final YearMonth month, final int billingDay) {
        return month.atDay(Math.min(billingDay, month.lengthOfMonth()));
    }
}
