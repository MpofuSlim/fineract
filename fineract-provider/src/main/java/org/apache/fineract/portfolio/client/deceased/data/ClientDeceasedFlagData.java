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
package org.apache.fineract.portfolio.client.deceased.data;

import java.io.Serializable;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import lombok.Builder;
import lombok.Getter;

/**
 * One deceased flag on a client: who placed it, when and on what evidence, the accounts it blocked, and the same for
 * its removal once it is removed. The client and office fields are filled only by the bank-wide list, where a row has
 * to say which client it is about; the accounts are filled only when one client is read.
 */
@Getter
@Builder(toBuilder = true)
public class ClientDeceasedFlagData implements Serializable {

    private final Long id;
    private final Long clientId;
    private final boolean active;
    private final LocalDate dateOfDeath;
    private final String note;
    private final LocalDate flaggedOnDate;
    private final OffsetDateTime flaggedAt;
    private final Long flaggedByUserId;
    private final String flaggedByUsername;
    private final String reasonForUnflag;
    private final LocalDate unflaggedOnDate;
    private final OffsetDateTime unflaggedAt;
    private final Long unflaggedByUserId;
    private final String unflaggedByUsername;
    private final List<ClientDeceasedAccountData> accounts;

    private final String clientAccountNo;
    private final String clientName;
    private final Long officeId;
    private final String officeName;
}
