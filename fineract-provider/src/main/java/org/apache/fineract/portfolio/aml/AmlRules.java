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
package org.apache.fineract.portfolio.aml;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The monitoring rules, their settings and the arithmetic of each check. Pure: the scanner reads the figures, this
 * decides.
 *
 * <p>
 * Every threshold is a setting compliance owns; the defaults here are only starting values and every rule ships
 * switched off. A setting is read strictly: an unknown key, a wrong type or a value out of range is refused, never
 * ignored, so a typo can never quietly switch a check off.
 */
public final class AmlRules {

    public static final String STRUCTURING = "STRUCTURING";
    public static final String RAPID_MOVEMENT = "RAPID_MOVEMENT";
    public static final String DORMANT_REACTIVATION = "DORMANT_REACTIVATION";
    public static final String INCOME_MISMATCH = "INCOME_MISMATCH";
    public static final String SHARED_IDENTITY = "SHARED_IDENTITY";
    public static final List<String> CODES = List.of(STRUCTURING, RAPID_MOVEMENT, DORMANT_REACTIVATION, INCOME_MISMATCH, SHARED_IDENTITY);
    /** Rules whose amounts are in one currency: each row names it, and a currency needs a row of its own. */
    public static final Set<String> PER_CURRENCY = Set.of(STRUCTURING, RAPID_MOVEMENT, DORMANT_REACTIVATION, INCOME_MISMATCH);

    /**
     * One setting: its type (A amount, I whole number, D decimal, B yes/no), range, default (null = required to
     * enable).
     */
    record Spec(String name, char type, BigDecimal min, BigDecimal max, Object dflt) {
    }

    private static final Map<String, List<Spec>> SPECS = new LinkedHashMap<>();

    static {
        SPECS.put(STRUCTURING,
                List.of(new Spec("threshold", 'A', new BigDecimal("0.01"), null, null),
                        new Spec("bandPercent", 'I', BigDecimal.ONE, new BigDecimal(50), 10),
                        new Spec("minCount", 'I', new BigDecimal(2), new BigDecimal(100), 3),
                        new Spec("windowDays", 'I', BigDecimal.ONE, new BigDecimal(90), 7), new Spec("cashOnly", 'B', null, null, true)));
        SPECS.put(RAPID_MOVEMENT,
                List.of(new Spec("minInflow", 'A', new BigDecimal("0.01"), null, null),
                        new Spec("outPercent", 'I', BigDecimal.TEN, new BigDecimal(100), 80),
                        new Spec("windowMinutes", 'I', new BigDecimal(5), new BigDecimal(10080), 60),
                        new Spec("minCounterparties", 'I', BigDecimal.ONE, new BigDecimal(100), 3)));
        SPECS.put(DORMANT_REACTIVATION, List.of(new Spec("dormantDays", 'I', new BigDecimal(30), new BigDecimal(3650), 180),
                new Spec("minAmount", 'A', new BigDecimal("0.01"), null, null)));
        SPECS.put(INCOME_MISMATCH,
                List.of(new Spec("multiple", 'D', BigDecimal.ONE, new BigDecimal(100), new BigDecimal(3)),
                        new Spec("windowDays", 'I', new BigDecimal(7), new BigDecimal(365), 30),
                        new Spec("minTotal", 'A', BigDecimal.ZERO, null, BigDecimal.ZERO)));
        SPECS.put(SHARED_IDENTITY,
                List.of(new Spec("checkMobile", 'B', null, null, true), new Spec("checkIdNumber", 'B', null, null, true),
                        new Spec("maxClientsPerMobile", 'I', BigDecimal.ONE, new BigDecimal(20), 1),
                        new Spec("maxClientsPerIdNumber", 'I', BigDecimal.ONE, new BigDecimal(20), 1)));
    }

    private AmlRules() {}

    public static List<String> settingNames(final String code) {
        return SPECS.getOrDefault(code, List.of()).stream().map(Spec::name).toList();
    }

    /** One problem with a setting: the parameter and a sentence for the user. */
    public record Problem(String parameter, String message) {
    }

