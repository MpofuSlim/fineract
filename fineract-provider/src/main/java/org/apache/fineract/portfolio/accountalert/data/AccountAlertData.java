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
package org.apache.fineract.portfolio.accountalert.data;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * An alert on a client, a savings account or a loan (exactly one of clientId, savingsAccountId and loanId is the one it
 * was put on; clientName is that client's, or the account holder's). inEffect: ACTIVE and today is within its dates.
 * acknowledgedByYouAt and needsYourAcknowledgement are filled only in the active view, for the user asking.
 */
public record AccountAlertData(Long id, Long clientId, String clientName, Long savingsAccountId, String savingsAccountNo, Long loanId,
        String loanAccountNo, Long holderClientId, Long officeId, Integer alertTypeId, String alertTypeName, String severity,
        String message, LocalDate startDate, LocalDate endDate, boolean requiresAcknowledgement, String status, int revision,
        boolean inEffect, String createdBy, LocalDateTime createdAt, String updatedBy, LocalDateTime updatedAt, String closedBy,
        LocalDateTime closedAt, String closeReason, LocalDateTime acknowledgedByYouAt, Boolean needsYourAcknowledgement) {

    public static final String ACTIVE = "ACTIVE";
    public static final String CLOSED = "CLOSED";
    public static final String INFO = "INFO";
    public static final String WARNING = "WARNING";

    public boolean active() {
        return ACTIVE.equals(this.status);
    }

    /** This alert as the user asking sees it: when they last acknowledged it, and whether they must before posting. */
    public AccountAlertData forViewer(final LocalDateTime acknowledgedAt, final boolean needsAcknowledgement) {
        return new AccountAlertData(this.id, this.clientId, this.clientName, this.savingsAccountId, this.savingsAccountNo, this.loanId,
                this.loanAccountNo, this.holderClientId, this.officeId, this.alertTypeId, this.alertTypeName, this.severity, this.message,
                this.startDate, this.endDate, this.requiresAcknowledgement, this.status, this.revision, this.inEffect, this.createdBy,
                this.createdAt, this.updatedBy, this.updatedAt, this.closedBy, this.closedAt, this.closeReason, acknowledgedAt,
                needsAcknowledgement);
    }
}
