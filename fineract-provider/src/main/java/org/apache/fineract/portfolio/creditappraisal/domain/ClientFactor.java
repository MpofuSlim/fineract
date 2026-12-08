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
package org.apache.fineract.portfolio.creditappraisal.domain;

/**
 * Facts about a client that a scorecard can score besides its financial ratios (row 235), read from the bank's own
 * records when the score is computed.
 */
public enum ClientFactor {

    YEARS_AS_CLIENT("Years since the client was activated"), //
    AGE_YEARS("Age in whole years; unknown without a date of birth"), //
    ACTIVE_LOANS("Loans now active"), //
    LOANS_REPAID("Loans repaid in full"), //
    LOANS_WRITTEN_OFF("Loans written off"), //
    MAX_DAYS_IN_ARREARS("Most days overdue on any active loan today; 0 when none is overdue"), //
    SAVINGS_BALANCE("Balance of active savings accounts, in the score's currency; unknown without one"), //
    ON_BLACKLIST("1 when the client matches an active entry on the bank's blacklist, else 0");

    private final String label;

    ClientFactor(final String label) {
        this.label = label;
    }

    public String label() {
        return this.label;
    }

    public static ClientFactor fromCode(final String code) {
        for (final ClientFactor factor : values()) {
            if (factor.name().equals(code)) {
                return factor;
            }
        }
        return null;
    }
}
