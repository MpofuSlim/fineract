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
package org.apache.fineract.infrastructure.security.alert;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.fineract.useradministration.dormancy.DormancyRules;

/**
 * Which recorded events raise a security alert, and how severe. Pure: the scanner hands in what it read, and gets back
 * the alert to keep (if any).
 *
 * <p>
 * Severities: HIGH (a change that widens access or weakens a control: role permissions, user roles, dual control
 * switched off, security settings, IP rules, report SQL, our own security jobs changed, an AML rule changed, a failed
 * seal check, a seal finding acknowledged), MEDIUM (worth a look the same day: a user created, unlocked or reactivated,
 * an API key issued, an address blocked, an administrator signing in from a new address) and LOW (listed, never
 * emailed). A MEDIUM change made outside working hours becomes HIGH.
 */
public final class SecurityAlertRules {

    public static final String HIGH = "HIGH";
    public static final String MEDIUM = "MEDIUM";
    public static final String LOW = "LOW";
    public static final List<String> SEVERITIES = List.of(HIGH, MEDIUM, LOW);

    public static final String WORKING_HOURS_CONFIG = "security-alert-working-hours";
    public static final String DEFAULT_WORKING_HOURS = "MON-FRI 07:00-18:00";

    /** The sources an alert is raised from. */
    public static final String COMMAND = "COMMAND";
    public static final String ACCESS = "ACCESS";
    public static final String SEALCHECK = "SEALCHECK";

    /** Jobs whose change switches off or weakens a security control. */
    static final Set<String> SECURITY_JOBS = Set.of("Seal Audit Records", "Verify Audit Seals", "Raise Security Alerts",
            "Switch Off Dormant Staff Accounts");

    /** Settings that are security controls; others matching SECURITY_WORDS count too. */
    static final Set<String> SECURITY_SETTINGS = Set.of("maker-checker", "ip-allow-list", "ip-auto-block", "ip-auto-block-minutes",
            "ip-auto-block-window-minutes", "api-key-max-days", "access-log-reads", "access-log-read-dedup-minutes", "staff-dormant-days",
            "purge-processed-commands-older-than-days", WORKING_HOURS_CONFIG);
    static final List<String> SECURITY_WORDS = List.of("password", "login", "maker-checker", "two-factor", "otp", "security", "audit",
            "purge", "session", "api-key", "ip-", "access-log", "dormant");

    private static final int LIST_MAX = 10;
    private static final Pattern HOURS = Pattern.compile("(MON|TUE|WED|THU|FRI|SAT|SUN)(?:-(MON|TUE|WED|THU|FRI|SAT|SUN))?\\s+"
            + "([01]\\d|2[0-3]):([0-5]\\d)-([01]\\d|2[0-3]):([0-5]\\d)");

    private SecurityAlertRules() {}

    public record Alert(String kind, String severity, String subject, String detail) {

        Alert escalated(final String why) {
            return new Alert(this.kind, HIGH, this.subject, join(this.detail, why));
        }
    }

    /** A processed command, with the names the scanner resolved for it. */
    public record CommandFact(long id, String entity, String action, Long makerId, String maker, Long resourceId, String json,
            String configName, String jobName, Long officeId, Instant madeAt) {
    }

    /**
     * An access-log row. For a sign-in the scanner says whether the user holds a powerful permission, whether this
     * address signed in as them in the last 90 days, and whether they signed in at all before.
     */
    public record AccessFact(long id, String eventType, Long userId, String username, String ip, String detail, Instant occurredAt,
            boolean powerfulUser, boolean addressSeenBefore, boolean signedInBefore) {
    }

    /** Working days and hours in the tenant's time zone; the end is exclusive. */
    public record WorkingHours(Set<DayOfWeek> days, LocalTime from, LocalTime to) {

        public boolean covers(final Instant at, final ZoneId zone) {
            final ZonedDateTime t = at.atZone(zone);
            final LocalTime time = t.toLocalTime();
            return this.days.contains(t.getDayOfWeek()) && !time.isBefore(this.from) && time.isBefore(this.to);
        }
    }

    /** "MON-FRI 07:00-18:00" or "MON-SAT 08:00-17:30", the end after the start. Null when it is not that shape. */
    public static WorkingHours parseHours(final String text) {
        if (text == null) {
            return null;
        }
        final Matcher m = HOURS.matcher(text.trim().toUpperCase(Locale.ROOT));
        if (!m.matches()) {
            return null;
        }
        final DayOfWeek first = day(m.group(1));
        final DayOfWeek last = m.group(2) == null ? first : day(m.group(2));
        final LocalTime from = LocalTime.of(Integer.parseInt(m.group(3)), Integer.parseInt(m.group(4)));
        final LocalTime to = LocalTime.of(Integer.parseInt(m.group(5)), Integer.parseInt(m.group(6)));
        if (!to.isAfter(from)) {
            return null;
        }
        final Set<DayOfWeek> days = EnumSet.noneOf(DayOfWeek.class);
        DayOfWeek d = first;
        while (true) {
            days.add(d);
            if (d == last) {
                break;
            }
            d = d.plus(1);
        }
        return new WorkingHours(days, from, to);
    }

