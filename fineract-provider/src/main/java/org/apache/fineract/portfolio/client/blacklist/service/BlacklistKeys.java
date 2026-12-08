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
package org.apache.fineract.portfolio.client.blacklist.service;

import java.util.Locale;

/**
 * How a document number and a mobile number are compared. The same rule is applied to a blacklist entry when it is
 * stored and to a client's details when they are checked, so spelling differences do not hide a match.
 */
public final class BlacklistKeys {

    /** The digits a mobile number is compared on: its national significant number in ZW and KE. */
    static final int MOBILE_DIGITS = 9;
    /** Fewer digits than this is not a mobile number; it never matches. */
    static final int MOBILE_MIN_DIGITS = 7;

    private BlacklistKeys() {}

    /** In capitals, without spaces, dashes, slashes or dots: "63-123456 x 18" and "63123456X18" are one document. */
    public static String documentKey(final String documentNumber) {
        if (documentNumber == null) {
            return null;
        }
        final String key = documentNumber.toUpperCase(Locale.ROOT).replaceAll("[\\s\\-/.]", "");
        return key.isEmpty() ? null : key;
    }

    /**
     * The last nine digits: "+263 77 123 4567", "0771234567" and "263771234567" are one number. Null when there are
     * fewer than seven digits.
     */
    public static String mobileKey(final String mobileNo) {
        if (mobileNo == null) {
            return null;
        }
        final String digits = mobileNo.replaceAll("\\D", "");
        if (digits.length() < MOBILE_MIN_DIGITS) {
            return null;
        }
        return digits.length() > MOBILE_DIGITS ? digits.substring(digits.length() - MOBILE_DIGITS) : digits;
    }
}
