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
package org.apache.fineract.accounting.securities.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

/**
 * The pure rules of treasury bills and bonds (row 168).
 *
 * <p>
 * A position is held at amortised cost: what was paid for it, moved in a straight line to its face value (nominal) by
 * maturity. A bill is bought at a discount, so its carrying amount rises to the nominal; a bond bought above par falls
 * to it. A bond also earns a coupon, accrued daily on the day count, and paid on its coupon dates, which run back from
 * maturity every 12 / frequency months.
 */
public final class SecurityRules {

    public static final String TREASURY_BILL = "TREASURY_BILL";
    public static final String BOND = "BOND";
    public static final Set<String> TYPES = Set.of(TREASURY_BILL, BOND);
    public static final Set<Integer> FREQUENCIES = Set.of(1, 2, 4, 12);

    public static final String ACT_365 = "ACT_365";
    public static final String ACT_360 = "ACT_360";
    public static final Set<String> DAY_COUNTS = Set.of(ACT_365, ACT_360);

    public static final String BUY = "BUY";
    public static final String SELL = "SELL";
    public static final Set<String> SIDES = Set.of(BUY, SELL);

    public static final String CAPTURED = "CAPTURED";
    public static final String VERIFIED = "VERIFIED";
    public static final String SETTLED = "SETTLED";
    public static final String CANCELLED = "CANCELLED";

    public static final String OPEN = "OPEN";
    public static final String CLOSED = "CLOSED";

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    private SecurityRules() {}

    public static int basis(final String dayCount) {
        return ACT_360.equals(dayCount) ? 360 : 365;
    }

    public static long days(final LocalDate from, final LocalDate to) {
        return ChronoUnit.DAYS.between(from, to);
    }

    /** What a nominal amount costs at a price in percent of face value. */
    public static BigDecimal consideration(final BigDecimal nominal, final BigDecimal pricePercent, final int scale) {
        return nominal.multiply(pricePercent).divide(HUNDRED, scale, RoundingMode.HALF_UP);
    }

    /** One coupon on a nominal amount: the annual rate divided by the number of coupons a year. */
    public static BigDecimal coupon(final BigDecimal nominal, final BigDecimal ratePercent, final int frequency, final int scale) {
        return nominal.multiply(ratePercent).divide(HUNDRED.multiply(BigDecimal.valueOf(frequency)), scale, RoundingMode.HALF_UP);
    }

    /** The coupon accrued on a nominal amount over a number of days, on the day count. */
    public static BigDecimal accrued(final BigDecimal nominal, final BigDecimal ratePercent, final long days, final String dayCount,
            final int scale) {
        if (days <= 0 || ratePercent.signum() == 0) {
            return BigDecimal.ZERO.setScale(scale, RoundingMode.HALF_UP);
        }
        return nominal.multiply(ratePercent).multiply(BigDecimal.valueOf(days)).divide(BigDecimal.valueOf(100L * basis(dayCount)), scale,
                RoundingMode.HALF_UP);
    }

    /** A bond's coupon dates after its issue date, oldest first: back from maturity every 12 / frequency months. */
    public static List<LocalDate> couponDates(final LocalDate issueDate, final LocalDate maturityDate, final int frequency) {
        final List<LocalDate> dates = new ArrayList<>();
        final int months = 12 / frequency;
        LocalDate date = maturityDate;
        for (int n = 1; date.isAfter(issueDate); n++) {
            dates.add(date);
            date = maturityDate.minusMonths((long) months * n);
        }
        Collections.reverse(dates);
        return dates;
    }

    /** The last coupon date on or before a date, or the issue date when none has passed. */
    public static LocalDate previousCoupon(final LocalDate issueDate, final LocalDate maturityDate, final int frequency,
            final LocalDate date) {
        LocalDate previous = issueDate;
        for (final LocalDate coupon : couponDates(issueDate, maturityDate, frequency)) {
            if (coupon.isAfter(date)) {
                break;
            }
            previous = coupon;
        }
        return previous;
    }

    /** The first coupon date after a date, or null when none is left. */
    public static LocalDate nextCoupon(final LocalDate issueDate, final LocalDate maturityDate, final int frequency, final LocalDate date) {
        for (final LocalDate coupon : couponDates(issueDate, maturityDate, frequency)) {
            if (coupon.isAfter(date)) {
                return coupon;
            }
        }
        return null;
    }

    /**
     * How much the carrying amount moves from {@code from} to {@code to}: the rest of the way to the nominal, spread in
     * a straight line over the days left to maturity. Positive for a discount, negative for a premium; the whole of
     * what is left once the date reaches maturity.
     */
    public static BigDecimal amortisation(final BigDecimal carrying, final BigDecimal nominal, final LocalDate from, final LocalDate to,
            final LocalDate maturityDate, final int scale) {
        final BigDecimal left = nominal.subtract(carrying);
        if (!to.isAfter(from) || left.signum() == 0) {
            return BigDecimal.ZERO.setScale(scale, RoundingMode.HALF_UP);
        }
        if (!to.isBefore(maturityDate) || !from.isBefore(maturityDate)) {
            return left.setScale(scale, RoundingMode.HALF_UP);
        }
        return left.multiply(BigDecimal.valueOf(days(from, to))).divide(BigDecimal.valueOf(days(from, maturityDate)), scale,
                RoundingMode.HALF_UP);
    }

    /** A share of an amount, in proportion to part of a whole: what a partial sale takes out of a position. */
    public static BigDecimal share(final BigDecimal amount, final BigDecimal part, final BigDecimal whole, final int scale) {
        if (part.compareTo(whole) >= 0) {
            return amount.setScale(scale, RoundingMode.HALF_UP);
        }
        return amount.multiply(part).divide(whole, scale, RoundingMode.HALF_UP);
    }

    /** Why a trade cannot move to a status, or null when it can. */
    public static String transitionProblem(final String from, final String to) {
        final boolean allowed = switch (to) {
            case VERIFIED -> CAPTURED.equals(from);
            case SETTLED -> VERIFIED.equals(from);
            case CANCELLED -> CAPTURED.equals(from) || VERIFIED.equals(from);
            default -> false;
        };
        if (allowed) {
            return null;
        }
        return switch (to) {
            case VERIFIED -> "Only a captured trade is verified; this one is " + from + ".";
            case SETTLED -> "Only a verified trade is settled; this one is " + from + ".";
            case CANCELLED -> "A trade is cancelled before it is settled; this one is " + from + ".";
            default -> "A trade cannot become " + to + ".";
        };
    }
}
