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
import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * What a cashier's till holds in one currency, against its limits.
 */
@Getter
@RequiredArgsConstructor
public class TellerCashPositionData implements Serializable {

    private final String currencyCode;
    /** Cash allocated and taken in, less cash paid out and settled back: what the till should hold. */
    private final BigDecimal netCash;
    private final BigDecimal cashLimit;
    /** How far the till is over its cash limit; zero when it is within it or has none. */
    private final BigDecimal overCashLimitBy;
    private final BigDecimal transactionLimit;
    /** Sent to this till by another and not yet received: not in the drawer, and not in netCash. */
    private final BigDecimal inTransitIn;
    /** Sent from this till to another and not yet received: out of the drawer, and already out of netCash. */
    private final BigDecimal inTransitOut;
}
