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
package org.apache.fineract.portfolio.printout;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.math.BigDecimal;
import java.time.LocalDate;
import org.apache.fineract.portfolio.printout.service.PrintFormat;
import org.junit.jupiter.api.Test;

class PrintFormatTest {

    @Test
    void amountsHaveGroupingAndTwoDecimals() {
        assertEquals("1,250.50", PrintFormat.money(new BigDecimal("1250.5")));
        assertEquals("0.07", PrintFormat.money(new BigDecimal("0.0666")));
        assertEquals("-20.00", PrintFormat.money(new BigDecimal("-20")));
        assertEquals("", PrintFormat.money(null));
    }

    @Test
    void amountsInWordsReadAsOnACheque() {
        assertEquals("One thousand two hundred fifty and 50/100", PrintFormat.words(new BigDecimal("1250.50")));
        assertEquals("Zero and 07/100", PrintFormat.words(new BigDecimal("0.07")));
        assertEquals("Twenty-one and 00/100", PrintFormat.words(new BigDecimal("21")));
        assertEquals("One hundred one and 00/100", PrintFormat.words(new BigDecimal("101")));
        assertEquals("One million and 00/100", PrintFormat.words(new BigDecimal("1000000")));
        assertEquals("Twelve million three hundred forty-five thousand six hundred seventy-eight and 90/100",
                PrintFormat.words(new BigDecimal("12345678.90")));
        assertEquals("Nineteen and 99/100", PrintFormat.words(new BigDecimal("19.994")));
    }

    @Test
    void datesAreWrittenOut() {
        assertEquals("09 December 2026", PrintFormat.date(LocalDate.of(2026, 12, 9)));
        assertEquals("", PrintFormat.date(null));
    }
}
