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
package org.apache.fineract.organisation.teller.transfer.api;

import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

/**
 * Shapes of the cash transfer and vault endpoints, for the generated API description only.
 */
final class CashTransfersApiResourceSwagger {

    private CashTransfersApiResourceSwagger() {}

    @Schema(description = "EnumOptionData")
    public static final class EnumOption {

        private EnumOption() {}

        @Schema(example = "100")
        public Long id;
        @Schema(example = "inTransit")
        public String code;
        @Schema(example = "In transit")
        public String value;
    }

    @Schema(description = "CashTransfer")
    public static final class CashTransfer {

        private CashTransfer() {}

        @Schema(example = "12")
        public Long id;
        @Schema(description = "tillToTill, vaultToVault, bankToVault or vaultToBank")
        public EnumOption kind;
        @Schema(description = "inTransit, received or cancelled")
        public EnumOption status;
        @Schema(example = "USD")
        public String currencyCode;
        @Schema(example = "20000.000000", description = "what was sent")
        public BigDecimal amount;
        @Schema(example = "19980.000000", description = "what the receiver counted; absent until received")
        public BigDecimal receivedAmount;
        @Schema(example = "-20.000000", description = "received less sent: negative for a shortage, positive for an excess")
        public BigDecimal difference;
        @Schema(example = "1")
        public Long fromOfficeId;
        @Schema(example = "Head Office")
        public String fromOfficeName;
        @Schema(example = "2")
        public Long toOfficeId;
        @Schema(example = "Harare Branch")
        public String toOfficeName;
        @Schema(example = "7", description = "the sending till allocation, for a transfer between tills")
        public Long fromCashierId;
        @Schema(example = "3")
        public Long fromTellerId;
        @Schema(example = "Till 1")
        public String fromTellerName;
        @Schema(example = "Moyo, Tendai")
        public String fromStaffName;
        @Schema(example = "8", description = "the receiving till allocation, for a transfer between tills")
        public Long toCashierId;
        @Schema(example = "4")
        public Long toTellerId;
        @Schema(example = "Till 2")
        public String toTellerName;
        @Schema(example = "Ncube, Sibusiso")
        public String toStaffName;
        @Schema(example = "31", description = "the ledger account of the bank account, for a transfer from or to a bank")
        public Long bankGlAccountId;
        @Schema(example = "Nostro - CBZ")
        public String bankGlAccountName;
        @Schema(example = "110201")
        public String bankGlAccountCode;
        @Schema(example = "SEAL-004417")
        public String reference;
        @Schema(example = "Fawcett Security")
        public String carrier;
        @Schema(example = "Month-end float")
        public String note;
        @Schema(example = "[2026, 12, 7]")
        public LocalDate sentDate;
        @Schema(example = "5")
        public Long sentByUserId;
        @Schema(example = "vault.custodian")
        public String sentByUsername;
        @Schema(example = "2026-12-07T08:15:30Z")
        public OffsetDateTime sentAt;
        @Schema(example = "[2026, 12, 7]", description = "when it was received or cancelled; absent while in transit")
        public LocalDate closedDate;
        @Schema(example = "9")
        public Long closedByUserId;
        @Schema(example = "branch.custodian")
        public String closedByUsername;
        @Schema(example = "2026-12-07T11:40:02Z")
        public OffsetDateTime closedAt;
        @Schema(example = "One bundle of 20s short; seal intact")
        public String closeNote;
        @Schema(example = "3", description = "whole hours since it was sent; absent once it is no longer in transit")
        public Long hoursInTransit;
        @Schema(example = "false", description = "in transit for longer than cash-transfer-overdue-after-hours")
        public boolean overdue;
        @Schema(example = "CT12-S", description = "the ledger transaction the sending was booked under; absent for a till transfer")
        public String dispatchJournalId;
        @Schema(example = "CT12-R", description = "the ledger transaction the receipt (-R) or cancellation (-C) was booked under")
        public String closeJournalId;
    }

