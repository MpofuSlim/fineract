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
package org.apache.fineract.portfolio.account.checkdigit;

import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.configuration.data.GlobalConfigurationPropertyData;
import org.apache.fineract.infrastructure.configuration.service.ConfigurationReadPlatformService;
import org.springframework.stereotype.Component;

/**
 * The check digit on account numbers.
 *
 * Account numbers were an id padded with zeros, so every slip of the finger named somebody else's account: 000000123
 * typed as 000000132 is a real account. With the setting {@value #CONFIGURATION_NAME} on, every number generated from
 * then on ends in one more digit computed from the rest, and a number with one digit wrong, or two neighbouring digits
 * swapped, is no account at all.
 *
 * The algorithm is Luhn's (ISO/IEC 7812-1), the one on every bank card, because a console, a phone app and a partner
 * can each check a number with a few lines or an existing library before sending it. It catches every single wrong
 * digit and every swap of two neighbours except 09 with 90.
 *
 * A number can carry a prefix (an office name, a product short name). Letters count as on an IBAN: A is 10, B is 11,
 * up to Z as 35, whatever their case, each written as its two digits. Any other character (a space, a dash) is left
 * out of the sum. A number that is all digits is therefore checked by plain Luhn.
 *
 * Numbers issued before the setting was switched on keep the number they have; an account number is printed on
 * statements and known to its customer, and is never changed. They are one character shorter than a new number of the
 * same format, so an old and a new number can never be the same.
 */
@Component
@RequiredArgsConstructor
public class AccountNumberCheckDigit {

    public static final String CONFIGURATION_NAME = "account-number-check-digit";

    /** The width of every account_no column. */
    static final int ACCOUNT_NUMBER_MAX_LENGTH = 20;

    private final ConfigurationReadPlatformService configurationReadPlatformService;

    public boolean isEnabled() {
        final GlobalConfigurationPropertyData setting = this.configurationReadPlatformService
                .retrieveGlobalConfiguration(CONFIGURATION_NAME);
        return setting != null && setting.isEnabled();
    }

    /**
     * @param accountNumber
     *            a number as the generator built it, prefix included
     * @return the number with its check digit when the setting is on, the number unchanged when it is off
     * @throws AccountNumberCheckDigitDoesNotFitException
     *             when the setting is on and the number already fills the column: issuing it without a check digit
     *             would leave a number nobody can check, with nothing to say so
     */
    public String appendIfEnabled(final String accountNumber) {
        if (accountNumber == null || !isEnabled()) {
            return accountNumber;
        }
        if (accountNumber.length() >= ACCOUNT_NUMBER_MAX_LENGTH) {
            throw new AccountNumberCheckDigitDoesNotFitException(accountNumber.length(), ACCOUNT_NUMBER_MAX_LENGTH);
        }
        return accountNumber + compute(accountNumber);
    }

    /**
     * @param body
     *            an account number without its check digit
     * @return the check digit that completes it
     */
    public static char compute(final String body) {
        final int remainder = luhnSum(body, true) % 10;
        return (char) ('0' + (10 - remainder) % 10);
    }

    /**
     * @param accountNumber
     *            a number as typed, check digit last
     * @return whether its last character is the check digit of the rest. False for a number too short to have one, or
     *         whose last character is not a digit
     */
    public static boolean isValid(final String accountNumber) {
        if (accountNumber == null) {
            return false;
        }
        final String trimmed = accountNumber.trim();
        if (trimmed.length() < 2 || !isAsciiDigit(trimmed.charAt(trimmed.length() - 1))) {
            return false;
        }
        return luhnSum(trimmed, false) % 10 == 0;
    }

    /**
     * Luhn's sum over the digits of the text, letters expanded to two digits each. Walking from the right, every
     * second digit is doubled (and 9 taken off a result above 9).
     *
     * @param doubleFirst
     *            whether the rightmost digit is one of the doubled ones: true when the check digit is still to come
     *            and will sit to its right, false when the text already ends in it
     */
    private static int luhnSum(final String text, final boolean doubleFirst) {
        int sum = 0;
        boolean doubled = doubleFirst;
        for (int i = text.length() - 1; i >= 0; i--) {
            final int value = valueOf(text.charAt(i));
            if (value < 0) {
                continue;
            }
            if (value >= 10) {
                // two digits, taken right to left like any others
                sum += luhnDigit(value % 10, doubled);
                doubled = !doubled;
                sum += luhnDigit(value / 10, doubled);
            } else {
                sum += luhnDigit(value, doubled);
            }
            doubled = !doubled;
        }
        return sum;
    }

    private static int luhnDigit(final int digit, final boolean doubled) {
        if (!doubled) {
            return digit;
        }
        final int twice = digit * 2;
        return twice > 9 ? twice - 9 : twice;
    }

    /** 0 to 9 for a digit, 10 to 35 for a letter of the basic alphabet, -1 for anything else. */
    private static int valueOf(final char c) {
        if (isAsciiDigit(c)) {
            return c - '0';
        }
        if (c >= 'A' && c <= 'Z') {
            return c - 'A' + 10;
        }
        if (c >= 'a' && c <= 'z') {
            return c - 'a' + 10;
        }
        return -1;
    }

    private static boolean isAsciiDigit(final char c) {
        return c >= '0' && c <= '9';
    }
}
