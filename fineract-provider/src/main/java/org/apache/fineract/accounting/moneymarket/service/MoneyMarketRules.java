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
package org.apache.fineract.accounting.moneymarket.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The arithmetic and the life cycle of a money market deal (row 166). No database, no Spring. */
public final class MoneyMarketRules {

    public static final String PLACEMENT = "PLACEMENT";
    public static final String BORROWING = "BORROWING";
    public static final Set<String> DEAL_TYPES = Set.of(PLACEMENT, BORROWING);

    public static final String ACT_365 = "ACT_365";
    public static final String ACT_360 = "ACT_360";
    public static final Set<String> DAY_COUNTS = Set.of(ACT_365, ACT_360);

    public static final String CAPTURED = "CAPTURED";
    public static final String VERIFIED = "VERIFIED";
    public static final String SETTLED = "SETTLED";
    public static final String MATURED = "MATURED";
    public static final String CANCELLED = "CANCELLED";

    public static final Set<String> COUNTERPARTY_TYPES = Set.of("BANK", "CENTRAL_BANK", "FINANCIAL_INSTITUTION", "CORPORATE", "GOVERNMENT");

    /** The maturity ladder's buckets, by days from the date to maturity. PAST_DUE: matured, not yet processed. */
    public static final List<String> BUCKETS = List.of("PAST_DUE", "OVERNIGHT", "UP_TO_7_DAYS", "UP_TO_1_MONTH", "UP_TO_3_MONTHS",
            "UP_TO_6_MONTHS", "UP_TO_1_YEAR", "OVER_1_YEAR");

    private MoneyMarketRules() {}

    public static int basis(final String dayCount) {
        return ACT_360.equals(dayCount) ? 360 : 365;
    }

    public static long days(final LocalDate from, final LocalDate to) {
        return ChronoUnit.DAYS.between(from, to);
    }

    /** Simple interest: principal x rate% x days / basis, to the currency's decimal places. */
    public static BigDecimal interest(final BigDecimal principal, final BigDecimal ratePercent, final long days, final String dayCount,
            final int scale) {
        return principal.multiply(ratePercent).multiply(BigDecimal.valueOf(days)).divide(BigDecimal.valueOf(100L * basis(dayCount)), scale,
                RoundingMode.HALF_UP);
    }

    /**
     * The interest earned (or owed) by the date, straight-line over the deal's days: nothing before the value date, all
     * of it from maturity.
     */
    public static BigDecimal accruedBy(final BigDecimal totalInterest, final LocalDate valueDate, final LocalDate maturityDate,
            final LocalDate asOf, final int scale) {
        if (!asOf.isAfter(valueDate)) {
            return BigDecimal.ZERO.setScale(scale, RoundingMode.HALF_UP);
        }
        if (!asOf.isBefore(maturityDate)) {
            return totalInterest.setScale(scale, RoundingMode.HALF_UP);
        }
        final long total = days(valueDate, maturityDate);
        return totalInterest.multiply(BigDecimal.valueOf(days(valueDate, asOf))).divide(BigDecimal.valueOf(total), scale,
                RoundingMode.HALF_UP);
    }

    /** Why a deal cannot move from one status to another, or null when it can. */
    public static String transitionProblem(final String from, final String to) {
        final boolean allowed = switch (to) {
            case VERIFIED -> CAPTURED.equals(from);
            case SETTLED -> VERIFIED.equals(from);
            case MATURED -> SETTLED.equals(from);
            case CANCELLED -> CAPTURED.equals(from) || VERIFIED.equals(from);
            default -> false;
        };
        if (allowed) {
            return null;
        }
        return switch (to) {
            case VERIFIED -> "Only a captured deal is verified; this one is " + from + ".";
            case SETTLED -> "Only a verified deal is settled; this one is " + from + ".";
            case MATURED -> "Only a settled deal matures; this one is " + from + ".";
            case CANCELLED -> "A deal is cancelled before it is settled; this one is " + from + ".";
            default -> "A deal cannot become " + to + ".";
        };
    }

    /** What may still be placed with a counterparty: its limit less what is out, null when it has no limit. */
    public static BigDecimal headroom(final BigDecimal limit, final BigDecimal outstanding) {
        return limit == null ? null : limit.subtract(outstanding == null ? BigDecimal.ZERO : outstanding);
    }

    public static String bucket(final LocalDate asOf, final LocalDate maturity) {
        final long days = days(asOf, maturity);
        if (days < 0) {
            return "PAST_DUE";
        }
        if (days <= 1) {
            return "OVERNIGHT";
        }
        if (days <= 7) {
            return "UP_TO_7_DAYS";
        }
        if (days <= 31) {
            return "UP_TO_1_MONTH";
        }
        if (days <= 92) {
            return "UP_TO_3_MONTHS";
        }
        if (days <= 183) {
            return "UP_TO_6_MONTHS";
        }
        if (days <= 366) {
            return "UP_TO_1_YEAR";
        }
        return "OVER_1_YEAR";
    }

    /** A live deal for the ladder: its type, what is out and when it comes back. */
    public record LivePosition(String dealType, BigDecimal principal, LocalDate maturityDate) {
    }

    public record LadderRow(String bucket, BigDecimal placements, BigDecimal borrowings, BigDecimal gap, BigDecimal cumulativeGap) {
    }

    /** Placements and borrowings by when they mature, with the gap and the running gap, every bucket present. */
    public static List<LadderRow> ladder(final List<LivePosition> positions, final LocalDate asOf) {
        final Map<String, BigDecimal[]> sums = new LinkedHashMap<>();
        for (final String bucket : BUCKETS) {
            sums.put(bucket, new BigDecimal[] { BigDecimal.ZERO, BigDecimal.ZERO });
        }
        for (final LivePosition position : positions) {
            final BigDecimal[] sum = sums.get(bucket(asOf, position.maturityDate()));
            final int side = PLACEMENT.equals(position.dealType()) ? 0 : 1;
            sum[side] = sum[side].add(position.principal());
        }
        final List<LadderRow> rows = new ArrayList<>();
        BigDecimal cumulative = BigDecimal.ZERO;
        for (final Map.Entry<String, BigDecimal[]> entry : sums.entrySet()) {
            final BigDecimal gap = entry.getValue()[0].subtract(entry.getValue()[1]);
            cumulative = cumulative.add(gap);
            rows.add(new LadderRow(entry.getKey(), entry.getValue()[0], entry.getValue()[1], gap, cumulative));
        }
        return rows;
    }
}
