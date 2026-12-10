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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

class SecurityRulesTest {

    private static final LocalDate ISSUE = LocalDate.of(2026, 1, 15);
    private static final LocalDate MATURITY = LocalDate.of(2028, 1, 15);

    @Test
    void considerationIsNominalTimesPrice() {
        assertEquals(new BigDecimal("97500.00"), SecurityRules.consideration(new BigDecimal("100000"), new BigDecimal("97.5"), 2));
        assertEquals(new BigDecimal("101250.00"), SecurityRules.consideration(new BigDecimal("100000"), new BigDecimal("101.25"), 2));
    }

    @Test
    void couponDatesRunBackFromMaturity() {
        assertEquals(List.of(LocalDate.of(2026, 7, 15), LocalDate.of(2027, 1, 15), LocalDate.of(2027, 7, 15), MATURITY),
                SecurityRules.couponDates(ISSUE, MATURITY, 2));
        assertEquals(List.of(LocalDate.of(2027, 1, 15), MATURITY), SecurityRules.couponDates(ISSUE, MATURITY, 1));
        // a short first period: the first coupon comes sooner than a full period after issue
        assertEquals(List.of(LocalDate.of(2026, 9, 30), LocalDate.of(2027, 3, 31)),
                SecurityRules.couponDates(LocalDate.of(2026, 6, 1), LocalDate.of(2027, 3, 31), 2));
    }

    @Test
    void previousAndNextCoupon() {
        assertEquals(ISSUE, SecurityRules.previousCoupon(ISSUE, MATURITY, 2, LocalDate.of(2026, 3, 1)));
        assertEquals(LocalDate.of(2026, 7, 15), SecurityRules.previousCoupon(ISSUE, MATURITY, 2, LocalDate.of(2026, 7, 15)));
        assertEquals(LocalDate.of(2027, 1, 15), SecurityRules.nextCoupon(ISSUE, MATURITY, 2, LocalDate.of(2026, 7, 15)));
        assertNull(SecurityRules.nextCoupon(ISSUE, MATURITY, 2, MATURITY));
    }

    @Test
    void couponAndAccrual() {
        assertEquals(new BigDecimal("6000.00"), SecurityRules.coupon(new BigDecimal("100000"), new BigDecimal("12"), 2, 2));
        // 73 days at 12% on 100,000, ACT/365
        assertEquals(new BigDecimal("2400.00"), SecurityRules.accrued(new BigDecimal("100000"), new BigDecimal("12"), 73, "ACT_365", 2));
        assertEquals(new BigDecimal("0.00"), SecurityRules.accrued(new BigDecimal("100000"), new BigDecimal("12"), 0, "ACT_365", 2));
        assertEquals(new BigDecimal("2433.33"), SecurityRules.accrued(new BigDecimal("100000"), new BigDecimal("12"), 73, "ACT_360", 2));
    }

    @Test
    void amortisationIsAStraightLineToTheNominal() {
        final LocalDate from = LocalDate.of(2026, 1, 1);
        final LocalDate maturity = LocalDate.of(2026, 4, 11); // 100 days
        // a discount: 9,000 left over 100 days, 25 days of it
        assertEquals(new BigDecimal("2250.00"),
                SecurityRules.amortisation(new BigDecimal("91000"), new BigDecimal("100000"), from, from.plusDays(25), maturity, 2));
        // a premium amortises down
        assertEquals(new BigDecimal("-500.00"),
                SecurityRules.amortisation(new BigDecimal("102000"), new BigDecimal("100000"), from, from.plusDays(25), maturity, 2));
        // all that is left at maturity, and nothing backwards
        assertEquals(new BigDecimal("9000.00"),
                SecurityRules.amortisation(new BigDecimal("91000"), new BigDecimal("100000"), from, maturity, maturity, 2));
        assertEquals(new BigDecimal("0.00"),
                SecurityRules.amortisation(new BigDecimal("91000"), new BigDecimal("100000"), from, from, maturity, 2));
        // step by step lands on the nominal exactly
        BigDecimal carrying = new BigDecimal("91000.00");
        LocalDate at = from;
        for (final LocalDate next : List.of(from.plusDays(7), from.plusDays(31), from.plusDays(64), from.plusDays(99), maturity)) {
            carrying = carrying.add(SecurityRules.amortisation(carrying, new BigDecimal("100000"), at, next, maturity, 2));
            at = next;
        }
        assertEquals(new BigDecimal("100000.00"), carrying);
    }

    @Test
    void aShareIsProportionalAndTheWholeTakesAll() {
        assertEquals(new BigDecimal("39000.00"),
                SecurityRules.share(new BigDecimal("97500"), new BigDecimal("40000"), new BigDecimal("100000"), 2));
        assertEquals(new BigDecimal("97500.00"),
                SecurityRules.share(new BigDecimal("97500"), new BigDecimal("100000"), new BigDecimal("100000"), 2));
    }

    @Test
    void tradesMoveForwardOnly() {
        assertNull(SecurityRules.transitionProblem(SecurityRules.CAPTURED, SecurityRules.VERIFIED));
        assertNull(SecurityRules.transitionProblem(SecurityRules.VERIFIED, SecurityRules.SETTLED));
        assertNull(SecurityRules.transitionProblem(SecurityRules.VERIFIED, SecurityRules.CANCELLED));
        assertEquals("Only a verified trade is settled; this one is CAPTURED.",
                SecurityRules.transitionProblem(SecurityRules.CAPTURED, SecurityRules.SETTLED));
        assertEquals("A trade is cancelled before it is settled; this one is SETTLED.",
                SecurityRules.transitionProblem(SecurityRules.SETTLED, SecurityRules.CANCELLED));
    }
}
