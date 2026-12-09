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

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

/**
 * A position in the event feed: the time an event took effect, to the microsecond, and its id, written {@code
 * <microseconds since 1970>.<id>}. Opaque to a consumer, who passes back the {@code nextCursor} it was given.
 */
public record EventFeedCursor(OffsetDateTime at, long id) {

    public static final EventFeedCursor START = new EventFeedCursor(OffsetDateTime.of(1970, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC), 0);

    public String encode() {
        final Instant instant = this.at.toInstant();
        return (instant.getEpochSecond() * 1_000_000L + instant.getNano() / 1_000) + "." + this.id;
    }

    /** The cursor a consumer sent; null or blank is the start of the feed; anything malformed is null. */
    public static EventFeedCursor decode(final String value) {
        if (value == null || value.isBlank()) {
            return START;
        }
        final String[] parts = value.trim().split("\\.");
        if (parts.length != 2) {
            return null;
        }
        try {
            final long micros = Long.parseLong(parts[0]);
            final long id = Long.parseLong(parts[1]);
            if (micros < 0 || id < 0) {
                return null;
            }
            final Instant instant = Instant.ofEpochSecond(Math.floorDiv(micros, 1_000_000L), Math.floorMod(micros, 1_000_000L) * 1_000L);
            return new EventFeedCursor(instant.atOffset(ZoneOffset.UTC), id);
        } catch (NumberFormatException | java.time.DateTimeException e) {
            return null;
        }
    }

    public static EventFeedCursor of(final OffsetDateTime at, final long id) {
        return new EventFeedCursor(at.withOffsetSameInstant(ZoneOffset.UTC), id);
    }
}