    /**
     * Merge {@code changes} into {@code current} (both setting maps) and check the result. Returns the problems; when
     * there are none, {@code out} holds the merged settings with defaults filled in. A required setting (an amount with
     * no default) may stay empty only while the rule is off.
     */
    public static List<Problem> merge(final String code, final Map<String, Object> current, final JsonObject changes, final boolean enabled,
            final Map<String, Object> out) {
        final List<Problem> problems = new ArrayList<>();
        final List<Spec> specs = SPECS.get(code);
        if (specs == null) {
            problems.add(new Problem("code", "Unknown rule " + code + "."));
            return problems;
        }
        for (final String key : changes.keySet()) {
            if (specs.stream().noneMatch(s -> s.name().equals(key))) {
                problems.add(new Problem(key, key + " is not a setting of " + code + ". Its settings are " + settingNames(code) + "."));
            }
        }
        for (final Spec s : specs) {
            Object value = current == null ? null : current.get(s.name());
            if (changes.has(s.name())) {
                final JsonElement e = changes.get(s.name());
                value = e == null || e.isJsonNull() ? null : read(s, e, problems);
            }
            if (value == null) {
                value = s.dflt();
            }
            if (value == null) {
                if (enabled) {
                    problems.add(new Problem(s.name(), s.name() + " is required to switch " + code + " on."));
                }
                continue;
            }
            out.put(s.name(), value);
        }
        return problems;
    }

    private static Object read(final Spec s, final JsonElement e, final List<Problem> problems) {
        if (!e.isJsonPrimitive()) {
            problems.add(new Problem(s.name(), s.name() + " must be a " + typeName(s) + "."));
            return null;
        }
        if (s.type() == 'B') {
            if (!e.getAsJsonPrimitive().isBoolean()) {
                problems.add(new Problem(s.name(), s.name() + " must be true or false."));
                return null;
            }
            return e.getAsBoolean();
        }
        final BigDecimal n;
        try {
            n = new BigDecimal(e.getAsString().trim());
        } catch (NumberFormatException ex) {
            problems.add(new Problem(s.name(), s.name() + " must be a " + typeName(s) + "."));
            return null;
        }
        if (s.type() == 'I' && n.stripTrailingZeros().scale() > 0) {
            problems.add(new Problem(s.name(), s.name() + " must be a whole number."));
            return null;
        }
        if ((s.min() != null && n.compareTo(s.min()) < 0) || (s.max() != null && n.compareTo(s.max()) > 0)) {
            problems.add(new Problem(s.name(), s.name() + " must be " + range(s) + "."));
            return null;
        }
        return s.type() == 'I' ? (Object) n.intValueExact() : n;
    }

    private static String typeName(final Spec s) {
        return switch (s.type()) {
            case 'I' -> "whole number";
            case 'B' -> "true or false";
            default -> "number";
        };
    }

    private static String range(final Spec s) {
        if (s.max() == null) {
            return "at least " + s.min().toPlainString();
        }
        return "from " + s.min().toPlainString() + " to " + s.max().toPlainString();
    }

    /**
     * The stored settings JSON as a map, typed as the specs say, with defaults for what is missing. Unknown keys in
     * storage are dropped.
     */
    public static Map<String, Object> parse(final String code, final String json) {
        final Map<String, Object> out = new LinkedHashMap<>();
        if (json == null || json.isBlank() || !SPECS.containsKey(code)) {
            return out;
        }
        final JsonObject o = JsonParser.parseString(json).getAsJsonObject();
        for (final Spec s : SPECS.get(code)) {
            final JsonElement e = o.get(s.name());
            if (e == null || e.isJsonNull()) {
                if (s.dflt() != null) {
                    out.put(s.name(), s.dflt());
                }
                continue;
            }
            out.put(s.name(), switch (s.type()) {
                case 'B' -> e.getAsBoolean();
                case 'I' -> e.getAsInt();
                default -> e.getAsBigDecimal();
            });
        }
        return out;
    }

    // ----- typed views of the settings

    public record Structuring(BigDecimal threshold, int bandPercent, int minCount, int windowDays, boolean cashOnly) {

        /** The lowest amount that counts as "just under" the threshold. */
        public BigDecimal bandFloor() {
            return this.threshold.multiply(BigDecimal.valueOf(100 - this.bandPercent)).divide(BigDecimal.valueOf(100), 6,
                    RoundingMode.HALF_UP);
        }

        public boolean inBand(final BigDecimal amount) {
            return amount != null && amount.compareTo(bandFloor()) >= 0 && amount.compareTo(this.threshold) < 0;
        }

        /** Enough deposits in the band, together at or over the threshold. */
        public boolean hit(final long count, final BigDecimal total) {
            return count >= this.minCount && total != null && total.compareTo(this.threshold) >= 0;
        }
    }

