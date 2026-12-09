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
package org.apache.fineract.portfolio.loanaccount.servicing;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;

/**
 * How well a loan is secured against what its product requires: guarantees and collateral together must cover a percent
 * of the principal, and each may also have a minimum of its own.
 */
public final class SecurityCover {

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    private SecurityCover() {}

    public record Rule(BigDecimal coverPercent, BigDecimal minGuaranteePercent, BigDecimal minCollateralPercent) {
    }

    public record Result(BigDecimal principal, BigDecimal required, BigDecimal guarantees, BigDecimal collateral, BigDecimal covered,
            BigDecimal coveredPercent, BigDecimal shortfall, List<String> shortOf) {

        public boolean met() {
            return this.shortOf.isEmpty();
        }
    }

    public static Result assess(final Rule rule, final BigDecimal principal, final BigDecimal guarantees, final BigDecimal collateral) {
        final BigDecimal covered = guarantees.add(collateral);
        final BigDecimal required = percentOf(rule.coverPercent(), principal);
        final List<String> shortOf = new ArrayList<>();
        if (covered.compareTo(required) < 0) {
            shortOf.add("TOTAL");
        }
        if (rule.minGuaranteePercent() != null && guarantees.compareTo(percentOf(rule.minGuaranteePercent(), principal)) < 0) {
            shortOf.add("GUARANTEES");
        }
        if (rule.minCollateralPercent() != null && collateral.compareTo(percentOf(rule.minCollateralPercent(), principal)) < 0) {
            shortOf.add("COLLATERAL");
        }
        final BigDecimal coveredPercent = principal.signum() == 0 ? null
                : covered.multiply(HUNDRED).divide(principal, MathContext.DECIMAL64).setScale(2, RoundingMode.HALF_UP);
        final BigDecimal shortfall = required.subtract(covered).max(BigDecimal.ZERO);
        return new Result(principal, required, guarantees, collateral, covered, coveredPercent, shortfall, List.copyOf(shortOf));
    }

    static BigDecimal percentOf(final BigDecimal percent, final BigDecimal amount) {
        return percent == null ? BigDecimal.ZERO : amount.multiply(percent).divide(HUNDRED, MathContext.DECIMAL64);
    }

    /**
     * What a loan has cost its borrower so far, against a cap as a percent of the principal disbursed (an in-duplum
     * style limit): interest, fees and penalties charged together.
     */
    public record Cost(BigDecimal principalDisbursed, BigDecimal interest, BigDecimal fees, BigDecimal penalties, BigDecimal capPercent) {

        public BigDecimal total() {
            return this.interest.add(this.fees).add(this.penalties);
        }

        public BigDecimal cap() {
            return percentOf(this.capPercent, this.principalDisbursed);
        }

        /** What may still be charged before the cap; zero when it is reached or passed. */
        public BigDecimal room() {
            return cap().subtract(total()).max(BigDecimal.ZERO);
        }

        public boolean over() {
            return total().compareTo(cap()) > 0;
        }
    }
}
