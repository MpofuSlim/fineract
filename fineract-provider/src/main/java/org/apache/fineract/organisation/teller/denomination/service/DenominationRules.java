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

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** The pure rules of cash denominations (rows 122, 133). */
public final class DenominationRules {

    public static final String TILL = "TILL";
    public static final String VAULT = "VAULT";
    public static final String NOTE = "NOTE";
    public static final String COIN = "COIN";
    public static final String COUNT = "COUNT";
    public static final String EXCHANGE = "EXCHANGE";
    public static final String IN = "IN";
    public static final String OUT = "OUT";
    public static final int MAX_QUANTITY = 10_000_000;

    /** A quantity of one denomination. */
    public record Qty(Long denominationId, int quantity) {
    }

    private DenominationRules() {}

    /** The value of a set of quantities, each denomination's value times its quantity. */
    public static BigDecimal total(final List<Qty> quantities, final Map<Long, BigDecimal> values) {
        BigDecimal total = BigDecimal.ZERO;
        for (final Qty q : quantities) {
            total = total.add(values.get(q.denominationId()).multiply(BigDecimal.valueOf(q.quantity())));
        }
        return total;
    }

    /** Holdings after adding some quantities and taking others away. */
    public static Map<Long, Integer> apply(final Map<Long, Integer> holdings, final List<Qty> added, final List<Qty> taken) {
        final Map<Long, Integer> after = new HashMap<>(holdings);
        added.forEach(q -> after.merge(q.denominationId(), q.quantity(), Integer::sum));
        taken.forEach(q -> after.merge(q.denominationId(), -q.quantity(), Integer::sum));
        return after;
    }

    /** The denominations a set of holdings is short of: those below nothing. */
    public static List<Long> shortOf(final Map<Long, Integer> holdings) {
        final List<Long> shortOf = new ArrayList<>();
        holdings.forEach((id, quantity) -> {
            if (quantity < 0) {
                shortOf.add(id);
            }
        });
        shortOf.sort(Long::compareTo);
        return shortOf;
    }
}
