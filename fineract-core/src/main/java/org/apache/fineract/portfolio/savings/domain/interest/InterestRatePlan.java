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
package org.apache.fineract.portfolio.savings.domain.interest;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * Rates that vary with the day or the balance: a rate change from a date, tiers by balance, or an index plus a margin.
 * Asked for the interest a positive balance earns over a run of days; the account's own rate is used for any day no
 * rate of the plan covers.
 */
@FunctionalInterface
public interface InterestRatePlan {

    /**
     * Simple interest a balance earns over {@code days} days starting on {@code from}.
     *
     * @param nominalRateAsFraction
     *            the account's own annual rate as a fraction, for days the plan doesn't cover
     */
    BigDecimal interest(LocalDate from, int days, BigDecimal balance, long daysInYear, BigDecimal nominalRateAsFraction);
}