    @Schema(description = "GetCashTransfersResponse")
    public static final class GetCashTransfersResponse {

        private GetCashTransfersResponse() {}

        @Schema(example = "1")
        public Integer totalFilteredRecords;
        public List<CashTransfer> pageItems;
    }

    @Schema(description = "PostCashTransferRequest")
    public static final class PostCashTransferRequest {

        private PostCashTransferRequest() {}

        @Schema(example = "vaultToVault", description = "tillToTill, vaultToVault, bankToVault or vaultToBank")
        public String kind;
        @Schema(example = "7", description = "tillToTill only")
        public Long fromCashierId;
        @Schema(example = "8", description = "tillToTill only")
        public Long toCashierId;
        @Schema(example = "1", description = "vaultToVault and vaultToBank")
        public Long fromOfficeId;
        @Schema(example = "2", description = "vaultToVault and bankToVault")
        public Long toOfficeId;
        @Schema(example = "31", description = "bankToVault and vaultToBank")
        public Long bankGlAccountId;
        @Schema(example = "USD")
        public String currencyCode;
        @Schema(example = "20000")
        public BigDecimal amount;
        @Schema(example = "SEAL-004417", description = "up to 100 characters")
        public String reference;
        @Schema(example = "Fawcett Security", description = "up to 100 characters")
        public String carrier;
        @Schema(example = "Month-end float", description = "up to 500 characters")
        public String note;
        @Schema(example = "en")
        public String locale;
    }

    @Schema(description = "PostCashTransferCommandRequest")
    public static final class PostCashTransferCommandRequest {

        private PostCashTransferCommandRequest() {}

        @Schema(example = "19980", description = "receive only, and not for a till transfer: what was counted, when it is not what "
                + "was sent. Zero or more.")
        public BigDecimal receivedAmount;
        @Schema(example = "One bundle of 20s short; seal intact", description = "required to cancel, and to receive an amount "
                + "other than the one sent; up to 500 characters")
        public String note;
        @Schema(example = "en", description = "needed with receivedAmount")
        public String locale;
    }

    @Schema(description = "VaultPosition")
    public static final class VaultPosition {

        private VaultPosition() {}

        @Schema(example = "2")
        public Long officeId;
        @Schema(example = "Harare Branch")
        public String officeName;
        @Schema(example = "USD")
        public String currencyCode;
        @Schema(example = "180000.000000", description = "what the books say the vault holds; absent when no ledger account is "
                + "mapped to cashAtMainVault")
        public BigDecimal cash;
        @Schema(example = "250000.000000", description = "the most the vault may hold; absent for no limit")
        public BigDecimal cashLimit;
        @Schema(example = "0")
        public BigDecimal overCashLimitBy;
        @Schema(example = "20000.000000", description = "sent to this vault and not yet received")
        public BigDecimal inTransitIn;
        @Schema(example = "0", description = "sent from this vault and not yet received")
        public BigDecimal inTransitOut;
        @Schema(example = "2026-12-07T10:15:30Z")
        public OffsetDateTime limitUpdatedAt;
        @Schema(example = "treasury.manager")
        public String limitUpdatedByUsername;
    }

    @Schema(description = "VaultCashLimit")
    public static final class VaultCashLimit {

        private VaultCashLimit() {}

        @Schema(example = "USD")
        public String currencyCode;
        @Schema(example = "250000")
        public BigDecimal cashLimit;
    }

    @Schema(description = "PutVaultCashLimitsRequest")
    public static final class PutVaultCashLimitsRequest {

        private PutVaultCashLimitsRequest() {}

        public List<VaultCashLimit> limits;
        @Schema(example = "en")
        public String locale;
    }

    @Schema(description = "CommandResponse")
    public static final class CommandResponse {

        private CommandResponse() {}

        @Schema(example = "12")
        public Long resourceId;
        @Schema(example = "2")
        public Long officeId;
    }
}
