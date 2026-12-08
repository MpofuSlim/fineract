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
package org.apache.fineract.accounting.glaccount.exception;

import org.apache.fineract.infrastructure.core.exception.AbstractPlatformDomainRuleException;

/**
 * An off-balance-sheet GL account (a memorandum account: guarantees issued, undrawn commitments, collateral held) used
 * where only a balance-sheet account belongs, or the other way round (BR comparison row 38).
 */
public final class GLAccountOffBalanceSheetException extends AbstractPlatformDomainRuleException {

    private GLAccountOffBalanceSheetException(final String code, final String message, final Object... args) {
        super(code, message, args);
    }

    /**
     * A product, financial activity, tax, provisioning or till mapping, or an opening balance, names a memo account.
     */
    public static GLAccountOffBalanceSheetException notAllowed(final Long glAccountId, final String use) {
        return new GLAccountOffBalanceSheetException("error.msg.glaccount.off.balance.sheet.not.allowed",
                "GL account " + glAccountId + " is off the balance sheet and can't be used for " + use
                        + ": automatic postings and opening balances go to balance-sheet accounts only",
                glAccountId, use);
    }

    /** A journal entry with lines on both sides: it would move the balance sheet by a memorandum amount. */
    public static GLAccountOffBalanceSheetException mixed() {
        return new GLAccountOffBalanceSheetException("error.msg.journalentry.mixes.on.and.off.balance.sheet.accounts",
                "A journal entry posts either to balance-sheet accounts only or to off-balance-sheet accounts only");
    }

    public static GLAccountOffBalanceSheetException differsFromParent(final Long parentId) {
        return new GLAccountOffBalanceSheetException("error.msg.glaccount.off.balance.sheet.differs.from.parent",
                "A GL account is off the balance sheet exactly when its parent " + parentId + " is", parentId);
    }

    public static GLAccountOffBalanceSheetException cannotChange(final Long glAccountId) {
        return new GLAccountOffBalanceSheetException("error.msg.glaccount.off.balance.sheet.cannot.change",
                "Whether GL account " + glAccountId + " is off the balance sheet is set when it is created: create a new account instead",
                glAccountId);
    }
}
