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
package org.apache.fineract.portfolio.savings.card;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import org.apache.fineract.organisation.monetary.domain.MonetaryCurrency;
import org.apache.fineract.organisation.monetary.domain.Money;
import org.apache.fineract.organisation.monetary.domain.MoneyHelper;
import org.apache.fineract.portfolio.savings.domain.SavingsAccount;
import org.apache.fineract.portfolio.savings.domain.SavingsAccountSummary;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

class CardFundsTest {

    private static BigDecimal d(final String value) {
        return new BigDecimal(value);
    }

    /**
     * A savings account whose withdrawable balance is worked out by the core's own code, so the test fails if the card
     * check ever adds the overdraft limit on top of it again.
     */
    private static SavingsAccount account(final String balance, final boolean allowOverdraft, final String overdraftLimit,
            final String minRequired, final String onHold) {
        final MonetaryCurrency usd = new MonetaryCurrency("USD", 2, null);
        final SavingsAccountSummary summary = mock(SavingsAccountSummary.class);
        final Money money = Money.of(usd, d(balance));
        when(summary.getAccountBalance(usd)).thenReturn(money);
        final SavingsAccount savings = mock(SavingsAccount.class, Mockito.CALLS_REAL_METHODS);
        ReflectionTestUtils.setField(savings, "currency", usd);
        ReflectionTestUtils.setField(savings, "summary", summary);
        ReflectionTestUtils.setField(savings, "allowOverdraft", allowOverdraft);
        ReflectionTestUtils.setField(savings, "overdraftLimit", overdraftLimit == null ? null : d(overdraftLimit));
        ReflectionTestUtils.setField(savings, "enforceMinRequiredBalance", minRequired != null);
        ReflectionTestUtils.setField(savings, "minRequiredBalance", minRequired == null ? null : d(minRequired));
        ReflectionTestUtils.setField(savings, "onHoldFunds", onHold == null ? null : d(onHold));
        return savings;
    }

    @Test
    void availableIsWhatTheAccountCanPayOutCountingTheOverdraftOnce() {
        try (MockedStatic<MoneyHelper> money = Mockito.mockStatic(MoneyHelper.class)) {
            money.when(MoneyHelper::getMathContext).thenReturn(new MathContext(12, RoundingMode.HALF_EVEN));
            money.when(MoneyHelper::getRoundingMode).thenReturn(RoundingMode.HALF_EVEN);
            assertEquals(0, d("70").compareTo(CardFunds.available(account("70", false, "500", null, null))));
            // balance 70 with a 500 overdraft: 570 can be paid out, not 1070
            assertEquals(0, d("570").compareTo(CardFunds.available(account("70", true, "500", null, null))));
            // already overdrawn by 120: what is left of the limit
            assertEquals(0, d("380").compareTo(CardFunds.available(account("-120", true, "500", null, null))));
            // amounts on hold (other card authorizations among them) and a minimum balance come off
            assertEquals(0, d("520").compareTo(CardFunds.available(account("70", true, "500", "10", "40"))));
        }
    }

    @Test
    void technicalOverdraftIsHowFarPastTheFloor() {
        assertEquals(0, BigDecimal.ZERO.compareTo(CardFunds.technicalOverdraft(d("10"), false, null)));
        assertEquals(0, BigDecimal.ZERO.compareTo(CardFunds.technicalOverdraft(d("0"), false, null)));
        assertEquals(0, d("25").compareTo(CardFunds.technicalOverdraft(d("-25"), false, null)));
        // within an overdraft limit is no technical overdraft
        assertEquals(0, BigDecimal.ZERO.compareTo(CardFunds.technicalOverdraft(d("-400"), true, d("500"))));
        assertEquals(0, d("30").compareTo(CardFunds.technicalOverdraft(d("-530"), true, d("500"))));
        // an account that may be overdrawn but has no limit set may not go below zero
        assertEquals(0, d("5").compareTo(CardFunds.technicalOverdraft(d("-5"), true, null)));
    }

    @Test
    void aWholeCardNumberIsRefusedAsACardReference() {
        assertTrue(CardFunds.looksLikeCardNumber("4111111111111111"));
        assertTrue(CardFunds.looksLikeCardNumber("4111 1111 1111 1111"));
        assertTrue(CardFunds.looksLikeCardNumber("4111-1111-1111-1111"));
        assertFalse(CardFunds.looksLikeCardNumber("1111"));
        assertFalse(CardFunds.looksLikeCardNumber("tok_9f8a7b6c"));
        assertFalse(CardFunds.looksLikeCardNumber("**** **** **** 1111"));
        assertFalse(CardFunds.looksLikeCardNumber(null));
    }
}
