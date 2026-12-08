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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import org.apache.fineract.portfolio.savings.exception.SavingsAccountReactivationException;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class SavingsAccountReactivationRuleTest {

    private static final LocalDate DAY = LocalDate.of(2026, 12, 8);

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final SavingsAccountReactivationRule rule = new SavingsAccountReactivationRule(jdbc);

    private SavingsAccount account(final boolean dormant, final Integer min, final Integer window, final boolean approval) {
        final SavingsProduct product = mock(SavingsProduct.class);
        when(product.getReactivationMinTransactions()).thenReturn(min);
        when(product.getReactivationWindowDays()).thenReturn(window);
        when(product.isReactivationRequiresApproval()).thenReturn(approval);
        final SavingsAccount account = mock(SavingsAccount.class);
        when(account.isInactiveOrDormant()).thenReturn(dormant);
        when(account.savingsProduct()).thenReturn(product);
        when(account.getId()).thenReturn(7L);
        return account;
    }

    private void madeInWindow(final int count) {
        when(jdbc.queryForObject(anyString(), eq(Integer.class), any(), any(), any())).thenReturn(count);
    }

    @Test
    void anActiveAccountIsNeverHeld() {
        assertFalse(rule.keepsDormant(account(false, 3, 30, true), DAY));
        verify(jdbc, never()).queryForObject(anyString(), eq(Integer.class), any(), any(), any());
    }

    @Test
    void withNoRulesTheNextTransactionReactivates() {
        assertFalse(rule.keepsDormant(account(true, null, null, false), DAY));
        verify(jdbc, never()).queryForObject(anyString(), eq(Integer.class), any(), any(), any());
    }

    @Test
    void approvalHoldsTheAccountWhateverItsTransactions() {
        assertTrue(rule.keepsDormant(account(true, null, null, true), DAY));
    }

    @Test
    void theTransactionThatMakesTheNumberReactivates_countingItself() {
        madeInWindow(1);
        assertTrue(rule.keepsDormant(account(true, 3, 30, false), DAY), "1 made + this one = 2 of 3");
        madeInWindow(2);
        assertFalse(rule.keepsDormant(account(true, 3, 30, false), DAY), "2 made + this one = 3 of 3");
    }

    @Test
    void theWindowEndsOnTheDayAndCountsBothEnds() {
        madeInWindow(0);
        rule.keepsDormant(account(true, 2, 30, false), DAY);
        verify(jdbc).queryForObject(SavingsAccountReactivationRule.COUNT_SQL, Integer.class, 7L, DAY.minusDays(29), DAY);
    }

    @Test
    void theCommandIsRefusedUntilTheTransactionsAreMade() {
        madeInWindow(1);
        final SavingsAccountReactivationException refused = assertThrows(SavingsAccountReactivationException.class,
                () -> rule.checkCanReactivate(account(true, 2, 30, true), DAY));
        assertEquals("error.msg.savingsaccount.reactivation.not.enough.transactions", refused.getGlobalisationMessageCode());
        madeInWindow(2);
        rule.checkCanReactivate(account(true, 2, 30, true), DAY);
    }

    @Test
    void theCommandNeedsNothingWhenTheProductAsksForNoTransactions() {
        rule.checkCanReactivate(account(true, null, null, true), DAY);
        verify(jdbc, never()).queryForObject(anyString(), eq(Integer.class), any(), any(), any());
    }
}
