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
import java.math.BigDecimal;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * A till day's cash in one currency.
 */
@Getter
@RequiredArgsConstructor
public class TillDayBalanceData implements Serializable {

    private final String currencyCode;
    /** What the till held when the day was opened. */
    private final BigDecimal openingCash;
    /**
     * What the till should hold. While the day is open this is worked out as it is read; once the cashier has counted
     * it is the figure the count was set against.
     */
    private final BigDecimal expectedCash;
    /** What the cashier counted. Null until they have. */
    private final BigDecimal declaredCash;
    /** Declared less expected: negative for a shortage, positive for an excess. Null until the cashier has counted. */
    private final BigDecimal difference;
}
