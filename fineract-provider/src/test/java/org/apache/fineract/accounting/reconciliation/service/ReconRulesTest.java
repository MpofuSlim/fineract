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
package org.apache.fineract.accounting.reconciliation.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.apache.fineract.accounting.reconciliation.service.ReconRules.Csv;
import org.apache.fineract.accounting.reconciliation.service.ReconRules.Entry;
import org.apache.fineract.accounting.reconciliation.service.ReconRules.Line;
import org.apache.fineract.accounting.reconciliation.service.ReconRules.Pair;
import org.junit.jupiter.api.Test;

class ReconRulesTest {

    private static LocalDate d(final String s) {
        return LocalDate.parse(s);
    }

    private static BigDecimal n(final String s) {
        return new BigDecimal(s);
    }

    @Test
    void csvTakesItsColumnsInAnyOrderWithQuotes() {
        final Csv csv = ReconRules.parseCsv("﻿Amount,Description,ValueDate,Reference\r\n" + "-25.50,\"Bank charge, December\",2026-12-01,"
                + "CHG1\r\n" + "1000,\"Deposit \"\"cash\"\"\",2026-12-02,\r\n\r\n");
        assertTrue(csv.problems().isEmpty(), csv.problems().toString());
        assertEquals(2, csv.lines().size());
        assertEquals(n("-25.50"), csv.lines().get(0).amount());
        assertEquals("Bank charge, December", csv.lines().get(0).description());
        assertEquals("CHG1", csv.lines().get(0).reference());
        assertEquals(d("2026-12-02"), csv.lines().get(1).valueDate());
        assertEquals("Deposit \"cash\"", csv.lines().get(1).description());
        assertEquals(null, csv.lines().get(1).reference());
    }

    @Test
    void csvNamesEachBadLine() {
        final Csv csv = ReconRules.parseCsv("valueDate,amount\n01/12/2026,10\n2026-12-01,1 000\n2026-12-02,5");
        assertEquals(1, csv.lines().size());
        assertEquals(2, csv.problems().size());
        assertEquals(2, csv.problems().get(0).lineNumber());
        assertEquals(3, csv.problems().get(1).lineNumber());
    }

    @Test
    void csvNeedsDateAndAmountColumns() {
        assertEquals(1, ReconRules.parseCsv("date,value\n2026-12-01,5").problems().size());
        assertEquals(1, ReconRules.parseCsv("").problems().size());
    }

    @Test
    void referenceMatchesFirst() {
        final List<Line> lines = List.of(new Line(1L, d("2026-12-01"), n("500"), "TT123"));
        final List<Entry> entries = List.of(new Entry(10L, d("2026-12-01"), n("500"), null, "X1"),
                new Entry(11L, d("2026-12-09"), n("500"), "tt123", "X2"));
        final List<Pair> pairs = ReconRules.autoMatch(lines, entries, 3);
        assertEquals(List.of(new Pair(1L, 11L, ReconRules.BY_REFERENCE)), pairs);
    }

    @Test
    void amountWithinTheToleranceMatches() {
        final List<Line> lines = List.of(new Line(1L, d("2026-12-03"), n("-75.25"), null));
        final List<Entry> entries = List.of(new Entry(10L, d("2026-12-01"), n("-75.25"), null, "X1"),
                new Entry(11L, d("2026-12-01"), n("75.25"), null, "X2"));
        assertEquals(List.of(new Pair(1L, 10L, ReconRules.BY_AMOUNT_AND_DATE)), ReconRules.autoMatch(lines, entries, 3));
        assertTrue(ReconRules.autoMatch(lines, entries, 1).isEmpty(), "two days apart is outside a tolerance of one");
    }

    @Test
    void aTieIsLeftToAPerson() {
        final List<Line> lines = List.of(new Line(1L, d("2026-12-01"), n("100"), null), new Line(2L, d("2026-12-02"), n("100"), null));
        final List<Entry> entries = List.of(new Entry(10L, d("2026-12-01"), n("100"), null, "X1"));
        assertTrue(ReconRules.autoMatch(lines, entries, 3).isEmpty());
        final List<Entry> two = List.of(new Entry(10L, d("2026-12-01"), n("100"), null, "X1"),
                new Entry(11L, d("2026-12-02"), n("100"), null, "X2"));
        assertTrue(ReconRules.autoMatch(List.of(lines.get(0)), two, 3).isEmpty());
    }

    @Test
    void aReferenceMatchFreesTheRestForAmountMatching() {
        final List<Line> lines = List.of(new Line(1L, d("2026-12-01"), n("100"), "A"), new Line(2L, d("2026-12-01"), n("100"), null));
        final List<Entry> entries = List.of(new Entry(10L, d("2026-12-01"), n("100"), "A", "X1"),
                new Entry(11L, d("2026-12-02"), n("100"), null, "X2"));
        final List<Pair> pairs = ReconRules.autoMatch(lines, entries, 3);
        assertEquals(List.of(new Pair(1L, 10L, ReconRules.BY_REFERENCE), new Pair(2L, 11L, ReconRules.BY_AMOUNT_AND_DATE)), pairs);
    }

    @Test
    void amountsCompareByValueNotScale() {
        final List<Pair> pairs = ReconRules.autoMatch(List.of(new Line(1L, d("2026-12-01"), n("50.000000"), null)),
                List.of(new Entry(10L, d("2026-12-01"), n("50.00"), null, "X")), 0);
        assertEquals(1, pairs.size());
    }
}
