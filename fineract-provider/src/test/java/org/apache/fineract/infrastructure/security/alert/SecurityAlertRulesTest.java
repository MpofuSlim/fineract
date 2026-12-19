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

import static org.assertj.core.api.Assertions.assertThat;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Optional;
import org.apache.fineract.infrastructure.security.alert.SecurityAlertRules.AccessFact;
import org.apache.fineract.infrastructure.security.alert.SecurityAlertRules.Alert;
import org.apache.fineract.infrastructure.security.alert.SecurityAlertRules.CommandFact;
import org.apache.fineract.infrastructure.security.alert.SecurityAlertRules.WorkingHours;
import org.junit.jupiter.api.Test;

class SecurityAlertRulesTest {

    private static final ZoneId HARARE = ZoneId.of("Africa/Harare");
    /** Thursday 2026-12-10, 10:00 in Harare (08:00 UTC). */
    private static final Instant WORKDAY = Instant.parse("2026-12-10T08:00:00Z");
    /** Saturday 2026-12-12, 23:00 in Harare. */
    private static final Instant WEEKEND_NIGHT = Instant.parse("2026-12-12T21:00:00Z");
    private static final WorkingHours HOURS = SecurityAlertRules.parseHours("MON-FRI 07:00-18:00");

    private static CommandFact command(final String entity, final String action, final String json) {
        return command(entity, action, json, 7L, WORKDAY);
    }

    private static CommandFact command(final String entity, final String action, final String json, final Long resourceId,
            final Instant at) {
        return new CommandFact(1, entity, action, 3L, "alice", resourceId, json, null, null, 1L, at);
    }

    private static Alert only(final Optional<Alert> alert) {
        assertThat(alert).isPresent();
        return alert.get();
    }

    @Test
    void workingHoursParse() {
        assertThat(HOURS.days()).containsExactly(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY,
                DayOfWeek.FRIDAY);
        assertThat(HOURS.from()).isEqualTo(LocalTime.of(7, 0));
        assertThat(HOURS.to()).isEqualTo(LocalTime.of(18, 0));
        assertThat(SecurityAlertRules.parseHours(" sat 08:00-12:30 ").days()).containsExactly(DayOfWeek.SATURDAY);
        assertThat(SecurityAlertRules.parseHours("FRI-MON 08:00-17:00").days()).containsExactlyInAnyOrder(DayOfWeek.FRIDAY,
                DayOfWeek.SATURDAY, DayOfWeek.SUNDAY, DayOfWeek.MONDAY);
        assertThat(SecurityAlertRules.parseHours("MON-FRI 18:00-07:00")).isNull();
        assertThat(SecurityAlertRules.parseHours("MON-FRI 7:00-18:00")).isNull();
        assertThat(SecurityAlertRules.parseHours("weekdays")).isNull();
        assertThat(SecurityAlertRules.parseHours(null)).isNull();
        assertThat(HOURS.covers(WORKDAY, HARARE)).isTrue();
        assertThat(HOURS.covers(WEEKEND_NIGHT, HARARE)).isFalse();
        assertThat(HOURS.covers(Instant.parse("2026-12-10T16:00:00Z"), HARARE)).as("18:00 is the end, not inside").isFalse();
    }

    @Test
    void grantingAPowerfulPermissionToARoleIsHigh() {
        final Alert a = only(SecurityAlertRules.forCommand(
                command("ROLE", "PERMISSIONS", "{\"permissions\":{\"ALL_FUNCTIONS\":true,\"READ_CLIENT\":true,\"CREATE_LOAN\":false}}"),
                HOURS, HARARE));
        assertThat(a.kind()).isEqualTo("ROLE_PERMISSIONS_CHANGED");
        assertThat(a.severity()).isEqualTo("HIGH");
        assertThat(a.subject()).isEqualTo("role 7");
        assertThat(a.detail()).contains("by alice").contains("grants ALL_FUNCTIONS").contains("granted ALL_FUNCTIONS, READ_CLIENT")
                .contains("removed CREATE_LOAN");
    }

    @Test
    void userRolesChangedIsHighOtherUserChangesAreLow() {
        assertThat(only(SecurityAlertRules.forCommand(command("USER", "UPDATE", "{\"roles\":[\"1\",\"2\"]}"), null, HARARE)))
                .extracting(Alert::kind, Alert::severity).containsExactly("USER_ROLES_CHANGED", "HIGH");
        final Alert other = only(SecurityAlertRules.forCommand(command("USER", "UPDATE", "{\"firstname\":\"A\"}"), null, HARARE));
        assertThat(other.severity()).isEqualTo("LOW");
        assertThat(other.detail()).contains("firstname").doesNotContain("\"A\"");
    }

