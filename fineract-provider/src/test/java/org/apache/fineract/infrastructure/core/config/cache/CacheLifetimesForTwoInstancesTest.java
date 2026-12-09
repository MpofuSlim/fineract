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
package org.apache.fineract.infrastructure.core.config.cache;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.boot.convert.DurationStyle;

/**
 * A cache entry evicted on one instance stays on any other until its lifetime runs out, so with two instances a
 * lifetime is how long a change made through one can go unseen by the other. These are the shipped defaults (an
 * environment variable can still move each).
 */
class CacheLifetimesForTwoInstancesTest {

    private static final Pattern PLACEHOLDER = Pattern.compile("\\$\\{[^:}]+:([^}]*)}");

    private static Properties shipped() throws IOException {
        final Properties properties = new Properties();
        try (InputStream in = CacheLifetimesForTwoInstancesTest.class.getResourceAsStream("/application.properties")) {
            assertNotNull(in, "application.properties is on the classpath");
            properties.load(in);
        }
        return properties;
    }

    private static Duration lifetime(final Properties properties, final String key) {
        final String raw = properties.getProperty(key);
        assertNotNull(raw, key);
        final Matcher placeholder = PLACEHOLDER.matcher(raw.trim());
        return DurationStyle.detectAndParse(placeholder.matches() ? placeholder.group(1) : raw.trim());
    }

    @Test
    void aSignedOutTwoFactorTokenStopsWorkingOnEveryInstanceWithinHalfAMinute() throws IOException {
        final Duration ttl = lifetime(shipped(), "fineract.cache.custom-templates.userTFAccessToken.ttl");
        assertTrue(ttl.compareTo(Duration.ofSeconds(30)) <= 0, "two-factor token cache lifetime is " + ttl);
    }

    @Test
    void everyOtherCachedReadIsSeenByTheOtherInstanceWithinAMinute() throws IOException {
        final Duration ttl = lifetime(shipped(), "fineract.cache.default-template.ttl");
        assertTrue(ttl.compareTo(Duration.ofMinutes(1)) <= 0, "default cache lifetime is " + ttl);
    }
}
