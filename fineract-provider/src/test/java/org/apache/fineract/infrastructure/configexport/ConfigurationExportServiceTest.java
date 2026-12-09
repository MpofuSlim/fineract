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
package org.apache.fineract.infrastructure.configexport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ConfigurationExportServiceTest {

    private static final ConfigurationExportService.Section CHARGE_LINKS = ConfigurationExportService.SECTIONS.stream()
            .filter(s -> s.name().equals("loanProductCharges")).findFirst().orElseThrow();

    @Test
    void aRowIsNamedByItsKeyColumnsInOrder() {
        final Map<String, Object> row = new HashMap<>();
        row.put("product_loan_id", "HL01");
        row.put("charge_id", "Arrangement fee");
        assertEquals("HL01|Arrangement fee", ConfigurationExportService.key(CHARGE_LINKS, row));
    }

    @Test
    void valuesAreWrittenTheSameWayWhateverTheDatabaseHandsBack() {
        assertEquals("12.5", ConfigurationExportService.plain(new BigDecimal("12.500000")));
        assertEquals("0", ConfigurationExportService.plain(new BigDecimal("0.000000")));
        assertEquals("100", ConfigurationExportService.plain(new BigDecimal("1E+2")));
        assertEquals("2026-12-09", ConfigurationExportService.plain(Date.valueOf(LocalDate.of(2026, 12, 9))));
        assertEquals("2026-12-09T10:15", ConfigurationExportService.plain(Timestamp.valueOf(LocalDateTime.of(2026, 12, 9, 10, 15))));
        assertEquals("2026-12-09", ConfigurationExportService.plain(LocalDate.of(2026, 12, 9)));
        assertEquals(7, ConfigurationExportService.plain(7));
        assertEquals(Boolean.TRUE, ConfigurationExportService.plain(Boolean.TRUE));
    }

    @Test
    void theHashFollowsTheContent() {
        assertEquals(ConfigurationExportService.sha256("{\"a\":1}"), ConfigurationExportService.sha256("{\"a\":1}"));
        assertNotEquals(ConfigurationExportService.sha256("{\"a\":1}"), ConfigurationExportService.sha256("{\"a\":2}"));
        assertEquals(64, ConfigurationExportService.sha256("").length());
    }

    @Test
    void everySectionNamesItsRowsAndNoneIsListedTwice() {
        final List<String> names = ConfigurationExportService.SECTIONS.stream().map(ConfigurationExportService.Section::name).toList();
        assertEquals(names.size(), names.stream().distinct().count());
        ConfigurationExportService.SECTIONS.forEach(s -> assertFalse(s.key().isEmpty(), s.name()));
        // the tables that hold people, money or credentials are never exported
        final List<String> tables = ConfigurationExportService.SECTIONS.stream().map(ConfigurationExportService.Section::table).toList();
        for (final String never : List.of("m_appuser", "m_client", "m_loan", "m_savings_account", "m_hook", "m_hook_configuration",
                "m_hook_signing_secret", "c_external_service_properties", "m_api_key")) {
            assertFalse(tables.contains(never), never);
        }
    }

    @Test
    void identicalExportsHaveNoDifferences() {
        final Map<String, Object> sections = Map.of("charges", List.of(row("Arrangement fee", "amount", 25.0)));
        final Map<String, Object> diff = ConfigurationExportService.diff(sections, sections);
        assertEquals(Boolean.TRUE, diff.get("identical"));
        assertEquals(0, diff.get("changed"));
        assertEquals(List.of(), diff.get("sections"));
    }

    @Test
    void rowsOnOneSideOnlyAndChangedFieldsAreListed() {
        final Map<String, Object> ours = Map.of("charges",
                List.of(row("Arrangement fee", "amount", 25.0), row("Ledger fee", "amount", 1.0)), "codes", List.of(row("Gender")));
        final Map<String, Object> theirs = Map.of("charges", List.of(row("Arrangement fee", "amount", 30.0), row("SMS fee", "amount", 0.5)),
                "codes", List.of(row("Gender")));

        final Map<String, Object> diff = ConfigurationExportService.diff(ours, theirs);

        assertEquals(Boolean.FALSE, diff.get("identical"));
        assertEquals(1, diff.get("onlyHere"));
        assertEquals(1, diff.get("onlyThere"));
        assertEquals(1, diff.get("changed"));
        @SuppressWarnings("unchecked")
        final List<Map<String, Object>> sections = (List<Map<String, Object>>) diff.get("sections");
        assertEquals(1, sections.size(), "codes is the same on both sides and is not listed");
        final Map<String, Object> charges = sections.get(0);
        assertEquals("charges", charges.get("section"));
        assertEquals(List.of("Ledger fee"), charges.get("onlyHere"));
        assertEquals(List.of("SMS fee"), charges.get("onlyThere"));
        assertEquals(List.of(Map.of("key", "Arrangement fee", "fields", List.of(field("amount", 30.0, 25.0)))), charges.get("changed"));
    }

    @Test
    void aFieldOnlyOneSideHasIsADifferenceAndANullIsTheSameAsAbsent() {
        final Map<String, Object> withNote = row("Arrangement fee", "note", "x");
        final Map<String, Object> withNull = row("Arrangement fee", "note", null);
        final Map<String, Object> without = row("Arrangement fee");

        assertTrue((Boolean) ConfigurationExportService.diff(Map.of("charges", List.of(withNull)), Map.of("charges", List.of(without)))
                .get("identical"));
        assertEquals(1,
                ConfigurationExportService.diff(Map.of("charges", List.of(withNote)), Map.of("charges", List.of(without))).get("changed"));
    }

    @Test
    void aSectionOnlyOneCellHasListsAllItsRows() {
        final Map<String, Object> diff = ConfigurationExportService.diff(Map.of("jobs", List.of(row("Apply penalties"))), Map.of());
        assertEquals(1, diff.get("onlyHere"));
        assertEquals(0, diff.get("onlyThere"));
    }

    private static Map<String, Object> row(final String key, final Object... pairs) {
        final Map<String, Object> row = new HashMap<>();
        row.put("_key", key);
        for (int i = 0; i < pairs.length; i += 2) {
            row.put((String) pairs[i], pairs[i + 1]);
        }
        return row;
    }

    private static Map<String, Object> field(final String name, final Object theirs, final Object ours) {
        final Map<String, Object> field = new HashMap<>();
        field.put("field", name);
        field.put("theirs", theirs);
        field.put("ours", ours);
        return field;
    }
}
