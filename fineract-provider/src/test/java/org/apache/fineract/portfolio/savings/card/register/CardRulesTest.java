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
package org.apache.fineract.portfolio.savings.card.register;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.time.YearMonth;
import org.junit.jupiter.api.Test;

class CardRulesTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 10);

    @Test
    void aFullCardNumberIsNeverAccepted() {
        assertThat(CardRules.maskedPanProblem("4111111111111111")).contains("never the full card number");
        assertThat(CardRules.maskedPanProblem("4111 1111 1111 1111")).contains("never the full card number");
        assertThat(CardRules.maskedPanProblem("411111******1111")).isNull();
        assertThat(CardRules.maskedPanProblem("4111-11XX-XXXX-1111")).isNull();
        assertThat(CardRules.maskedPanProblem("************1111")).isNull();
        assertThat(CardRules.maskedPanProblem(null)).isNull();
    }

    @Test
    void aMaskedNumberShowsAtMostSixAndFourDigits() {
        assertThat(CardRules.maskedPanProblem("4111111******111")).isNotNull(); // seven leading digits
        assertThat(CardRules.maskedPanProblem("411111*****11111")).isNotNull(); // five trailing digits
        assertThat(CardRules.maskedPanProblem("411111***1111")).isNotNull(); // too short
        assertThat(CardRules.maskedPanProblem("4111*11*1111*111")).isNotNull(); // digits inside the mask
        assertThat(CardRules.normalisedPan("4111-11XX-XXXX-1111")).isEqualTo("411111******1111");
    }

    @Test
    void aCardIsValidToTheEndOfItsExpiryMonth() {
        assertThat(CardRules.expired(YearMonth.of(2026, 12), TODAY)).isFalse();
        assertThat(CardRules.expired(YearMonth.of(2026, 11), TODAY)).isTrue();
        assertThat(CardRules.effectiveStatus("ACTIVE", YearMonth.of(2026, 11), TODAY)).isEqualTo("EXPIRED");
        assertThat(CardRules.effectiveStatus("BLOCKED", YearMonth.of(2026, 11), TODAY)).isEqualTo("BLOCKED");
        assertThat(CardRules.expiry("2029-02")).isEqualTo(YearMonth.of(2029, 2));
        assertThat(CardRules.expiry("02/29")).isNull();
    }

    @Test
    void statusChanges() {
        assertThat(CardRules.transitionProblem("block", "ACTIVE", false)).isNull();
        assertThat(CardRules.transitionProblem("block", "BLOCKED", false)).isNotNull();
        assertThat(CardRules.transitionProblem("unblock", "BLOCKED", false)).isNull();
        assertThat(CardRules.transitionProblem("unblock", "LOST", false)).contains("cannot be unblocked");
        assertThat(CardRules.transitionProblem("reportlost", "BLOCKED", false)).isNull();
        assertThat(CardRules.transitionProblem("reportlost", "STOLEN", false)).isNotNull();
        assertThat(CardRules.transitionProblem("replace", "LOST", false)).isNull();
        assertThat(CardRules.transitionProblem("replace", "LOST", true)).contains("replaced already");
        assertThat(CardRules.transitionProblem("replace", "CLOSED", false)).isNotNull();
        assertThat(CardRules.transitionProblem("close", "ACTIVE", false)).isNull();
        assertThat(CardRules.transitionProblem("close", "REPLACED", false)).isNotNull();
    }

    @Test
    void anAuthorizationOnACardTheRegisterKnows() {
        final YearMonth valid = YearMonth.of(2028, 6);
        assertThat(CardRules.decline(null, null, null, 5L, TODAY)).isNull(); // unknown card: decided on the account as
                                                                             // before
        assertThat(CardRules.decline("ACTIVE", 5L, valid, 5L, TODAY)).isNull();
        assertThat(CardRules.decline("ACTIVE", 6L, valid, 5L, TODAY)).isEqualTo("CARD_NOT_ON_ACCOUNT");
        assertThat(CardRules.decline("LOST", 5L, valid, 5L, TODAY)).isEqualTo("CARD_LOST");
        assertThat(CardRules.decline("BLOCKED", 5L, valid, 5L, TODAY)).isEqualTo("CARD_BLOCKED");
        assertThat(CardRules.decline("ACTIVE", 5L, YearMonth.of(2026, 10), 5L, TODAY)).isEqualTo("CARD_EXPIRED");
    }
}
