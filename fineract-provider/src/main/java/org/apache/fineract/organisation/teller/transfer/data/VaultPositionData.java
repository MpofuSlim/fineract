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
import java.time.OffsetDateTime;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * An office's vault in one currency: what the books say it holds, what it may hold, and what is on its way.
 */
@Getter
@RequiredArgsConstructor
public class VaultPositionData implements Serializable {

    private final Long officeId;
    private final String officeName;
    private final String currencyCode;
    /**
     * The balance, in this office and currency, of the ledger account mapped to "cash at main vault". Null when no
     * account is mapped.
     */
    private final BigDecimal cash;
    private final BigDecimal cashLimit;
    /** How far the vault is over its cash limit; zero when it is within it, has none, or its cash is not known. */
    private final BigDecimal overCashLimitBy;
    /** Sent to this vault and not yet received. */
    private final BigDecimal inTransitIn;
    /** Sent from this vault and not yet received. */
    private final BigDecimal inTransitOut;
    private final OffsetDateTime limitUpdatedAt;
    private final String limitUpdatedByUsername;
}
