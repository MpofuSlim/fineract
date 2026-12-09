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
package org.apache.fineract.infrastructure.recordsearch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.infrastructure.recordsearch.RecordSearchCatalog.Entity;
import org.apache.fineract.infrastructure.recordsearch.RecordSearchCatalog.FieldType;
import org.apache.fineract.infrastructure.recordsearch.RecordSearchService.Plan;
import org.junit.jupiter.api.Test;

class RecordSearchServiceTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 9);
    private static final Entity SAVINGS = RecordSearchCatalog.ENTITIES.get("savingsaccounts");
    private static final Entity CLIENTS = RecordSearchCatalog.ENTITIES.get("clients");
    private static final Entity LOAN_TRANSACTIONS = RecordSearchCatalog.ENTITIES.get("loantransactions");

    private static Plan plan(final Entity entity, final String body) {
        return RecordSearchService.plan(entity, body, ".1.", TODAY);
    }

    private static List<String> codes(final PlatformApiDataValidationException e) {
        return e.getErrors().stream().map(ApiParameterError::getUserMessageGlobalisationCode).toList();
    }

    @Test
    void anEmptySearchReadsTheCallersOfficesByIdFiftyAtATime() {
        final Plan plan = plan(SAVINGS, "");
        assertTrue(plan.sql().contains(" where o.hierarchy like ?"));
        assertTrue(plan.sql().endsWith(" order by coalesce(s.id, -999999999999999) asc, s.id asc limit ?"));
        assertEquals(List.of(".1.%", 51), plan.params());
        assertEquals(SAVINGS.fields(), plan.projection());
        assertEquals(50, plan.limit());
    }

    @Test
    void filtersAreTypedAndBoundNeverWrittenIntoTheSql() {
        final Plan plan = plan(SAVINGS, """
                {"filters": [
                  {"field": "status", "operator": "IN", "values": [300, "600"]},
                  {"field": "balance", "operator": "BETWEEN", "value": "10.50", "secondValue": 500},
                  {"field": "accountNo", "operator": "STARTS_WITH", "value": "00_1%"},
                  {"field": "activatedOnDate", "operator": "LAST_DAYS", "value": 30}
                ], "limit": 200}""");
        assertTrue(plan.sql().contains("s.status_enum in (?, ?)"));
        assertTrue(plan.sql().contains("s.account_balance_derived between ? and ?"));
        assertTrue(plan.sql().contains("lower(s.account_no) like ? escape '!'"));
        assertTrue(plan.sql().contains("s.activatedon_date >= ? and s.activatedon_date <= ?"));
        assertFalse(plan.sql().contains("00_1"));
        assertEquals(
                List.of(".1.%", 300L, 600L, new BigDecimal("10.50"), new BigDecimal("500"), "00!_1!%%", TODAY.minusDays(30), TODAY, 201),
                plan.params());
    }

    @Test
    void textComparesWithoutCaseAndDifferentThanKeepsTheEmpty() {
        final Plan plan = plan(CLIENTS, """
                {"filters": [{"field": "lastname", "operator": "EQUALS", "value": "MOYO"},
                             {"field": "emailAddress", "operator": "DIFFERENT_THAN", "value": "A@B.CO"},
                             {"field": "mobileNo", "operator": "EMPTY"}]}""");
        assertTrue(plan.sql().contains("lower(c.lastname) = ?"));
        assertTrue(plan.sql().contains("(c.email_address is null or lower(c.email_address) <> ?)"));
        assertTrue(plan.sql().contains("(c.mobile_no is null or c.mobile_no = '')"));
        assertEquals(List.of(".1.%", "moyo", "a@b.co", 51), plan.params());
    }

    @Test
    void aDayAgainstATimeMeansTheWholeUtcDay() {
        final Plan plan = plan(LOAN_TRANSACTIONS, """
                {"filters": [{"field": "createdAt", "operator": "EQUALS", "value": "2026-12-01"},
                             {"field": "createdAt", "operator": "LESS_THAN_OR_EQUAL", "value": "2026-12-05"}]}""");
        final OffsetDateTime first = OffsetDateTime.of(2026, 12, 1, 0, 0, 0, 0, ZoneOffset.UTC);
        assertTrue(plan.sql().contains("t.created_on_utc >= ? and t.created_on_utc < ?"));
        assertEquals(List.of(".1.%", first, first.plusDays(1), first.plusDays(5), 51), plan.params());
    }

    @Test
    void everyProblemIsNamedWithItsPlace() {
        final PlatformApiDataValidationException refused = assertThrows(PlatformApiDataValidationException.class, () -> plan(SAVINGS, """
                {"filters": [{"field": "nickname", "operator": "EQUALS", "value": "x"},
                             {"field": "balance", "operator": "CONTAINS", "value": "1"},
                             {"field": "balance", "operator": "MORE_THAN", "value": "lots"},
                             {"field": "status", "operator": "BETWEEN", "value": 100}],
                 "sort": {"field": "nothing", "order": "UP"}, "limit": 5000, "page": 2}"""));
        assertEquals(List.of("validation.msg.recordsearch.page.unsupported", "validation.msg.recordsearch.filters.field.unknown",
                "validation.msg.recordsearch.filters.operator.not.for.type", "validation.msg.recordsearch.filters.value.invalid",
                "validation.msg.recordsearch.filters.secondValue.required", "validation.msg.recordsearch.sort.field.unknown",
                "validation.msg.recordsearch.sort.order.invalid", "validation.msg.recordsearch.limit.invalid"), codes(refused));
        assertEquals("filters[2].value", refused.getErrors().get(3).getParameterName());
    }

    @Test
    void aFieldThatCannotBeSortedIsRefused() {
        final PlatformApiDataValidationException refused = assertThrows(PlatformApiDataValidationException.class,
                () -> plan(LOAN_TRANSACTIONS, "{\"sort\": {\"field\": \"reversed\"}}"));
        assertEquals(List.of("validation.msg.recordsearch.sort.field.not.sortable"), codes(refused));
    }

    @Test
    void theNextPageStartsAfterTheLastRowBySortThenId() {
        final String body = "{\"filters\": [{\"field\": \"currency\", \"operator\": \"EQUALS\", \"value\": \"USD\"}],"
                + " \"sort\": {\"field\": \"balance\", \"order\": \"DESC\"}, \"fields\": [\"id\", \"balance\"], \"limit\": 2";
        final Plan first = plan(SAVINGS, body + "}");
        final String cursor = RecordSearchService.cursor(first.queryHash(), 41L, "120.5");
        final Plan next = plan(SAVINGS, body + ", \"cursor\": \"" + cursor + "\"}");

        assertTrue(next.sql().contains("(coalesce(s.account_balance_derived, -999999999999999) < ? or "
                + "(coalesce(s.account_balance_derived, -999999999999999) = ? and s.id < ?))"));
        assertTrue(next.sql().endsWith(" desc, s.id desc limit ?"));
        assertEquals(List.of(".1.%", "usd", new BigDecimal("120.5"), new BigDecimal("120.5"), 41L, 3), next.params());
        assertEquals(2, next.projection().size());
        assertEquals(first.queryHash(), next.queryHash());
    }

    @Test
    void aCursorWorksOnlyWithTheSearchItCameFrom() {
        final String cursor = RecordSearchService.cursor(plan(SAVINGS, "{}").queryHash(), 9L, "9");
        final PlatformApiDataValidationException other = assertThrows(PlatformApiDataValidationException.class,
                () -> plan(SAVINGS, "{\"sort\": {\"field\": \"balance\"}, \"cursor\": \"" + cursor + "\"}"));
        assertEquals(List.of("validation.msg.recordsearch.cursor.other.search"), codes(other));
        final PlatformApiDataValidationException forged = assertThrows(PlatformApiDataValidationException.class,
                () -> plan(SAVINGS, "{\"cursor\": \"not-a-cursor\"}"));
        assertEquals(List.of("validation.msg.recordsearch.cursor.invalid"), codes(forged));
        // the page size and the fields returned are not part of the search
        assertEquals(plan(SAVINGS, "{}").queryHash(), plan(SAVINGS, "{\"limit\": 7, \"fields\": [\"id\"]}").queryHash());
        assertNotEquals(plan(SAVINGS, "{}").queryHash(), plan(SAVINGS, "{\"sort\": {\"field\": \"id\", \"order\": \"DESC\"}}").queryHash());
    }

    @Test
    void aCursorRoundTripsAnySortValue() {
        final String[] parts = RecordSearchService.decodeCursor(RecordSearchService.cursor("abc", 12L, "Moyo | Banda"));
        assertEquals(List.of("abc", "12", "Moyo | Banda"), List.of(parts));
        assertNull(RecordSearchService.decodeCursor("!!!"));
    }

    @Test
    void valuesAreReadAsTheirFieldsType() {
        assertEquals(7L, RecordSearchService.bind(FieldType.ID, "7"));
        assertEquals(7L, RecordSearchService.bind(FieldType.INTEGER, "7.0"));
        assertThrows(ArithmeticException.class, () -> RecordSearchService.bind(FieldType.ID, "7.5"));
        assertEquals(Boolean.TRUE, RecordSearchService.bind(FieldType.BOOLEAN, "TRUE"));
        assertThrows(IllegalArgumentException.class, () -> RecordSearchService.bind(FieldType.BOOLEAN, "yes"));
        assertEquals(OffsetDateTime.of(2026, 12, 9, 7, 0, 0, 0, ZoneOffset.UTC),
                RecordSearchService.bind(FieldType.DATETIME, "2026-12-09T09:00:00+02:00"));
        assertEquals("2026-12-09T07:00Z", RecordSearchService.utc(OffsetDateTime.of(2026, 12, 9, 9, 0, 0, 0, ZoneOffset.ofHours(2))));
        assertEquals("ab!!c!%d!_", RecordSearchService.likeEscape("ab!c%d_"));
    }

    @Test
    void codedFieldsNameTheirValuesFromTheCoresOwnCodes() {
        final RecordSearchCatalog.Field status = SAVINGS.field("status").orElseThrow();
        assertEquals("active", status.values().get(300));
        assertFalse(status.values().containsValue("invalid"));
        assertEquals("disbursement", LOAN_TRANSACTIONS.field("type").orElseThrow().values().get(1));
        for (final Entity entity : RecordSearchCatalog.ENTITIES.values()) {
            assertTrue(entity.field("id").isPresent(), entity.name());
            assertTrue(entity.from().contains(" o on o.id = "), entity.name() + " is scoped by office");
        }
    }
}