    @Test
    void anAmlRuleChangedIsHigh() {
        final Alert a = only(SecurityAlertRules.forCommand(command("AMLRULE", "UPDATE", "{\"enabled\":false}"), null, HARARE));
        assertThat(a).extracting(Alert::kind, Alert::severity).containsExactly("AML_RULE_CHANGED", "HIGH");
        assertThat(a.detail()).contains("updated by alice");
    }

    @Test
    void anAcknowledgedSealFindingIsHigh() {
        // an acknowledged finding stops failing the seal check, so every one reaches the security team
        final Alert a = only(SecurityAlertRules.forCommand(command("AUDITSEAL", "ACKNOWLEDGE", "{}"), null, HARARE));
        assertThat(a).extracting(Alert::kind, Alert::severity).containsExactly("AUDIT_FINDING_ACKNOWLEDGED", "HIGH");
        assertThat(a.detail()).contains("acknowledged by alice");
    }

    @Test
    void aPasswordSetByAnotherPersonIsAlertedOneOwnIsNot() {
        assertThat(SecurityAlertRules.forCommand(command("USER", "CHANGEPWD", "{}", 3L, WORKDAY), null, HARARE)).isEmpty();
        assertThat(only(SecurityAlertRules.forCommand(command("USER", "CHANGEPWD", "{}", 9L, WORKDAY), null, HARARE)).kind())
                .isEqualTo("USER_PASSWORD_SET_BY_ANOTHER");
    }

    @Test
    void dualControlSwitchedOffIsHighSwitchedOnIsMedium() {
        assertThat(only(SecurityAlertRules.forCommand(command("PERMISSION", "UPDATE", "{\"permissions\":{\"CREATE_CLIENT\":false}}"), null,
                HARARE))).extracting(Alert::kind, Alert::severity).containsExactly("MAKER_CHECKER_SWITCHED_OFF", "HIGH");
        assertThat(only(
                SecurityAlertRules.forCommand(command("PERMISSION", "UPDATE", "{\"permissions\":{\"CREATE_CLIENT\":true}}"), null, HARARE)))
                .extracting(Alert::kind, Alert::severity).containsExactly("MAKER_CHECKER_CHANGED", "MEDIUM");
    }

    @Test
    void aSecuritySettingIsHighOthersAreLow() {
        final CommandFact security = new CommandFact(1, "CONFIGURATION", "UPDATE", 3L, "alice", 40L, "{\"enabled\":false}", "ip-allow-list",
                null, null, WORKDAY);
        assertThat(only(SecurityAlertRules.forCommand(security, null, HARARE))).extracting(Alert::kind, Alert::severity, Alert::subject)
                .containsExactly("SECURITY_SETTING_CHANGED", "HIGH", "ip-allow-list");
        final CommandFact byWord = new CommandFact(1, "CONFIGURATION", "UPDATE", 3L, "alice", 41L, "{\"value\":3}",
                "max-login-retry-attempts", null, null, WORKDAY);
        assertThat(only(SecurityAlertRules.forCommand(byWord, null, HARARE)).severity()).isEqualTo("HIGH");
        final CommandFact plain = new CommandFact(1, "CONFIGURATION", "UPDATE", 3L, "alice", 42L, "{\"enabled\":true}",
                "allow-backdated-transaction-before-interest-posting", null, null, WORKDAY);
        assertThat(only(SecurityAlertRules.forCommand(plain, null, HARARE))).extracting(Alert::kind, Alert::severity)
                .containsExactly("SETTING_CHANGED", "LOW");
    }

    @Test
    void ourSecurityJobsChangedIsHigh() {
        final CommandFact seal = new CommandFact(1, "SCHEDULER", "UPDATE", 3L, "alice", 5L, "{\"active\":false}", null,
                "Seal Audit Records", null, WORKDAY);
        assertThat(only(SecurityAlertRules.forCommand(seal, null, HARARE))).extracting(Alert::kind, Alert::severity, Alert::detail)
                .containsExactly("SECURITY_JOB_CHANGED", "HIGH", "switched off by alice");
        final CommandFact other = new CommandFact(1, "SCHEDULER", "UPDATE", 3L, "alice", 6L, "{\"active\":false}", null, "Post Interest",
                null, WORKDAY);
        assertThat(only(SecurityAlertRules.forCommand(other, null, HARARE)).severity()).isEqualTo("MEDIUM");
        final CommandFact run = new CommandFact(1, "SCHEDULER", "EXECUTEJOB", 3L, "alice", 5L, "{}", null, "Seal Audit Records", null,
                WORKDAY);
        assertThat(SecurityAlertRules.forCommand(run, null, HARARE)).as("running a job by hand").isEmpty();
    }

    @Test
    void reportSqlAndIpRulesAreHigh() {
        assertThat(only(SecurityAlertRules.forCommand(command("REPORT", "UPDATE", null), null, HARARE)).severity()).isEqualTo("HIGH");
        assertThat(SecurityAlertRules.forCommand(command("REPORT", "DELETE", null), null, HARARE)).isEmpty();
        assertThat(only(SecurityAlertRules.forCommand(command("IPACCESSRULE", "DELETE", null), null, HARARE)).kind())
                .isEqualTo("IP_RULE_CHANGED");
        assertThat(only(SecurityAlertRules.forCommand(command("APIKEY", "CREATE", null), null, HARARE)).severity()).isEqualTo("MEDIUM");
    }

