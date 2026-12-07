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
package org.apache.fineract.commands.fieldchange;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import org.apache.fineract.infrastructure.core.domain.ExternalId;
import org.junit.jupiter.api.Test;

class FieldChangeRulesTest {

    @Test
    void theCommandLogAndHighVolumeRecordsAreLeftOut() {
        assertThat(FieldChangeRules.isExcludedEntity("CommandSource")).isTrue();
        assertThat(FieldChangeRules.isExcludedEntity("LoanTransaction")).isTrue();
        assertThat(FieldChangeRules.isExcludedEntity("LoanRepaymentScheduleInstallment")).isTrue();
        assertThat(FieldChangeRules.isExcludedEntity("SavingsAccountTransaction")).isTrue();
        assertThat(FieldChangeRules.isExcludedEntity("JournalEntry")).isTrue();
        assertThat(FieldChangeRules.isExcludedEntity(null)).isTrue();

        // what an auditor asks about is recorded
        assertThat(FieldChangeRules.isExcludedEntity("Client")).isFalse();
        assertThat(FieldChangeRules.isExcludedEntity("AppUser")).isFalse();
        assertThat(FieldChangeRules.isExcludedEntity("Role")).isFalse();
        assertThat(FieldChangeRules.isExcludedEntity("LoanProduct")).isFalse();
        assertThat(FieldChangeRules.isExcludedEntity("Loan")).isFalse();
        assertThat(FieldChangeRules.isExcludedEntity("SavingsAccount")).isFalse();
        assertThat(FieldChangeRules.isExcludedEntity("GlobalConfigurationProperty")).isFalse();
    }

    @Test
    void bookkeepingFieldsAndDerivedColumnsAreLeftOut() {
        assertThat(FieldChangeRules.isExcludedField("version", "version")).isTrue();
        assertThat(FieldChangeRules.isExcludedField("lastModifiedDate", "last_modified_on_utc")).isTrue();
        assertThat(FieldChangeRules.isExcludedField("accountBalance", "account_balance_derived")).isTrue();
        assertThat(FieldChangeRules.isExcludedField("totalOutstanding", "TOTAL_OUTSTANDING_DERIVED")).isTrue();
        assertThat(FieldChangeRules.isExcludedField(null, "x")).isTrue();

        assertThat(FieldChangeRules.isExcludedField("mobileNo", "mobile_no")).isFalse();
        assertThat(FieldChangeRules.isExcludedField("nominalAnnualInterestRate", "nominal_annual_interest_rate")).isFalse();
        // an embedded part has no column of its own; it is opened, not skipped
        assertThat(FieldChangeRules.isExcludedField("summary", null)).isFalse();
    }

    @Test
    void secretsAreHiddenByNameAndByRecord() {
        assertThat(FieldChangeRules.isHidden("AppUser", "password")).isTrue();
        assertThat(FieldChangeRules.isHidden("AppUser", "firstTimeLoginRemaining")).isFalse();
        assertThat(FieldChangeRules.isHidden("Hook", "secretKey")).isTrue();
        assertThat(FieldChangeRules.isHidden("X", "accessToken")).isTrue();
        assertThat(FieldChangeRules.isHidden("X", "cardPin")).isTrue();
        // a stored setting of an outside service can be a password whatever its field is called
        assertThat(FieldChangeRules.isHidden("ExternalServicesProperties", "value")).isTrue();

        assertThat(FieldChangeRules.isHidden("Client", "mobileNo")).isFalse();
        assertThat(FieldChangeRules.isHidden("Client", "displayName")).isFalse();
        assertThat(FieldChangeRules.isHidden("Loan", "principal")).isFalse();
        assertThat(FieldChangeRules.isHidden(null, null)).isFalse();
    }

    @Test
    void valuesAreWrittenPlainly() {
        assertThat(FieldChangeRules.render(null)).isNull();
        assertThat(FieldChangeRules.render("Harare")).isEqualTo("Harare");
        assertThat(FieldChangeRules.render(new BigDecimal("1E+3"))).isEqualTo("1000");
        // a number is the number, whatever scale the column or the request gave it
        assertThat(FieldChangeRules.render(new BigDecimal("12.500000"))).isEqualTo("12.5");
        assertThat(FieldChangeRules.render(new BigDecimal("5.000000"))).isEqualTo(FieldChangeRules.render(new BigDecimal("5")));
        assertThat(FieldChangeRules.render(new BigDecimal("0.000000"))).isEqualTo("0");
        assertThat(FieldChangeRules.render(new BigDecimal("1200"))).isEqualTo("1200");
        assertThat(FieldChangeRules.render(300)).isEqualTo("300");
        assertThat(FieldChangeRules.render(true)).isEqualTo("true");
        assertThat(FieldChangeRules.render(LocalDate.of(2026, 12, 7))).isEqualTo("2026-12-07");
        assertThat(FieldChangeRules.render(Thread.State.BLOCKED)).isEqualTo("BLOCKED");
        assertThat(FieldChangeRules.render(new byte[] { 1, 2, 3 })).isEqualTo("(binary)");
        // an external id is the id, not the object that wraps it
        assertThat(FieldChangeRules.render(new ExternalId("EXT-1"))).isEqualTo("EXT-1");
        assertThat(FieldChangeRules.render(ExternalId.empty())).isNull();
        // a value object that prints nothing of itself is named by its kind, never by its memory address
        assertThat(FieldChangeRules.render(new Object())).isEqualTo("(Object)");
    }

    @Test
    void aValueTheDatabaseCouldNotStoreIsMadeStorable() {
        // PostgreSQL refuses a NUL character in text, and a refused insert would take the command with it
        assertThat(FieldChangeRules.render("a\u0000b")).isEqualTo("ab");

        final String longValue = "x".repeat(FieldChangeRules.VALUE_MAX_LENGTH + 500);
        final String stored = FieldChangeRules.render(longValue);
        assertThat(stored).hasSize(FieldChangeRules.VALUE_MAX_LENGTH).endsWith("…");
        assertThat(FieldChangeRules.render("x".repeat(FieldChangeRules.VALUE_MAX_LENGTH))).hasSize(FieldChangeRules.VALUE_MAX_LENGTH)
                .doesNotContain("…");
    }
}
