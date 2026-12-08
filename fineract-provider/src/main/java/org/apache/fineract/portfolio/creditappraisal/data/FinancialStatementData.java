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
package org.apache.fineract.portfolio.creditappraisal.data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Map;

/**
 * A client's financial statement (row 233). In a list, {@code lines}, {@code totals} and {@code ratios} are absent;
 * read one statement to get them, worked out from its lines.
 *
 * @param balanced
 *            whether total assets equal total liabilities plus equity, within 0.01; absent when any of them is unknown
 */
public record FinancialStatementData(Long id, Long clientId, Long loanId, LocalDate periodEnd, int periodMonths, String basis,
        String currencyCode, String notes, boolean active, String capturedBy, LocalDate capturedOnDate, String voidedBy,
        LocalDate voidedOnDate, String voidReason, Map<String, BigDecimal> lines, Map<String, BigDecimal> totals,
        Map<String, BigDecimal> ratios, Boolean balanced) {

    public FinancialStatementData withFigures(final Map<String, BigDecimal> lines, final Map<String, BigDecimal> totals,
            final Map<String, BigDecimal> ratios, final Boolean balanced) {
        return new FinancialStatementData(this.id, this.clientId, this.loanId, this.periodEnd, this.periodMonths, this.basis,
                this.currencyCode, this.notes, this.active, this.capturedBy, this.capturedOnDate, this.voidedBy, this.voidedOnDate,
                this.voidReason, lines, totals, ratios, balanced);
    }
}
