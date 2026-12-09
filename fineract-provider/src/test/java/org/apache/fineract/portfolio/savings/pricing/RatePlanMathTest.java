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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class RatePlanMathTest {

    private static final LocalDate JAN1 = LocalDate.of(2027, 1, 1);
    private static final BigDecimal NOMINAL = new BigDecimal("0.02");

    private static RatePlanMath.Plan flat(final long id, final LocalDate from, final String rate) {
        return new RatePlanMath.Plan(id, from, RatePlanMath.FLAT, new BigDecimal(rate), null, List.of(), null, null, null, null);
    }

    private static RatePlanMath.Plan tiered(final long id, final String method, final RatePlanMath.Tier... tiers) {
        return new RatePlanMath.Plan(id, JAN1, RatePlanMath.TIERED, null, method, List.of(tiers), null, null, null, null);
    }

    private static RatePlanMath.Tier tier(final String from, final String rate) {
        return new RatePlanMath.Tier(new BigDecimal(from), new BigDecimal(rate));
    }

    private static RatePlanMath.Plan indexed(final String margin, final String floor, final String cap) {
        return new RatePlanMath.Plan(9L, JAN1, RatePlanMath.INDEXED, null, null, List.of(), 1L, new BigDecimal(margin),
                floor == null ? null : new BigDecimal(floor), cap == null ? null : new BigDecimal(cap));
    }

    private static String cents(final BigDecimal value) {
        return value.setScale(2, RoundingMode.HALF_EVEN).toPlainString();
    }

    @Test
    void noPlanEarnsTheNominalRate() {
        final RatePlanMath math = new RatePlanMath(List.of(), List.of(), Map.of());
        // 10,000 at 2% for 365 of 365 days
        assertEquals("200.00", cents(math.interest(JAN1, 365, new BigDecimal("10000"), 365, NOMINAL)));
        assertNull(math.inForce(JAN1));
    }

    @Test
    void flatPlanReplacesTheNominalRateFromItsDate() {
        final RatePlanMath math = new RatePlanMath(List.of(), List.of(flat(1, JAN1.plusDays(10), "5")), Map.of());
        // 10 days at 2%, 355 at 5%, on 36,500 over a 365-day year: 20 + 1,775
        assertEquals("1795.00", cents(math.interest(JAN1, 365, new BigDecimal("36500"), 365, NOMINAL)));
    }

    @Test
    void anAccountPlanOverridesItsProductsAndAnEarlierProductPlanAppliesBeforeIt() {
        final RatePlanMath math = new RatePlanMath(List.of(flat(2, JAN1.plusDays(5), "10")), List.of(flat(1, JAN1, "4")), Map.of());
        assertEquals(1L, math.inForce(JAN1.plusDays(4)).id());
        assertEquals(2L, math.inForce(JAN1.plusDays(5)).id());
        // 5 days at 4% then 5 days at 10% on 36,500: 20 + 50
        assertEquals("70.00", cents(math.interest(JAN1, 10, new BigDecimal("36500"), 365, NOMINAL)));
    }

    @Test
    void aNominalAccountPlanTakesTheAccountOffItsProductsPlan() {
        final RatePlanMath.Plan nominal = new RatePlanMath.Plan(3L, JAN1, RatePlanMath.NOMINAL, null, null, List.of(), null, null, null,
                null);
        final RatePlanMath math = new RatePlanMath(List.of(nominal), List.of(flat(1, JAN1, "9")), Map.of());
        assertEquals("2.00", cents(math.interest(JAN1, 10, new BigDecimal("3650"), 365, NOMINAL)));
        assertNull(math.annualRate(JAN1, new BigDecimal("100")));
    }

    @Test
    void slabPaysTheWholeBalanceAtTheTierItReaches() {
        final RatePlanMath.Plan plan = tiered(1, RatePlanMath.SLAB, tier("0", "1"), tier("1000", "3"), tier("10000", "5"));
        final RatePlanMath math = new RatePlanMath(List.of(), List.of(plan), Map.of());
        assertEquals(0, new BigDecimal("1").compareTo(math.annualRate(JAN1, new BigDecimal("999.99"))));
        assertEquals(0, new BigDecimal("3").compareTo(math.annualRate(JAN1, new BigDecimal("1000"))));
        assertEquals(0, new BigDecimal("5").compareTo(math.annualRate(JAN1, new BigDecimal("20000"))));
        assertEquals("1000.00", cents(math.interest(JAN1, 365, new BigDecimal("20000"), 365, NOMINAL)));
    }

    @Test
    void bandPaysEachSliceAtItsOwnTier() {
        final RatePlanMath.Plan plan = tiered(1, RatePlanMath.BAND, tier("0", "1"), tier("1000", "3"), tier("10000", "5"));
        final RatePlanMath math = new RatePlanMath(List.of(), List.of(plan), Map.of());
        // 1,000 at 1% + 9,000 at 3% + 10,000 at 5% = 10 + 270 + 500
        assertEquals("780.00", cents(math.interest(JAN1, 365, new BigDecimal("20000"), 365, NOMINAL)));
        // below the second tier: only the first band
        assertEquals("5.00", cents(math.interest(JAN1, 365, new BigDecimal("500"), 365, NOMINAL)));
        assertEquals(0, new BigDecimal("3.9").compareTo(math.annualRate(JAN1, new BigDecimal("20000"))));
    }

    @Test
    void indexedFollowsTheIndexPlusMarginWithinTheFloorAndCap() {
        final Map<Long, List<RatePlanMath.IndexValue>> values = Map.of(1L,
                List.of(new RatePlanMath.IndexValue(JAN1.plusDays(10), new BigDecimal("4")),
                        new RatePlanMath.IndexValue(JAN1, new BigDecimal("2")),
                        new RatePlanMath.IndexValue(JAN1.plusDays(20), new BigDecimal("12"))));
        final RatePlanMath math = new RatePlanMath(List.of(), List.of(indexed("1.5", "3", "10")), values);
        // day 0-9: 2 + 1.5 = 3.5; day 10-19: 4 + 1.5 = 5.5; day 20+: 13.5 capped at 10
        assertEquals(0, new BigDecimal("3.5").compareTo(math.annualRate(JAN1, new BigDecimal("100"))));
        assertEquals(0, new BigDecimal("5.5").compareTo(math.annualRate(JAN1.plusDays(15), new BigDecimal("100"))));
        assertEquals(0, new BigDecimal("10").compareTo(math.annualRate(JAN1.plusDays(25), new BigDecimal("100"))));
        // 36,500 for 30 days: 10*3.5 + 10*5.5 + 10*10 = 35 + 55 + 100
        assertEquals("190.00", cents(math.interest(JAN1, 30, new BigDecimal("36500"), 365, NOMINAL)));
    }

    @Test
    void indexedHoldsTheFloorAndNeverGoesBelowZero() {
        final Map<Long, List<RatePlanMath.IndexValue>> values = Map.of(1L,
                List.of(new RatePlanMath.IndexValue(JAN1, new BigDecimal("-2"))));
        assertEquals(0, new BigDecimal("1")
                .compareTo(new RatePlanMath(List.of(), List.of(indexed("0", "1", null)), values).annualRate(JAN1, new BigDecimal("100"))));
        assertEquals(0, BigDecimal.ZERO.compareTo(
                new RatePlanMath(List.of(), List.of(indexed("0.5", null, null)), values).annualRate(JAN1, new BigDecimal("100"))));
    }

    @Test
    void aDayWithNoIndexValueEarnsTheNominalRate() {
        final Map<Long, List<RatePlanMath.IndexValue>> values = Map.of(1L,
                List.of(new RatePlanMath.IndexValue(JAN1.plusDays(5), new BigDecimal("8"))));
        final RatePlanMath math = new RatePlanMath(List.of(), List.of(indexed("0", null, null)), values);
        // 5 days at the nominal 2%, 5 at 8%, on 36,500: 10 + 40
        assertEquals("50.00", cents(math.interest(JAN1, 10, new BigDecimal("36500"), 365, NOMINAL)));
    }

    @Test
    void zeroOrNegativeBalancesAndNoDaysEarnNothing() {
        final RatePlanMath math = new RatePlanMath(List.of(), List.of(flat(1, JAN1, "5")), Map.of());
        assertEquals(0, BigDecimal.ZERO.compareTo(math.interest(JAN1, 10, BigDecimal.ZERO, 365, NOMINAL)));
        assertEquals(0, BigDecimal.ZERO.compareTo(math.interest(JAN1, 10, new BigDecimal("-50"), 365, NOMINAL)));
        assertEquals(0, BigDecimal.ZERO.compareTo(math.interest(JAN1, 0, new BigDecimal("50"), 365, NOMINAL)));
    }

    @Test
    void aSpanStartingOnAPlansDateUsesThatPlan() {
        final RatePlanMath math = new RatePlanMath(List.of(), List.of(flat(1, JAN1, "3"), flat(2, JAN1.plusDays(3), "6")), Map.of());
        assertEquals("18.00", cents(math.interest(JAN1.plusDays(3), 3, new BigDecimal("36500"), 365, NOMINAL)));
    }
}
