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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;

class FxDealRulesTest {

    @Test
    void theOtherSideFollowsTheRateEitherWay() {
        // 1 USD = 26.5 ZWG: buying 1,000 USD costs 26,500 ZWG; buying 26,500 ZWG costs 1,000 USD
        assertEquals(new BigDecimal("26500.00"), FxDealRules.counterAmount(true, new BigDecimal("1000"), new BigDecimal("26.5"), 2));
        assertEquals(new BigDecimal("1000.00"), FxDealRules.counterAmount(false, new BigDecimal("26500"), new BigDecimal("26.5"), 2));
        // rounded half-even to the other currency's decimals
        assertEquals(new BigDecimal("33.33"), FxDealRules.counterAmount(false, new BigDecimal("100"), new BigDecimal("3"), 2));
        assertEquals(new BigDecimal("4"), FxDealRules.counterAmount(true, new BigDecimal("3"), new BigDecimal("1.25"), 0));
    }

    @Test
    void deviationIsAPercentOfTheReference() {
        assertEquals(new BigDecimal("2.0000"), FxDealRules.deviationPercent(new BigDecimal("25.5"), new BigDecimal("25")));
        assertEquals(new BigDecimal("-4.0000"), FxDealRules.deviationPercent(new BigDecimal("24"), new BigDecimal("25")));
        assertEquals(new BigDecimal("0.0000"), FxDealRules.deviationPercent(new BigDecimal("25"), new BigDecimal("25.0")));
    }

    @Test
    void toleranceIsEitherWayAndNoneAllowsAny() {
        assertTrue(FxDealRules.withinTolerance(new BigDecimal("-10.0000"), BigDecimal.TEN));
        assertFalse(FxDealRules.withinTolerance(new BigDecimal("10.0001"), BigDecimal.TEN));
        assertFalse(FxDealRules.withinTolerance(new BigDecimal("-10.5"), BigDecimal.TEN));
        assertTrue(FxDealRules.withinTolerance(new BigDecimal("400"), null));
    }

    @Test
    void spotSettlesWithinTwoDaysAndForwardLater() {
        final LocalDate trade = LocalDate.of(2026, 12, 10);
        assertTrue(FxDealRules.valueDateFits(FxDealRules.SPOT, trade, trade));
        assertTrue(FxDealRules.valueDateFits(FxDealRules.SPOT, trade, trade.plusDays(2)));
        assertFalse(FxDealRules.valueDateFits(FxDealRules.SPOT, trade, trade.plusDays(3)));
        assertFalse(FxDealRules.valueDateFits(FxDealRules.FORWARD, trade, trade.plusDays(2)));
        assertTrue(FxDealRules.valueDateFits(FxDealRules.FORWARD, trade, trade.plusDays(30)));
    }

    @Test
    void aDealMovesForwardOnly() {
        assertTrue(FxDealRules.canMove(FxDealRules.CAPTURED, FxDealRules.VERIFIED));
        assertTrue(FxDealRules.canMove(FxDealRules.CAPTURED, FxDealRules.CANCELLED));
        assertTrue(FxDealRules.canMove(FxDealRules.VERIFIED, FxDealRules.SETTLED));
        assertTrue(FxDealRules.canMove(FxDealRules.VERIFIED, FxDealRules.CANCELLED));
        assertFalse(FxDealRules.canMove(FxDealRules.CAPTURED, FxDealRules.SETTLED));
        assertFalse(FxDealRules.canMove(FxDealRules.SETTLED, FxDealRules.CANCELLED));
        assertFalse(FxDealRules.canMove(FxDealRules.CANCELLED, FxDealRules.VERIFIED));
    }
}
