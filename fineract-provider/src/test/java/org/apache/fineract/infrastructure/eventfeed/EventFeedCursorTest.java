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
package org.apache.fineract.infrastructure.eventfeed;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.apache.fineract.infrastructure.core.exception.UnrecognizedQueryParamException;
import org.junit.jupiter.api.Test;

class EventFeedCursorTest {

    @Test
    void aCursorKeepsTheMicrosecondAndTheId() {
        final OffsetDateTime at = OffsetDateTime.of(2026, 12, 9, 6, 30, 15, 123_456_000, ZoneOffset.UTC);
        final EventFeedCursor cursor = EventFeedCursor.of(at, 4711);
        assertEquals("1796797815123456.4711", cursor.encode());
        assertEquals(cursor, EventFeedCursor.decode(cursor.encode()));
        // another offset is the same instant
        assertEquals(cursor, EventFeedCursor.of(at.withOffsetSameInstant(ZoneOffset.ofHours(2)), 4711));
    }

    @Test
    void noCursorIsTheStart() {
        assertEquals(EventFeedCursor.START, EventFeedCursor.decode(null));
        assertEquals(EventFeedCursor.START, EventFeedCursor.decode(" "));
        assertEquals("0.0", EventFeedCursor.START.encode());
    }

    @Test
    void aMalformedCursorIsRefused() {
        assertNull(EventFeedCursor.decode("abc"));
        assertNull(EventFeedCursor.decode("1.2.3"));
        assertNull(EventFeedCursor.decode("-5.1"));
        assertNull(EventFeedCursor.decode("12.x"));
    }

    @Test
    void entitiesAreUpperCasedAndChecked() {
        assertEquals(java.util.List.of("LOAN", "SAVINGSACCOUNT"),
                java.util.List.copyOf(EventFeedService.entities("loan, SavingsAccount,")));
        assertEquals(0, EventFeedService.entities(null).size());
        assertThrows(UnrecognizedQueryParamException.class, () -> EventFeedService.entities("LOAN;DROP"));
        assertThrows(UnrecognizedQueryParamException.class, () -> EventFeedService.entities("1LOAN"));
    }
}
