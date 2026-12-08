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
package org.apache.fineract.accounting.fx;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;

class FxQuoteTest {

    // 1 USD = 18.20 (buy) / 18.50 (mid) / 18.80 (sell) ZAR
    private static final FxStore.ExchangeRate USD_ZAR = new FxStore.ExchangeRate(7L, "USD", "ZAR", LocalDateTime.of(2026, 12, 1, 8, 0),
            new BigDecimal("18.20"), new BigDecimal("18.80"), new BigDecimal("18.50"), null, null, null);

    private static void same(final String expected, final BigDecimal actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(actual), () -> "wanted " + expected + ", got " + actual);
    }

    @Test
    void payingTheBaseCurrency_theBankBuysItAtTheBuyRate() {
        final FxQuote q = FxQuote.forAmountPaid(true, USD_ZAR, new BigDecimal("100"), 2);
        assertEquals(FxQuote.BUY, q.side());
        same("18.20", q.rate());
        same("1820.00", q.toAmount());
        same("1850.00", q.midToAmount());
        same("30.00", q.spread());
    }

    @Test
    void payingTheQuoteCurrency_theBankSellsTheBaseAtTheSellRate_andRoundsDown() {
        final FxQuote q = FxQuote.forAmountPaid(false, USD_ZAR, new BigDecimal("925"), 2);
        assertEquals(FxQuote.SELL, q.side());
        same("18.80", q.rate());
        same("49.20", q.toAmount()); // 49.2021...
        same("50.00", q.midToAmount());
        same("0.80", q.spread());
    }

    @Test
    void aFixedAmountReceived_isPaidForRoundedUp_andStillBuysIt() {
        final FxQuote q = FxQuote.forAmountReceived(true, USD_ZAR, new BigDecimal("370"), 2, 2);
        same("20.33", q.fromAmount()); // 370 / 18.20 = 20.3296...
        same("370", q.toAmount());
        same("376.10", q.midToAmount()); // 20.33 x 18.50 = 376.105, half-even
        same("6.10", q.spread());
        final FxQuote paid = FxQuote.forAmountPaid(true, USD_ZAR, q.fromAmount(), 2);
        assertTrue(paid.toAmount().compareTo(new BigDecimal("370")) >= 0, "what is paid buys what was asked for");
    }

    @Test
    void roundingNeverFavoursTheCustomer() {
        for (int cents = 1; cents <= 500; cents++) {
            final BigDecimal paid = BigDecimal.valueOf(cents, 2);
            final FxQuote q = FxQuote.forAmountPaid(true, USD_ZAR, paid, 2);
            assertTrue(q.toAmount().compareTo(paid.multiply(new BigDecimal("18.20"))) <= 0, "never more than the buy rate gives");
            assertTrue(q.spread().signum() >= 0, "the spread is never negative");
        }
    }

    @Test
    void aCurrencyWithNoDecimals_receivesWholeUnits() {
        final FxQuote q = FxQuote.forAmountPaid(false, USD_ZAR, new BigDecimal("100"), 0);
        same("5", q.toAmount()); // 100 / 18.80 = 5.319...
    }
}