    private static DayOfWeek day(final String abbreviation) {
        return switch (abbreviation) {
            case "MON" -> DayOfWeek.MONDAY;
            case "TUE" -> DayOfWeek.TUESDAY;
            case "WED" -> DayOfWeek.WEDNESDAY;
            case "THU" -> DayOfWeek.THURSDAY;
            case "FRI" -> DayOfWeek.FRIDAY;
            case "SAT" -> DayOfWeek.SATURDAY;
            default -> DayOfWeek.SUNDAY;
        };
    }

    // ----- commands

    public static Optional<Alert> forCommand(final CommandFact c, final WorkingHours hours, final ZoneId zone) {
        final Optional<Alert> alert = commandAlert(c);
        if (alert.isEmpty() || hours == null || c.madeAt() == null || hours.covers(c.madeAt(), zone)
                || LOW.equals(alert.get().severity())) {
            return alert;
        }
        return Optional.of(alert.get().escalated("outside working hours"));
    }

    private static Optional<Alert> commandAlert(final CommandFact c) {
        final String entity = c.entity() == null ? "" : c.entity();
        final String action = c.action() == null ? "" : c.action();
        final String by = c.maker() == null ? "an unknown user" : c.maker();
        final String id = c.resourceId() == null ? "" : " " + c.resourceId();
        return switch (entity) {
            case "ROLE" -> switch (action) {
                case "PERMISSIONS" -> Optional.of(rolePermissions(c, by, id));
                case "CREATE" -> alert("ROLE_CREATED", MEDIUM, "role" + id, "created by " + by);
                case "UPDATE", "DELETE", "DISABLE", "ENABLE" ->
                    alert("ROLE_CHANGED", MEDIUM, "role" + id, action.toLowerCase(Locale.ROOT) + " by " + by);
                default -> Optional.empty();
            };
            case "USER" -> switch (action) {
                case "CREATE" -> alert("USER_CREATED", MEDIUM, "user" + id, "created by " + by);
                case "UPDATE" -> {
                    final JsonObject o = object(c.json());
                    if (o.has("roles")) {
                        yield alert("USER_ROLES_CHANGED", HIGH, "user" + id, "roles set to " + ids(o.get("roles")) + " by " + by);
                    }
                    yield alert("USER_CHANGED", LOW, "user" + id, "fields " + String.join(", ", o.keySet()) + " changed by " + by);
                }
                case "DELETE" -> alert("USER_DELETED", MEDIUM, "user" + id, "deleted by " + by);
                case "UNLOCK" -> alert("USER_UNLOCKED", MEDIUM, "user" + id, "unlocked by " + by);
                case "REACTIVATE" -> alert("USER_REACTIVATED", MEDIUM, "user" + id, "reactivated after dormancy by " + by);
                case "EXEMPTDORMANCY" -> alert("USER_DORMANCY_EXEMPTED", MEDIUM, "user" + id, "exempted from dormancy by " + by);
                case "CHANGEPWD" -> c.makerId() != null && c.makerId().equals(c.resourceId()) ? Optional.empty()
                        : alert("USER_PASSWORD_SET_BY_ANOTHER", MEDIUM, "user" + id, "password set by " + by);
                default -> Optional.empty();
            };
            case "PERMISSION" -> Optional.of(makerChecker(c, by));
            case "CONFIGURATION" -> Optional.of(setting(c, by));
            case "PASSWORD_PREFERENCES" -> alert("PASSWORD_POLICY_CHANGED", HIGH, "password policy", "changed by " + by);
            case "TWOFACTOR_CONFIGURATION" -> alert("TWO_FACTOR_CHANGED", HIGH, "two-factor settings", "changed by " + by);
            case "EXTERNALSERVICES" -> alert("EXTERNAL_SERVICE_CHANGED", HIGH, "external service settings",
                    "changed by " + by + " (email, SMS or storage credentials)");
            case "IPACCESSRULE" -> alert("IP_RULE_CHANGED", HIGH, "IP access rule" + id, action.toLowerCase(Locale.ROOT) + " by " + by);
            case "IPBLOCK" -> "DELETE".equals(action) ? alert("IP_UNBLOCKED", MEDIUM, "IP block", "lifted by " + by)
                    : alert("IP_BLOCKED_BY_HAND", LOW, "IP block", "added by " + by);
            case "APIKEY" -> switch (action) {
                case "CREATE", "ROTATE" ->
                    alert("API_KEY_ISSUED", MEDIUM, "API key" + id, ("CREATE".equals(action) ? "issued" : "rotated") + " by " + by);
                default -> alert("API_KEY_REVOKED", LOW, "API key" + id, action.toLowerCase(Locale.ROOT) + " by " + by);
            };
            case "USERLIMIT" -> alert("USER_LIMIT_CHANGED", MEDIUM, "posting limit" + id, action.toLowerCase(Locale.ROOT) + " by " + by);
            case "REPORT" -> "DELETE".equals(action) ? Optional.empty()
                    : alert("REPORT_SQL_CHANGED", HIGH, "report" + id,
                            action.toLowerCase(Locale.ROOT) + "d by " + by + " (a report runs its SQL against the database)");
            case "HOOK", "HOOKSIGNINGSECRET" ->
                alert("WEBHOOK_CHANGED", MEDIUM, "webhook" + id, action.toLowerCase(Locale.ROOT) + " by " + by + " (where data is sent)");
            // running a job by hand (EXECUTEJOB) changes nothing about it
            case "SCHEDULER" -> "UPDATE".equals(action) ? Optional.of(job(c, by)) : Optional.empty();
            // a monitoring rule switched off or its threshold raised lets laundering through unseen
            case "AMLRULE" -> alert("AML_RULE_CHANGED", HIGH, "AML rule" + id, action.toLowerCase(Locale.ROOT) + "d by " + by);
            // an acknowledged finding stops failing the seal check, so the security team hears of every one
            case "AUDITSEAL" -> "ACKNOWLEDGE".equals(action)
                    ? alert("AUDIT_FINDING_ACKNOWLEDGED", HIGH, "audit seal finding acknowledgement" + id,
                            "acknowledged by " + by + "; the finding no longer fails the seal check")
                    : Optional.empty();
            default -> Optional.empty();
        };
    }

