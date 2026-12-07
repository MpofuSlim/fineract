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

import java.math.BigDecimal;
import java.util.Locale;
import java.util.Set;
import org.apache.fineract.infrastructure.core.domain.ExternalId;

/**
 * What the field-change record leaves out, hides and trims. Kept in one place because each rule is a decision about
 * what an auditor needs against what a busy system can afford to write.
 */
public final class FieldChangeRules {

    /** The setting that switches the record on and off. */
    public static final String CONFIGURATION_NAME = "audit-field-changes";

    /** Written in place of a value that must never be stored a second time. */
    public static final String HIDDEN = "(hidden)";

    /** The widest value stored; a longer one is cut and ends in an ellipsis. */
    public static final int VALUE_MAX_LENGTH = 2000;

    /**
     * The most field changes recorded for one command. A command that changes more (a reschedule, a bulk operation)
     * gets this many and one closing row saying how many were left out, so no single command can flood the table.
     */
    public static final int MAX_CHANGES_PER_COMMAND = 200;

    /**
     * The most records one command is remembered to have created. Past it, an update of a record the command created
     * later is recorded like any other update, which costs a few rows and loses nothing.
     */
    public static final int MAX_CREATED_REMEMBERED = 5000;

    /**
     * Records whose every update is bookkeeping the command already describes, or that change in their hundreds on one
     * command: the command log itself, money transactions and their links, repayment schedule lines, journal entries,
     * scheduler state. By simple class name.
     */
    private static final Set<String> EXCLUDED_ENTITIES = Set.of("CommandSource", "LoanTransaction", "LoanRepaymentScheduleInstallment",
            "LoanTransactionToRepaymentScheduleMapping", "LoanChargePaidBy", "LoanInstallmentCharge", "LoanTransactionRelation",
            "LoanRepaymentScheduleHistory", "LoanInterestRecalcualtionAdditionalDetails", "LoanAccountLock", "SavingsAccountTransaction",
            "SavingsAccountChargePaidBy", "SavingsAccountTransactionTaxDetails", "DepositAccountOnHoldTransaction", "JournalEntry",
            "AccountTransferTransaction", "ScheduledJobDetail", "ScheduledJobRunHistory", "SchedulerDetail", "ExternalEvent",
            "Notification", "NotificationMapper", "BusinessDate");

    /**
     * Records whose values are secrets whatever the field is called: stored settings of outside services, reset tokens.
     */
    private static final Set<String> HIDDEN_ENTITIES = Set.of("ExternalServicesProperties", "PlatformPasswordHistory", "TFAccessToken",
            "OTPRequest");

    /**
     * Fields the platform maintains on every write; they say nothing an auditor does not already have on the command.
     */
    private static final Set<String> EXCLUDED_FIELDS = Set.of("version", "lastModifiedDate", "lastModifiedBy", "createdDate", "createdBy",
            "lastTimePasswordUpdated");

    private FieldChangeRules() {}

    public static boolean isExcludedEntity(final String simpleClassName) {
        return simpleClassName == null || EXCLUDED_ENTITIES.contains(simpleClassName);
    }

    /**
     * @param fieldName
     *            the attribute's name
     * @param columnName
     *            the column it is stored in, null when it has none of its own
     * @return whether a change to it is left out: the platform's own bookkeeping fields, and every derived column
     *         (Fineract names them ..._derived), which restate what transactions already record
     */
    public static boolean isExcludedField(final String fieldName, final String columnName) {
        if (fieldName == null || EXCLUDED_FIELDS.contains(fieldName)) {
            return true;
        }
        return columnName != null && columnName.toLowerCase(Locale.ROOT).endsWith("_derived");
    }

    /**
     * @return whether the values of this field are replaced by {@value #HIDDEN}. That a secret changed is recorded;
     *         what it was and what it became never is, not even as a hash
     */
    public static boolean isHidden(final String simpleClassName, final String fieldName) {
        if (simpleClassName != null && HIDDEN_ENTITIES.contains(simpleClassName)) {
            return true;
        }
        if (fieldName == null) {
            return false;
        }
        final String name = fieldName.toLowerCase(Locale.ROOT);
        return name.contains("password") || name.contains("secret") || name.contains("token") || name.contains("credential")
                || name.contains("apikey") || name.contains("privatekey") || name.endsWith("pin");
    }

    /**
     * @return whether the value prints nothing of itself (its text is the default: a class name and a memory address)
     */
    public static boolean isOpaque(final Object value) {
        return value != null && String.valueOf(value).startsWith(value.getClass().getName() + "@");
    }

    /**
     * @return the value as text, or null for no value. Numbers are written plainly (no exponent, no trailing zeros), an external id as the
     *         id itself, bytes are never written, a character PostgreSQL cannot store is dropped, and a long value is
     *         cut
     */
    public static String render(final Object value) {
        if (value == null) {
            return null;
        }
        final String text;
        if (value instanceof ExternalId externalId) {
            if (externalId.isEmpty()) {
                return null;
            }
            text = externalId.getValue();
        } else if (value instanceof BigDecimal number) {
            // 5 and 5.000000 are one value: the same number read back at the column's scale is not a change
            text = number.stripTrailingZeros().toPlainString();
        } else if (value instanceof byte[] || value instanceof Byte[]) {
            text = "(binary)";
        } else if (value instanceof Enum<?> constant) {
            text = constant.name();
        } else if (isOpaque(value)) {
            // a value object that does not say what it holds: its kind is all that can be written
            text = "(" + value.getClass().getSimpleName() + ")";
        } else {
            text = String.valueOf(value);
        }
        final String storable = text.indexOf('\u0000') >= 0 ? text.replace("\u0000", "") : text;
        return storable.length() <= VALUE_MAX_LENGTH ? storable : storable.substring(0, VALUE_MAX_LENGTH - 1) + "…";
    }
}
