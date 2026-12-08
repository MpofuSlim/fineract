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
package org.apache.fineract.organisation.teller.day.exception;

import java.time.LocalDate;
import org.apache.fineract.infrastructure.core.exception.AbstractPlatformDomainRuleException;

/**
 * A step in a till's day that the state of things does not allow.
 */
public class TillDayStateException extends AbstractPlatformDomainRuleException {

    public TillDayStateException(final String code, final String message, final Object... args) {
        super(code, message, args);
    }

    /** A till's day is opened by the cashier working the till. */
    public static TillDayStateException notOwnTill(final Long cashierId) {
        return new TillDayStateException("error.msg.till.day.not.own.till",
                "A till's day is opened by the cashier working the till, and you are not allocated to till allocation " + cashierId
                        + " now",
                cashierId);
    }

    /** The cash is counted by the cashier working the till, or by a supervisor on their behalf. */
    public static TillDayStateException notAllowedToClose(final Long dayId) {
        return new TillDayStateException("error.msg.till.day.close.not.allowed",
                "A till's day is closed by the cashier working the till, or by someone who may authorise differences", dayId);
    }

    public static TillDayStateException alreadyExists(final Long dayId, final LocalDate date, final String status) {
        return new TillDayStateException("error.msg.till.day.already.exists",
                "This till's day of " + date + " already exists and is " + status + " (till day " + dayId + ")", dayId, date, status);
    }

    /** The day before is finished before the next one starts. */
    public static TillDayStateException previousNotClosed(final Long dayId, final LocalDate date) {
        return new TillDayStateException("error.msg.till.day.previous.not.closed",
                "Your till day of " + date + " is not closed yet (till day " + dayId + "). Close it before opening another", dayId, date);
    }

    public static TillDayStateException notOpen(final Long dayId, final String status) {
        return new TillDayStateException("error.msg.till.day.not.open", "Till day " + dayId + " is " + status + ", not open", dayId,
                status);
    }

    public static TillDayStateException notAwaitingAuthorisation(final Long dayId, final String status) {
        return new TillDayStateException("error.msg.till.day.not.awaiting.authorisation",
                "Till day " + dayId + " is " + status + ", not awaiting authorisation", dayId, status);
    }

    /** Everything the till started is finished before its cash is counted. */
    public static TillDayStateException unfinishedBusiness(final Long dayId, final int transfersInTransit, final int pendingLimitApprovals,
            final int commandsAwaitingApproval) {
        return new TillDayStateException("error.msg.till.day.unfinished.business",
                "The till's day cannot be closed yet: " + transfersInTransit + " cash transfer(s) in transit, " + pendingLimitApprovals
                        + " limit approval request(s) waiting, " + commandsAwaitingApproval + " transaction(s) awaiting approval",
                dayId, transfersInTransit, pendingLimitApprovals, commandsAwaitingApproval);
    }

    /** A difference is authorised by someone who neither counted the cash nor works the till. */
    public static TillDayStateException ownCount(final Long dayId) {
        return new TillDayStateException("error.msg.till.day.own.count",
                "A difference is authorised, or the count sent back, by someone other than the person who counted the cash and the "
                        + "cashier whose till it is",
                dayId);
    }

    /** The till posts no more cash on a day that is closed or waiting for a difference to be authorised. */
    public static TillDayStateException tillClosed(final Long cashierId, final LocalDate date, final String status) {
        return new TillDayStateException("error.msg.till.day.till.closed",
                "The till's day of " + date + " is " + status + ": it moves no more cash that day", cashierId, date, status);
    }

    /** The bank requires a till's day to be opened before the till posts cash. */
    public static TillDayStateException dayNotOpened(final Long cashierId, final LocalDate date) {
        return new TillDayStateException("error.msg.till.day.not.opened",
                "Open the till's day of " + date + " before posting a cash transaction", cashierId, date);
    }
}