    private static Alert rolePermissions(final CommandFact c, final String by, final String id) {
        final Map<String, List<String>> split = switches(object(c.json()).get("permissions"));
        final List<String> granted = split.get("on");
        final List<String> removed = split.get("off");
        final List<String> powerful = granted.stream().filter(DormancyRules.POWERFUL::contains).toList();
        final StringBuilder detail = new StringBuilder("changed by ").append(by);
        if (!powerful.isEmpty()) {
            detail.append("; grants ").append(String.join(", ", powerful));
        }
        if (!granted.isEmpty()) {
            detail.append("; granted ").append(list(granted));
        }
        if (!removed.isEmpty()) {
            detail.append("; removed ").append(list(removed));
        }
        return new Alert("ROLE_PERMISSIONS_CHANGED", HIGH, "role" + id, detail.toString());
    }

    private static Alert makerChecker(final CommandFact c, final String by) {
        final Map<String, List<String>> split = switches(object(c.json()).get("permissions"));
        final List<String> off = split.get("off");
        if (!off.isEmpty()) {
            return new Alert("MAKER_CHECKER_SWITCHED_OFF", HIGH, "maker-checker tasks",
                    "dual control switched off for " + list(off) + " by " + by);
        }
        return new Alert("MAKER_CHECKER_CHANGED", MEDIUM, "maker-checker tasks",
                "dual control switched on for " + list(split.get("on")) + " by " + by);
    }

    private static Alert setting(final CommandFact c, final String by) {
        final String name = c.configName() == null ? "setting " + c.resourceId() : c.configName();
        final JsonObject o = object(c.json());
        final List<String> parts = new ArrayList<>();
        for (final String key : List.of("enabled", "value", "stringValue", "dateValue")) {
            if (o.has(key) && !o.get(key).isJsonNull()) {
                parts.add(key + " " + (o.get(key).isJsonPrimitive() ? o.get(key).getAsString() : o.get(key).toString()));
            }
        }
        final String detail = (parts.isEmpty() ? "changed" : String.join(", ", parts)) + " by " + by;
        return securitySetting(name) ? new Alert("SECURITY_SETTING_CHANGED", HIGH, name, detail)
                : new Alert("SETTING_CHANGED", LOW, name, detail);
    }

    static boolean securitySetting(final String name) {
        if (name == null) {
            return false;
        }
        final String n = name.toLowerCase(Locale.ROOT);
        return SECURITY_SETTINGS.contains(n) || SECURITY_WORDS.stream().anyMatch(n::contains);
    }

    private static Alert job(final CommandFact c, final String by) {
        final String name = c.jobName() == null ? "job " + c.resourceId() : c.jobName();
        final JsonObject o = object(c.json());
        final boolean switchedOff = o.has("active") && o.get("active").isJsonPrimitive() && !o.get("active").getAsBoolean();
        final String detail = (switchedOff ? "switched off" : "changed (" + String.join(", ", o.keySet()) + ")") + " by " + by;
        if (SECURITY_JOBS.contains(name)) {
            return new Alert("SECURITY_JOB_CHANGED", HIGH, name, detail);
        }
        return new Alert("JOB_CHANGED", switchedOff ? MEDIUM : LOW, name, detail);
    }

