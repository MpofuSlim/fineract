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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

class OverdraftPositionTest {

    private static final LocalDate START = LocalDate.of(2026, 10, 1);
    private static final LocalDate EXPIRY = LocalDate.of(2026, 12, 31);

    private static OverdraftFacilityStore.Facility facility(final String type, final String status, final LocalDate endedOn,
            final String minPercent, final String minAmount, final Integer billingDay) {
        return new OverdraftFacilityStore.Facility(1L, 9L, type, new BigDecimal("1000"), null, START, EXPIRY, null,
                minPercent == null ? null : new BigDecimal(minPercent), minAmount == null ? null : new BigDecimal(minAmount), billingDay,
                14, status, endedOn, null, null, null, null, null);
    }

    private static OverdraftPosition.Movement m(final LocalDate date, final int type, final String amount, final String balance) {
        return new OverdraftPosition.Movement(date, type, new BigDecimal(amount), new BigDecimal(balance));
    }

    private static void same(final String expected, final BigDecimal actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(actual), () -> "wanted " + expected + ", got " + actual);
    }

    @Test
    void withinTheLimit_isOverdrawnButNotInArrears() {
        final List<OverdraftPosition.Movement> ms = List.of(m(START.plusDays(1), 1, "100", "100"), m(START.plusDays(5), 2, "600", "-500"));
        final OverdraftPosition.Position p = OverdraftPosition.compute(facility("OVERDRAFT", "ACTIVE", null, null, null, null),
                new BigDecimal("-500"), ms, START.plusDays(10), 2);
        same("500", p.drawn());
        same("500", p.available());
        same("0", p.overLimit());
        assertEquals(5, p.daysOverdrawn());
        assertEquals(0, p.daysInArrears());
        assertFalse(p.inArrears());
        assertNull(p.statement());
    }

    @Test
    void overTheLimit_isInArrearsSinceItWentOver() {
        final List<OverdraftPosition.Movement> ms = List.of(m(START.plusDays(2), 2, "800", "-800"),
                m(START.plusDays(5), 2, "400", "-1200"));
        final OverdraftPosition.Position p = OverdraftPosition.compute(facility("OVERDRAFT", "ACTIVE", null, null, null, null),
                new BigDecimal("-1200"), ms, START.plusDays(10), 2);
        same("200", p.overLimit());
        assertEquals(8, p.daysOverdrawn());
        assertEquals(5, p.daysOverLimit());
        assertTrue(p.inArrears());
    }

    @Test
    void afterExpiry_anythingOverdrawnIsOverTheLimit_fromTheDayAfter() {
        final List<OverdraftPosition.Movement> ms = List.of(m(START.plusDays(2), 2, "500", "-500"));
        final OverdraftPosition.Position p = OverdraftPosition.compute(facility("OVERDRAFT", "ACTIVE", null, null, null, null),
                new BigDecimal("-500"), ms, EXPIRY.plusDays(3), 2);
        same("0", p.allowedLimit());
        same("500", p.overLimit());
        assertEquals(2, p.daysOverLimit());
        assertTrue(p.ended());
    }

    @Test
    void aCancelledFacility_allowsNothingFromTheDayItEnded() {
        final LocalDate cancelled = START.plusDays(20);
        final List<OverdraftPosition.Movement> ms = List.of(m(START.plusDays(2), 2, "300", "-300"));
        final OverdraftPosition.Position p = OverdraftPosition.compute(facility("OVERDRAFT", "CANCELLED", cancelled, null, null, null),
                new BigDecimal("-300"), ms, cancelled.plusDays(4), 2);
        same("300", p.overLimit());
        assertEquals(4, p.daysOverLimit());
    }

    @Test
    void revolving_owesTheLargerMinimum_andIsPastDueOnceItsDueDatePasses() {
        final List<OverdraftPosition.Movement> ms = List.of(m(LocalDate.of(2026, 11, 2), 2, "1000", "-1000"),
                m(LocalDate.of(2026, 11, 20), 1, "30", "-970"));
        final OverdraftPosition.Position p = OverdraftPosition.compute(facility("REVOLVING", "ACTIVE", null, "5", "20", 15),
                new BigDecimal("-970"), ms, LocalDate.of(2026, 12, 1), 2);
        final OverdraftPosition.Statement s = p.statement();
        assertEquals(LocalDate.of(2026, 11, 15), s.statementDate());
        same("1000", s.drawnAtStatement());
        same("50", s.minimumDue());
        same("30", s.paidSinceStatement());
        same("20", s.shortfall());
        assertEquals(LocalDate.of(2026, 11, 29), s.dueDate());
        assertTrue(s.pastDue());
        assertEquals(2, s.daysPastDue());
        assertTrue(p.inArrears());
        assertEquals(2, p.daysInArrears());
    }

    @Test
    void revolving_paidInFull_isNotPastDue_andTheMinimumNeverExceedsWhatIsDrawn() {
        final List<OverdraftPosition.Movement> ms = List.of(m(LocalDate.of(2026, 11, 2), 2, "10", "-10"),
                m(LocalDate.of(2026, 11, 16), 1, "10", "0"));
        final OverdraftPosition.Statement s = OverdraftPosition.statement(facility("REVOLVING", "ACTIVE", null, "5", "20", 15), ms,
                LocalDate.of(2026, 12, 10), 2);
        same("10", s.minimumDue());
        same("0", s.shortfall());
        assertFalse(s.pastDue());
    }
}
