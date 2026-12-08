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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class TranslationTest {

    private static final LocalDate D1 = LocalDate.of(2026, 11, 1);
    private static final LocalDate D3 = LocalDate.of(2026, 11, 3);
    private static final List<FxStore.AccountingRate> ZAR = List.of(rate(D1, "0.054"), rate(D3, "0.055"));

    private static FxStore.AccountingRate rate(final LocalDate date, final String value) {
        return new FxStore.AccountingRate(null, "ZAR", date, new BigDecimal(value), null, null);
    }

    private static FxStore.DailyNet net(final String currency, final LocalDate date, final String amount) {
        return new FxStore.DailyNet(1L, 10L, currency, date, new BigDecimal(amount));
    }

    private static void same(final String expected, final BigDecimal actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(actual), () -> "wanted " + expected + ", got " + actual);
    }

    @Test
    void theRateInForce_isTheLatestFromOnOrBeforeTheDate_andBeforeTheFirstItIsTheFirst() {
        same("0.054", Translation.rateOn(ZAR, D1.minusDays(10)));
        same("0.054", Translation.rateOn(ZAR, D1));
        same("0.054", Translation.rateOn(ZAR, D1.plusDays(1)));
        same("0.055", Translation.rateOn(ZAR, D3));
        same("0.055", Translation.rateOn(ZAR, D3.plusDays(30)));
    }

    @Test
    void eachDayIsTranslatedAtItsOwnRate() {
        final Map<Translation.Key, Translation.Historical> h = Translation
                .historical(List.of(net("ZAR", D1, "1000"), net("ZAR", D3, "-200")), c -> ZAR, 2);
        final Translation.Historical one = h.get(new Translation.Key(1L, 10L, "ZAR"));
        same("800", one.foreign());
        same("43.00", one.base()); // 1000 x 0.054 - 200 x 0.055
        assertFalse(one.atFirstRate());
    }

    @Test
    void entriesBeforeTheFirstRate_takeIt_andSaySo() {
        final Translation.Historical one = Translation.historical(List.of(net("ZAR", D1.minusDays(5), "100")), c -> ZAR, 2)
                .get(new Translation.Key(1L, 10L, "ZAR"));
        same("5.40", one.base());
        assertTrue(one.atFirstRate());
    }

    @Test
    void aCurrencyWithNoRate_isNotTranslated() {
        final Translation.Historical one = Translation.historical(List.of(net("EUR", D1, "100")), c -> List.of(), 2)
                .get(new Translation.Key(1L, 10L, "EUR"));
        same("100", one.foreign());
        assertNull(one.base());
    }
}
