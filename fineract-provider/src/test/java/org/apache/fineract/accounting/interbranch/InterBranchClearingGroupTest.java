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
package org.apache.fineract.accounting.interbranch;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.apache.fineract.accounting.interbranch.InterBranchClearingService.PendingGroup;
import org.apache.fineract.accounting.interbranch.InterBranchClearingStore.PendingItem;
import org.junit.jupiter.api.Test;

class InterBranchClearingGroupTest {

    private static PendingItem item(final long id, final long cashOffice, final long accountOffice, final String currency, final long gl,
            final String amount) {
        return new PendingItem("SAVINGS", id, 1, LocalDate.of(2026, 12, 9), "0001", currency, cashOffice, "Office " + cashOffice,
                accountOffice, "Office " + accountOffice, gl, "G" + gl, "Cash " + gl, new BigDecimal(amount));
    }

    @Test
    void postingsAreGroupedByOfficesCurrencyAndCashAccountAndNetted() {
        final List<PendingGroup> groups = InterBranchClearingService
                .group(List.of(item(1, 2, 3, "USD", 10, "100"), item(2, 2, 3, "USD", 10, "-30"), item(3, 3, 2, "USD", 10, "50"),
                        item(4, 2, 3, "ZWG", 10, "7"), item(5, 2, 3, "USD", 11, "5"), item(6, 2, 3, "USD", 10, "0.25")));
        assertEquals(4, groups.size());
        assertEquals(new BigDecimal("70.25"), groups.get(0).amount());
        assertEquals(List.of(1L, 2L, 6L), groups.get(0).items().stream().map(PendingItem::sourceId).toList());
        assertEquals(3L, groups.get(1).cashOfficeId());
        assertEquals(new BigDecimal("50"), groups.get(1).amount());
        assertEquals("ZWG", groups.get(2).currencyCode());
        assertEquals(11L, groups.get(3).glAccountId());
    }

    @Test
    void aPostingAndItsUndoingCancelOut() {
        final List<PendingGroup> groups = InterBranchClearingService
                .group(List.of(item(1, 2, 3, "USD", 10, "100"), item(1, 2, 3, "USD", 10, "-100")));
        assertEquals(0, groups.get(0).amount().signum());
        assertEquals(2, groups.get(0).items().size());
    }
}
