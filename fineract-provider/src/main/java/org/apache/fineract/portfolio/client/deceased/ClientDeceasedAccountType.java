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
package org.apache.fineract.portfolio.client.deceased;

import org.apache.fineract.infrastructure.core.data.EnumOptionData;

/**
 * The kind of account a deceased flag blocked. SAVINGS covers every row of m_savings_account: savings, fixed deposit
 * and recurring deposit accounts. The ids are the values stored in m_client_deceased_flag_account.account_type.
 */
public enum ClientDeceasedAccountType {

    SAVINGS(1, "clientDeceasedAccountType.savings", "Savings"), //
    LOAN(2, "clientDeceasedAccountType.loan", "Loan");

    private final int value;
    private final String code;
    private final String description;

    ClientDeceasedAccountType(final int value, final String code, final String description) {
        this.value = value;
        this.code = code;
        this.description = description;
    }

    public int getValue() {
        return this.value;
    }

    public EnumOptionData toData() {
        return new EnumOptionData((long) this.value, this.code, this.description);
    }

    public static ClientDeceasedAccountType fromInt(final int value) {
        for (final ClientDeceasedAccountType type : values()) {
            if (type.value == value) {
                return type;
            }
        }
        throw new IllegalArgumentException("Unknown deceased-flag account type: " + value);
    }
}
