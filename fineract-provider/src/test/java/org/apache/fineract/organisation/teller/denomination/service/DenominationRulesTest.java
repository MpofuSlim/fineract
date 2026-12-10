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
package org.apache.fineract.organisation.teller.denomination.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.apache.fineract.organisation.teller.denomination.service.DenominationRules.Qty;
import org.junit.jupiter.api.Test;

class DenominationRulesTest {

    private static final Map<Long, BigDecimal> VALUES = Map.of(1L, new BigDecimal("100"), 2L, new BigDecimal("20"), 3L,
            new BigDecimal("0.50"));

    @Test
    void totalIsValueTimesQuantity() {
        assertEquals(0, new BigDecimal("231.50")
                .compareTo(DenominationRules.total(List.of(new Qty(1L, 2), new Qty(2L, 1), new Qty(3L, 23)), VALUES)));
        assertEquals(0, BigDecimal.ZERO.compareTo(DenominationRules.total(List.of(), VALUES)));
    }

    @Test
    void anExchangeMovesQuantitiesBothWays() {
        final Map<Long, Integer> after = DenominationRules.apply(Map.of(1L, 3, 2L, 10), List.of(new Qty(1L, 1)), List.of(new Qty(2L, 5)));
        assertEquals(4, after.get(1L));
        assertEquals(5, after.get(2L));
        assertTrue(DenominationRules.shortOf(after).isEmpty());
    }

    @Test
    void payingOutWhatIsNotHeldIsShort() {
        final Map<Long, Integer> after = DenominationRules.apply(Map.of(2L, 4), List.of(new Qty(1L, 1)),
                List.of(new Qty(2L, 5), new Qty(3L, 1)));
        assertEquals(List.of(2L, 3L), DenominationRules.shortOf(after));
    }

    @Test
    void whatComesInCanGoOutInTheSameExchange() {
        final Map<Long, Integer> after = DenominationRules.apply(Map.of(), List.of(new Qty(2L, 5)), List.of(new Qty(2L, 5)));
        assertEquals(0, after.get(2L));
        assertTrue(DenominationRules.shortOf(after).isEmpty());
    }
}
