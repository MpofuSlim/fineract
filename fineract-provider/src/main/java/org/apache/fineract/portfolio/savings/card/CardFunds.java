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

import java.math.BigDecimal;
import java.util.regex.Pattern;
import org.apache.fineract.portfolio.savings.domain.SavingsAccount;

/**
 * The money arithmetic and the card-data rules of card authorizations, kept apart so they can be tested on their own.
 */
public final class CardFunds {

    private static final Pattern CARD_NUMBER = Pattern.compile("\\d{12,19}");

    private CardFunds() {}

    /**
     * What a card may still spend: what the account can pay out. That is the account's withdrawable balance, which
     * already counts its overdraft limit (the core lowers the account's floor by it) and its minimum required balance,
     * and takes off every amount on hold, other card authorizations included. Never add the overdraft limit to it
     * again: it was once, and cards were approved up to twice the limit.
     */
    public static BigDecimal available(final SavingsAccount savings) {
        return savings.getWithdrawableBalance();
    }

    /**
     * How far a balance is below what the account may go to: below zero, or below its overdraft limit when it may be
     * overdrawn. Zero when it is within.
     */
    public static BigDecimal technicalOverdraft(final BigDecimal balance, final boolean allowOverdraft, final BigDecimal overdraftLimit) {
        final BigDecimal floor = allowOverdraft && overdraftLimit != null ? overdraftLimit.negate() : BigDecimal.ZERO;
        final BigDecimal over = floor.subtract(balance);
        return over.signum() > 0 ? over : BigDecimal.ZERO;
    }

    /**
     * Whether a card reference looks like a whole card number once spaces and dashes are taken out. A card number is
     * never stored: a processor sends its token or the last four digits.
     */
    public static boolean looksLikeCardNumber(final String cardRef) {
        return cardRef != null && CARD_NUMBER.matcher(cardRef.replaceAll("[\\s-]", "")).matches();
    }
}
