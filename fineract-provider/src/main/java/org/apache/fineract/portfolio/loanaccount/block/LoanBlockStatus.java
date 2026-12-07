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
 * What is blocked on a loan right now, derived from its standing blocks. The ids for the three blocked states are the
 * ones a savings account's sub-status uses (400 block, 500 block credit, 600 block debit), so a client that already
 * renders a savings block can render a loan block with the same mapping.
 */
public enum LoanBlockStatus {

    NONE(0, "loanBlockStatus.none", "None"), //
    BLOCK(400, "loanBlockStatus.block", "Block"), //
    BLOCK_CREDIT(500, "loanBlockStatus.blockCredit", "Block Credit"), //
    BLOCK_DEBIT(600, "loanBlockStatus.blockDebit", "Block Debit");

    private final int value;
    private final String code;
    private final String description;

    LoanBlockStatus(final int value, final String code, final String description) {
        this.value = value;
        this.code = code;
        this.description = description;
    }

    public static LoanBlockStatus of(final boolean debitBlocked, final boolean creditBlocked) {
        if (debitBlocked && creditBlocked) {
            return BLOCK;
        }
        if (debitBlocked) {
            return BLOCK_DEBIT;
        }
        return creditBlocked ? BLOCK_CREDIT : NONE;
    }

    public EnumOptionData toData() {
        return new EnumOptionData((long) this.value, this.code, this.description);
    }
}
