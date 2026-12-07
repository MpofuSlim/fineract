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
package org.apache.fineract.portfolio.account.jobs.executestandinginstructions;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * What a sweep or a top-up moves on a run, worked out from the two savings accounts' balances as they stand.
 *
 * A sweep moves what the paying account holds above its target balance. A top-up moves what the receiving account
 * lacks below its target. Neither moves more than the paying account can release: its balance less what is held on
 * it, less its minimum balance when that is enforced, plus its overdraft when it has one, exactly as a withdrawal
 * would allow. Amounts are rounded down to the currency's decimal places, so a run never moves more than is there.
 */
@RequiredArgsConstructor
public class StandingInstructionBalances {

    private final JdbcTemplate jdbcTemplate;

    /** A savings account's balance, and what it can release by withdrawal. */
    public record SavingsBalance(BigDecimal balance, BigDecimal withdrawable, int currencyDigits) {
    }

    /**
     * @return the account's balance, or empty when there is no savings account by that id
     */
    public Optional<SavingsBalance> savingsBalance(final Long accountId) {
        return this.jdbcTemplate.query(
                "select sa.account_balance_derived, sa.on_hold_funds_derived, sa.total_savings_amount_on_hold, "
                        + "sa.enforce_min_required_balance, sa.min_required_balance, sa.allow_overdraft, sa.overdraft_limit, "
                        + "sa.currency_digits from m_savings_account sa where sa.id = ?",
                (rs, rowNum) -> {
                    final BigDecimal balance = zeroIfNull(rs.getBigDecimal("account_balance_derived"));
                    BigDecimal floor = BigDecimal.ZERO;
                    if (rs.getBoolean("enforce_min_required_balance")) {
                        floor = floor.add(zeroIfNull(rs.getBigDecimal("min_required_balance")));
                    }
                    if (rs.getBoolean("allow_overdraft")) {
                        floor = floor.subtract(zeroIfNull(rs.getBigDecimal("overdraft_limit")));
                    }
                    final BigDecimal withdrawable = balance.subtract(floor).subtract(zeroIfNull(rs.getBigDecimal("on_hold_funds_derived")))
                            .subtract(zeroIfNull(rs.getBigDecimal("total_savings_amount_on_hold")));
                    return new SavingsBalance(balance, withdrawable, rs.getInt("currency_digits"));
                }, accountId).stream().findFirst();
    }

    /**
     * @return what a sweep moves: the paying account's balance above the target, no more than it can release; zero
     *         when there is nothing to move
     */
    public static BigDecimal sweepAmount(final SavingsBalance from, final BigDecimal target) {
        return positiveOrZero(from.balance().subtract(target).min(from.withdrawable()), from.currencyDigits());
    }

    /**
     * @return what a top-up moves: what the receiving account lacks below the target, no more than the paying account
     *         can release; zero when there is nothing to move
     */
    public static BigDecimal topUpAmount(final SavingsBalance from, final SavingsBalance to, final BigDecimal target) {
        return positiveOrZero(target.subtract(to.balance()).min(from.withdrawable()), from.currencyDigits());
    }

    private static BigDecimal positiveOrZero(final BigDecimal amount, final int currencyDigits) {
        final BigDecimal rounded = amount.setScale(Math.max(currencyDigits, 0), RoundingMode.DOWN);
        return rounded.signum() > 0 ? rounded : BigDecimal.ZERO;
    }

    private static BigDecimal zeroIfNull(final BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }
}
