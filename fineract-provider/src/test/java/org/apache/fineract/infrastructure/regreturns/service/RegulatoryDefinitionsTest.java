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
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.List;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.infrastructure.regreturns.service.ReportLayoutRenderer.Layout;
import org.apache.fineract.infrastructure.regreturns.service.ReturnCalculator.Definition;
import org.junit.jupiter.api.Test;

class RegulatoryDefinitionsTest {

    private static JsonObject json(final String text) {
        return JsonParser.parseString(text).getAsJsonObject();
    }

    @Test
    void aLayoutIsReadFromTheRequestAndStoredBack() {
        final Layout layout = RegulatoryService.layoutOf(json("""
                {"columns":[{"name":"branch","label":"Branch"}],"groupBy":["branch"],"subtotals":["amount"],
                 "sort":[{"column":"amount","descending":true}],"grandTotal":true}"""), null);
        assertEquals("Branch", layout.columns().get(0).label());
        assertTrue(layout.sort().get(0).descending());
        final Layout stored = RegulatoryService.readLayout("{\"columns\":[{\"name\":\"branch\"}],\"grandTotal\":true}");
        assertEquals(List.of(), stored.groupBy());
        assertTrue(stored.grandTotal());
    }

    @Test
    void aChangeKeepsWhatItDoesNotSend() {
        final Layout stored = new Layout(List.of(), List.of("branch"), List.of("amount"), List.of(), true);
        final Layout changed = RegulatoryService.layoutOf(json("{\"name\":\"x\",\"groupBy\":[\"product\"]}"), stored);
        assertEquals(List.of("product"), changed.groupBy());
        assertEquals(List.of("amount"), changed.subtotals());
        assertTrue(changed.grandTotal());
    }

    @Test
    void aLayoutThatAddsUpNothingOrIsMisshapenIsRefused() {
        assertThrows(PlatformApiDataValidationException.class,
                () -> RegulatoryService.layoutOf(json("{\"subtotals\":[\"amount\"]}"), null));
        assertThrows(PlatformApiDataValidationException.class, () -> RegulatoryService.layoutOf(json("{\"sort\":\"amount\"}"), null));
        assertThrows(PlatformApiDataValidationException.class, () -> RegulatoryService.layoutOf(json("{\"groupBy\":[\"a\",\"a\"]}"), null));
    }

    @Test
    void aDefinitionIsNormalisedAndChecked() {
        final Definition definition = RegulatoryService.definitionOf(json("""
                {"lines":[{"code":"A1","label":"Cash","type":"gl","glCodes":["10*"],"side":"debit","basis":"balance"},
                          {"code":"A9","label":"Total","type":"sum","sumOf":["A1"]}]}"""), null);
        assertEquals("GL", definition.lines().get(0).type());
        assertEquals("DEBIT", definition.lines().get(0).side());
        assertEquals(List.of(), definition.checks());
        final PlatformApiDataValidationException refused = assertThrows(PlatformApiDataValidationException.class, () -> RegulatoryService
                .definitionOf(json("{\"lines\":[{\"code\":\"A9\",\"label\":\"Total\",\"type\":\"SUM\",\"sumOf\":[\"Z\"]}]}"), null));
        assertEquals(1, refused.getErrors().size());
    }

    @Test
    void checksAloneReplaceTheChecksAndKeepTheLines() {
        final Definition stored = RegulatoryService.readDefinition(
                "{\"lines\":[{\"code\":\"A1\",\"label\":\"Cash\",\"type\":\"GL\",\"glCodes\":[\"10\"],\"side\":\"DEBIT\",\"basis\":\"BALANCE\"}],"
                        + "\"checks\":[{\"name\":\"c\",\"left\":[\"A1\"],\"right\":[\"A1\"]}]}");
        final Definition changed = RegulatoryService.definitionOf(json("{\"checks\":[]}"), stored);
        assertEquals(1, changed.lines().size());
        assertEquals(0, changed.checks().size());
    }
}
