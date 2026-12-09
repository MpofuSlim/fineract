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
package org.apache.fineract.portfolio.loanaccount.servicing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;

class SecurityCoverTest {

    private static BigDecimal d(final String value) {
        return new BigDecimal(value);
    }

    private static void same(final String expected, final BigDecimal actual) {
        assertEquals(0, d(expected).compareTo(actual), () -> "expected " + expected + " but was " + actual);
    }

    @Test
    void coverIsGuaranteesAndCollateralTogether() {
        final SecurityCover.Result result = SecurityCover.assess(new SecurityCover.Rule(d("120"), null, null), d("1000"), d("700"),
                d("500"));
        assertTrue(result.met());
        same("1200", result.required());
        same("1200", result.covered());
        same("120", result.coveredPercent());
        same("0", result.shortfall());
    }

    @Test
    void shortOfTheTotalSaysByHowMuch() {
        final SecurityCover.Result result = SecurityCover.assess(new SecurityCover.Rule(d("100"), null, null), d("1000"), d("300"),
                d("400"));
        assertFalse(result.met());
        assertEquals(List.of("TOTAL"), result.shortOf());
        same("300", result.shortfall());
        same("70", result.coveredPercent());
    }

    @Test
    void eachMinimumIsCheckedOnItsOwn() {
        // enough in total, but too little of it guaranteed
        final SecurityCover.Result guarantees = SecurityCover.assess(new SecurityCover.Rule(d("100"), d("50"), null), d("1000"), d("200"),
                d("900"));
        assertEquals(List.of("GUARANTEES"), guarantees.shortOf());
        same("0", guarantees.shortfall());
        // short of everything at once
        final SecurityCover.Result all = SecurityCover.assess(new SecurityCover.Rule(d("100"), d("30"), d("30")), d("1000"), d("100"),
                d("100"));
        assertEquals(List.of("TOTAL", "GUARANTEES", "COLLATERAL"), all.shortOf());
        // a zero minimum asks for nothing
        assertTrue(SecurityCover.assess(new SecurityCover.Rule(d("50"), d("0"), d("0")), d("1000"), d("0"), d("500")).met());
    }

    @Test
    void aLoanWithNoPrincipalHasNoCoveredPercent() {
        final SecurityCover.Result result = SecurityCover.assess(new SecurityCover.Rule(d("100"), null, null), d("0"), d("0"), d("0"));
        assertTrue(result.met());
        assertNull(result.coveredPercent());
    }

    @Test
    void costIsInterestFeesAndPenaltiesAgainstTheCap() {
        final SecurityCover.Cost cost = new SecurityCover.Cost(d("1000"), d("600"), d("250"), d("100"), d("100"));
        same("950", cost.total());
        same("1000", cost.cap());
        same("50", cost.room());
        assertFalse(cost.over());
    }

    @Test
    void reachingTheCapLeavesNoRoomAndPassingItIsOver() {
        final SecurityCover.Cost at = new SecurityCover.Cost(d("1000"), d("700"), d("200"), d("100"), d("100"));
        same("0", at.room());
        assertFalse(at.over());
        final SecurityCover.Cost past = new SecurityCover.Cost(d("1000"), d("700"), d("200"), d("150"), d("100"));
        same("0", past.room());
        assertTrue(past.over());
        // a cap below 100%: half the principal
        final SecurityCover.Cost half = new SecurityCover.Cost(d("2000"), d("900"), d("50"), d("0"), d("50"));
        same("1000", half.cap());
        same("50", half.room());
    }
}
