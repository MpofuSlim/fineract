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
package org.apache.fineract.organisation.teller.transfer.data;

import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import lombok.Builder;
import lombok.Getter;
import org.apache.fineract.infrastructure.core.data.EnumOptionData;

/**
 * One movement of the bank's own cash, and how it ended.
 */
@Getter
@Builder(toBuilder = true)
public class CashTransferData implements Serializable {

    private final Long id;
    /** tillToTill, vaultToVault, bankToVault or vaultToBank. */
    private final EnumOptionData kind;
    /** inTransit, received or cancelled. */
    private final EnumOptionData status;
    private final String currencyCode;
    /** What was sent. */
    private final BigDecimal amount;
    /** What the receiver counted. Null until received. */
    private final BigDecimal receivedAmount;
    /**
     * Received less sent: negative for a shortage, positive for an excess, zero when they agree. Null until received.
     */
    private final BigDecimal difference;

    private final Long fromOfficeId;
    private final String fromOfficeName;
    private final Long toOfficeId;
    private final String toOfficeName;

    /** The till allocations, for a transfer between tills. */
    private final Long fromCashierId;
    private final Long fromTellerId;
    private final String fromTellerName;
    private final String fromStaffName;
    private final Long toCashierId;
    private final Long toTellerId;
    private final String toTellerName;
    private final String toStaffName;

    /** The ledger account of the bank account, for a transfer from or to a bank. */
    private final Long bankGlAccountId;
    private final String bankGlAccountName;
    private final String bankGlAccountCode;

    /** The slip, seal or bank reference that travels with the cash. */
    private final String reference;
    /** Who carries it. */
    private final String carrier;
    private final String note;

    private final LocalDate sentDate;
    private final Long sentByUserId;
    private final String sentByUsername;
    private final OffsetDateTime sentAt;

    /** Who received or cancelled it, when and why. Null while in transit. */
    private final LocalDate closedDate;
    private final Long closedByUserId;
    private final String closedByUsername;
    private final OffsetDateTime closedAt;
    private final String closeNote;

    /** Whole hours since it was sent. Null once it is no longer in transit. */
    private final Long hoursInTransit;
    /** In transit for longer than the configuration cash-transfer-overdue-after-hours allows. */
    private final boolean overdue;

    /** The ledger transactions it was booked under: sending, and receiving or cancelling. Null for a till transfer. */
    private final String dispatchJournalId;
    private final String closeJournalId;
}
