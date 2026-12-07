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
package org.apache.fineract.organisation.teller.limit.data;

import java.io.Serializable;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import lombok.Builder;
import lombok.Getter;
import org.apache.fineract.infrastructure.core.data.EnumOptionData;

/**
 * One request to post a cash transaction above a till's transaction limit, and what was decided.
 */
@Getter
@Builder(toBuilder = true)
public class TellerLimitApprovalData implements Serializable {

    private final Long id;
    private final Long tellerId;
    private final String tellerName;
    private final Long cashierId;
    private final Long staffId;
    private final String staffName;
    private final Long officeId;
    private final String officeName;
    private final EnumOptionData transactionType;
    /** A savings, fixed deposit or recurring deposit account for a savings transaction; a loan for a loan one. */
    private final Long accountId;
    private final String accountNo;
    private final String currencyCode;
    private final BigDecimal amount;
    /** pending, approved, rejected, used, or lapsed (approved and not used in time). */
    private final EnumOptionData status;
    /** Why the cashier asked. */
    private final String note;
    private final Long requestedByUserId;
    private final String requestedByUsername;
    private final OffsetDateTime requestedAt;
    private final Long decidedByUserId;
    private final String decidedByUsername;
    private final OffsetDateTime decidedAt;
    private final String decisionNote;
    /** Until when an approved request may be used. Null unless approved. */
    private final OffsetDateTime validUntil;
    private final OffsetDateTime usedAt;
}
