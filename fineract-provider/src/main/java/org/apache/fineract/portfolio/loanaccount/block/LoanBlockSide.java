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
package org.apache.fineract.portfolio.loanaccount.block;

import org.apache.fineract.infrastructure.core.data.EnumOptionData;

/**
 * The side of a loan account a block stops. Debits are money leaving the bank on the loan (disbursement, refunds to the
 * client); credits are money coming in (repayments of every kind). The ids are the values stored in
 * m_loan_block.block_side.
 */
public enum LoanBlockSide {

    DEBIT(1, "loanBlockSide.debit", "Debit"), //
    CREDIT(2, "loanBlockSide.credit", "Credit");

    private final int value;
    private final String code;
    private final String description;

    LoanBlockSide(final int value, final String code, final String description) {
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

    public static LoanBlockSide fromInt(final int value) {
        for (final LoanBlockSide side : values()) {
            if (side.value == value) {
                return side;
            }
        }
        throw new IllegalArgumentException("Unknown loan block side: " + value);
    }
}
