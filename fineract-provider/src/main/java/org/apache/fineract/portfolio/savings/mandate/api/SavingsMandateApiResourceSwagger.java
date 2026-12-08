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
package org.apache.fineract.portfolio.savings.mandate.api;

import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.util.List;

/** Request and response shapes for the joint account, mandate and signature endpoints. */
final class SavingsMandateApiResourceSwagger {

    private SavingsMandateApiResourceSwagger() {}

    @Schema(description = "PostSavingsAccountPartyRequest")
    public static final class PostPartyRequest {

        @Schema(example = "42", description = "the client to put on the account; active, and a person unless role is MANDATE")
        public Long clientId;
        @Schema(example = "JOINT_HOLDER", description = "JOINT_HOLDER (a person's account only), SIGNATORY, ATTORNEY or MANDATE")
        public String role;
        @Schema(example = "17", description = "ATTORNEY only, required: the holder the attorney signs for")
        public Long forClientId;
        @Schema(example = "500", description = "MANDATE: required, the most one debit may be when they sign alone. ATTORNEY: optional")
        public BigDecimal maxAmount;
        @Schema(example = "01 January 2027", description = "optional; with dateFormat and locale")
        public String validFrom;
        @Schema(example = "31 December 2027", description = "optional, not in the past")
        public String validTo;
        @Schema(example = "POA-2027-0045", description = "the signed power of attorney or mandate; required for ATTORNEY and MANDATE")
        public String documentReference;
        @Schema(example = "dd MMMM yyyy")
        public String dateFormat;
        @Schema(example = "en")
        public String locale;
    }

    @Schema(description = "PutSavingsAccountPartyRequest")
    public static final class PutPartyRequest {

        @Schema(example = "750")
        public BigDecimal maxAmount;
        @Schema(example = "01 January 2027")
        public String validFrom;
        @Schema(example = "30 June 2028")
        public String validTo;
        @Schema(example = "POA-2027-0045-R1")
        public String documentReference;
        @Schema(example = "dd MMMM yyyy")
        public String dateFormat;
        @Schema(example = "en")
        public String locale;
    }

    @Schema(description = "RevokeSavingsAccountPartyRequest")
    public static final class RevokePartyRequest {

        @Schema(example = "Joint holder left the account at both holders' written request", description = "required, at most 500")
        public String revokeReason;
    }

    @Schema(description = "PutSavingsAccountMandateRequest")
    public static final class PutMandateRequest {

        @Schema(example = "ANY_N", description = "ANY_ONE, ANY_N, ALL, or NONE (only once no one else is on the account)")
        public String rule;
        @Schema(example = "2", description = "ANY_N only, required: 2 or more, at most the number who can sign today")
        public Integer requiredCount;
        @Schema(example = "1000", description = "ANY_N or ALL, optional: at or below it, one holder's signature is enough")
        public BigDecimal aboveAmount;
        @Schema(example = "en")
        public String locale;
    }

    @Schema(description = "PutClientSignatureRequest")
    public static final class PutSignatureRequest {

        @Schema(example = "12", description = "one of the client's documents (POST /clients/{clientId}/documents)")
        public Integer documentId;
    }

    @Schema(description = "SavingsAccountParty")
    public static final class Party {

        public Long id;
        public Long savingsAccountId;
        public Long clientId;
        public String clientName;
        @Schema(example = "ATTORNEY")
        public String role;
        public Long forClientId;
        public String forClientName;
        public BigDecimal maxAmount;
        @Schema(example = "[2027, 1, 1]")
        public List<Integer> validFrom;
        public List<Integer> validTo;
        public String documentReference;
        public Boolean active;
        @Schema(description = "active, and today within its valid dates")
        public Boolean inForce;
        public Boolean hasPhoto;
        @Schema(description = "the client's specimen signature document, or absent")
        public Integer signatureDocumentId;
        public String addedBy;
        public List<Integer> addedOnDate;
        public String revokedBy;
        public List<Integer> revokedOnDate;
        public String revokeReason;
    }

    @Schema(description = "SavingsAccountMandate")
    public static final class Mandate {

        public Long savingsAccountId;
        public String accountNo;
        @Schema(example = "JOINT", description = "INDIVIDUAL, JOINT, CORPORATE or GROUP")
        public String accountCategory;
        @Schema(description = "whether debits must say who signed (signedBy)")
        public Boolean governed;
        @Schema(example = "ANY_N")
        public String rule;
        public Integer requiredCount;
        public BigDecimal aboveAmount;
        @Schema(description = "how many people the mandate counts today")
        public Integer holdersInForce;
        public PrimaryHolder primaryHolder;
        public List<Party> parties;
        public String setBy;
        public List<Integer> setOnDate;
    }

    @Schema(description = "SavingsAccountPrimaryHolder")
    public static final class PrimaryHolder {

        public Long clientId;
        public Long groupId;
        public String name;
        @Schema(description = "false for a company or a group: its signatories sign")
        public Boolean signs;
        public Boolean hasPhoto;
        public Integer signatureDocumentId;
    }

    @Schema(description = "ClientSignature")
    public static final class Signature {

        public Long clientId;
        public Specimen current;
        public List<Specimen> history;
    }

    @Schema(description = "ClientSignatureSpecimen")
    public static final class Specimen {

        public Long id;
        public Integer documentId;
        public String documentName;
        public String fileName;
        public Boolean active;
        public List<Integer> setOnDate;
        public String setBy;
        public List<Integer> replacedOnDate;
        public String replacedBy;
    }

    @Schema(description = "ClientAccountRole")
    public static final class AccountRole {

        public Long partyId;
        public Long savingsAccountId;
        public String accountNo;
        public Long primaryClientId;
        public String primaryClientName;
        public String role;
        public Long forClientId;
        public String forClientName;
        public BigDecimal maxAmount;
        public List<Integer> validFrom;
        public List<Integer> validTo;
        public Boolean active;
    }

    @Schema(description = "SavingsMandateCommandResponse")
    public static final class CommandResponse {

        public Long resourceId;
        public Long savingsId;
        public Long clientId;
        public Long officeId;
        public Object changes;
    }
}
