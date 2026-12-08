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
package org.apache.fineract.infrastructure.security.access;

import java.util.List;
import java.util.Map;

/**
 * The tenant's access settings, read from the global configuration. Every value has a safe default, used when its row
 * is missing.
 */
public record AccessSettings(boolean allowListEnforced, boolean autoBlockEnabled, int autoBlockFailures, int autoBlockWindowMinutes,
        int autoBlockMinutes, boolean readAuditEnabled, int readAuditDedupMinutes, int apiKeyMaxDays) {

    public static final String ALLOW_LIST = "ip-allow-list";
    public static final String AUTO_BLOCK = "ip-auto-block";
    public static final String AUTO_BLOCK_WINDOW = "ip-auto-block-window-minutes";
    public static final String AUTO_BLOCK_MINUTES = "ip-auto-block-minutes";
    public static final String READ_AUDIT = "access-log-reads";
    public static final String READ_AUDIT_DEDUP = "access-log-read-dedup-minutes";
    public static final String API_KEY_MAX_DAYS = "api-key-max-days";
    public static final List<String> NAMES = List.of(ALLOW_LIST, AUTO_BLOCK, AUTO_BLOCK_WINDOW, AUTO_BLOCK_MINUTES, READ_AUDIT,
            READ_AUDIT_DEDUP, API_KEY_MAX_DAYS);

    public static final AccessSettings DEFAULTS = new AccessSettings(false, true, 20, 15, 60, true, 15, 365);

    /** One configuration row: whether it is enabled and its numeric value. */
    public record Row(boolean enabled, Long value) {
    }

    static AccessSettings from(final Map<String, Row> rows) {
        return new AccessSettings(enabled(rows, ALLOW_LIST, DEFAULTS.allowListEnforced()),
                enabled(rows, AUTO_BLOCK, DEFAULTS.autoBlockEnabled()), value(rows, AUTO_BLOCK, DEFAULTS.autoBlockFailures(), 3, 10_000),
                value(rows, AUTO_BLOCK_WINDOW, DEFAULTS.autoBlockWindowMinutes(), 1, 1440),
                value(rows, AUTO_BLOCK_MINUTES, DEFAULTS.autoBlockMinutes(), 0, 525_600),
                enabled(rows, READ_AUDIT, DEFAULTS.readAuditEnabled()),
                value(rows, READ_AUDIT_DEDUP, DEFAULTS.readAuditDedupMinutes(), 0, 1440),
                value(rows, API_KEY_MAX_DAYS, DEFAULTS.apiKeyMaxDays(), 1, 3650));
    }

    private static boolean enabled(final Map<String, Row> rows, final String name, final boolean fallback) {
        final Row row = rows.get(name);
        return row == null ? fallback : row.enabled();
    }

    /** A disabled or missing row, or a value out of bounds, reads as the default. */
    private static int value(final Map<String, Row> rows, final String name, final int fallback, final int min, final int max) {
        final Row row = rows.get(name);
        if (row == null || !row.enabled() || row.value() == null || row.value() < min || row.value() > max) {
            return fallback;
        }
        return row.value().intValue();
    }
}
