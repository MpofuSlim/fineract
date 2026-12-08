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

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.Optional;
import org.apache.fineract.portfolio.account.domain.StandingInstructionType;
import org.apache.fineract.portfolio.account.jobs.executestandinginstructions.StandingInstructionBalances.SavingsBalance;
import org.junit.jupiter.api.Test;

/**
 * What a sweep and a top-up move on a run, from the two accounts' balances.
 */
class StandingInstructionBalancesTest {

    @Test
    void aSweepMovesWhatIsAboveTheTarget() {
        assertThat(StandingInstructionBalances.sweepAmount(balance("1500", "1500"), new BigDecimal("1000"))).isEqualByComparingTo("500");
        // a target of nothing empties the account: the zero-balance account
        assertThat(StandingInstructionBalances.sweepAmount(balance("1500", "1500"), BigDecimal.ZERO)).isEqualByComparingTo("1500");
    }

    @Test
    void aSweepMovesNothingWhenTheAccountIsAtOrBelowTheTarget() {
        assertThat(StandingInstructionBalances.sweepAmount(balance("1000", "1000"), new BigDecimal("1000"))).isZero();
        assertThat(StandingInstructionBalances.sweepAmount(balance("800", "800"), new BigDecimal("1000"))).isZero();
        assertThat(StandingInstructionBalances.sweepAmount(balance("-50", "0"), BigDecimal.ZERO)).isZero();
    }

    @Test
    void aSweepNeverMovesMoreThanTheAccountCanRelease() {
        // 300 held, or a minimum balance of 300: only 1200 can be withdrawn, so a zero target leaves the 300
        assertThat(StandingInstructionBalances.sweepAmount(balance("1500", "1200"), BigDecimal.ZERO)).isEqualByComparingTo("1200");
        // a hold that fits inside what the target leaves behind does not limit the sweep
        assertThat(StandingInstructionBalances.sweepAmount(balance("1500", "1200"), new BigDecimal("1000"))).isEqualByComparingTo("500");
        // 1200 held: only 300 can be withdrawn, though 500 is above the target
        assertThat(StandingInstructionBalances.sweepAmount(balance("1500", "300"), new BigDecimal("1000"))).isEqualByComparingTo("300");
        // an overdraft makes more withdrawable than the balance, but a sweep only moves what is above the target
        assertThat(StandingInstructionBalances.sweepAmount(balance("1500", "2500"), new BigDecimal("1000"))).isEqualByComparingTo("500");
    }

    @Test
    void aTopUpMovesWhatTheReceivingAccountLacksAndNoMoreThanThePayerCanRelease() {
        assertThat(StandingInstructionBalances.topUpAmount(balance("5000", "5000"), balance("200", "200"), new BigDecimal("1000")))
                .isEqualByComparingTo("800");
        assertThat(StandingInstructionBalances.topUpAmount(balance("5000", "500"), balance("200", "200"), new BigDecimal("1000")))
                .isEqualByComparingTo("500");
        assertThat(StandingInstructionBalances.topUpAmount(balance("5000", "5000"), balance("1000", "1000"), new BigDecimal("1000")))
                .isZero();
        assertThat(StandingInstructionBalances.topUpAmount(balance("5000", "0"), balance("200", "200"), new BigDecimal("1000"))).isZero();
        // an overdrawn receiving account is brought up from below zero
        assertThat(StandingInstructionBalances.topUpAmount(balance("5000", "5000"), balance("-75", "0"), new BigDecimal("100")))
                .isEqualByComparingTo("175");
    }

    @Test
    void anAmountIsRoundedDownToTheCurrencysDecimalPlaces() {
        assertThat(StandingInstructionBalances.sweepAmount(balance("1500.559", "1500.559"), new BigDecimal("1000")))
                .isEqualByComparingTo("500.55");
        assertThat(StandingInstructionBalances.sweepAmount(new SavingsBalance(new BigDecimal("1500.9"), new BigDecimal("1500.9"), 0),
                new BigDecimal("1000"))).isEqualByComparingTo("500");
        // less than a cent above the target is nothing to move
        assertThat(StandingInstructionBalances.sweepAmount(balance("1000.004", "1000.004"), new BigDecimal("1000"))).isZero();
    }

    @Test
    void theJobAsksForTheAccountsItNeedsAndMovesNothingWhenOneCannotBeRead() {
        final StandingInstructionBalances balances = mock(StandingInstructionBalances.class);
        final ExecuteStandingInstructionsTasklet tasklet = new ExecuteStandingInstructionsTasklet(null, null, null, null, balances);
        when(balances.savingsBalance(12L)).thenReturn(Optional.of(balance("1500", "1500")));
        when(balances.savingsBalance(88L)).thenReturn(Optional.of(balance("200", "200")));

        assertThat(tasklet.balanceTargetAmount(StandingInstructionType.SWEEP, new BigDecimal("1000"), 12L, 88L))
                .isEqualByComparingTo("500");
        verify(balances, never()).savingsBalance(88L);
        assertThat(tasklet.balanceTargetAmount(StandingInstructionType.TOP_UP, new BigDecimal("1000"), 12L, 88L))
                .isEqualByComparingTo("800");
        // a sweep with no target recorded leaves nothing behind
        assertThat(tasklet.balanceTargetAmount(StandingInstructionType.SWEEP, null, 12L, 88L)).isEqualByComparingTo("1500");

        when(balances.savingsBalance(88L)).thenReturn(Optional.empty());
        assertThat(tasklet.balanceTargetAmount(StandingInstructionType.TOP_UP, new BigDecimal("1000"), 12L, 88L)).isZero();
        when(balances.savingsBalance(12L)).thenReturn(Optional.empty());
        assertThat(tasklet.balanceTargetAmount(StandingInstructionType.SWEEP, new BigDecimal("1000"), 12L, 88L)).isZero();
    }

    private static SavingsBalance balance(final String balance, final String withdrawable) {
        return new SavingsBalance(new BigDecimal(balance), new BigDecimal(withdrawable), 2);
    }
}
