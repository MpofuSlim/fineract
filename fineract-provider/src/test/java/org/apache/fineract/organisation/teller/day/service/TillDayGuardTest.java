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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import org.apache.fineract.infrastructure.businessdate.domain.BusinessDateType;
import org.apache.fineract.infrastructure.core.domain.FineractPlatformTenant;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.apache.fineract.organisation.teller.day.TillDayStatus;
import org.apache.fineract.organisation.teller.day.exception.TillDayStateException;
import org.apache.fineract.organisation.teller.day.service.TillDayStore.DayFacts;
import org.apache.fineract.organisation.teller.limit.service.TellerLimitStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

/**
 * What a till's day lets through and what it stops, and that a cash transaction looks at the day again once it holds
 * the till's lock.
 */
class TillDayGuardTest {

    private static final Long CASHIER = 15L;
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 7);

    private TillDayStore store;
    private TillDaySettings settings;
    private TellerLimitStore tellerStore;
    private TillDayGuard underTest;

    @BeforeEach
    void setUp() {
        ThreadLocalContextUtil.setTenant(new FineractPlatformTenant(1L, "default", "Default", "Africa/Harare", null));
        ThreadLocalContextUtil.setBusinessDates(
                new HashMap<>(Map.of(BusinessDateType.BUSINESS_DATE, TODAY, BusinessDateType.COB_DATE, TODAY.minusDays(1))));
        this.store = mock(TillDayStore.class);
        when(this.store.findDayOn(CASHIER, TODAY)).thenReturn(Optional.empty());
        this.settings = mock(TillDaySettings.class);
        this.tellerStore = mock(TellerLimitStore.class);
        this.underTest = new TillDayGuard(this.store, this.settings, this.tellerStore);
    }

    @AfterEach
    void tearDown() {
        ThreadLocalContextUtil.reset();
    }

    // ---- the bank's own movements ----------------------------------------------------------------------------------

    @Test
    void theBankMovesCashInAndOutOfATillWhoseDayIsOpenOrNotYetOpened() {
        assertThatCode(() -> this.underTest.checkNotClosed(CASHIER)).doesNotThrowAnyException();

        when(this.store.findDayOn(CASHIER, TODAY)).thenReturn(Optional.of(day(TillDayStatus.OPEN)));
        assertThatCode(() -> this.underTest.checkNotClosed(CASHIER)).doesNotThrowAnyException();
        // whatever the setting says: a till may be given its float before its day is opened
        verifyNoInteractions(this.settings);
    }

    @Test
    void theBankMovesNoCashOnceTheTillsDayIsCounted() {
        for (final TillDayStatus status : new TillDayStatus[] { TillDayStatus.AWAITING_AUTHORISATION, TillDayStatus.CLOSED }) {
            when(this.store.findDayOn(CASHIER, TODAY)).thenReturn(Optional.of(day(status)));
            assertThatThrownBy(() -> this.underTest.checkNotClosed(CASHIER)).as("%s", status)
                    .isInstanceOfSatisfying(TillDayStateException.class,
                            e -> assertThat(e.getGlobalisationMessageCode()).isEqualTo("error.msg.till.day.till.closed"));
        }
    }

    @Test
    void theDayLookedAtIsTodaysBusinessDate() {
        assertThatCode(() -> this.underTest.checkNotClosed(CASHIER)).doesNotThrowAnyException();
        verify(this.store).findDayOn(CASHIER, TODAY);
        assertThatCode(() -> this.underTest.checkNotClosed(null)).doesNotThrowAnyException();
    }

    // ---- a customer's cash -----------------------------------------------------------------------------------------

    @Test
    void customerCashIsPostedWhileTheDayIsOpenAndLooksAgainUnderTheTillsLock() {
        when(this.store.findDayOn(CASHIER, TODAY)).thenReturn(Optional.of(day(TillDayStatus.OPEN)));

        assertThat(this.underTest.refusalOfCustomerCash(CASHIER)).isEmpty();

        final InOrder inOrder = inOrder(this.store, this.tellerStore);
        inOrder.verify(this.store).findDayOn(CASHIER, TODAY);
        inOrder.verify(this.tellerStore).lockCashier(CASHIER);
        inOrder.verify(this.store).findDayOn(CASHIER, TODAY);
    }

    @Test
    void cashThatWaitedForACountIsRefusedOnceTheCountIsTaken() {
        // open when first read; counted by the time the till's lock was had
        when(this.store.findDayOn(CASHIER, TODAY)).thenReturn(Optional.of(day(TillDayStatus.OPEN)),
                Optional.of(day(TillDayStatus.AWAITING_AUTHORISATION)));

        assertThat(this.underTest.refusalOfCustomerCash(CASHIER)).hasValueSatisfying(
                refusal -> assertThat(refusal.getGlobalisationMessageCode()).isEqualTo("error.msg.till.day.till.closed"));
    }

    @Test
    void customerCashIsRefusedOnACountedDayWithoutWaitingForTheTill() {
        when(this.store.findDayOn(CASHIER, TODAY)).thenReturn(Optional.of(day(TillDayStatus.CLOSED)));

        assertThat(this.underTest.refusalOfCustomerCash(CASHIER)).isPresent();
        verify(this.tellerStore, never()).lockCashier(CASHIER);
    }

    @Test
    void withNoDayOpenedCustomerCashIsPostedUnlessTheBankRequiresADay() {
        assertThat(this.underTest.refusalOfCustomerCash(CASHIER)).isEmpty();
        // a cell that does not use till days takes no lock and is not slowed by them
        verifyNoInteractions(this.tellerStore);

        when(this.settings.dayRequiredForCash()).thenReturn(true);
        assertThat(this.underTest.refusalOfCustomerCash(CASHIER)).hasValueSatisfying(
                refusal -> assertThat(refusal.getGlobalisationMessageCode()).isEqualTo("error.msg.till.day.not.opened"));
    }

    private static DayFacts day(final TillDayStatus status) {
        return new DayFacts(41L, CASHIER, 3L, 2L, ".2.", 9L, TODAY, status, 21L, status == TillDayStatus.OPEN ? null : 21L);
    }
}
