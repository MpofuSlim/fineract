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
package org.apache.fineract.organisation.teller.limit;

import java.util.Arrays;
import java.util.List;
import org.apache.fineract.infrastructure.core.data.EnumOptionData;

/**
 * The cash transactions a till's transaction limit applies to. The value is what m_teller_limit_approval stores; the
 * code is what the API takes and gives.
 */
public enum TellerLimitTransactionType {

    SAVINGS_DEPOSIT(1, "savingsDeposit", "Savings deposit", false, true), //
    SAVINGS_WITHDRAWAL(2, "savingsWithdrawal", "Savings withdrawal", false, false), //
    LOAN_REPAYMENT(3, "loanRepayment", "Loan repayment", true, true), //
    LOAN_DISBURSEMENT(4, "loanDisbursement", "Loan disbursement", true, false);

    private final int value;
    private final String code;
    private final String description;
    private final boolean loan;
    private final boolean cashIn;

    TellerLimitTransactionType(final int value, final String code, final String description, final boolean loan, final boolean cashIn) {
        this.value = value;
        this.code = code;
        this.description = description;
        this.loan = loan;
        this.cashIn = cashIn;
    }

    public int getValue() {
        return this.value;
    }

    public String getCode() {
        return this.code;
    }

    /** True for a transaction on a loan, false for one on a savings, fixed deposit or recurring deposit account. */
    public boolean isLoan() {
        return this.loan;
    }

    /** True when the customer hands cash to the till, false when the till pays cash out. */
    public boolean isCashIn() {
        return this.cashIn;
    }

    public EnumOptionData toData() {
        return new EnumOptionData((long) this.value, this.code, this.description);
    }

    /**
     * @return the type by its API code, whatever its letter case (the request validation accepts any), or null when the
     *         code names none
     */
    public static TellerLimitTransactionType fromCode(final String code) {
        return Arrays.stream(values()).filter(type -> type.code.equalsIgnoreCase(code)).findFirst().orElse(null);
    }

    public static TellerLimitTransactionType fromInt(final int value) {
        return Arrays.stream(values()).filter(type -> type.value == value).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Unknown teller limit transaction type: " + value));
    }

    public static List<String> codes() {
        return Arrays.stream(values()).map(TellerLimitTransactionType::getCode).toList();
    }
}
