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
package org.apache.fineract.organisation.teller.transfer.exception;

import java.math.BigDecimal;
import java.time.LocalDate;
import org.apache.fineract.infrastructure.core.exception.AbstractPlatformDomainRuleException;

/**
 * A cash transfer, or a step of one, that the state of things does not allow.
 */
public class CashTransferStateException extends AbstractPlatformDomainRuleException {

    public CashTransferStateException(final String code, final String message, final Object... args) {
        super(code, message, args);
    }

    /** Cash leaves a till by the hand of the cashier working it, and enters one the same way. */
    public static CashTransferStateException notOwnTill(final Long cashierId) {
        return new CashTransferStateException("error.msg.cash.transfer.not.own.till",
                "Cash is moved out of or into a till by the cashier working it, and you are not allocated to till allocation " + cashierId
                        + " now",
                cashierId);
    }

    public static CashTransferStateException sameTill(final Long cashierId) {
        return new CashTransferStateException("error.msg.cash.transfer.same.till", "A till does not send cash to itself", cashierId);
    }

    public static CashTransferStateException otherOffice(final Long fromCashierId, final Long toCashierId) {
        return new CashTransferStateException("error.msg.cash.transfer.till.other.office",
                "Cash moves between tills of one office; between offices it goes from vault to vault", fromCashierId, toCashierId);
    }

    public static CashTransferStateException tillNotAllocatedToday(final Long cashierId, final LocalDate date) {
        return new CashTransferStateException("error.msg.cash.transfer.till.not.allocated.today",
                "Till allocation " + cashierId + " does not cover " + date + ", so nobody is there to receive the cash", cashierId, date);
    }

    public static CashTransferStateException sameOffice(final Long officeId) {
        return new CashTransferStateException("error.msg.cash.transfer.same.office", "A vault does not send cash to itself", officeId);
    }

    public static CashTransferStateException insufficientCash(final String where, final String currencyCode, final BigDecimal held,
            final BigDecimal amount) {
        return new CashTransferStateException(
                "error.msg.cash.transfer.insufficient.cash", "The " + where + " holds " + held.stripTrailingZeros().toPlainString() + " "
                        + currencyCode + ", less than the " + amount.stripTrailingZeros().toPlainString() + " to be sent",
                where, currencyCode, held, amount);
    }

    public static CashTransferStateException vaultAccountNotMapped() {
        return new CashTransferStateException("error.msg.cash.transfer.vault.account.not.mapped",
                "No ledger account is mapped to the financial activity 'cash at main vault', so the vault's cash is not known");
    }

    public static CashTransferStateException accountNotMapped(final String activity) {
        return new CashTransferStateException("error.msg.cash.transfer.account.not.mapped",
                "No ledger account is mapped to the financial activity '" + activity + "'", activity);
    }

    public static CashTransferStateException accountNotUsable(final Long glAccountId, final String why) {
        return new CashTransferStateException("error.msg.cash.transfer.gl.account.not.usable",
                "Ledger account " + glAccountId + " cannot be used for a cash transfer: " + why, glAccountId, why);
    }

    public static CashTransferStateException accountingClosed(final Long officeId, final LocalDate closedUpTo) {
        return new CashTransferStateException("error.msg.cash.transfer.accounting.closed",
                "The books of office " + officeId + " are closed up to " + closedUpTo, officeId, closedUpTo);
    }

    public static CashTransferStateException notInTransit(final Long transferId, final String status) {
        return new CashTransferStateException("error.msg.cash.transfer.not.in.transit",
                "Cash transfer " + transferId + " is already " + status, transferId, status);
    }

    /** The person who sent the cash does not also say it arrived. */
    public static CashTransferStateException ownTransfer(final Long transferId) {
        return new CashTransferStateException("error.msg.cash.transfer.own.transfer",
                "A cash transfer is received by someone other than the person who sent it", transferId);
    }

    /** Cash is said to have arrived by the side it was sent to. */
    public static CashTransferStateException notReceivingSide(final Long transferId) {
        return new CashTransferStateException("error.msg.cash.transfer.not.receiving.side",
                "Cash transfer " + transferId + " is received by the office it was sent to, and that office is not one of yours",
                transferId);
    }

    /** Cash is taken back by the side that sent it. */
    public static CashTransferStateException notSendingSide(final Long transferId) {
        return new CashTransferStateException("error.msg.cash.transfer.not.sending.side",
                "Cash transfer " + transferId + " is cancelled by the office that sent it, and that office is not one of yours",
                transferId);
    }

    public static CashTransferStateException notSender(final Long transferId) {
        return new CashTransferStateException("error.msg.cash.transfer.not.sender",
                "A transfer between tills is cancelled by the person who sent it or the cashier working the till it left", transferId);
    }

    public static CashTransferStateException tillAmountDiffers(final Long transferId) {
        return new CashTransferStateException("error.msg.cash.transfer.till.amount.differs",
                "A transfer between tills is received for the amount sent. If the cash differs, the sender cancels it and sends the "
                        + "right amount",
                transferId);
    }

    public static CashTransferStateException wrongKind(final String kind, final String entity) {
        return new CashTransferStateException("error.msg.cash.transfer.wrong.kind", "A " + kind + " transfer is not a command on " + entity,
                kind, entity);
    }
}
