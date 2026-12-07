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
package org.apache.fineract.portfolio.account.bulk.api;

import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

/**
 * Shapes of the bulk transfer endpoints, for the generated API description only.
 */
final class BulkTransfersApiResourceSwagger {

    private BulkTransfersApiResourceSwagger() {}

    @Schema(description = "EnumOptionData")
    public static final class EnumOption {

        private EnumOption() {}

        @Schema(example = "2")
        public Long id;
        @Schema(example = "accountType.savings")
        public String code;
        @Schema(example = "Savings")
        public String value;
    }

    @Schema(description = "BulkTransferPayment")
    public static final class Payment {

        private Payment() {}

        @Schema(example = "1", description = "its place in the request, from 1")
        public Integer legNo;
        @Schema(description = "loan or savings")
        public EnumOption toAccountType;
        @Schema(example = "88")
        public Long toAccountId;
        @Schema(example = "000000088")
        public String toAccountNo;
        @Schema(example = "450.000000")
        public BigDecimal amount;
        @Schema(example = "December salary")
        public String description;
        @Schema(example = "3051", description = "the account transfer that carried it; undo it through /v1/accounttransfers")
        public Long accountTransferId;
        @Schema(example = "false", description = "whether that transfer has since been undone")
        public Boolean reversed;
    }

    @Schema(description = "BulkTransfer")
    public static final class BulkTransfer {

        private BulkTransfer() {}

        @Schema(example = "17")
        public Long id;
        @Schema(example = "PAYROLL-2026-12")
        public String reference;
        @Schema(example = "Staff salaries, December 2026")
        public String description;
        @Schema(example = "12")
        public Long fromAccountId;
        @Schema(example = "000000012")
        public String fromAccountNo;
        @Schema(example = "2")
        public Long officeId;
        @Schema(example = "Harare Branch")
        public String officeName;
        @Schema(example = "USD")
        public String currencyCode;
        @Schema(example = "1350.000000")
        public BigDecimal totalAmount;
        @Schema(example = "3")
        public Integer transferCount;
        @Schema(example = "[2026, 12, 7]")
        public LocalDate transferDate;
        @Schema(example = "21")
        public Long createdByUserId;
        @Schema(example = "payroll.officer")
        public String createdByUsername;
        @Schema(example = "2026-12-07T09:15:02Z")
        public OffsetDateTime createdAt;
        @Schema(description = "each payment in the order given; present when one bulk transfer is read")
        public List<Payment> transfers;
    }

    @Schema(description = "GetBulkTransfersResponse")
    public static final class GetBulkTransfersResponse {

        private GetBulkTransfersResponse() {}

        @Schema(example = "1")
        public Integer totalFilteredRecords;
        public List<BulkTransfer> pageItems;
    }

    @Schema(description = "BulkTransferPaymentRequest")
    public static final class PaymentRequest {

        private PaymentRequest() {}

        @Schema(example = "2", description = "1 for a loan (paid as a repayment), 2 for a savings account")
        public Integer toAccountType;
        @Schema(example = "88")
        public Long toAccountId;
        @Schema(example = "450", description = "more than zero, read with the request's locale")
        public BigDecimal transferAmount;
        @Schema(example = "December salary", description = "optional, up to 100 characters")
        public String transferDescription;
    }

    @Schema(description = "PostBulkTransferRequest")
    public static final class PostBulkTransferRequest {

        private PostBulkTransferRequest() {}

        @Schema(example = "12", description = "the paying savings account")
        public Long fromAccountId;
        @Schema(example = "2", description = "optional; if given, 2 (savings)")
        public Integer fromAccountType;
        @Schema(example = "07 December 2026")
        public String transferDate;
        @Schema(example = "dd MMMM yyyy")
        public String dateFormat;
        @Schema(example = "en")
        public String locale;
        @Schema(example = "PAYROLL-2026-12", description = "up to 50 characters, unique for the paying account")
        public String reference;
        @Schema(example = "Staff salaries, December 2026", description = "optional, up to 500 characters")
        public String description;
        @Schema(description = "1 to 500 payments, each to a different account")
        public List<PaymentRequest> transfers;
    }

    @Schema(description = "PostBulkTransferResponse")
    public static final class PostBulkTransferResponse {

        private PostBulkTransferResponse() {}

        @Schema(example = "17", description = "the bulk transfer")
        public Long resourceId;
        @Schema(example = "12", description = "the paying account")
        public Long savingsId;
        @Schema(example = "5")
        public Long clientId;
        @Schema(example = "2")
        public Long officeId;
    }
}
