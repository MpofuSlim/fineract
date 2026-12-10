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
package org.apache.fineract.accounting.fiscal.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.apache.fineract.accounting.fiscal.service.FiscalRules.AccountNet;
import org.apache.fineract.accounting.fiscal.service.FiscalRules.Closing;
import org.apache.fineract.accounting.fiscal.service.FiscalRules.ClosingLine;
import org.apache.fineract.accounting.fiscal.service.FiscalRules.CustomPeriod;
import org.apache.fineract.accounting.fiscal.service.FiscalRules.Plan;
import org.junit.jupiter.api.Test;

class FiscalRulesTest {

    private static LocalDate d(final String s) {
        return LocalDate.parse(s);
    }

    @Test
    void monthlyYearIsTwelveCalendarMonths() {
        final Plan plan = FiscalRules.plan("FY2025", FiscalRules.MONTHLY, d("2025-01-01"), d("2025-12-31"), List.of());
        assertTrue(plan.ok());
        assertEquals(12, plan.periods().size());
        assertEquals("January 2025", plan.periods().get(0).name());
        assertEquals(d("2025-02-28"), plan.periods().get(1).endDate());
        assertEquals(d("2025-12-01"), plan.periods().get(11).startDate());
        assertEquals(d("2025-12-31"), plan.periods().get(11).endDate());
    }

    @Test
    void aYearNeedNotStartInJanuary() {
        final Plan plan = FiscalRules.plan("FY2026", FiscalRules.QUARTERLY, d("2025-07-01"), FiscalRules.defaultEnd(d("2025-07-01")),
                List.of());
        assertTrue(plan.ok());
        assertEquals(4, plan.periods().size());
        assertEquals("FY2026 Q1", plan.periods().get(0).name());
        assertEquals(d("2025-09-30"), plan.periods().get(0).endDate());
        assertEquals(d("2026-06-30"), plan.periods().get(3).endDate());
    }

    @Test
    void monthlyAndQuarterlyYearsLineUpWithMonths() {
        assertEquals("startDate", FiscalRules.plan("X", FiscalRules.MONTHLY, d("2025-01-15"), d("2026-01-14"), List.of()).parameter());
        assertEquals("endDate", FiscalRules.plan("X", FiscalRules.MONTHLY, d("2025-01-01"), d("2025-12-30"), List.of()).parameter());
        assertEquals("endDate", FiscalRules.plan("X", FiscalRules.QUARTERLY, d("2025-01-01"), d("2025-11-30"), List.of()).parameter());
        assertEquals("endDate", FiscalRules.plan("X", FiscalRules.MONTHLY, d("2025-01-01"), d("2027-01-31"), List.of()).parameter());
        assertEquals("periods",
                FiscalRules
                        .plan("X", FiscalRules.MONTHLY, d("2025-01-01"), d("2025-12-31"), List.of(new CustomPeriod(null, d("2025-12-31"))))
                        .parameter());
        // an 18-month transition year is allowed
        assertEquals(18, FiscalRules.plan("X", FiscalRules.MONTHLY, d("2025-01-01"), d("2026-06-30"), List.of()).periods().size());
    }

    @Test
    void customPeriodsRunOnFromOneAnotherToTheYearEnd() {
        final Plan plan = FiscalRules.plan("FY2025", FiscalRules.CUSTOM, d("2025-01-01"), d("2025-12-31"),
                List.of(new CustomPeriod("H1", d("2025-06-30")), new CustomPeriod(null, d("2025-12-31"))));
        assertTrue(plan.ok());
        assertEquals("H1", plan.periods().get(0).name());
        assertEquals("FY2025 P2", plan.periods().get(1).name());
        assertEquals(d("2025-07-01"), plan.periods().get(1).startDate());

        assertEquals("periods", FiscalRules.plan("X", FiscalRules.CUSTOM, d("2025-01-01"), d("2025-12-31"), List.of()).parameter());
        assertEquals("periods",
                FiscalRules
                        .plan("X", FiscalRules.CUSTOM, d("2025-01-01"), d("2025-12-31"), List.of(new CustomPeriod(null, d("2025-06-30"))))
                        .parameter());
        assertEquals("periods[1].endDate", FiscalRules.plan("X", FiscalRules.CUSTOM, d("2025-01-01"), d("2025-12-31"),
                List.of(new CustomPeriod(null, d("2025-06-30")), new CustomPeriod(null, d("2025-03-31")))).parameter());
    }

    @Test
    void closingBringsIncomeAndExpensesToNothingAgainstRetainedEarnings() {
        // income account 10 has 1000 credited; expense account 20 has 400 debited: a profit of 600
        final Closing c = FiscalRules.closing(List.of(new AccountNet(10L, FiscalRules.INCOME, new BigDecimal("1000")),
                new AccountNet(20L, FiscalRules.EXPENSE, new BigDecimal("-400")),
                new AccountNet(30L, FiscalRules.EXPENSE, BigDecimal.ZERO)), 99L);
        assertEquals(List.of(new ClosingLine(10L, true, new BigDecimal("1000")), new ClosingLine(20L, false, new BigDecimal("400")),
                new ClosingLine(99L, false, new BigDecimal("600"))), c.lines());
        assertEquals(new BigDecimal("1000"), c.income());
        assertEquals(new BigDecimal("400"), c.expenses());
        assertEquals(new BigDecimal("600"), c.netProfit());
        BigDecimal debits = BigDecimal.ZERO;
        BigDecimal credits = BigDecimal.ZERO;
        for (final ClosingLine l : c.lines()) {
            if (l.debit()) {
                debits = debits.add(l.amount());
            } else {
                credits = credits.add(l.amount());
            }
        }
        assertEquals(debits, credits);
    }

    @Test
    void aLossDebitsRetainedEarnings() {
        final Closing c = FiscalRules.closing(List.of(new AccountNet(10L, FiscalRules.INCOME, new BigDecimal("100")),
                new AccountNet(20L, FiscalRules.EXPENSE, new BigDecimal("-250"))), 99L);
        assertEquals(new ClosingLine(99L, true, new BigDecimal("150")), c.lines().get(2));
        assertEquals(new BigDecimal("-150"), c.netProfit());
        assertTrue(FiscalRules.closing(List.of(new AccountNet(10L, FiscalRules.INCOME, BigDecimal.ZERO)), 99L).isEmpty());
    }

    @Test
    void periodsCloseInOrderAndReopenFromTheLatest() {
        final List<String> s = List.of(FiscalRules.CLOSED, FiscalRules.OPEN, FiscalRules.OPEN);
        assertEquals(0, FiscalRules.firstOpenBefore(s, 2));
        assertEquals(2, FiscalRules.firstOpenBefore(s, 3));
        assertEquals(1, FiscalRules.lastClosed(s));
        assertEquals(0, FiscalRules.lastClosed(List.of(FiscalRules.OPEN)));
        assertFalse(FiscalRules.plan("X", FiscalRules.MONTHLY, d("2025-01-01"), d("2024-12-31"), List.of()).ok());
    }
}
