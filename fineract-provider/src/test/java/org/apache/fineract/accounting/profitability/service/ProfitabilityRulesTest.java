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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.List;
import org.apache.fineract.accounting.profitability.service.ProfitabilityRules.Facts;
import org.apache.fineract.accounting.profitability.service.ProfitabilityRules.MatchType;
import org.apache.fineract.accounting.profitability.service.ProfitabilityRules.Rule;
import org.junit.jupiter.api.Test;

class ProfitabilityRulesTest {

    private static final long TREASURY = 1;
    private static final long CORPORATE = 2;
    private static final long RETAIL = 3;
    private static final long HEAD_OFFICE = 4;

    private static BigDecimal n(final String s) {
        return new BigDecimal(s);
    }

    private static List<BigDecimal> ns(final String... s) {
        return Arrays.stream(s).map(BigDecimal::new).toList();
    }

    /** A loan of product 7 to an entity, in office 2, on account 40. */
    private static final Facts CORPORATE_LOAN = new Facts(2L, 40L, 7L, null, ProfitabilityRules.LEGAL_FORM_ENTITY, 11L, 21L);
    /** A savings account of product 9 of a person, in office 2, on account 41. */
    private static final Facts RETAIL_SAVINGS = new Facts(2L, 41L, null, 9L, ProfitabilityRules.LEGAL_FORM_PERSON, null, null);
    /** A journal entry made by hand at head office, on account 42. */
    private static final Facts MANUAL_HEAD_OFFICE = new Facts(1L, 42L, null, null, null, null, null);

    @Test
    void theFirstMatchingRuleWins() {
        final List<Rule> rules = List.of(new Rule(MatchType.GL_ACCOUNT, 42, TREASURY), new Rule(MatchType.LOAN_PRODUCT, 7, CORPORATE),
                new Rule(MatchType.CLIENT_LEGAL_FORM, ProfitabilityRules.LEGAL_FORM_ENTITY, RETAIL),
                new Rule(MatchType.CLIENT_LEGAL_FORM, ProfitabilityRules.LEGAL_FORM_PERSON, RETAIL),
                new Rule(MatchType.OFFICE, 1, HEAD_OFFICE));
        assertEquals(CORPORATE, ProfitabilityRules.profitCentre(rules, CORPORATE_LOAN));
        assertEquals(RETAIL, ProfitabilityRules.profitCentre(rules, RETAIL_SAVINGS));
        assertEquals(TREASURY, ProfitabilityRules.profitCentre(rules, MANUAL_HEAD_OFFICE));
    }

    @Test
    void orderDecides() {
        final List<Rule> officeFirst = List.of(new Rule(MatchType.OFFICE, 2, HEAD_OFFICE), new Rule(MatchType.LOAN_PRODUCT, 7, CORPORATE));
        assertEquals(HEAD_OFFICE, ProfitabilityRules.profitCentre(officeFirst, CORPORATE_LOAN));
    }

    @Test
    void anEntryNoRuleMatchesIsUnassigned() {
        final List<Rule> rules = List.of(new Rule(MatchType.SAVINGS_PRODUCT, 99, RETAIL), new Rule(MatchType.CLIENT_TYPE, 22, CORPORATE));
        assertNull(ProfitabilityRules.profitCentre(rules, CORPORATE_LOAN));
        assertNull(ProfitabilityRules.profitCentre(List.of(), MANUAL_HEAD_OFFICE));
    }

    @Test
    void eachMatchTypeLooksAtItsOwnFact() {
        assertEquals(CORPORATE,
                ProfitabilityRules.profitCentre(List.of(new Rule(MatchType.CLIENT_CLASSIFICATION, 11, CORPORATE)), CORPORATE_LOAN));
        assertEquals(CORPORATE, ProfitabilityRules.profitCentre(List.of(new Rule(MatchType.CLIENT_TYPE, 21, CORPORATE)), CORPORATE_LOAN));
        assertEquals(RETAIL, ProfitabilityRules.profitCentre(List.of(new Rule(MatchType.SAVINGS_PRODUCT, 9, RETAIL)), RETAIL_SAVINGS));
        assertNull(ProfitabilityRules.profitCentre(List.of(new Rule(MatchType.CLIENT_LEGAL_FORM, 1, RETAIL)), MANUAL_HEAD_OFFICE));
        assertNull(ProfitabilityRules.profitCentre(List.of(new Rule(MatchType.LOAN_PRODUCT, 9, RETAIL)), RETAIL_SAVINGS));
    }

    @Test
    void aSpreadAddsUpExactly() {
        assertEquals(ns("33.33", "33.33", "33.34"), ProfitabilityRules.spread(n("100.00"), ProfitabilityRules.equalWeights(3), 2));
        assertEquals(ns("60.00", "40.00"), ProfitabilityRules.spread(n("100"), ns("60", "40"), 2));
        assertEquals(ns("250.00", "750.00"), ProfitabilityRules.spread(n("1000"), ns("300", "900"), 2));
        assertNull(ProfitabilityRules.spread(n("100"), ns("0", "0"), 2));
        assertNull(ProfitabilityRules.spread(n("100"), List.of(), 2));
    }

    @Test
    void incomeWeightsIgnoreLossesAndFallBackToEqual() {
        assertEquals(ns("300", "0"), ProfitabilityRules.incomeWeights(ns("300", "-50")));
        assertEquals(ns("1", "1"), ProfitabilityRules.incomeWeights(Arrays.asList(null, n("0"))));
    }

    @Test
    void costToIncome() {
        assertEquals(n("25.00"), ProfitabilityRules.costToIncomePercent(n("250"), n("1000")));
        assertNull(ProfitabilityRules.costToIncomePercent(n("250"), n("0")));
        assertNull(ProfitabilityRules.costToIncomePercent(n("250"), n("-5")));
    }
}
