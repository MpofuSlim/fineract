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

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;

/**
 * What a conversion pays at a rate. A rate is quoted base to quote (1 base = rate quote). Converting base into quote,
 * the bank BUYS the base currency at its buy rate; converting quote into base, the bank SELLS the base currency at its
 * sell rate. What the customer receives is rounded down to the currency's decimals, and what they pay for a fixed
 * amount received is rounded up: the rounding never costs the bank. The spread is what the customer receives less than
 * at the mid rate, in the currency received.
 *
 * @param side
 *            BUY or SELL: what the bank does with the base currency
 */
public record FxQuote(String side, BigDecimal rate, BigDecimal midRate, BigDecimal fromAmount, BigDecimal toAmount, BigDecimal midToAmount,
        BigDecimal spread) {

    public static final String BUY = "BUY";
    public static final String SELL = "SELL";
    private static final MathContext MC = new MathContext(34);

    /**
     * Converts a fixed amount paid.
     *
     * @param fromIsBase
     *            whether the currency paid is the pair's base currency
     */
    public static FxQuote forAmountPaid(final boolean fromIsBase, final FxStore.ExchangeRate pair, final BigDecimal fromAmount,
            final int toDecimals) {
        final String side = fromIsBase ? BUY : SELL;
        final BigDecimal rate = fromIsBase ? pair.buyRate() : pair.sellRate();
        final BigDecimal exact = fromIsBase ? fromAmount.multiply(rate, MC) : fromAmount.divide(rate, MC);
        final BigDecimal mid = fromIsBase ? fromAmount.multiply(pair.midRate(), MC) : fromAmount.divide(pair.midRate(), MC);
        final BigDecimal to = exact.setScale(toDecimals, RoundingMode.DOWN);
        final BigDecimal midTo = mid.setScale(toDecimals, RoundingMode.HALF_EVEN);
        return new FxQuote(side, rate, pair.midRate(), fromAmount, to, midTo, midTo.subtract(to).max(BigDecimal.ZERO));
    }

    /** Converts for a fixed amount received: what must be paid for it, rounded up. */
    public static FxQuote forAmountReceived(final boolean fromIsBase, final FxStore.ExchangeRate pair, final BigDecimal toAmount,
            final int fromDecimals, final int toDecimals) {
        final BigDecimal rate = fromIsBase ? pair.buyRate() : pair.sellRate();
        final BigDecimal exactFrom = fromIsBase ? toAmount.divide(rate, MC) : toAmount.multiply(rate, MC);
        final BigDecimal from = exactFrom.setScale(fromDecimals, RoundingMode.UP);
        final FxQuote paid = forAmountPaid(fromIsBase, pair, from, toDecimals);
        // what the amount paid buys can exceed the amount asked for by the rounding: the customer receives what they
        // asked
        return new FxQuote(paid.side(), paid.rate(), paid.midRate(), from, toAmount, paid.midToAmount(),
                paid.midToAmount().subtract(toAmount).max(BigDecimal.ZERO));
    }
}
