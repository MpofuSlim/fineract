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
package org.apache.fineract.organisation.teller.day.api;

import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

/**
 * Shapes of the till day endpoints, for the generated API description only.
 */
final class TillDaysApiResourceSwagger {

    private TillDaysApiResourceSwagger() {}

    @Schema(description = "EnumOptionData")
    public static final class EnumOption {

        private EnumOption() {}

        @Schema(example = "200")
        public Long id;
        @Schema(example = "awaitingAuthorisation")
        public String code;
        @Schema(example = "Awaiting authorisation")
        public String value;
    }

    @Schema(description = "TillDayBalance")
    public static final class TillDayBalance {

        private TillDayBalance() {}

        @Schema(example = "USD")
        public String currencyCode;
        @Schema(example = "10000.000000", description = "what the till held when the day was opened")
        public BigDecimal openingCash;
        @Schema(example = "12480.000000", description = "what the till should hold: now, while the day is open; as counted against, "
                + "afterwards")
        public BigDecimal expectedCash;
        @Schema(example = "12460.000000", description = "what the cashier counted; absent until they have")
        public BigDecimal declaredCash;
        @Schema(example = "-20.000000", description = "declared less expected: negative for a shortage, positive for an excess")
        public BigDecimal difference;
    }

    @Schema(description = "TillDay")
    public static final class TillDay {

        private TillDay() {}

        @Schema(example = "41")
        public Long id;
        @Schema(example = "3")
        public Long tellerId;
        @Schema(example = "Till 1")
        public String tellerName;
        @Schema(example = "15", description = "the till allocation")
        public Long cashierId;
        @Schema(example = "9")
        public Long staffId;
        @Schema(example = "Moyo, Tendai")
        public String staffName;
        @Schema(example = "2")
        public Long officeId;
        @Schema(example = "Harare Branch")
        public String officeName;
        @Schema(example = "[2026, 12, 7]")
        public LocalDate businessDate;
        @Schema(description = "open, awaitingAuthorisation or closed")
        public EnumOption status;
        @Schema(example = "21")
        public Long openedByUserId;
        @Schema(example = "t.moyo")
        public String openedByUsername;
        @Schema(example = "2026-12-07T06:02:11Z")
        public OffsetDateTime openedAt;
        public String openNote;
        @Schema(example = "21", description = "who counted the cash; absent while the day is open")
        public Long closedByUserId;
        @Schema(example = "t.moyo")
        public String closedByUsername;
        @Schema(example = "2026-12-07T15:31:40Z")
        public OffsetDateTime closedAt;
        public String closeNote;
        @Schema(example = "4", description = "who authorised the difference or sent the count back")
        public Long decidedByUserId;
        @Schema(example = "chief.teller")
        public String decidedByUsername;
        @Schema(example = "2026-12-07T15:40:02Z")
        public OffsetDateTime decidedAt;
        @Schema(example = "Counted again with the cashier; 20 short")
        public String decisionNote;
        @Schema(description = "one entry per currency; present when one day is read")
        public List<TillDayBalance> balances;
        @Schema(example = "0", description = "present for an open day: cash transfers from or to the till still in transit")
        public Integer transfersInTransit;
        @Schema(example = "0", description = "present for an open day: the cashier's limit approval requests still waiting")
        public Integer pendingLimitApprovals;
        @Schema(example = "0", description = "present for an open day: the cashier's transactions still awaiting a checker")
        public Integer commandsAwaitingApproval;
    }

    @Schema(description = "GetTillDaysResponse")
    public static final class GetTillDaysResponse {

        private GetTillDaysResponse() {}

        @Schema(example = "1")
        public Integer totalFilteredRecords;
        public List<TillDay> pageItems;
    }

    @Schema(description = "PostTillDayRequest")
    public static final class PostTillDayRequest {

        private PostTillDayRequest() {}

        @Schema(example = "15", description = "the till allocation the caller is working")
        public Long cashierId;
        @Schema(example = "Float received from the vault", description = "optional, up to 500 characters")
        public String note;
    }

    @Schema(description = "DeclaredCash")
    public static final class DeclaredCash {

        private DeclaredCash() {}

        @Schema(example = "USD")
        public String currencyCode;
        @Schema(example = "12460", description = "zero or more")
        public BigDecimal amount;
    }

    @Schema(description = "PostTillDayCommandRequest")
    public static final class PostTillDayCommandRequest {

        private PostTillDayCommandRequest() {}

        @Schema(description = "close only: the cash counted, one entry for each currency the till holds cash in")
        public List<DeclaredCash> declared;
        @Schema(example = "Counted twice", description = "optional to close and to authorise, required to reject; up to 500 "
                + "characters")
        public String note;
        @Schema(example = "en", description = "needed with declared")
        public String locale;
    }

    @Schema(description = "CommandResponse")
    public static final class CommandResponse {

        private CommandResponse() {}

        @Schema(example = "41")
        public Long resourceId;
        @Schema(example = "15")
        public Long subResourceId;
        @Schema(example = "2")
        public Long officeId;
    }
}
