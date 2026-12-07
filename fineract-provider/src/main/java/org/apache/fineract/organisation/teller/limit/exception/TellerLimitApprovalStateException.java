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
package org.apache.fineract.organisation.teller.limit.exception;

import org.apache.fineract.infrastructure.core.exception.AbstractPlatformDomainRuleException;

/**
 * An approval request or decision the state of things does not allow.
 */
public class TellerLimitApprovalStateException extends AbstractPlatformDomainRuleException {

    public TellerLimitApprovalStateException(final String code, final String message, final Object... args) {
        super(code, message, args);
    }

    /** Only the cashier working a till asks for approvals on it. */
    public static TellerLimitApprovalStateException notOwnTill(final Long cashierId) {
        return new TellerLimitApprovalStateException("error.msg.teller.limit.approval.not.own.till",
                "An approval is asked for by the cashier working the till, and you are not allocated to till allocation " + cashierId
                        + " now",
                cashierId);
    }

    public static TellerLimitApprovalStateException notNeeded(final Long tellerId, final String currencyCode) {
        return new TellerLimitApprovalStateException("error.msg.teller.limit.approval.not.needed",
                "This amount is within the till's transaction limit in " + currencyCode + " and needs no approval", tellerId, currencyCode);
    }

    public static TellerLimitApprovalStateException ownRequest(final Long approvalId) {
        return new TellerLimitApprovalStateException("error.msg.teller.limit.approval.own.request",
                "An approval request is decided by someone other than the person who made it", approvalId);
    }

    public static TellerLimitApprovalStateException notPending(final Long approvalId, final String status) {
        return new TellerLimitApprovalStateException("error.msg.teller.limit.approval.not.pending",
                "Approval request " + approvalId + " is already " + status, approvalId, status);
    }

    /** The same request is already waiting. */
    public static TellerLimitApprovalStateException alreadyRequested(final Long approvalId) {
        return new TellerLimitApprovalStateException("error.msg.teller.limit.approval.already.requested",
                "The same approval has already been asked for and is waiting for a decision (request " + approvalId + ")", approvalId);
    }

    /**
     * The same request is already waiting, found out from the database's unique key. Its refusal is kept as the cause:
     * a platform exception takes its cause from among its message arguments.
     */
    public static TellerLimitApprovalStateException alreadyRequested(final Throwable cause) {
        return new TellerLimitApprovalStateException("error.msg.teller.limit.approval.already.requested",
                "The same approval has already been asked for and is waiting for a decision", cause);
    }
}
