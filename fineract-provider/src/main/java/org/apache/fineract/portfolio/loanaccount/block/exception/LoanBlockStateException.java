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
package org.apache.fineract.portfolio.loanaccount.block.exception;

import org.apache.fineract.infrastructure.core.exception.AbstractPlatformDomainRuleException;

/**
 * A block command that would change nothing, or that the loan's state does not allow. Refused, never answered as done:
 * the reason the caller gave would otherwise be dropped without a word.
 */
public class LoanBlockStateException extends AbstractPlatformDomainRuleException {

    public LoanBlockStateException(final String code, final String message, final Object... args) {
        super(code, message, args);
    }

    public static LoanBlockStateException alreadyBlocked(final Long loanId, final String what) {
        return new LoanBlockStateException("error.msg.loan.block.already.blocked", "Loan " + loanId + " is already blocked for " + what,
                loanId, what);
    }

    /**
     * As {@link #alreadyBlocked(Long, String)}, keeping the database's refusal as the cause. A platform exception takes
     * its cause from among its message arguments and fixes it in its constructor, so it is passed there: initCause on
     * one of these throws.
     */
    public static LoanBlockStateException alreadyBlocked(final Long loanId, final String what, final Throwable cause) {
        return new LoanBlockStateException("error.msg.loan.block.already.blocked", "Loan " + loanId + " is already blocked for " + what,
                loanId, what, cause);
    }

    public static LoanBlockStateException notBlocked(final Long loanId, final String what) {
        return new LoanBlockStateException("error.msg.loan.block.not.blocked", "Loan " + loanId + " is not blocked for " + what, loanId,
                what);
    }

    public static LoanBlockStateException closedLoan(final Long loanId) {
        return new LoanBlockStateException("error.msg.loan.block.not.allowed.on.closed.loan",
                "Loan " + loanId + " is closed, rejected or withdrawn and cannot be blocked", loanId);
    }
}
