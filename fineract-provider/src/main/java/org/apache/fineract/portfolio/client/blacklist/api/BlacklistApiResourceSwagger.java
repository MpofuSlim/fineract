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
package org.apache.fineract.portfolio.client.blacklist.api;

import io.swagger.v3.oas.annotations.media.Schema;

/** Swagger shapes of the blacklist endpoints. */
final class BlacklistApiResourceSwagger {

    private BlacklistApiResourceSwagger() {}

    @Schema(description = "A blacklist entry")
    public static final class BlacklistEntry {

        private BlacklistEntry() {}

        @Schema(example = "3")
        public Long id;
        @Schema(example = "17", description = "The client it names, when it names one")
        public Long clientId;
        @Schema(example = "Tendai Moyo")
        public String clientName;
        @Schema(example = "21", description = "The document's type (a Customer Identifier code value), when given")
        public Integer documentTypeId;
        @Schema(example = "National ID")
        public String documentTypeName;
        @Schema(example = "63-123456 X 18", description = "As entered")
        public String documentKey;
        @Schema(example = "+263 77 123 4567", description = "As entered")
        public String mobileNo;
        @Schema(example = "Tendai Moyo")
        public String fullName;
        @Schema(example = "[1985, 4, 12]")
        public String dateOfBirth;
        @Schema(example = "Defaulted on loan 000000123 and absconded")
        public String reason;
        @Schema(example = "ALL", description = "LENDING (the default): no loan can be made, approved or disbursed. ALL: all new "
                + "business is frozen as well: becoming a client, activation, opening or activating a savings, deposit or share account, "
                + "and being named a guarantor")
        public String scope;
        @Schema(example = "Collections")
        public String source;
        @Schema(example = "true", description = "false once removed")
        public Boolean active;
        @Schema(example = "mifos")
        public String addedBy;
        @Schema(example = "[2026, 12, 8]")
        public String addedOnDate;
        public String removedBy;
        public String removedOnDate;
        public String removalReason;
        @Schema(example = "document", description = "Only in a check's answer: client, document or mobile")
        public String matchedBy;
    }

    @Schema(description = "Add a person to the blacklist")
    public static final class PostBlacklistRequest {

        private PostBlacklistRequest() {}

        @Schema(example = "17")
        public Long clientId;
        @Schema(example = "21")
        public Integer documentTypeId;
        @Schema(example = "63-123456 X 18")
        public String documentKey;
        @Schema(example = "+263 77 123 4567")
        public String mobileNo;
        @Schema(example = "Tendai Moyo")
        public String fullName;
        @Schema(example = "12 April 1985")
        public String dateOfBirth;
        @Schema(example = "Defaulted on loan 000000123 and absconded")
        public String reason;
        @Schema(example = "ALL", description = "LENDING (the default): no loan can be made, approved or disbursed. ALL: all new "
                + "business is frozen as well: becoming a client, activation, opening or activating a savings, deposit or share account, "
                + "and being named a guarantor")
        public String scope;
        @Schema(example = "Collections")
        public String source;
        @Schema(example = "dd MMMM yyyy")
        public String dateFormat;
        @Schema(example = "en")
        public String locale;
    }

    @Schema(description = "Change an entry's details")
    public static final class PutBlacklistRequest {

        private PutBlacklistRequest() {}

        @Schema(example = "Tendai Moyo")
        public String fullName;
        @Schema(example = "12 April 1985")
        public String dateOfBirth;
        @Schema(example = "Defaulted on two loans")
        public String reason;
        @Schema(example = "ALL", description = "LENDING (the default): no loan can be made, approved or disbursed. ALL: all new "
                + "business is frozen as well: becoming a client, activation, opening or activating a savings, deposit or share account, "
                + "and being named a guarantor")
        public String scope;
        @Schema(example = "Collections")
        public String source;
        @Schema(example = "dd MMMM yyyy")
        public String dateFormat;
        @Schema(example = "en")
        public String locale;
    }

    @Schema(description = "Take an entry off the list")
    public static final class RemoveBlacklistRequest {

        private RemoveBlacklistRequest() {}

        @Schema(example = "Debt settled in full on 1 December 2026")
        public String removalReason;
    }

    @Schema(description = "The result of a command")
    public static final class CommandResponse {

        private CommandResponse() {}

        @Schema(example = "3", description = "The entry's id")
        public Long resourceId;
        @Schema(example = "17")
        public Long clientId;
    }
}
