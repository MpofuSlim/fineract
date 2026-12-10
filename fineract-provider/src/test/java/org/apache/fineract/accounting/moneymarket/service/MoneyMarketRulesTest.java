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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.apache.fineract.accounting.moneymarket.service.MoneyMarketRules.LadderRow;
import org.apache.fineract.accounting.moneymarket.service.MoneyMarketRules.LivePosition;
import org.junit.jupiter.api.Test;

class MoneyMarketRulesTest {

    private static final LocalDate VALUE = LocalDate.of(2026, 10, 1);
    private static final LocalDate MATURITY = LocalDate.of(2026, 12, 31);

    @Test
    void simpleInterestOnEitherDayCount() {
        final BigDecimal principal = new BigDecimal("1000000");
        final long days = MoneyMarketRules.days(VALUE, MATURITY);
        assertEquals(91, days);
        assertEquals(new BigDecimal("24931.51"), MoneyMarketRules.interest(principal, BigDecimal.TEN, days, "ACT_365", 2));
        assertEquals(new BigDecimal("25277.78"), MoneyMarketRules.interest(principal, BigDecimal.TEN, days, "ACT_360", 2));
        assertEquals(new BigDecimal("24932"), MoneyMarketRules.interest(principal, BigDecimal.TEN, days, "ACT_365", 0));
    }

    @Test
    void interestAccruesStraightLineAndIsAllThereAtMaturity() {
        final BigDecimal interest = new BigDecimal("24931.51");
        assertEquals(new BigDecimal("0.00"), MoneyMarketRules.accruedBy(interest, VALUE, MATURITY, VALUE, 2));
        assertEquals(new BigDecimal("0.00"), MoneyMarketRules.accruedBy(interest, VALUE, MATURITY, VALUE.minusDays(3), 2));
        // 30 of 91 days
        assertEquals(new BigDecimal("8219.18"), MoneyMarketRules.accruedBy(interest, VALUE, MATURITY, LocalDate.of(2026, 10, 31), 2));
        assertEquals(interest, MoneyMarketRules.accruedBy(interest, VALUE, MATURITY, MATURITY, 2));
        assertEquals(interest, MoneyMarketRules.accruedBy(interest, VALUE, MATURITY, MATURITY.plusDays(5), 2));
    }

    @Test
    void aDealMovesOneWay() {
        assertNull(MoneyMarketRules.transitionProblem("CAPTURED", "VERIFIED"));
        assertNull(MoneyMarketRules.transitionProblem("VERIFIED", "SETTLED"));
        assertNull(MoneyMarketRules.transitionProblem("SETTLED", "MATURED"));
        assertNull(MoneyMarketRules.transitionProblem("CAPTURED", "CANCELLED"));
        assertNull(MoneyMarketRules.transitionProblem("VERIFIED", "CANCELLED"));
        assertEquals("Only a verified deal is settled; this one is CAPTURED.", MoneyMarketRules.transitionProblem("CAPTURED", "SETTLED"));
        assertNotNull(MoneyMarketRules.transitionProblem("SETTLED", "CANCELLED"));
        assertNotNull(MoneyMarketRules.transitionProblem("MATURED", "MATURED"));
    }

    @Test
    void theLadderBucketsByDaysToMaturityWithARunningGap() {
        final LocalDate asOf = LocalDate.of(2026, 12, 10);
        assertEquals("PAST_DUE", MoneyMarketRules.bucket(asOf, asOf.minusDays(1)));
        assertEquals("OVERNIGHT", MoneyMarketRules.bucket(asOf, asOf.plusDays(1)));
        assertEquals("UP_TO_7_DAYS", MoneyMarketRules.bucket(asOf, asOf.plusDays(7)));
        assertEquals("UP_TO_1_MONTH", MoneyMarketRules.bucket(asOf, asOf.plusDays(21)));
        assertEquals("UP_TO_1_YEAR", MoneyMarketRules.bucket(asOf, asOf.plusDays(300)));
        assertEquals("OVER_1_YEAR", MoneyMarketRules.bucket(asOf, asOf.plusDays(400)));
        final List<LadderRow> ladder = MoneyMarketRules
                .ladder(List.of(new LivePosition("PLACEMENT", new BigDecimal("500"), asOf.plusDays(1)),
                        new LivePosition("BORROWING", new BigDecimal("800"), asOf.plusDays(5)),
                        new LivePosition("PLACEMENT", new BigDecimal("1000"), asOf.plusDays(60))), asOf);
        assertEquals(MoneyMarketRules.BUCKETS, ladder.stream().map(LadderRow::bucket).toList());
        assertEquals(new BigDecimal("500"), ladder.get(1).gap());
        assertEquals(new BigDecimal("-800"), ladder.get(2).gap());
        assertEquals(new BigDecimal("-300"), ladder.get(2).cumulativeGap());
        assertEquals(new BigDecimal("700"), ladder.get(7).cumulativeGap());
    }

    @Test
    void headroomIsTheLimitLessWhatIsOut() {
        assertNull(MoneyMarketRules.headroom(null, BigDecimal.TEN));
        assertEquals(new BigDecimal("40"), MoneyMarketRules.headroom(new BigDecimal("100"), new BigDecimal("60")));
        assertEquals(new BigDecimal("100"), MoneyMarketRules.headroom(new BigDecimal("100"), null));
    }
}
