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
package org.apache.fineract.infrastructure.regreturns.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.apache.fineract.infrastructure.regreturns.service.ReturnCalculator.Check;
import org.apache.fineract.infrastructure.regreturns.service.ReturnCalculator.Definition;
import org.apache.fineract.infrastructure.regreturns.service.ReturnCalculator.Line;
import org.apache.fineract.infrastructure.regreturns.service.ReturnCalculator.Result;
import org.junit.jupiter.api.Test;

class ReturnCalculatorTest {

    private static final Definition BALANCE_SHEET = new Definition(
            List.of(new Line("A", "Assets", "HEADING", null, null, null, null),
                    new Line("A1", "Cash", "GL", List.of("1001", "1002"), "DEBIT", "BALANCE", null),
                    new Line("A2", "Loans", "GL", List.of("120*", "121*"), "DEBIT", "BALANCE", null),
                    new Line("A2a", "Loss allowance", "GL", List.of("1290"), "CREDIT", "BALANCE", null),
                    new Line("AT", "Total assets", "SUM", null, null, null, List.of("A1", "A2", "-A2a")),
                    new Line("L1", "Deposits", "GL", List.of("2*"), "CREDIT", "BALANCE", null),
                    new Line("E1", "Profit for the period", "GL", List.of("4*", "5*"), "CREDIT", "MOVEMENT", null),
                    new Line("E2", "Retained earnings", "GL", List.of("3*"), "CREDIT", "BALANCE", null)),
            List.of(new Check("Assets = liabilities + equity", List.of("AT"), List.of("L1", "E1", "E2"))));

    @Test
    void linesComeFromTheLedgerAndShowPositive() {
        final Map<String, BigDecimal> balances = Map.of("1001", big("100"), "1002", big("50"), "1200", big("1000"), "1210", big("500"),
                "1290", big("-30"), "2000", big("-1400"), "3000", big("-120"), "4000", big("-80"), "5000", big("60"));
        final Map<String, BigDecimal> movements = Map.of("4000", big("-80"), "5000", big("60"));
        final Result r = ReturnCalculator.compute(BALANCE_SHEET, balances, movements);
        assertEquals(null, r.lines().get(0).value(), "a heading has no figure");
        assertEquals(0, big("150").compareTo(r.lines().get(1).value()));
        assertEquals(0, big("1500").compareTo(r.lines().get(2).value()), "120* and 121* take 1200 and 1210, not the allowance on 1290");
        assertEquals(0, big("30").compareTo(r.lines().get(3).value()), "a credit balance shows positive on a CREDIT line");
        assertEquals(0, big("1620").compareTo(r.lines().get(4).value()), "150 + 1500 - 30");
        assertEquals(0, big("20").compareTo(r.lines().get(6).value()), "income 80 less expenses 60 over the period");
        assertFalse(r.passed(), "1620 against 1400 + 20 + 120");
        assertEquals(0, big("80").compareTo(r.checks().get(0).difference()));
    }

    @Test
    void aBalancedReturnPasses() {
        final Map<String, BigDecimal> balances = Map.of("1001", big("200"), "2000", big("-150"), "3000", big("-30"));
        final Map<String, BigDecimal> movements = Map.of("4000", big("-20"));
        assertTrue(ReturnCalculator.compute(BALANCE_SHEET, balances, movements).passed());
    }

    @Test
    void aDefinitionIsChecked() {
        assertEquals(List.of(), ReturnCalculator.problems(BALANCE_SHEET));
        final Definition bad = new Definition(List.of(new Line("A1", "Cash", "GL", List.of("10 01"), "LEFT", "BALANCE", null),
                new Line("A1", "Again", "SUM", null, null, null, List.of("A9")), new Line("B", "", "TABLE", null, null, null, null)),
                List.of(new Check("x", List.of("Z"), List.of())));
        assertEquals(List.of("lines[0].glCodes: GL codes, each optionally ending in *", "lines[0].side: DEBIT or CREDIT",
                "lines[1].code: A1 is used twice", "lines[1].sumOf: A9 is not an earlier line", "lines[2].label: required, at most 200",
                "lines[2].type: HEADING, GL or SUM", "checks[0]: Z is not a line", "checks[0]: both sides name lines"),
                ReturnCalculator.problems(bad));
        assertEquals(List.of("lines: a return has at least one line"), ReturnCalculator.problems(new Definition(List.of(), List.of())));
    }

    @Test
    void codePatternsMatchExactlyOrByPrefix() {
        assertTrue(ReturnCalculator.matches(List.of("12*"), "1290"));
        assertTrue(ReturnCalculator.matches(List.of("1001"), "1001"));
        assertFalse(ReturnCalculator.matches(List.of("1001"), "10011"));
    }

    private static BigDecimal big(final String value) {
        return new BigDecimal(value);
    }
}
