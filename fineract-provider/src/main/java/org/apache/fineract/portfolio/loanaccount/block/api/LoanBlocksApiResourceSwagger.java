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
package org.apache.fineract.portfolio.loanaccount.block.api;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

/**
 * Shapes of the loan block endpoints, for the generated API description only.
 */
final class LoanBlocksApiResourceSwagger {

    private LoanBlocksApiResourceSwagger() {}

    @Schema(description = "EnumOptionData")
    public static final class EnumOption {

        private EnumOption() {}

        @Schema(example = "600")
        public Long id;
        @Schema(example = "loanBlockStatus.blockDebit")
        public String code;
        @Schema(example = "Block Debit")
        public String value;
    }

    @Schema(description = "LoanBlock")
    public static final class LoanBlock {

        private LoanBlock() {}

        @Schema(example = "7")
        public Long id;
        @Schema(example = "12")
        public Long loanId;
        public EnumOption side;
        @Schema(example = "true")
        public boolean active;
        @Schema(example = "false", description = "true when the arrears rule placed the block")
        public boolean automatic;
        @Schema(example = "Fraud investigation, case 2026-114")
        public String reasonForBlock;
        @Schema(example = "[2026, 12, 7]")
        public LocalDate blockedOnDate;
        @Schema(example = "2026-12-07T10:15:30+02:00")
        public OffsetDateTime blockedAt;
        @Schema(example = "4", description = "absent on a block the arrears rule placed")
        public Long blockedByUserId;
        @Schema(example = "credit.control")
        public String blockedByUsername;
        public String reasonForUnblock;
        public LocalDate releasedOnDate;
        public OffsetDateTime releasedAt;
        public Long releasedByUserId;
        public String releasedByUsername;
        @Schema(example = "000000012", description = "in the list of standing blocks only")
        public String loanAccountNo;
        @Schema(description = "in the list of standing blocks only")
        public Long clientId;
        @Schema(description = "in the list of standing blocks only")
        public String clientName;
        @Schema(description = "in the list of standing blocks only")
        public Long officeId;
        @Schema(description = "in the list of standing blocks only")
        public String officeName;
    }

    @Schema(description = "GetLoanBlocksResponse")
    public static final class GetLoanBlocksResponse {

        private GetLoanBlocksResponse() {}

        @Schema(example = "12")
        public Long loanId;
        public EnumOption status;
        @Schema(example = "true")
        public boolean debitBlocked;
        @Schema(example = "false")
        public boolean creditBlocked;
        public List<LoanBlock> blocks;
    }

    @Schema(description = "GetLoanBlocksListResponse")
    public static final class GetLoanBlocksListResponse {

        private GetLoanBlocksListResponse() {}

        @Schema(example = "1")
        public Integer totalFilteredRecords;
        public List<LoanBlock> pageItems;
    }

    @Schema(description = "PostLoanBlocksRequest")
    public static final class PostLoanBlocksRequest {

        private PostLoanBlocksRequest() {}

        @Schema(example = "Fraud investigation, case 2026-114", description = "required by block, blockDebit and blockCredit")
        public String reasonForBlock;
        @Schema(example = "Investigation closed, no finding", description = "required by unblock, unblockDebit and unblockCredit")
        public String reasonForUnblock;
    }

    @Schema(description = "PostLoanBlocksResponse")
    public static final class PostLoanBlocksResponse {

        private PostLoanBlocksResponse() {}

        public static final class Changes {

            private Changes() {}

            @Schema(example = "true", description = "present when the debit side changed")
            public Boolean debitBlocked;
            @Schema(example = "true", description = "present when the credit side changed")
            public Boolean creditBlocked;
            public EnumOption status;
        }

        @Schema(example = "1")
        public Long officeId;
        @Schema(example = "3")
        public Long clientId;
        @Schema(example = "12")
        public Long loanId;
        @Schema(example = "12")
        public Long resourceId;
        public Changes changes;
    }
}
