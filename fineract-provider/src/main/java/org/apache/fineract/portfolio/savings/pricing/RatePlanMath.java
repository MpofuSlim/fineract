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
package org.apache.fineract.portfolio.savings.pricing;

import java.math.BigDecimal;
import java.math.MathContext;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import org.apache.fineract.portfolio.savings.domain.interest.InterestRatePlan;

/**
 * The interest a savings account earns under its dated rate plans. Each day takes the account's own plan in force that
 * day (the latest with an effective date on or before it), else its product's, else the account's nominal rate. A plan
 * pays a FLAT rate, a TIERED rate by balance (SLAB: the whole balance at the rate of the tier it reaches; BAND: each
 * slice of the balance at its own tier's rate), an INDEXED rate (the index's value that day plus a margin, held between
 * a floor and a cap; a day with no index value earns the nominal rate), or NOMINAL (the account's own rate, to take one
 * account off its product's plan). Interest for a day is the balance times the annual rate over the days in the year,
 * as Fineract computes it without a plan.
 */
public final class RatePlanMath implements InterestRatePlan {

    public static final String FLAT = "FLAT";
    public static final String TIERED = "TIERED";
    public static final String INDEXED = "INDEXED";
    public static final String NOMINAL = "NOMINAL";
    public static final String SLAB = "SLAB";
    public static final String BAND = "BAND";
    private static final MathContext MC = MathContext.DECIMAL64;
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    public record Tier(BigDecimal fromBalance, BigDecimal rate) {
    }

    public record Plan(Long id, LocalDate effectiveFrom, String kind, BigDecimal rate, String tierMethod, List<Tier> tiers, Long indexId,
            BigDecimal margin, BigDecimal floor, BigDecimal cap) {
    }

    public record IndexValue(LocalDate effectiveFrom, BigDecimal value) {
    }

    private final List<Plan> accountPlans;
    private final List<Plan> productPlans;
    private final Map<Long, List<IndexValue>> indexValues;

    /** Plans and index values in any order; they are sorted by effective date here. */
    public RatePlanMath(final List<Plan> accountPlans, final List<Plan> productPlans, final Map<Long, List<IndexValue>> indexValues) {
        this.accountPlans = sorted(accountPlans);
        this.productPlans = sorted(productPlans);
        this.indexValues = indexValues.entrySet().stream().collect(java.util.stream.Collectors.toMap(Map.Entry::getKey,
                e -> e.getValue().stream().sorted(Comparator.comparing(IndexValue::effectiveFrom)).toList()));
    }

    public boolean isEmpty() {
        return this.accountPlans.isEmpty() && this.productPlans.isEmpty();
    }

    /** The plan in force on a day, or null when the account earns its nominal rate. */
    public Plan inForce(final LocalDate day) {
        final Plan own = latestOnOrBefore(this.accountPlans, day);
        return own != null ? own : latestOnOrBefore(this.productPlans, day);
    }

    /** The annual rate, in percent, that a balance earns on a day; null when it earns the nominal rate. */
    public BigDecimal annualRate(final LocalDate day, final BigDecimal balance) {
        final Plan plan = inForce(day);
        if (plan == null || balance.signum() <= 0) {
            return plan == null ? null : BigDecimal.ZERO;
        }
        final BigDecimal yearly = yearlyInterest(plan, day, balance);
        return yearly == null ? null : yearly.multiply(HUNDRED).divide(balance, MC);
    }

    @Override
    public BigDecimal interest(final LocalDate from, final int days, final BigDecimal balance, final long daysInYear,
            final BigDecimal nominalRateAsFraction) {
        if (days <= 0 || balance.signum() <= 0) {
            return BigDecimal.ZERO;
        }
        final LocalDate end = from.plusDays(days);
        BigDecimal interest = BigDecimal.ZERO;
        LocalDate start = from;
        for (final LocalDate change : changesWithin(from, end)) {
            interest = interest.add(span(start, change, balance, daysInYear, nominalRateAsFraction));
            start = change;
        }
        return interest.add(span(start, end, balance, daysInYear, nominalRateAsFraction));
    }