    public record RapidMovement(BigDecimal minInflow, int outPercent, int windowMinutes, int minCounterparties) {

        public boolean hit(final BigDecimal inflow, final BigDecimal outflow, final int counterparties) {
            if (inflow == null || outflow == null || inflow.signum() <= 0) {
                return false;
            }
            final BigDecimal needed = inflow.multiply(BigDecimal.valueOf(this.outPercent)).divide(BigDecimal.valueOf(100), 6,
                    RoundingMode.HALF_UP);
            return outflow.compareTo(needed) >= 0 && counterparties >= this.minCounterparties;
        }

        public int percentOut(final BigDecimal inflow, final BigDecimal outflow) {
            return outflow.multiply(BigDecimal.valueOf(100)).divide(inflow, 0, RoundingMode.DOWN).intValue();
        }
    }

    public record DormantReactivation(int dormantDays, BigDecimal minAmount) {

        /** Quiet for at least dormantDays before this transaction, and the amount large enough. */
        public boolean hit(final LocalDate lastActivity, final LocalDate on, final BigDecimal amount) {
            return lastActivity != null && on != null && amount != null && amount.compareTo(this.minAmount) >= 0
                    && ChronoUnit.DAYS.between(lastActivity, on) >= this.dormantDays;
        }
    }

    public record IncomeMismatch(BigDecimal multiple, int windowDays, BigDecimal minTotal) {

        /** What the declared monthly income allows over the window: monthly × windowDays / 30 × multiple. */
        public BigDecimal limit(final BigDecimal monthlyIncome) {
            return monthlyIncome.multiply(BigDecimal.valueOf(this.windowDays)).multiply(this.multiple).divide(BigDecimal.valueOf(30), 6,
                    RoundingMode.HALF_UP);
        }

        public boolean hit(final BigDecimal monthlyIncome, final BigDecimal credits) {
            return monthlyIncome != null && credits != null && credits.compareTo(this.minTotal) >= 0
                    && credits.compareTo(limit(monthlyIncome)) > 0;
        }
    }

    public record SharedIdentity(boolean checkMobile, boolean checkIdNumber, int maxClientsPerMobile, int maxClientsPerIdNumber) {
    }

    public static Structuring structuring(final Map<String, Object> s) {
        return new Structuring((BigDecimal) s.get("threshold"), (Integer) s.get("bandPercent"), (Integer) s.get("minCount"),
                (Integer) s.get("windowDays"), (Boolean) s.get("cashOnly"));
    }

    public static RapidMovement rapidMovement(final Map<String, Object> s) {
        return new RapidMovement((BigDecimal) s.get("minInflow"), (Integer) s.get("outPercent"), (Integer) s.get("windowMinutes"),
                (Integer) s.get("minCounterparties"));
    }

    public static DormantReactivation dormantReactivation(final Map<String, Object> s) {
        return new DormantReactivation((Integer) s.get("dormantDays"), (BigDecimal) s.get("minAmount"));
    }

    public static IncomeMismatch incomeMismatch(final Map<String, Object> s) {
        return new IncomeMismatch((BigDecimal) s.get("multiple"), (Integer) s.get("windowDays"), (BigDecimal) s.get("minTotal"));
    }

    public static SharedIdentity sharedIdentity(final Map<String, Object> s) {
        return new SharedIdentity((Boolean) s.get("checkMobile"), (Boolean) s.get("checkIdNumber"), (Integer) s.get("maxClientsPerMobile"),
                (Integer) s.get("maxClientsPerIdNumber"));
    }

    // ----- identity normalisation

    /** A mobile number reduced to its last nine digits, so +263 77 123 4567, 0771234567 and 263771234567 match. */
    public static String normalMobile(final String mobile) {
        if (mobile == null) {
            return null;
        }
        final String digits = mobile.replaceAll("[^0-9]", "");
        return digits.length() < 7 ? null : digits.length() > 9 ? digits.substring(digits.length() - 9) : digits;
    }

    /** An ID number with spaces, dashes and other separators removed, in upper case: 63-123456 A 78 is 63123456A78. */
    public static String normalIdNumber(final String key) {
        if (key == null) {
            return null;
        }
        final String s = key.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", "");
        return s.length() < 4 ? null : s;
    }

    /** The last four characters, for subjects shown to people. */
    public static String tail(final String s) {
        return s == null ? "" : s.length() <= 4 ? s : "…" + s.substring(s.length() - 4);
    }
}
