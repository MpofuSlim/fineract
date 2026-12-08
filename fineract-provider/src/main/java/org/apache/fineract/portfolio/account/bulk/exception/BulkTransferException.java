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
package org.apache.fineract.portfolio.account.bulk.exception;

import org.apache.fineract.infrastructure.core.exception.AbstractPlatformDomainRuleException;
import org.apache.fineract.portfolio.account.PortfolioAccountType;

/**
 * A bulk transfer that cannot go through. Whatever the reason, nothing was transferred: every payment of a bulk
 * transfer goes through, or none does. A refusal about one payment names it by its place in the request, from 1.
 */
public class BulkTransferException extends AbstractPlatformDomainRuleException {

    public BulkTransferException(final String code, final String message, final Object... args) {
        super(code, message, args);
    }

    /** A second submission of the same batch is refused rather than paid twice. */
    public static BulkTransferException referenceUsed(final Long accountId, final String reference, final Long bulkTransferId) {
        return new BulkTransferException(
                "error.msg.bulk.transfer.reference.already.used", "Savings account " + accountId + " already made bulk transfer "
                        + bulkTransferId + " with the reference " + reference + ". Nothing was transferred",
                accountId, reference, bulkTransferId);
    }

    /** An account transfer needs a client on both sides; an account held by a group has none. */
    public static BulkTransferException payingAccountHasNoClient(final Long accountId) {
        return new BulkTransferException("error.msg.bulk.transfer.paying.account.has.no.client",
                "Savings account " + accountId + " is not held by a client, so it cannot make account transfers", accountId);
    }

    public static BulkTransferException accountNotFound(final int legNo, final PortfolioAccountType type, final Long accountId) {
        return new BulkTransferException("error.msg.bulk.transfer.account.not.found",
                "Payment " + legNo + ": " + name(type) + " account " + accountId + " does not exist. Nothing was transferred", legNo,
                type.getValue(), accountId);
    }

    public static BulkTransferException accountHasNoClient(final int legNo, final PortfolioAccountType type, final Long accountId) {
        return new BulkTransferException("error.msg.bulk.transfer.account.has.no.client",
                "Payment " + legNo + ": " + name(type) + " account " + accountId
                        + " is not held by a client, so it cannot be paid by account transfer. Nothing was transferred",
                legNo, type.getValue(), accountId);
    }

    public static BulkTransferException currencyDiffers(final int legNo, final PortfolioAccountType type, final Long accountId,
            final String accountCurrency, final String payingCurrency) {
        return new BulkTransferException("error.msg.bulk.transfer.currency.differs",
                "Payment " + legNo + ": " + name(type) + " account " + accountId + " is in " + accountCurrency
                        + ", and the paying account is in " + payingCurrency + ". Nothing was transferred",
                legNo, type.getValue(), accountId, accountCurrency, payingCurrency);
    }

    /**
     * One payment was refused by the account rules (a balance too low, an account not active, a block). The refusal of
     * that payment is passed on as it was given. The cause is kept as the exception's cause, not as an argument.
     */
    public static BulkTransferException paymentRefused(final int legNo, final PortfolioAccountType type, final Long accountId,
            final String reasonCode, final String reason, final Throwable cause) {
        return new BulkTransferException(
                "error.msg.bulk.transfer.payment.refused", "Payment " + legNo + " to " + name(type) + " account " + accountId
                        + " was refused: " + reason + ". Nothing was transferred",
                legNo, type.getValue(), accountId, reasonCode, reason, cause);
    }

    private static String name(final PortfolioAccountType type) {
        return type == PortfolioAccountType.LOAN ? "loan" : "savings";
    }
}