    /** Interest from start (inclusive) to end (exclusive), over which neither the plan nor any index value changes. */
    private BigDecimal span(final LocalDate start, final LocalDate end, final BigDecimal balance, final long daysInYear,
            final BigDecimal nominalRateAsFraction) {
        final long days = end.toEpochDay() - start.toEpochDay();
        if (days <= 0) {
            return BigDecimal.ZERO;
        }
        final Plan plan = inForce(start);
        BigDecimal yearly = plan == null ? null : yearlyInterest(plan, start, balance);
        if (yearly == null) {
            yearly = balance.multiply(nominalRateAsFraction, MC);
        }
        return yearly.multiply(BigDecimal.valueOf(days), MC).divide(BigDecimal.valueOf(daysInYear), MC);
    }

    /** A year's interest on a balance under a plan on a day; null when the day falls back to the nominal rate. */
    private BigDecimal yearlyInterest(final Plan plan, final LocalDate day, final BigDecimal balance) {
        switch (plan.kind()) {
            case FLAT -> {
                return balance.multiply(plan.rate(), MC).divide(HUNDRED, MC);
            }
            case TIERED -> {
                return BAND.equals(plan.tierMethod()) ? banded(plan.tiers(), balance) : slab(plan.tiers(), balance);
            }
            case INDEXED -> {
                final BigDecimal value = indexValueOn(plan.indexId(), day);
                if (value == null) {
                    return null;
                }
                return balance.multiply(indexed(plan, value), MC).divide(HUNDRED, MC);
            }
            default -> {
                return null;
            }
        }
    }

    /**
     * The rate an index value gives under a plan: value plus margin, held between the floor and the cap, never below
     * zero.
     */
    public static BigDecimal indexed(final Plan plan, final BigDecimal value) {
        BigDecimal rate = value.add(plan.margin() == null ? BigDecimal.ZERO : plan.margin());
        if (plan.floor() != null && rate.compareTo(plan.floor()) < 0) {
            rate = plan.floor();
        }
        if (plan.cap() != null && rate.compareTo(plan.cap()) > 0) {
            rate = plan.cap();
        }
        return rate.signum() < 0 ? BigDecimal.ZERO : rate;
    }

    static BigDecimal slab(final List<Tier> tiers, final BigDecimal balance) {
        BigDecimal rate = BigDecimal.ZERO;
        for (final Tier tier : tiers) {
            if (balance.compareTo(tier.fromBalance()) >= 0) {
                rate = tier.rate();
            }
        }
        return balance.multiply(rate, MC).divide(HUNDRED, MC);
    }

    static BigDecimal banded(final List<Tier> tiers, final BigDecimal balance) {
        BigDecimal yearly = BigDecimal.ZERO;
        for (int i = 0; i < tiers.size(); i++) {
            final Tier tier = tiers.get(i);
            if (balance.compareTo(tier.fromBalance()) <= 0) {
                break;
            }
            final BigDecimal top = i + 1 < tiers.size() ? tiers.get(i + 1).fromBalance().min(balance) : balance;
            yearly = yearly.add(top.subtract(tier.fromBalance()).multiply(tier.rate(), MC).divide(HUNDRED, MC));
        }
        return yearly;
    }

    private BigDecimal indexValueOn(final Long indexId, final LocalDate day) {
        final List<IndexValue> values = this.indexValues.get(indexId);
        if (values == null) {
            return null;
        }
        IndexValue found = null;
        for (final IndexValue value : values) {
            if (value.effectiveFrom().isAfter(day)) {
                break;
            }
            found = value;
        }
        return found == null ? null : found.value();
    }

    /** The days strictly inside (from, end) on which a plan or an index value takes effect. */
    private List<LocalDate> changesWithin(final LocalDate from, final LocalDate end) {
        final TreeSet<LocalDate> changes = new TreeSet<>();
        this.accountPlans.forEach(p -> changes.add(p.effectiveFrom()));
        this.productPlans.forEach(p -> changes.add(p.effectiveFrom()));
        this.indexValues.values().forEach(vs -> vs.forEach(v -> changes.add(v.effectiveFrom())));
        return new ArrayList<>(changes.subSet(from, false, end, false));
    }

    private static Plan latestOnOrBefore(final List<Plan> plans, final LocalDate day) {
        Plan found = null;
        for (final Plan plan : plans) {
            if (plan.effectiveFrom().isAfter(day)) {
                break;
            }
            found = plan;
        }
        return found;
    }

    private static List<Plan> sorted(final List<Plan> plans) {
        return plans.stream().sorted(Comparator.comparing(Plan::effectiveFrom)).toList();
    }
}