    // ----- access log

    public static Optional<Alert> forAccess(final AccessFact a, final WorkingHours hours, final ZoneId zone) {
        final String who = a.username() == null ? "an unknown user" : a.username();
        final String from = a.ip() == null ? "an unknown address" : a.ip();
        switch (a.eventType() == null ? "" : a.eventType()) {
            case "LOGIN_SUCCESS": {
                if (!a.signedInBefore()) {
                    return Optional.empty();
                }
                final boolean outside = hours != null && a.occurredAt() != null && !hours.covers(a.occurredAt(), zone);
                if (!a.addressSeenBefore()) {
                    if (!a.powerfulUser()) {
                        return alert("NEW_ADDRESS_SIGN_IN", LOW, "user " + who, "signed in from " + from + ", not seen in 90 days");
                    }
                    final Alert alert = new Alert("NEW_ADDRESS_SIGN_IN", MEDIUM, "user " + who,
                            "administrator signed in from " + from + ", not seen in 90 days");
                    return Optional.of(outside ? alert.escalated("outside working hours") : alert);
                }
                return a.powerfulUser() && outside
                        ? alert("ADMIN_SIGN_IN_OUT_OF_HOURS", MEDIUM, "user " + who,
                                "administrator signed in from " + from + " outside working hours")
                        : Optional.empty();
            }
            case "IP_BLOCKED":
                return alert("ADDRESS_BLOCKED", MEDIUM, "address " + from, join(a.detail(), "last username tried: " + who));
            case "USER_DORMANT":
                return alert("USER_SWITCHED_OFF_DORMANT", LOW, "user " + who, a.detail());
            default:
                return Optional.empty();
        }
    }

    // ----- seal checks

    public static Alert forSealCheck(final String firstProblem, final long chainBreaks, final long changed, final long deleted,
            final long unknownKey, final long unsealed, final boolean headOk) {
        final List<String> parts = new ArrayList<>();
        if (chainBreaks > 0) {
            parts.add(chainBreaks + " chain break(s)");
        }
        if (changed > 0) {
            parts.add(changed + " changed");
        }
        if (deleted > 0) {
            parts.add(deleted + " deleted");
        }
        if (unknownKey > 0) {
            parts.add(unknownKey + " under an unknown key");
        }
        if (unsealed > 0) {
            parts.add(unsealed + " unsealed");
        }
        if (!headOk) {
            parts.add("head cut");
        }
        return new Alert("AUDIT_SEAL_CHECK_FAILED", HIGH, "audit trail",
                join(String.join(", ", parts), firstProblem == null ? null : "first: " + firstProblem));
    }

    // -----

    private static Optional<Alert> alert(final String kind, final String severity, final String subject, final String detail) {
        return Optional.of(new Alert(kind, severity, subject, detail));
    }

    static JsonObject object(final String json) {
        if (json == null || json.isBlank()) {
            return new JsonObject();
        }
        try {
            final JsonElement e = JsonParser.parseString(json);
            return e.isJsonObject() ? e.getAsJsonObject() : new JsonObject();
        } catch (RuntimeException e) {
            return new JsonObject();
        }
    }

    /** {"CODE": true, "OTHER": false} → on: [CODE], off: [OTHER]. */
    static Map<String, List<String>> switches(final JsonElement permissions) {
        final List<String> on = new ArrayList<>();
        final List<String> off = new ArrayList<>();
        if (permissions != null && permissions.isJsonObject()) {
            for (final Map.Entry<String, JsonElement> e : permissions.getAsJsonObject().entrySet()) {
                final JsonElement v = e.getValue();
                final boolean value = v != null && v.isJsonPrimitive() && "true".equalsIgnoreCase(v.getAsString());
                (value ? on : off).add(e.getKey());
            }
        }
        return Map.of("on", on, "off", off);
    }

    private static String ids(final JsonElement roles) {
        if (roles == null || !roles.isJsonArray()) {
            return "[]";
        }
        final List<String> out = new ArrayList<>();
        roles.getAsJsonArray().forEach(r -> out.add(r.isJsonPrimitive() ? r.getAsString() : r.toString()));
        return "[" + String.join(", ", out) + "]";
    }

    private static String list(final List<String> codes) {
        if (codes.size() <= LIST_MAX) {
            return String.join(", ", codes);
        }
        return String.join(", ", codes.subList(0, LIST_MAX)) + " and " + (codes.size() - LIST_MAX) + " more";
    }

    static String join(final String a, final String b) {
        if (a == null || a.isBlank()) {
            return b;
        }
        if (b == null || b.isBlank()) {
            return a;
        }
        return a + "; " + b;
    }
}
