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
package org.apache.fineract.portfolio.savings.exception;

import org.apache.fineract.infrastructure.core.exception.AbstractPlatformDomainRuleException;

/** Why an inactive or dormant savings account is not reactivated. */
public final class SavingsAccountReactivationException extends AbstractPlatformDomainRuleException {

    private SavingsAccountReactivationException(final String code, final String message, final Object... args) {
        super(code, message, args);
    }

    /** Only an active account that is inactive or dormant is reactivated. */
    public static SavingsAccountReactivationException notDormant(final Long accountId, final String subStatus) {
        return new SavingsAccountReactivationException("error.msg.savingsaccount.reactivation.not.inactive.or.dormant",
                "Savings account " + accountId + " is not inactive or dormant (" + subStatus + "), so there is nothing to reactivate",
                accountId, subStatus);
    }

    /** The product asks for a number of transactions within a number of days before an account is reactivated. */
    public static SavingsAccountReactivationException notEnoughTransactions(final Long accountId, final int made, final int needed,
            final int windowDays) {
        return new SavingsAccountReactivationException("error.msg.savingsaccount.reactivation.not.enough.transactions",
                "Savings account " + accountId + " has made " + made + " deposits or withdrawals in the last " + windowDays
                        + " days; its product needs " + needed + " before it is reactivated",
                accountId, made, needed, windowDays);
    }
}
