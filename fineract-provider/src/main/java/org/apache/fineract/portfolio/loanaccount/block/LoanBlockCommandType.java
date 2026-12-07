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

import java.util.List;
import org.apache.fineract.commands.domain.CommandWrapperConstants;

/**
 * The six block commands, named as the savings account ones are. Each is its own action, and so its own permission
 * (BLOCK_LOAN, UNBLOCKDEBIT_LOAN, ...): a role can be allowed to block a loan and not to unblock one.
 */
public enum LoanBlockCommandType {

    BLOCK("block", CommandWrapperConstants.ACTION_BLOCK, true, List.of(LoanBlockSide.DEBIT, LoanBlockSide.CREDIT)), //
    UNBLOCK("unblock", CommandWrapperConstants.ACTION_UNBLOCK, false, List.of(LoanBlockSide.DEBIT, LoanBlockSide.CREDIT)), //
    BLOCK_DEBIT("blockDebit", CommandWrapperConstants.ACTION_BLOCKDEBIT, true, List.of(LoanBlockSide.DEBIT)), //
    UNBLOCK_DEBIT("unblockDebit", CommandWrapperConstants.ACTION_UNBLOCKDEBIT, false, List.of(LoanBlockSide.DEBIT)), //
    BLOCK_CREDIT("blockCredit", CommandWrapperConstants.ACTION_BLOCKCREDIT, true, List.of(LoanBlockSide.CREDIT)), //
    UNBLOCK_CREDIT("unblockCredit", CommandWrapperConstants.ACTION_UNBLOCKCREDIT, false, List.of(LoanBlockSide.CREDIT));

    private final String commandParam;
    private final String action;
    private final boolean blocking;
    private final List<LoanBlockSide> sides;

    LoanBlockCommandType(final String commandParam, final String action, final boolean blocking, final List<LoanBlockSide> sides) {
        this.commandParam = commandParam;
        this.action = action;
        this.blocking = blocking;
        this.sides = sides;
    }

    public String getCommandParam() {
        return this.commandParam;
    }

    public String getAction() {
        return this.action;
    }

    /** True for the three commands that place a block, false for the three that lift one. */
    public boolean isBlocking() {
        return this.blocking;
    }

    public List<LoanBlockSide> getSides() {
        return this.sides;
    }

    /** The command named by the API's {@code command} query parameter, or null when there is none by that name. */
    public static LoanBlockCommandType fromCommandParam(final String commandParam) {
        for (final LoanBlockCommandType type : values()) {
            if (type.commandParam.equals(commandParam)) {
                return type;
            }
        }
        return null;
    }
}
