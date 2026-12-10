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
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.math.BigDecimal;
import java.util.List;
import org.apache.fineract.infrastructure.regreturns.service.ReportLayoutRenderer.Column;
import org.apache.fineract.infrastructure.regreturns.service.ReportLayoutRenderer.Layout;
import org.apache.fineract.infrastructure.regreturns.service.ReportLayoutRenderer.Rendered;
import org.apache.fineract.infrastructure.regreturns.service.ReportLayoutRenderer.Row;
import org.apache.fineract.infrastructure.regreturns.service.ReportLayoutRenderer.SortKey;
import org.junit.jupiter.api.Test;

class ReportLayoutRendererTest {

    private static final List<String> COLUMNS = List.of("branch", "product", "account", "balance");
    private static final List<List<Object>> ROWS = List.of(List.of("Harare", "Loan", "003", "100.00"),
            List.of("Bulawayo", "Loan", "001", "50"), List.of("Harare", "Savings", "002", "25.5"),
            List.of("Harare", "Loan", "004", "1,000.00"));

    @Test
    void columnsArePickedOrderedAndRelabelled() {
        final Rendered r = ReportLayoutRenderer.render(COLUMNS, ROWS,
                new Layout(List.of(new Column("account", "Account no"), new Column("balance", null)), List.of(), List.of(),
                        List.of(new SortKey("account", false)), false));
        assertEquals(List.of("Account no", "balance"), r.columns());
        assertEquals(List.of("001", "002", "003", "004"), r.rows().stream().map(row -> row.values().get(0)).toList());
    }

    @Test
    void groupsGetASubtotalAndTheReportAGrandTotal() {
        final Rendered r = ReportLayoutRenderer.render(COLUMNS, ROWS,
                new Layout(List.of(), List.of("branch"), List.of("balance"), List.of(new SortKey("balance", true)), true));
        final List<String> types = r.rows().stream().map(Row::type).toList();
        assertEquals(List.of("DATA", "SUBTOTAL", "DATA", "DATA", "DATA", "SUBTOTAL", "TOTAL"), types, "Bulawayo first, then Harare");
        assertEquals("Subtotal Bulawayo", r.rows().get(1).label());
        assertEquals(0, new BigDecimal("50").compareTo((BigDecimal) r.rows().get(1).values().get(3)));
        assertEquals("004", r.rows().get(2).values().get(2), "largest balance first within the branch (1,000.00 is a number)");
        assertEquals(0, new BigDecimal("1125.50").compareTo((BigDecimal) r.rows().get(5).values().get(3)));
        assertEquals("Harare", r.rows().get(5).values().get(0), "the subtotal names its group");
        assertEquals(0, new BigDecimal("1175.50").compareTo((BigDecimal) r.rows().get(6).values().get(3)));
    }

    @Test
    void nestedGroupsCloseInnermostFirst() {
        final Rendered r = ReportLayoutRenderer.render(COLUMNS, ROWS,
                new Layout(List.of(), List.of("branch", "product"), List.of("balance"), List.of(), false));
        final List<String> labels = r.rows().stream().filter(row -> !row.type().equals("DATA")).map(Row::label).toList();
        assertEquals(List.of("Subtotal Loan", "Subtotal Bulawayo", "Subtotal Loan", "Subtotal Savings", "Subtotal Harare"), labels);
        assertEquals(List.of(2, 1, 2, 2, 1), r.rows().stream().filter(row -> !row.type().equals("DATA")).map(Row::level).toList());
    }

    @Test
    void aColumnTheReportDoesNotHaveIsRefused() {
        final IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> ReportLayoutRenderer.render(COLUMNS, ROWS,
                new Layout(List.of(new Column("acount", null)), List.of(), List.of("balanse"), List.of(), false)));
        assertEquals("The report has no column acount, balanse.", e.getMessage());
    }

    @Test
    void anEmptyReportStillHasItsTotal() {
        final Rendered r = ReportLayoutRenderer.render(COLUMNS, List.of(),
                new Layout(List.of(), List.of("branch"), List.of("balance"), List.of(), true));
        assertEquals(1, r.rows().size());
        assertEquals(0, BigDecimal.ZERO.compareTo((BigDecimal) r.rows().get(0).values().get(3)));
    }
}
