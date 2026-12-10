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
package org.apache.fineract.accounting.budget.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonNull;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import org.apache.fineract.accounting.budget.service.BudgetRules.Variance;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.junit.jupiter.api.Test;

class BudgetRulesTest {

    private static BigDecimal n(final String s) {
        return new BigDecimal(s);
    }

    @Test
    void annualAmountSpreadsEvenlyWithTheRemainderLast() {
        final List<BigDecimal> amounts = BudgetRules.spreadEvenly(n("1000"), 12, 2);
        assertEquals(12, amounts.size());
        assertEquals(n("83.33"), amounts.get(0));
        assertEquals(n("83.33"), amounts.get(10));
        assertEquals(n("83.37"), amounts.get(11));
        assertEquals(0, n("1000").compareTo(amounts.stream().reduce(BigDecimal.ZERO, BigDecimal::add)));
    }

    @Test
    void spreadOverOnePeriodIsTheWholeAmount() {
        assertEquals(List.of(n("500.00")), BudgetRules.spreadEvenly(n("500"), 1, 2));
        assertEquals(List.of(n("2"), n("2"), n("3")), BudgetRules.spreadEvenly(n("7"), 3, 0));
    }

    @Test
    void movementRunsTheWayTheBalanceDoes() {
        assertEquals(n("100"), BudgetRules.natural(BudgetRules.EXPENSE, n("100")));
        assertEquals(n("100"), BudgetRules.natural(BudgetRules.ASSET, n("100")));
        assertEquals(n("250"), BudgetRules.natural(BudgetRules.INCOME, n("-250")));
        assertEquals(n("-40"), BudgetRules.natural(BudgetRules.LIABILITY, n("40")));
        assertEquals("EXPENSE", BudgetRules.typeName(BudgetRules.EXPENSE));
        assertEquals("UNKNOWN", BudgetRules.typeName(9));
    }

    @Test
    void incomeAboveBudgetIsFavourable() {
        final Variance v = BudgetRules.variance(BudgetRules.INCOME, n("1000"), n("1200"), n("10"), 2);
        assertEquals(n("200.00"), v.variance());
        assertEquals(n("20.00"), v.variancePercent());
        assertEquals(Boolean.TRUE, v.favourable());
        assertFalse(v.attention());
    }

    @Test
    void expensesAboveBudgetBeyondTheThresholdNeedAttention() {
        final Variance over = BudgetRules.variance(BudgetRules.EXPENSE, n("400"), n("500"), n("10"), 2);
        assertEquals(n("100.00"), over.variance());
        assertEquals(n("25.00"), over.variancePercent());
        assertEquals(Boolean.FALSE, over.favourable());
        assertTrue(over.attention());
        final Variance within = BudgetRules.variance(BudgetRules.EXPENSE, n("400"), n("420"), n("10"), 2);
        assertFalse(within.attention());
        final Variance noThreshold = BudgetRules.variance(BudgetRules.EXPENSE, n("400"), n("500"), null, 2);
        assertFalse(noThreshold.attention());
    }

    @Test
    void incomeShortfallBeyondTheThresholdNeedsAttention() {
        final Variance v = BudgetRules.variance(BudgetRules.INCOME, n("1000"), n("700"), n("10"), 2);
        assertEquals(n("-300.00"), v.variance());
        assertEquals(n("-30.00"), v.variancePercent());
        assertTrue(v.attention());
    }

    @Test
    void nothingBudgetedHasNoPercentButSpendingStillNeedsAttention() {
        final Variance v = BudgetRules.variance(BudgetRules.EXPENSE, BigDecimal.ZERO, n("50"), n("10"), 2);
        assertNull(v.variancePercent());
        assertTrue(v.attention());
        final Variance none = BudgetRules.variance(BudgetRules.EXPENSE, BigDecimal.ZERO, BigDecimal.ZERO, n("10"), 2);
        assertFalse(none.attention());
    }

    @Test
    void otherAccountTypesAreNeverFavourableOrNot() {
        final Variance v = BudgetRules.variance(BudgetRules.ASSET, n("100"), n("300"), n("10"), 2);
        assertNull(v.favourable());
        assertTrue(v.attention());
    }

    @Test
    void numbersArePlainJson() {
        final List<ApiParameterError> errors = new ArrayList<>();
        assertEquals(n("1500.25"), BudgetService.decimal(new JsonPrimitive(n("1500.25")), "x", errors));
        assertEquals(n("12"), BudgetService.decimal(new JsonPrimitive("12"), "x", errors));
        assertNull(BudgetService.decimal(null, "x", errors));
        assertNull(BudgetService.decimal(JsonNull.INSTANCE, "x", errors));
        assertTrue(errors.isEmpty());
        assertNull(BudgetService.decimal(new JsonPrimitive("1,500"), "x", errors));
        assertNull(BudgetService.decimal(new JsonPrimitive(true), "y", errors));
        assertNull(BudgetService.decimal(JsonParser.parseString("[1]"), "z", errors));
        assertEquals(3, errors.size());
        assertEquals("validation.msg.budget.x.not.a.number", errors.get(0).getUserMessageGlobalisationCode());
    }
}
