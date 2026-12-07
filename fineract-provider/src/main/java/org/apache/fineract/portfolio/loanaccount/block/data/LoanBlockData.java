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
package org.apache.fineract.portfolio.loanaccount.block.data;

import java.io.Serializable;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import lombok.Builder;
import lombok.Getter;
import org.apache.fineract.infrastructure.core.data.EnumOptionData;

/**
 * One block of one side of a loan: who placed it, when and why, and the same for its release once it is lifted. The
 * loan, client and office fields are filled only by the bank-wide list, where a row has to say which loan it is about.
 */
@Getter
@Builder
public class LoanBlockData implements Serializable {

    private final Long id;
    private final Long loanId;
    private final EnumOptionData side;
    private final boolean active;
    /** True when the arrears rule placed the block, false when a person did. */
    private final boolean automatic;
    private final String reasonForBlock;
    private final LocalDate blockedOnDate;
    private final OffsetDateTime blockedAt;
    private final Long blockedByUserId;
    private final String blockedByUsername;
    private final String reasonForUnblock;
    private final LocalDate releasedOnDate;
    private final OffsetDateTime releasedAt;
    private final Long releasedByUserId;
    private final String releasedByUsername;

    private final String loanAccountNo;
    private final Long clientId;
    private final String clientName;
    private final Long officeId;
    private final String officeName;
}
