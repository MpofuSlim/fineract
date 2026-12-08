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
package org.apache.fineract.portfolio.savings.domain;

import java.time.LocalDate;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.portfolio.savings.exception.SavingsAccountReactivationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * When an inactive or dormant savings account is reactivated, by its product's rules (BR comparison row 76).
 *
 * <ul>
 * <li>A product with no rules works as Fineract always has: the account's next deposit or withdrawal reactivates
 * it.</li>
 * <li>A product that asks for a number of transactions within a number of days reactivates the account on the deposit
 * or withdrawal that makes that many, counting itself.</li>
 * <li>A product that asks for approval never reactivates an account by a transaction: someone reactivates it with the
 * reactivate command, which also needs the number of transactions when the product sets one.</li>
 * </ul>
 * Until then the account takes deposits and withdrawals as before; they only leave it inactive or dormant.
 */
@Component
@RequiredArgsConstructor
public class SavingsAccountReactivationRule {

    /** Deposits and withdrawals: the transactions the dormancy job reads as activity. */
    static final String COUNT_SQL = "select count(*) from m_savings_account_transaction where savings_account_id = ? "
            + "and transaction_type_enum in (1, 2) and is_reversed = false and is_reversal = false "
            + "and transaction_date between ? and ?";

    private final JdbcTemplate jdbcTemplate;

    /**
     * @return whether a deposit or withdrawal on this date leaves the account inactive or dormant
     */
    public boolean keepsDormant(final SavingsAccount account, final LocalDate transactionDate) {
        if (!account.isInactiveOrDormant()) {
            return false;
        }
        final SavingsProduct product = account.savingsProduct();
        if (product.isReactivationRequiresApproval()) {
            return true;
        }
        final Integer needed = product.getReactivationMinTransactions();
        final Integer windowDays = product.getReactivationWindowDays();
        if (needed == null || windowDays == null) {
            return false;
        }
        // this transaction is not written yet: it counts as one
        return transactionsInWindow(account.getId(), transactionDate, windowDays) + 1 < needed;
    }

    /**
     * Refuses the reactivate command for an account that has not made the transactions its product asks for.
     */
    public void checkCanReactivate(final SavingsAccount account, final LocalDate today) {
        final SavingsProduct product = account.savingsProduct();
        final Integer needed = product.getReactivationMinTransactions();
        final Integer windowDays = product.getReactivationWindowDays();
        if (needed == null || windowDays == null) {
            return;
        }
        final int made = transactionsInWindow(account.getId(), today, windowDays);
        if (made < needed) {
            throw SavingsAccountReactivationException.notEnoughTransactions(account.getId(), made, needed, windowDays);
        }
    }

    /**
     * @return the deposits and withdrawals not reversed in the window of that many days ending on the date, both days
     *         counted
     */
    int transactionsInWindow(final Long accountId, final LocalDate upTo, final int windowDays) {
        final Integer count = this.jdbcTemplate.queryForObject(COUNT_SQL, Integer.class, accountId, upTo.minusDays(windowDays - 1L),
                upTo);
        return count == null ? 0 : count;
    }
}
