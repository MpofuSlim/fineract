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

import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

class CardFundsTest {

    private static BigDecimal d(final String value) {
        return new BigDecimal(value);
    }

    @Test
    void availableIsWhatCanBeWithdrawnPlusOverdraftRoom() {
        assertEquals(0, d("70").compareTo(CardFunds.available(d("70"), false, d("500"))));
        assertEquals(0, d("570").compareTo(CardFunds.available(d("70"), true, d("500"))));
        assertEquals(0, d("70").compareTo(CardFunds.available(d("70"), true, null)));
        // already below: an overdraft limit still leaves what is left of it
        assertEquals(0, d("380").compareTo(CardFunds.available(d("-120"), true, d("500"))));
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
