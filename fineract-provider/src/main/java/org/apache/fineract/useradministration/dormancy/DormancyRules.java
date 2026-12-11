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
package org.apache.fineract.useradministration.dormancy;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;

/**
 * The rules for dormant staff accounts and the access review, with no database: when an account counts as unused, when
 * switching one off would leave nobody able to administer the system, and what a reviewer should look at.
 */
public final class DormancyRules {

    /** The global configuration: enabled switches dormancy on, its value is the number of days without use. */
    public static final String CONFIG = "staff-dormant-days";
    public static final int DEFAULT_DAYS = 90;
    public static final int MIN_DAYS = 30;
    public static final int MAX_DAYS = 3650;

    /** The permission that makes an account an administrator for the last-administrator guard. */
    public static final String ADMINISTRATOR = "ALL_FUNCTIONS";

    /** Permissions a reviewer should see by name, in this order. */
    public static final List<String> POWERFUL = List.of("ALL_FUNCTIONS", "ALL_FUNCTIONS_READ", "CHECKER_SUPER_USER", "BYPASS_TWOFACTOR",
            "BYPASS_LOAN_WRITE_PROTECTION");

    public static final String DORMANT = "DORMANT";
    public static final String LOCKED = "LOCKED";
    public static final String DISABLED = "DISABLED";
    public static final String SUPERUSER = "SUPERUSER";
    public static final String CHECKER_SUPERUSER = "CHECKER_SUPERUSER";
    public static final String TWO_FACTOR_BYPASS = "TWO_FACTOR_BYPASS";
    public static final String UNUSED = "UNUSED";
    public static final String NO_RECORDED_USE = "NO_RECORDED_USE";
    public static final String PASSWORD_NEVER_EXPIRES = "PASSWORD_NEVER_EXPIRES";
    public static final String DORMANCY_EXEMPT = "DORMANCY_EXEMPT";
    public static final Set<String> ATTENTION = Set.of(DORMANT, LOCKED, DISABLED, SUPERUSER, CHECKER_SUPERUSER, TWO_FACTOR_BYPASS, UNUSED,
            NO_RECORDED_USE, PASSWORD_NEVER_EXPIRES, DORMANCY_EXEMPT);

    private DormancyRules() {}

    /**
     * Dormancy as configured. Off when the row is missing or disabled; a stored value outside the bounds reads as the
     * default.
     */
    public record Setting(boolean enabled, int days) {
    }

    public static Setting setting(final Boolean enabled, final Long value) {
        final int days = value == null || value < MIN_DAYS || value > MAX_DAYS ? DEFAULT_DAYS : value.intValue();
        return new Setting(Boolean.TRUE.equals(enabled), days);
    }

    /** Why a value may not be switched on, or null. Checked when someone changes the configuration. */
    public static String valueProblem(final Long value) {
        if (value == null || value < MIN_DAYS || value > MAX_DAYS) {
            return "Set " + CONFIG + " to a number of days from " + MIN_DAYS + " to " + MAX_DAYS + " before enabling it.";
        }
        return null;
    }

    /**
     * Whether an account has gone unused past the cutoff. Use is counted from the later of its last recorded use and
     * when counting started (the first time this system saw the account, its last reactivation, or the end of an
     * exemption), so nobody is switched off for time before the system could have seen them.
     */
    public static boolean unused(final LocalDateTime lastUsedAt, final LocalDateTime countedFrom, final LocalDateTime cutoff) {
        if (countedFrom == null || !countedFrom.isBefore(cutoff)) {
            return false;
        }
        return lastUsedAt == null || lastUsedAt.isBefore(cutoff);
    }

    /** Whether switching this account off would leave no working administrator. */
    public static boolean lastAdministrator(final boolean isAdministrator, final long otherWorkingAdministrators) {
        return isAdministrator && otherWorkingAdministrators <= 0;
    }

    /** Whole days from {@code from} to {@code now}, or null when there is no {@code from}. */
    public static Long daysSince(final LocalDateTime from, final LocalDateTime now) {
        if (from == null || now == null) {
            return null;
        }
        return Math.max(0, Duration.between(from, now).toDays());
    }

    /** What the review shows about one account. */
    public record Facts(boolean enabled, boolean locked, boolean dormant, boolean exempt, boolean passwordNeverExpires,
            List<String> powerful, Long daysSinceUse, boolean usedSinceTracking) {
    }

    /** What a reviewer should look at on an account, in a stable order. */
    public static List<String> attention(final Facts f, final int unusedDays) {
        final List<String> out = new ArrayList<>();
        if (!f.enabled()) {
            out.add(DISABLED);
        }
        if (f.dormant()) {
            out.add(DORMANT);
        }
        if (f.locked()) {
            out.add(LOCKED);
        }
        if (f.powerful().contains("ALL_FUNCTIONS")) {
            out.add(SUPERUSER);
        }
        if (f.powerful().contains("CHECKER_SUPER_USER")) {
            out.add(CHECKER_SUPERUSER);
        }
        if (f.powerful().contains("BYPASS_TWOFACTOR")) {
            out.add(TWO_FACTOR_BYPASS);
        }
        if (!f.usedSinceTracking()) {
            out.add(NO_RECORDED_USE);
        } else if (f.daysSinceUse() != null && f.daysSinceUse() >= unusedDays) {
            out.add(UNUSED);
        }
        if (f.passwordNeverExpires()) {
            out.add(PASSWORD_NEVER_EXPIRES);
        }
        if (f.exempt()) {
            out.add(DORMANCY_EXEMPT);
        }
        return out;
    }

    /**
     * The fingerprint of a review: SHA-256 over one line per account, in the order given. A sign-off stores it, so
     * anyone can later tell whether the access they are looking at is what was signed off.
     */
    public static String fingerprint(final List<String> lines) {
        try {
            final MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (final String line : lines) {
                digest.update(line.getBytes(StandardCharsets.UTF_8));
                digest.update((byte) '\n');
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }
}
