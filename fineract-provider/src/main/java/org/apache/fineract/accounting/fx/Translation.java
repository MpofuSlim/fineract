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
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * Translating foreign-currency entries into the base currency at the accounting rate of the day they were booked (their
 * historical rate). An entry booked before its currency's first accounting rate takes that first rate: the earliest the
 * books know.
 */
public final class Translation {

    private static final MathContext MC = new MathContext(34);

    private Translation() {}

    /** An office's GL account in one currency. */
    public record Key(Long officeId, Long glAccountId, String currencyCode) {
    }

    /**
     * What a key's entries are worth in the base currency at their historical rates.
     *
     * @param foreign
     *            the net in the currency itself, debits positive
     * @param base
     *            its base equivalent, or null when the currency has no accounting rate at all
     * @param atFirstRate
     *            whether some of it was booked before the currency's first accounting rate
     */
    public record Historical(BigDecimal foreign, BigDecimal base, boolean atFirstRate) {
    }

    /** The rate in force on a date from a history ordered oldest first; before the first rate, the first. */
    static BigDecimal rateOn(final List<FxStore.AccountingRate> history, final LocalDate date) {
        int low = 0;
        int high = history.size() - 1;
        int found = -1;
        while (low <= high) {
            final int mid = (low + high) >>> 1;
            if (!history.get(mid).rateDate().isAfter(date)) {
                found = mid;
                low = mid + 1;
            } else {
                high = mid - 1;
            }
        }
        return history.get(Math.max(found, 0)).rate();
    }

    static Map<Key, Historical> historical(final List<FxStore.DailyNet> nets,
            final Function<String, List<FxStore.AccountingRate>> histories, final int baseDecimals) {
        final Map<String, List<FxStore.AccountingRate>> cache = new LinkedHashMap<>();
        final Map<Key, BigDecimal[]> sums = new LinkedHashMap<>();
        final Map<Key, Boolean> early = new LinkedHashMap<>();
        for (final FxStore.DailyNet net : nets) {
            final Key key = new Key(net.officeId(), net.glAccountId(), net.currencyCode());
            final List<FxStore.AccountingRate> history = cache.computeIfAbsent(net.currencyCode(), histories);
            final BigDecimal[] sum = sums.computeIfAbsent(key,
                    k -> new BigDecimal[] { BigDecimal.ZERO, history.isEmpty() ? null : BigDecimal.ZERO });
            sum[0] = sum[0].add(net.net());
            if (sum[1] != null) {
                sum[1] = sum[1].add(net.net().multiply(rateOn(history, net.entryDate()), MC));
                if (net.entryDate().isBefore(history.get(0).rateDate())) {
                    early.put(key, Boolean.TRUE);
                }
            }
        }
        final Map<Key, Historical> result = new LinkedHashMap<>();
        sums.forEach((key, sum) -> result.put(key, new Historical(sum[0],
                sum[1] == null ? null : sum[1].setScale(baseDecimals, RoundingMode.HALF_EVEN), early.getOrDefault(key, Boolean.FALSE))));
        return result;
    }
}
