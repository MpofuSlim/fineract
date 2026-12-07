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
package org.apache.fineract.organisation.teller.day.data;

import java.io.Serializable;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import lombok.Builder;
import lombok.Getter;
import org.apache.fineract.infrastructure.core.data.EnumOptionData;

/**
 * One working day of one till allocation.
 */
@Getter
@Builder(toBuilder = true)
public class TillDayData implements Serializable {

    private final Long id;
    private final Long tellerId;
    private final String tellerName;
    private final Long cashierId;
    private final Long staffId;
    private final String staffName;
    private final Long officeId;
    private final String officeName;
    private final LocalDate businessDate;
    /** open, awaitingAuthorisation or closed. */
    private final EnumOptionData status;

    private final Long openedByUserId;
    private final String openedByUsername;
    private final OffsetDateTime openedAt;
    private final String openNote;

    /** Who counted the cash, when, and what they had to say. Null while the day is open. */
    private final Long closedByUserId;
    private final String closedByUsername;
    private final OffsetDateTime closedAt;
    private final String closeNote;

    /** Who authorised a difference, or sent the count back, when and why. */
    private final Long decidedByUserId;
    private final String decidedByUsername;
    private final OffsetDateTime decidedAt;
    private final String decisionNote;

    /** One entry per currency. Present when one day is read; left out of the list. */
    private final List<TillDayBalanceData> balances;

    /**
     * What stands in the way of closing an open day: unfinished business of the till. Present when one open day is
     * read.
     */
    private final Integer transfersInTransit;
    private final Integer pendingLimitApprovals;
    private final Integer commandsAwaitingApproval;
}
