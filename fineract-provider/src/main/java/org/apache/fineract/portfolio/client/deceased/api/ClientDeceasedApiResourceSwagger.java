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
package org.apache.fineract.portfolio.client.deceased.api;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

/**
 * Shapes of the deceased flag endpoints, for the generated API description only.
 */
final class ClientDeceasedApiResourceSwagger {

    private ClientDeceasedApiResourceSwagger() {}

    @Schema(description = "EnumOptionData")
    public static final class EnumOption {

        private EnumOption() {}

        @Schema(example = "1")
        public Long id;
        @Schema(example = "clientDeceasedAccountType.savings")
        public String code;
        @Schema(example = "Savings")
        public String value;
    }

    @Schema(description = "ClientDeceasedAccount")
    public static final class Account {

        private Account() {}

        public EnumOption accountType;
        @Schema(example = "31")
        public Long accountId;
        @Schema(example = "000000031")
        public String accountNo;
        @Schema(description = "savings, fixed deposit or recurring deposit; absent for a loan")
        public EnumOption depositType;
        @Schema(example = "true", description = "false once a person has lifted the flag's block on this account")
        public boolean blockStanding;
    }

    @Schema(description = "ClientDeceasedFlag")
    public static final class Flag {

        private Flag() {}

        @Schema(example = "3")
        public Long id;
        @Schema(example = "12")
        public Long clientId;
        @Schema(example = "true")
        public boolean active;
        @Schema(example = "[2026, 11, 30]", description = "absent until it is known")
        public LocalDate dateOfDeath;
        @Schema(example = "Reported by the client's daughter by phone; death certificate to follow")
        public String note;
        @Schema(example = "[2026, 12, 7]")
        public LocalDate flaggedOnDate;
        @Schema(example = "2026-12-07T10:15:30+02:00")
        public OffsetDateTime flaggedAt;
        @Schema(example = "4")
        public Long flaggedByUserId;
        @Schema(example = "branch.supervisor")
        public String flaggedByUsername;
        public String reasonForUnflag;
        public LocalDate unflaggedOnDate;
        public OffsetDateTime unflaggedAt;
        public Long unflaggedByUserId;
        public String unflaggedByUsername;
        @Schema(description = "when one client is read only")
        public List<Account> accounts;
        @Schema(example = "000000012", description = "in the list of deceased clients only")
        public String clientAccountNo;
        @Schema(description = "in the list of deceased clients only")
        public String clientName;
        @Schema(description = "in the list of deceased clients only")
        public Long officeId;
        @Schema(description = "in the list of deceased clients only")
        public String officeName;
    }

    @Schema(description = "GetClientDeceasedResponse")
    public static final class GetClientDeceasedResponse {

        private GetClientDeceasedResponse() {}

        @Schema(example = "12")
        public Long clientId;
        @Schema(example = "true")
        public boolean deceased;
        @Schema(example = "[2026, 11, 30]", description = "the standing flag's date of death, when known")
        public LocalDate dateOfDeath;
        public List<Flag> flags;
    }

    @Schema(description = "GetDeceasedClientsResponse")
    public static final class GetDeceasedClientsResponse {

        private GetDeceasedClientsResponse() {}

        @Schema(example = "1")
        public Integer totalFilteredRecords;
        public List<Flag> pageItems;
    }

    @Schema(description = "PostClientDeceasedRequest")
    public static final class PostClientDeceasedRequest {

        private PostClientDeceasedRequest() {}

        @Schema(example = "Reported by the client's daughter by phone; death certificate to follow", description = "required by flag, "
                + "optional on update")
        public String note;
        @Schema(example = "30 November 2026", description = "optional on flag and update; needs dateFormat and locale")
        public String dateOfDeath;
        @Schema(example = "dd MMMM yyyy")
        public String dateFormat;
        @Schema(example = "en")
        public String locale;
        @Schema(example = "Flagged in error: wrong client of the same name", description = "required by unflag, which takes nothing else")
        public String reasonForUnflag;
    }

    @Schema(description = "PostClientDeceasedResponse")
    public static final class PostClientDeceasedResponse {

        private PostClientDeceasedResponse() {}

        public static final class Changes {

            private Changes() {}

            @Schema(example = "true", description = "present on flag (true) and unflag (false)")
            public Boolean deceased;
            @Schema(example = "30 November 2026", description = "as sent, when it was set or changed")
            public String dateOfDeath;
            @Schema(description = "when it was set or changed")
            public String note;
            @Schema(example = "2", description = "on flag: savings, fixed deposit and recurring deposit accounts fully blocked")
            public Integer savingsAccountsBlocked;
            @Schema(example = "1", description = "on flag: loans blocked for debits")
            public Integer loansBlocked;
            @Schema(description = "on unflag")
            public String reasonForUnflag;
            @Schema(example = "2", description = "on unflag: accounts put back as they were before the flag")
            public Integer savingsAccountsUnblocked;
            @Schema(example = "1", description = "on unflag: loan debit blocks lifted")
            public Integer loansUnblocked;
        }

        @Schema(example = "1")
        public Long officeId;
        @Schema(example = "12")
        public Long clientId;
        @Schema(example = "12")
        public Long resourceId;
        public Changes changes;
    }
}
