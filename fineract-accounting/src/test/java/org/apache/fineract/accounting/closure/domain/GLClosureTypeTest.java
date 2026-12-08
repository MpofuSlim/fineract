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
package org.apache.fineract.accounting.closure.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonParser;
import java.time.LocalDate;
import org.apache.fineract.accounting.closure.exception.GLClosureTypeException;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.junit.jupiter.api.Test;

class GLClosureTypeTest {

    private static final LocalDate YEAR_END = LocalDate.of(2026, 12, 31);

    private static JsonCommand command(final String json) {
        return JsonCommand.fromJsonElement(1L, JsonParser.parseString(json), new FromJsonHelper());
    }

    private static GLClosure closure(final GLClosureType type) {
        return new GLClosure(null, YEAR_END, "year end", type);
    }

    @Test
    void typesAreTheThreeValues() {
        assertEquals(GLClosureType.INTERIM, GLClosureType.fromInt(100));
        assertEquals(GLClosureType.PRELIMINARY, GLClosureType.fromInt(200));
        assertEquals(GLClosureType.FINAL, GLClosureType.fromInt(300));
        assertEquals(null, GLClosureType.fromInt(400));
    }

    @Test
    void aPreliminaryClosureIsMadeFinal() {
        final GLClosure preliminary = closure(GLClosureType.PRELIMINARY);
        assertEquals(300, preliminary.update(command("{\"closureType\": 300}")).get("closureType"));
        assertTrue(preliminary.isFinal());
    }

    @Test
    void nothingElseChangesType() {
        for (final GLClosureType from : GLClosureType.values()) {
            for (final GLClosureType to : GLClosureType.values()) {
                if (from == to || (from == GLClosureType.PRELIMINARY && to == GLClosureType.FINAL)) {
                    continue;
                }
                final GLClosureTypeException refused = assertThrows(GLClosureTypeException.class,
                        () -> closure(from).update(command("{\"closureType\": " + to.getValue() + "}")), from + " -> " + to);
                assertEquals("error.msg.glclosure.type.change.not.allowed", refused.getGlobalisationMessageCode());
            }
        }
    }

    @Test
    void sendingTheSameTypeIsNotAChange() {
        assertTrue(closure(GLClosureType.FINAL).update(command("{\"closureType\": 300}")).isEmpty());
    }

    @Test
    void anUnknownTypeIsRefused() {
        final GLClosureTypeException refused = assertThrows(GLClosureTypeException.class,
                () -> closure(GLClosureType.PRELIMINARY).update(command("{\"closureType\": 250}")));
        assertEquals("error.msg.glclosure.type.invalid", refused.getGlobalisationMessageCode());
    }

    @Test
    void onlyAPermittedAdjustmentIntoAPreliminaryPeriodIsAllowed() {
        assertTrue(ClosedPeriodPolicy.allowsAdjustment(GLClosureType.PRELIMINARY, false, true));
        assertFalse(ClosedPeriodPolicy.allowsAdjustment(GLClosureType.PRELIMINARY, false, false), "without the permission");
        assertFalse(ClosedPeriodPolicy.allowsAdjustment(GLClosureType.PRELIMINARY, true, true), "a final closure covers it since");
        assertFalse(ClosedPeriodPolicy.allowsAdjustment(GLClosureType.INTERIM, false, true), "an interim period");
        assertFalse(ClosedPeriodPolicy.allowsAdjustment(GLClosureType.FINAL, false, true), "a final period");
    }
}
