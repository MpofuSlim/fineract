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
package org.apache.fineract.portfolio.accountalert.api;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/** Swagger shapes of the account alert endpoints. */
final class AccountAlertsApiResourceSwagger {

    private AccountAlertsApiResourceSwagger() {}

    @Schema(description = "An account alert")
    public static final class AccountAlert {

        private AccountAlert() {}

        @Schema(example = "7")
        public Long id;
        @Schema(example = "17", description = "The client it is on, when it is on a client")
        public Long clientId;
        @Schema(example = "Tendai Moyo", description = "That client, or the account's holder")
        public String clientName;
        @Schema(example = "41", description = "The savings account it is on, when it is on one")
        public Long savingsAccountId;
        @Schema(example = "000000041")
        public String savingsAccountNo;
        @Schema(description = "The loan it is on, when it is on one")
        public Long loanId;
        public String loanAccountNo;
        @Schema(example = "17", description = "The client holding what it is on")
        public Long holderClientId;
        @Schema(example = "1")
        public Long officeId;
        @Schema(example = "88", description = "A value of the AccountAlertType code")
        public Integer alertTypeId;
        @Schema(example = "Identity check")
        public String alertTypeName;
        @Schema(example = "WARNING", description = "INFO or WARNING")
        public String severity;
        @Schema(example = "Holder reported a stolen ID on 2026-12-01. Ask for the police report before paying out.")
        public String message;
        @Schema(example = "[2026, 12, 1]")
        public String startDate;
        @Schema(example = "[2027, 3, 1]")
        public String endDate;
        @Schema(example = "true")
        public Boolean requiresAcknowledgement;
        @Schema(example = "ACTIVE", description = "ACTIVE or CLOSED")
        public String status;
        @Schema(example = "1", description = "Counts changes to what it says; an acknowledgement counts for one revision")
        public Integer revision;
        @Schema(example = "true", description = "ACTIVE and today is within its dates")
        public Boolean inEffect;
        @Schema(example = "branch.manager")
        public String createdBy;
        @Schema(example = "[2026, 12, 9, 8, 15, 2]", description = "UTC")
        public String createdAt;
        public String updatedBy;
        public String updatedAt;
        public String closedBy;
        public String closedAt;
        public String closeReason;
        @Schema(example = "[2026, 12, 9, 9, 1, 40]", description = "Active view only: when the user asking last acknowledged it (UTC)")
        public String acknowledgedByYouAt;
        @Schema(example = "false", description = "Active view only: a cash posting waits for the user asking to acknowledge it")
        public Boolean needsYourAcknowledgement;
    }

    @Schema(description = "A special condition read live")
    public static final class Condition {

        private Condition() {}

        @Schema(example = "DEBITS_BLOCKED", description = "CLIENT_NOT_ACTIVE, ACCOUNT_NOT_ACTIVE, ACCOUNT_INACTIVE, ACCOUNT_DORMANT, "
                + "ACCOUNT_ESCHEAT, ACCOUNT_BLOCKED, CREDITS_BLOCKED, DEBITS_BLOCKED, FUNDS_ON_HOLD, OVERDRAWN, LOAN_OVERDUE, "
                + "LOAN_NON_PERFORMING")
        public String code;
        @Schema(example = "WARNING")
        public String severity;
        @Schema(example = "Account 000000041 is blocked for debits: nothing may be paid out.")
        public String message;
        public Long clientId;
        @Schema(example = "41")
        public Long savingsAccountId;
        public Long loanId;
    }

    @Schema(description = "What to see before acting")
    public static final class ActiveAlerts {

        private ActiveAlerts() {}

        public Long clientId;
        @Schema(example = "41")
        public Long savingsAccountId;
        public Long loanId;
        public List<AccountAlert> alerts;
        public List<Condition> conditions;
        @Schema(example = "true", description = "At least one alert waits for the user asking to acknowledge it")
        public Boolean acknowledgementRequired;
        @Schema(example = "60", description = "How long an acknowledgement counts; absent when nothing waits for acknowledgements")
        public Integer acknowledgementMinutes;
    }

    @Schema(description = "A new alert")
    public static final class PostAccountAlertRequest {

        private PostAccountAlertRequest() {}

        @Schema(example = "41", description = "Exactly one of clientId, savingsAccountId and loanId")
        public Long savingsAccountId;
        public Long clientId;
        public Long loanId;
        @Schema(example = "88")
        public Long alertTypeId;
        @Schema(example = "WARNING")
        public String severity;
        @Schema(example = "Holder reported a stolen ID on 2026-12-01. Ask for the police report before paying out.")
        public String message;
        @Schema(example = "01 December 2026")
        public String startDate;
        @Schema(example = "01 March 2027")
        public String endDate;
        @Schema(example = "true")
        public Boolean requiresAcknowledgement;
        @Schema(example = "dd MMMM yyyy")
        public String dateFormat;
        @Schema(example = "en")
        public String locale;
    }

    @Schema(description = "A change to an alert: what is left out stays")
    public static final class PutAccountAlertRequest {

        private PutAccountAlertRequest() {}

        public Long alertTypeId;
        public String severity;
        @Schema(example = "Police report seen 2026-12-09. Normal service.")
        public String message;
        public String startDate;
        public String endDate;
        @Schema(example = "false")
        public Boolean requiresAcknowledgement;
        public String dateFormat;
        public String locale;
    }

    public static final class CommandResponse {

        private CommandResponse() {}

        @Schema(example = "7", description = "The alert's id")
        public Long resourceId;
        @Schema(example = "17")
        public Long clientId;
        @Schema(example = "41")
        public Long savingsId;
    }
}
