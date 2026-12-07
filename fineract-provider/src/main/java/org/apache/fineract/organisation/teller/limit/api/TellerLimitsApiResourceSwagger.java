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
package org.apache.fineract.organisation.teller.limit.api;

import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;

/**
 * Shapes of the teller limit endpoints, for the generated API description only.
 */
final class TellerLimitsApiResourceSwagger {

    private TellerLimitsApiResourceSwagger() {}

    @Schema(description = "EnumOptionData")
    public static final class EnumOption {

        private EnumOption() {}

        @Schema(example = "100")
        public Long id;
        @Schema(example = "pending")
        public String code;
        @Schema(example = "Pending")
        public String value;
    }

    @Schema(description = "TellerCashLimit")
    public static final class TellerCashLimit {

        private TellerCashLimit() {}

        @Schema(example = "USD")
        public String currencyCode;
        @Schema(example = "50000.000000", description = "the most cash the till may hold; absent for no limit")
        public BigDecimal cashLimit;
        @Schema(example = "2000.000000", description = "the largest cash transaction the cashier may post alone; absent for no limit")
        public BigDecimal transactionLimit;
        @Schema(example = "2026-12-07T10:15:30Z")
        public OffsetDateTime updatedAt;
        @Schema(example = "chief.teller")
        public String updatedByUsername;
    }

    @Schema(description = "TellerCashPosition")
    public static final class TellerCashPosition {

        private TellerCashPosition() {}

        @Schema(example = "USD")
        public String currencyCode;
        @Schema(example = "52500.000000")
        public BigDecimal netCash;
        @Schema(example = "50000.000000")
        public BigDecimal cashLimit;
        @Schema(example = "2500.000000")
        public BigDecimal overCashLimitBy;
        @Schema(example = "2000.000000")
        public BigDecimal transactionLimit;
        @Schema(example = "0", description = "sent to this till by another and not yet received")
        public BigDecimal inTransitIn;
        @Schema(example = "500.000000", description = "sent from this till to another and not yet received")
        public BigDecimal inTransitOut;
    }

    @Schema(description = "PutTellerCashLimitsRequest")
    public static final class PutTellerCashLimitsRequest {

        private PutTellerCashLimitsRequest() {}

        public List<Limit> limits;
        @Schema(example = "en")
        public String locale;

        public static final class Limit {

            private Limit() {}

            @Schema(example = "USD")
            public String currencyCode;
            @Schema(example = "50000")
            public BigDecimal cashLimit;
            @Schema(example = "2000")
            public BigDecimal transactionLimit;
        }
    }

    @Schema(description = "PostTellerLimitApprovalRequest")
    public static final class PostTellerLimitApprovalRequest {

        private PostTellerLimitApprovalRequest() {}

        @Schema(example = "savingsWithdrawal", description = "savingsDeposit, savingsWithdrawal, loanRepayment or loanDisbursement")
        public String transactionType;
        @Schema(example = "12")
        public Long accountId;
        @Schema(example = "5000")
        public BigDecimal amount;
        @Schema(example = "Customer is paying school fees in cash")
        public String note;
        @Schema(example = "en")
        public String locale;
    }

    @Schema(description = "PostTellerLimitApprovalDecisionRequest")
    public static final class PostTellerLimitApprovalDecisionRequest {

        private PostTellerLimitApprovalDecisionRequest() {}

        @Schema(example = "Identity and source of funds checked")
        public String note;
    }

    @Schema(description = "TellerLimitApproval")
    public static final class TellerLimitApproval {

        private TellerLimitApproval() {}

        @Schema(example = "7")
        public Long id;
        @Schema(example = "3")
        public Long tellerId;
        @Schema(example = "Till 3")
        public String tellerName;
        @Schema(example = "15")
        public Long cashierId;
        @Schema(example = "9")
        public Long staffId;
        @Schema(example = "Moyo, Tendai")
        public String staffName;
        @Schema(example = "2")
        public Long officeId;
        @Schema(example = "Harare Branch")
        public String officeName;
        public EnumOption transactionType;
        @Schema(example = "12")
        public Long accountId;
        @Schema(example = "000000012")
        public String accountNo;
        @Schema(example = "USD")
        public String currencyCode;
        @Schema(example = "5000.000000")
        public BigDecimal amount;
        public EnumOption status;
        @Schema(example = "Customer is paying school fees in cash")
        public String note;
        @Schema(example = "21")
        public Long requestedByUserId;
        @Schema(example = "t.moyo")
        public String requestedByUsername;
        @Schema(example = "2026-12-07T10:15:30Z")
        public OffsetDateTime requestedAt;
        @Schema(example = "4")
        public Long decidedByUserId;
        @Schema(example = "chief.teller")
        public String decidedByUsername;
        @Schema(example = "2026-12-07T10:17:02Z")
        public OffsetDateTime decidedAt;
        @Schema(example = "Identity and source of funds checked")
        public String decisionNote;
        @Schema(example = "2026-12-07T10:47:02Z", description = "until when an approved request may be used; absent unless approved")
        public OffsetDateTime validUntil;
        @Schema(example = "2026-12-07T10:19:40Z")
        public OffsetDateTime usedAt;
    }

    @Schema(description = "GetTellerLimitApprovalsResponse")
    public static final class GetTellerLimitApprovalsResponse {

        private GetTellerLimitApprovalsResponse() {}

        @Schema(example = "1")
        public Integer totalFilteredRecords;
        public List<TellerLimitApproval> pageItems;
    }

    @Schema(description = "CommandResponse")
    public static final class CommandResponse {

        private CommandResponse() {}

        @Schema(example = "2")
        public Long officeId;
        @Schema(example = "7")
        public Long resourceId;
    }
}
