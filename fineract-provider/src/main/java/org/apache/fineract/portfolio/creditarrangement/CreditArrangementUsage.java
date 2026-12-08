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
package org.apache.fineract.portfolio.creditarrangement;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/**
 * How much of a credit arrangement its linked accounts use.
 *
 * <p>
 * A REVOLVING arrangement is used by what is owed and committed now: an approved loan's approved principal, an active
 * loan's principal outstanding (plus, for a loan disbursed in tranches, what is approved and not yet disbursed), a
 * savings account's overdraft limit or its overdrawn balance if larger. What is repaid can be drawn again. A FIXED
 * arrangement is used by everything ever lent under it: a loan's disbursed principal stays used after it is repaid or
 * closed.
 */
public final class CreditArrangementUsage {

    public static final String REVOLVING = "REVOLVING";
    public static final String FIXED = "FIXED";

    private CreditArrangementUsage() {}

    /**
     * What one account uses and why.
     *
     * @param basis
     *            NOT_APPROVED, APPROVED, OUTSTANDING, DISBURSED, CLOSED, OVERDRAFT_LIMIT or OVERDRAWN
     */
    public record Contribution(Long linkId, Long loanId, Long savingsId, String accountNo, int status, BigDecimal amount, String basis) {
    }

    public record Usage(BigDecimal used, List<Contribution> contributions) {
    }

    public static Usage of(final String exposureType, final List<CreditArrangementStore.LinkedAccount> accounts) {
        final List<Contribution> contributions = new ArrayList<>();
        BigDecimal used = BigDecimal.ZERO;
        for (final CreditArrangementStore.LinkedAccount account : accounts) {
            final Contribution c = account.loanId() != null ? loan(exposureType, account) : savings(account);
            contributions.add(c);
            used = used.add(c.amount());
        }
        return new Usage(used, contributions);
    }

    static Contribution loan(final String exposureType, final CreditArrangementStore.LinkedAccount a) {
        final BigDecimal approved = zero(a.approvedPrincipal());
        final BigDecimal disbursed = zero(a.disbursedPrincipal());
        final BigDecimal outstanding = zero(a.outstandingPrincipal());
        final BigDecimal undrawn = a.multiTranche() ? approved.subtract(disbursed).max(BigDecimal.ZERO) : BigDecimal.ZERO;
        final int s = a.status();
        if (s == 200) {
            return contribution(a, approved, "APPROVED");
        }
        if (s == 300) {
            return FIXED.equals(exposureType) ? contribution(a, disbursed.add(undrawn), "DISBURSED")
                    : contribution(a, outstanding.add(undrawn), "OUTSTANDING");
        }
        if (s >= 600) {
            return FIXED.equals(exposureType) ? contribution(a, disbursed, "DISBURSED") : contribution(a, BigDecimal.ZERO, "CLOSED");
        }
        // submitted, withdrawn or rejected: nothing lent, nothing committed
        return contribution(a, BigDecimal.ZERO, "NOT_APPROVED");
    }

    static Contribution savings(final CreditArrangementStore.LinkedAccount a) {
        final BigDecimal limit = a.status() == 300 && a.allowOverdraft() ? zero(a.overdraftLimit()) : BigDecimal.ZERO;
        final BigDecimal overdrawn = zero(a.balance()).negate().max(BigDecimal.ZERO);
        return overdrawn.compareTo(limit) > 0 ? contribution(a, overdrawn, "OVERDRAWN") : contribution(a, limit, "OVERDRAFT_LIMIT");
    }

    /**
     * Whether an account draws on the arrangement now: an approved or active loan, an overdraft limit or overdrawn
     * balance.
     */
    static boolean drawing(final CreditArrangementStore.LinkedAccount a) {
        if (a.loanId() != null) {
            return a.status() == 200 || a.status() == 300;
        }
        return savings(a).amount().signum() > 0;
    }

    /** Whether unlinking an account would hide what it used: one drawing now, or under FIXED, a loan ever disbursed. */
    static boolean unlinkable(final String exposureType, final CreditArrangementStore.LinkedAccount a) {
        return !drawing(a) && !(a.loanId() != null && FIXED.equals(exposureType) && zero(a.disbursedPrincipal()).signum() > 0);
    }

    private static Contribution contribution(final CreditArrangementStore.LinkedAccount a, final BigDecimal amount, final String basis) {
        return new Contribution(a.linkId(), a.loanId(), a.savingsId(), a.accountNo(), a.status(), amount, basis);
    }

    private static BigDecimal zero(final BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }
}
