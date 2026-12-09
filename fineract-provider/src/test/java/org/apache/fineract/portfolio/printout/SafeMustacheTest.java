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
package org.apache.fineract.portfolio.printout;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.mustachejava.MustacheException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.apache.fineract.portfolio.printout.service.PrintKind;
import org.apache.fineract.portfolio.printout.service.SafeMustache;
import org.junit.jupiter.api.Test;

class SafeMustacheTest {

    @Test
    void fillsInKeysAndListsAndEscapesHtml() {
        final Map<String, Object> data = Map.of("client", Map.of("name", "Tendai <b>Moyo</b>"), "holders",
                List.of(Map.of("name", "A"), Map.of("name", "B")), "duplicate", true, "copy", "2");
        assertEquals("Tendai &lt;b&gt;Moyo&lt;/b&gt; A,B, COPY 2", SafeMustache
                .render("{{client.name}} {{#holders}}{{name}},{{/holders}} {{#duplicate}}COPY {{copy}}{{/duplicate}}", "t", data));
    }

    @Test
    void aLayoutCannotIncludeAFile() {
        assertThrows(MustacheException.class, () -> SafeMustache.compile("before {{> /etc/passwd}} after", "t"));
        assertThrows(MustacheException.class, () -> SafeMustache.compile("{{=<% %>=}}<%> /etc/hosts%>", "t"));
        assertThrows(MustacheException.class, () -> SafeMustache.compile("{{> printouts/voucher.html}}", "t"));
    }

    @Test
    void aNameReachesNoMethodOrField() {
        final Map<String, Object> data = Map.of("name", "Tendai", "list", List.of("x"));
        assertEquals("[][][]", SafeMustache.render("[{{name.class}}][{{name.bytes}}][{{list.size}}]", "t", data));
    }

    @Test
    void anUnclosedSectionIsRefused() {
        assertThrows(MustacheException.class, () -> SafeMustache.compile("{{#holders}}{{name}}", "t"));
    }

    @Test
    void everyBuiltInLayoutCompilesAndRendersWithNoData() {
        for (final PrintKind kind : PrintKind.values()) {
            final String html = SafeMustache.render(kind.builtIn(), kind.name(), new HashMap<>());
            assertTrue(html.startsWith("<!DOCTYPE html>"), kind.name());
            assertFalse(html.contains("{{"), kind.name());
        }
    }

    @Test
    void kindsAreReadInAnyCase() {
        assertEquals(PrintKind.VOUCHER, PrintKind.of(" voucher "));
        assertEquals(null, PrintKind.of("SLIP"));
    }
}
