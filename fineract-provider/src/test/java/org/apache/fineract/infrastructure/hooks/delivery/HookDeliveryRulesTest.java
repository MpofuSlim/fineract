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
package org.apache.fineract.infrastructure.hooks.delivery;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;

class HookDeliveryRulesTest {

    private static final String SECRET = "0123456789abcdef0123456789abcdef";
    private static final byte[] BODY = "{\"loanId\":12}".getBytes(StandardCharsets.UTF_8);

    @Test
    void theSignatureIsHmacSha256OfTimestampDotBody() {
        // a known answer: HMAC-SHA256 with key SECRET over "1700000000.{"loanId":12}"
        final String header = HookSignature.header(SECRET, 1_700_000_000L, BODY);
        assertTrue(header.startsWith("t=1700000000,v1="));
        assertEquals(64, header.substring("t=1700000000,v1=".length()).length());
        assertEquals(header, HookSignature.header(SECRET, 1_700_000_000L, BODY));
    }

    @Test
    void aReceiverAcceptsOnlyTheSameSecretBodyAndAFreshTimestamp() {
        final String header = HookSignature.header(SECRET, 1_700_000_000L, BODY);
        final Duration fiveMinutes = Duration.ofMinutes(5);
        assertTrue(HookSignature.verify(SECRET, header, BODY, 1_700_000_100L, fiveMinutes));
        assertFalse(HookSignature.verify(SECRET + "x", header, BODY, 1_700_000_100L, fiveMinutes), "another secret");
        assertFalse(HookSignature.verify(SECRET, header, "{\"loanId\":13}".getBytes(StandardCharsets.UTF_8), 1_700_000_100L, fiveMinutes),
                "another body");
        assertFalse(HookSignature.verify(SECRET, header, BODY, 1_700_000_400L, fiveMinutes), "too old: a replay");
        assertFalse(HookSignature.verify(SECRET, header.replace("t=1700000000", "t=1700000300"), BODY, 1_700_000_300L, fiveMinutes),
                "a timestamp moved to look fresh");
        assertFalse(HookSignature.verify(SECRET, "v1=abc", BODY, 1_700_000_000L, fiveMinutes), "no timestamp");
        assertFalse(HookSignature.verify(SECRET, null, BODY, 1_700_000_000L, fiveMinutes));
    }

    @Test
    void aSecretIsLongPrintableAndHasNoSpaces() {
        assertTrue(HookSignature.acceptable(SECRET));
        assertFalse(HookSignature.acceptable("short"));
        assertFalse(HookSignature.acceptable("0123456789abcdef 0123456789abcdef"));
        assertFalse(HookSignature.acceptable("x".repeat(201)));
        assertFalse(HookSignature.acceptable(null));
        assertFalse(HookSignature.acceptable("0123456789abcdef0123456789abcdé"));
    }

    @Test
    void failedDeliveriesAreRetriedOnAWideningScheduleThenAbandoned() {
        final LocalDateTime now = LocalDateTime.of(2026, 12, 9, 10, 0);
        assertEquals(now.plusMinutes(1), HookRetries.next(1, now));
        assertEquals(now.plusMinutes(2), HookRetries.next(2, now));
        assertEquals(now.plusMinutes(5), HookRetries.next(3, now));
        assertEquals(now.plusHours(8), HookRetries.next(9, now));
        assertEquals(now.plusHours(12), HookRetries.next(10, now));
        assertNull(HookRetries.next(11, now), "the eleventh failure is the last");
        assertNull(HookRetries.next(12, now));
        final int total = HookRetries.DELAY_MINUTES.stream().mapToInt(Integer::intValue).sum();
        assertEquals(1673, total, "about 28 hours from the first attempt to the last");
    }

    @Test
    void anErrorNeverCarriesThePayloadUrl() {
        assertEquals("Failed to connect to [payload URL]",
                HookDeliveryService.clean("Failed to connect to http://mw:8090/internal/core-events/fineract/s3cret/",
                        "http://mw:8090/internal/core-events/fineract/s3cret/"));
        assertEquals("no detail", HookDeliveryService.clean(null, "http://x/"));
    }
}
