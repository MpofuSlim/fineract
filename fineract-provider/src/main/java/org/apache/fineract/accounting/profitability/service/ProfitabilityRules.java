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
package org.apache.fineract.accounting.profitability.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** The pure rules of profitability (row 42): which profit centre a ledger row belongs to, and how a cost is split. */
public final class ProfitabilityRules {

    public static final int INCOME = 4;
    public static final int EXPENSE = 5;
    public static final int LEGAL_FORM_PERSON = 1;
    public static final int LEGAL_FORM_ENTITY = 2;

    /** What a profit centre rule looks at. */
    public enum MatchType {
        LOAN_PRODUCT, SAVINGS_PRODUCT, CLIENT_LEGAL_FORM, CLIENT_CLASSIFICATION, CLIENT_TYPE, GL_ACCOUNT, OFFICE
    }

    /** What a cost allocation rule moves costs between. */
    public enum Dimension {
        OFFICE, PROFIT_CENTRE
    }

    /** How a cost allocation rule splits the costs it moves. */
    public enum Basis {
        EQUAL, INCOME, FIXED
    }

    /** How the report groups the ledger. */
    public enum GroupBy {
        OFFICE, PROFIT_CENTRE, OFFICE_AND_PROFIT_CENTRE
    }

    /**
     * What a ledger row is about: its office and account, and, for an entry made by a loan, savings account or client,
     * the product and the client's legal form, classification and type.
     */
    public record Facts(Long officeId, Long accountId, Long loanProductId, Long savingsProductId, Integer legalForm, Long classificationId,
            Long clientTypeId) {
    }

    public record Rule(MatchType type, long value, long profitCentreId) {
    }

    private ProfitabilityRules() {}

    public static boolean matches(final Rule rule, final Facts f) {
        final Long value = rule.value();
        return switch (rule.type()) {
            case LOAN_PRODUCT -> value.equals(f.loanProductId());
            case SAVINGS_PRODUCT -> value.equals(f.savingsProductId());
            case CLIENT_LEGAL_FORM -> f.legalForm() != null && value.longValue() == f.legalForm().longValue();
            case CLIENT_CLASSIFICATION -> value.equals(f.classificationId());
            case CLIENT_TYPE -> value.equals(f.clientTypeId());
            case GL_ACCOUNT -> value.equals(f.accountId());
            case OFFICE -> value.equals(f.officeId());
        };
    }

    /** The profit centre of the first rule (in priority order) that matches, or null: unassigned. */
    public static Long profitCentre(final List<Rule> rulesInPriorityOrder, final Facts facts) {
        for (final Rule rule : rulesInPriorityOrder) {
            if (matches(rule, facts)) {
                return rule.profitCentreId();
            }
        }
        return null;
    }

    /**
     * An amount split in proportion to weights, each share rounded to the currency's decimals and the remainder on the
     * last share, so the shares add up to the amount exactly. Null when the weights add up to nothing.
     */
    public static List<BigDecimal> spread(final BigDecimal amount, final List<BigDecimal> weights, final int decimals) {
        final BigDecimal total = weights.stream().filter(Objects::nonNull).reduce(BigDecimal.ZERO, BigDecimal::add);
        if (weights.isEmpty() || total.signum() <= 0) {
            return null;
        }
        final List<BigDecimal> shares = new ArrayList<>();
        BigDecimal given = BigDecimal.ZERO;
        for (int i = 0; i < weights.size() - 1; i++) {
            final BigDecimal share = amount.multiply(weights.get(i)).divide(total, decimals, RoundingMode.HALF_UP);
            shares.add(share);
            given = given.add(share);
        }
        shares.add(amount.subtract(given).setScale(decimals, RoundingMode.HALF_UP));
        return shares;
    }

    /** Income-based weights: each target's income, none below nothing; equal weights when no target earned anything. */
    public static List<BigDecimal> incomeWeights(final List<BigDecimal> incomes) {
        final List<BigDecimal> weights = incomes.stream().map(i -> i == null || i.signum() < 0 ? BigDecimal.ZERO : i).toList();
        return weights.stream().anyMatch(w -> w.signum() > 0) ? weights : equalWeights(incomes.size());
    }

    public static List<BigDecimal> equalWeights(final int count) {
        final List<BigDecimal> weights = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            weights.add(BigDecimal.ONE);
        }
        return weights;
    }

    /** Costs over income, as a percent to two places; null when there is no income. */
    public static BigDecimal costToIncomePercent(final BigDecimal costs, final BigDecimal income) {
        return income.signum() <= 0 ? null : costs.multiply(BigDecimal.valueOf(100)).divide(income, 2, RoundingMode.HALF_UP);
    }
}
