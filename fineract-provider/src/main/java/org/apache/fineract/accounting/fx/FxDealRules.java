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
package org.apache.fineract.accounting.fx;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.Map;
import java.util.Set;

/** The pure rules of rates given by hand (rows 139, 167): rate overrides on conversions, and forex deals. */
public final class FxDealRules {

    public static final String SPOT = "SPOT";
    public static final String FORWARD = "FORWARD";
    public static final Set<String> DEAL_TYPES = Set.of(SPOT, FORWARD);

    public static final String CAPTURED = "CAPTURED";
    public static final String VERIFIED = "VERIFIED";
    public static final String SETTLED = "SETTLED";
    public static final String CANCELLED = "CANCELLED";

    public static final String PENDING = "PENDING";
    public static final String APPROVED = "APPROVED";
    public static final String REJECTED = "REJECTED";

    /** A spot deal settles at most this many days after it is traded; a forward deal later. */
    public static final int SPOT_DAYS = 2;

    private static final MathContext MC = new MathContext(34);
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    /** The statuses a deal moves to, from each status it can leave. */
    private static final Map<String, Set<String>> MOVES = Map.of(CAPTURED, Set.of(VERIFIED, CANCELLED), VERIFIED,
            Set.of(SETTLED, CANCELLED));

    private FxDealRules() {}

    /**
     * The amount on the other side at a rate quoted base to quote (1 base = rate quote), rounded half-even to the other
     * currency's decimals.
     *
     * @param givenIsBase
     *            whether the amount given is in the base currency
     */
    public static BigDecimal counterAmount(final boolean givenIsBase, final BigDecimal given, final BigDecimal rate, final int decimals) {
        final BigDecimal exact = givenIsBase ? given.multiply(rate, MC) : given.divide(rate, MC);
        return exact.setScale(decimals, RoundingMode.HALF_EVEN);
    }

    /** How far a rate is from a reference rate, in percent of the reference, to 4 decimals: positive above it. */
    public static BigDecimal deviationPercent(final BigDecimal rate, final BigDecimal reference) {
        return rate.subtract(reference).multiply(HUNDRED).divide(reference, 4, RoundingMode.HALF_EVEN);
    }

    /** Whether a deviation is within a tolerance either way; no tolerance allows any. */
    public static boolean withinTolerance(final BigDecimal deviation, final BigDecimal tolerance) {
        return tolerance == null || deviation.abs().compareTo(tolerance) <= 0;
    }

    /** A spot deal's value date is at most two days after its trade date; a forward deal's is later. */
    public static boolean valueDateFits(final String dealType, final LocalDate tradeDate, final LocalDate valueDate) {
        final boolean withinSpot = !valueDate.isAfter(tradeDate.plusDays(SPOT_DAYS));
        return SPOT.equals(dealType) ? withinSpot : !withinSpot;
    }

    /** Whether a deal in one status can move to another. */
    public static boolean canMove(final String from, final String to) {
        return MOVES.getOrDefault(from, Set.of()).contains(to);
    }
}