    @Test
    void anOrdinaryOrUnprocessedCommandRaisesNothing() {
        assertThat(SecurityAlertRules.forCommand(command("CLIENT", "CREATE", null), HOURS, HARARE)).isEmpty();
        assertThat(SecurityAlertRules.forCommand(command(null, "PERMISSIONS", "{}"), HOURS, HARARE)).isEmpty();
    }

    @Test
    void aMediumChangeOutsideWorkingHoursBecomesHighALowOneDoesNot() {
        final Alert night = only(SecurityAlertRules.forCommand(command("USER", "CREATE", null, 9L, WEEKEND_NIGHT), HOURS, HARARE));
        assertThat(night.severity()).isEqualTo("HIGH");
        assertThat(night.detail()).endsWith("outside working hours");
        assertThat(only(SecurityAlertRules.forCommand(command("USER", "CREATE", null, 9L, WORKDAY), HOURS, HARARE)).severity())
                .isEqualTo("MEDIUM");
        assertThat(only(SecurityAlertRules.forCommand(command("USER", "CREATE", null, 9L, WEEKEND_NIGHT), null, HARARE)).severity())
                .as("working hours off").isEqualTo("MEDIUM");
        assertThat(only(SecurityAlertRules.forCommand(command("USER", "UPDATE", "{\"firstname\":\"A\"}", 9L, WEEKEND_NIGHT), HOURS, HARARE))
                .severity()).isEqualTo("LOW");
    }

    @Test
    void signIns() {
        assertThat(SecurityAlertRules.forAccess(
                new AccessFact(1, "LOGIN_SUCCESS", 3L, "alice", "198.51.100.7", null, WORKDAY, true, false, false), HOURS, HARARE))
                .as("first sign-in ever: nothing to compare with").isEmpty();
        assertThat(only(SecurityAlertRules.forAccess(
                new AccessFact(2, "LOGIN_SUCCESS", 3L, "alice", "198.51.100.7", null, WORKDAY, true, false, true), HOURS, HARARE)))
                .extracting(Alert::kind, Alert::severity).containsExactly("NEW_ADDRESS_SIGN_IN", "MEDIUM");
        assertThat(only(SecurityAlertRules.forAccess(
                new AccessFact(3, "LOGIN_SUCCESS", 3L, "alice", "198.51.100.7", null, WEEKEND_NIGHT, true, false, true), HOURS, HARARE))
                .severity()).isEqualTo("HIGH");
        assertThat(only(SecurityAlertRules.forAccess(
                new AccessFact(4, "LOGIN_SUCCESS", 4L, "teller", "198.51.100.7", null, WORKDAY, false, false, true), HOURS, HARARE))
                .severity()).isEqualTo("LOW");
        assertThat(SecurityAlertRules
                .forAccess(new AccessFact(5, "LOGIN_SUCCESS", 3L, "alice", "198.51.100.7", null, WORKDAY, true, true, true), HOURS, HARARE))
                .isEmpty();
        assertThat(only(SecurityAlertRules.forAccess(
                new AccessFact(6, "LOGIN_SUCCESS", 3L, "alice", "198.51.100.7", null, WEEKEND_NIGHT, true, true, true), HOURS, HARARE))
                .kind()).isEqualTo("ADMIN_SIGN_IN_OUT_OF_HOURS");
    }

    @Test
    void anAutoBlockedAddressIsMedium() {
        final Alert a = only(SecurityAlertRules.forAccess(new AccessFact(7, "IP_BLOCKED", null, "mifos", "203.0.113.9",
                "20 failed sign-ins within 15 minutes; for 60 minutes", WORKDAY, false, false, false), null, HARARE));
        assertThat(a.kind()).isEqualTo("ADDRESS_BLOCKED");
        assertThat(a.subject()).isEqualTo("address 203.0.113.9");
        assertThat(a.detail()).contains("20 failed sign-ins").contains("last username tried: mifos");
        assertThat(SecurityAlertRules.forAccess(
                new AccessFact(8, "RECORD_VIEWED", 3L, "alice", "198.51.100.7", null, WORKDAY, true, false, true), HOURS, HARARE))
                .isEmpty();
    }

    @Test
    void aFailedSealCheckIsHigh() {
        final Alert a = SecurityAlertRules.forSealCheck("COMMAND 11 changed (seal 101)", 0, 1, 0, 0, 0, false);
        assertThat(a.severity()).isEqualTo("HIGH");
        assertThat(a.detail()).isEqualTo("1 changed, head cut; first: COMMAND 11 changed (seal 101)");
    }
}
