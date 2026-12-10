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

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;

/** The rules of budgets (row 41) that need no database. */
public final class BudgetRules {

    public static final String DRAFT = "DRAFT";
    public static final String APPROVED = "APPROVED";
    public static final String SUPERSEDED = "SUPERSEDED";

    public static final int ASSET = 1;
    public static final int LIABILITY = 2;
    public static final int EQUITY = 3;
    public static final int INCOME = 4;
    public static final int EXPENSE = 5;

    public static final int MAX_LINES = 5000;

    private BudgetRules() {}

    /** An annual amount spread evenly over the periods, rounded down to the currency, the remainder in the last one. */
    public static List<BigDecimal> spreadEvenly(final BigDecimal annual, final int periods, final int decimals) {
        final BigDecimal each = annual.divide(BigDecimal.valueOf(periods), decimals, RoundingMode.DOWN);
        final List<BigDecimal> amounts = new ArrayList<>();
        for (int i = 1; i < periods; i++) {
            amounts.add(each);
        }
        amounts.add(annual.subtract(each.multiply(BigDecimal.valueOf(periods - 1L))).setScale(decimals, RoundingMode.HALF_UP));
        return amounts;
    }

    /** The name of an account type, as the ledger has them. */
    public static String typeName(final int type) {
        return switch (type) {
            case ASSET -> "ASSET";
            case LIABILITY -> "LIABILITY";
            case EQUITY -> "EQUITY";
            case INCOME -> "INCOME";
            case EXPENSE -> "EXPENSE";
            default -> "UNKNOWN";
        };
    }

    /**
     * An account's movement the way its balance runs: debits less credits for assets and expenses, the reverse
     * otherwise.
     */
    public static BigDecimal natural(final int type, final BigDecimal debitsLessCredits) {
        return type == ASSET || type == EXPENSE ? debitsLessCredits : debitsLessCredits.negate();
    }

    /**
     * Actual against budget. variance is actual less budget; variancePercent is it over the budget (none when the
     * budget is nothing). favourable is judged for income (more is better) and expenses (less is better) only;
     * attention is set when the variance is beyond the threshold percent and not favourable.
     */
    public record Variance(BigDecimal budget, BigDecimal actual, BigDecimal variance, BigDecimal variancePercent, Boolean favourable,
            boolean attention) {
    }

    public static Variance variance(final int type, final BigDecimal budget, final BigDecimal actual, final BigDecimal thresholdPercent,
            final int decimals) {
        final BigDecimal b = budget.setScale(decimals, RoundingMode.HALF_UP);
        final BigDecimal a = actual.setScale(decimals, RoundingMode.HALF_UP);
        final BigDecimal v = a.subtract(b);
        final BigDecimal percent = b.signum() == 0 ? null : v.multiply(BigDecimal.valueOf(100)).divide(b.abs(), 2, RoundingMode.HALF_UP);
        final Boolean favourable = type == INCOME ? Boolean.valueOf(v.signum() >= 0)
                : type == EXPENSE ? Boolean.valueOf(v.signum() <= 0) : null;
        final boolean beyond = thresholdPercent != null && v.signum() != 0
                && (percent == null || percent.abs().compareTo(thresholdPercent) > 0);
        return new Variance(b, a, v, percent, favourable, beyond && !Boolean.TRUE.equals(favourable));
    }
}
