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
package org.apache.fineract.organisation.teller.day.service;

import java.time.LocalDate;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.organisation.teller.day.TillDayStatus;
import org.apache.fineract.organisation.teller.day.exception.TillDayStateException;
import org.apache.fineract.organisation.teller.day.service.TillDayStore.DayFacts;
import org.apache.fineract.organisation.teller.limit.service.TellerLimitStore;
import org.springframework.stereotype.Component;

/**
 * What a till's day stops. Once the cashier has counted the cash, the till moves no more cash that business date: what
 * it should hold is the figure the count was set against. And where the bank requires it, a cashier posts no customer
 * cash before opening the day.
 *
 * A till that has opened no day today works as it did before days existed, unless the setting says otherwise. So a
 * cell that does not use till days is not touched by them.
 *
 * The count reads what the till should hold while it has the till allocation's row lock. Everything that moves the
 * till's cash takes that lock before it looks at the day, so a movement and a count happen one after the other: either
 * the count includes the movement, or the movement finds the day counted and is refused. The look at the day after
 * the lock is a new statement, which sees what was committed while this one waited (the database's READ COMMITTED,
 * which is what tenant connections run at on PostgreSQL). A batch run as one REPEATABLE READ transaction reads the day
 * as it stood when the batch began, so a count taken while such a batch runs is not seen by it.
 */
@Component
@RequiredArgsConstructor
public class TillDayGuard {

    private final TillDayStore store;
    private final TillDaySettings settings;
    private final TellerLimitStore tellerStore;

    /**
     * For the bank's own movements of the till's cash: an allocation, a settlement, a transfer from or to another
     * till. Refused when the till's day of today is closed or waiting for a difference to be authorised. A till that
     * has not opened today's day yet may still be given its float. The caller holds the till allocation's row lock.
     */
    public void checkNotClosed(final Long cashierId) {
        if (cashierId == null) {
            return;
        }
        final LocalDate today = DateUtils.getBusinessLocalDate();
        final Optional<DayFacts> day = this.store.findDayOn(cashierId, today);
        if (day.isPresent() && day.get().status() != TillDayStatus.OPEN) {
            throw TillDayStateException.tillClosed(cashierId, today, day.get().status().getCode());
        }
    }

    /**
     * For a customer's cash posted by the cashier working the till.
     *
     * @return the refusal, when the till's day of today is closed or waiting for authorisation, or was not opened and
     *         the bank requires that; empty when the till may post cash
     */
    public Optional<TillDayStateException> refusalOfCustomerCash(final Long cashierId) {
        final LocalDate today = DateUtils.getBusinessLocalDate();
        Optional<DayFacts> day = this.store.findDayOn(cashierId, today);
        if (day.isPresent() && day.get().status() == TillDayStatus.OPEN) {
            // wait for a count that is being taken, then look again: this cash is either in it or refused
            this.tellerStore.lockCashier(cashierId);
            day = this.store.findDayOn(cashierId, today);
        }
        if (day.isPresent()) {
            return day.get().status() == TillDayStatus.OPEN ? Optional.empty()
                    : Optional.of(TillDayStateException.tillClosed(cashierId, today, day.get().status().getCode()));
        }
        return this.settings.dayRequiredForCash() ? Optional.of(TillDayStateException.dayNotOpened(cashierId, today)) : Optional.empty();
    }
}
