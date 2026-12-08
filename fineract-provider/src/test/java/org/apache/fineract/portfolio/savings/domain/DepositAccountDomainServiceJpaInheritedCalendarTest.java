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
package org.apache.fineract.portfolio.savings.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.Locale;
import java.util.Optional;
import org.apache.fineract.accounting.journalentry.service.JournalEntryWritePlatformService;
import org.apache.fineract.infrastructure.accountnumberformat.domain.AccountNumberFormatRepositoryWrapper;
import org.apache.fineract.infrastructure.configuration.domain.ConfigurationDomainService;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.service.ExternalIdFactory;
import org.apache.fineract.organisation.monetary.domain.MonetaryCurrency;
import org.apache.fineract.portfolio.account.service.AccountNumberGenerator;
import org.apache.fineract.portfolio.account.service.AccountTransfersWritePlatformService;
import org.apache.fineract.portfolio.calendar.domain.Calendar;
import org.apache.fineract.portfolio.calendar.domain.CalendarEntityType;
import org.apache.fineract.portfolio.calendar.domain.CalendarInstance;
import org.apache.fineract.portfolio.calendar.domain.CalendarInstanceRepository;
import org.apache.fineract.portfolio.calendar.domain.CalendarRepository;
import org.apache.fineract.portfolio.calendar.domain.CalendarType;
import org.apache.fineract.portfolio.savings.DepositAccountOnClosureType;
import org.apache.fineract.portfolio.savings.DepositsApiConstants;
import org.apache.fineract.portfolio.savings.SavingsApiConstants;
import org.apache.fineract.portfolio.savings.service.SavingsAccountDomainService;
import org.apache.fineract.useradministration.domain.AppUser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * Closing a matured recurring deposit that inherits its group's meeting calendar, with the deposit reinvested, has to
 * link that calendar's row again, not a copy of it.
 *
 * The matured account's calendar instance is looked up through a {@code @Cacheable} repository method. With Ehcache on,
 * the answer can be an instance read by an earlier request, whose calendar JPA does not manage in this request's
 * transaction. The calendar relation of a calendar instance cascades PERSIST, so saving a new instance that points at
 * such a calendar writes the calendar again as a new row. The new instance has to point at the calendar as this
 * transaction loads it.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class DepositAccountDomainServiceJpaInheritedCalendarTest {

    private static final Long SAVINGS_ID = 7L;
    private static final Long GROUP_CALENDAR_ID = 1L;
    private static final LocalDate MEETINGS_START = LocalDate.of(2026, 1, 5);
    private static final String EVERY_MONDAY = "FREQ=WEEKLY;BYDAY=MO";

    @Mock
    private SavingsAccountRepositoryWrapper savingsAccountRepository;
    @Mock
    private JournalEntryWritePlatformService journalEntryWritePlatformService;
    @Mock
    private AccountNumberGenerator accountNumberGenerator;
    @Mock
    private DepositAccountAssembler depositAccountAssembler;
    @Mock
    private SavingsAccountDomainService savingsAccountDomainService;
    @Mock
    private AccountTransfersWritePlatformService accountTransfersWritePlatformService;
    @Mock
    private ConfigurationDomainService configurationDomainService;
    @Mock
    private AccountNumberFormatRepositoryWrapper accountNumberFormatRepository;
    @Mock
    private CalendarInstanceRepository calendarInstanceRepository;
    @Mock
    private ExternalIdFactory externalIdFactory;
    @Mock
    private CalendarRepository calendarRepository;

    @InjectMocks
    private DepositAccountDomainServiceJpa service;

    @Mock
    private JsonCommand command;
    @Mock
    private AppUser user;
    @Mock
    private RecurringDepositAccount account;
    @Mock
    private RecurringDepositAccount reinvestedDeposit;
    @Mock
    private SavingsAccountTransaction withdrawal;

    @Test
    void handleRDAccountClosureWithReinvestmentLinksTheGroupCalendarAsThisTransactionLoadsIt() {
        final Calendar groupCalendar = groupCalendar();
        final Calendar cachedGroupCalendar = groupCalendar();
        givenAMaturedRecurringDepositThatInheritsTheGroupCalendarIsClosedWithReinvestment();
        when(calendarInstanceRepository.findByEntityIdAndEntityTypeIdAndCalendarTypeId(SAVINGS_ID, CalendarEntityType.SAVINGS.getValue(),
                CalendarType.COLLECTION.getValue()))
                .thenReturn(CalendarInstance.from(cachedGroupCalendar, SAVINGS_ID, CalendarEntityType.SAVINGS.getValue()));
        when(calendarRepository.findById(GROUP_CALENDAR_ID)).thenReturn(Optional.of(groupCalendar));

        service.handleRDAccountClosure(account, null, user, command, new HashMap<>());

        final ArgumentCaptor<CalendarInstance> saved = ArgumentCaptor.forClass(CalendarInstance.class);
        verify(calendarInstanceRepository).save(saved.capture());
        assertThat(saved.getValue().getEntityTypeId()).isEqualTo(CalendarEntityType.SAVINGS.getValue());
        assertThat(saved.getValue().getCalendar()).as("calendar of the new instance: the group's, as this transaction loads it")
                .isSameAs(groupCalendar);
    }

    private void givenAMaturedRecurringDepositThatInheritsTheGroupCalendarIsClosedWithReinvestment() {
        when(command.extractLocale()).thenReturn(Locale.ENGLISH);
        when(command.dateFormat()).thenReturn("dd MMMM yyyy");
        when(command.localDateValueOfParameterNamed(SavingsApiConstants.closedOnDateParamName)).thenReturn(LocalDate.of(2027, 1, 4));
        when(command.integerValueOfParameterNamed(DepositsApiConstants.onAccountClosureIdParamName))
                .thenReturn(DepositAccountOnClosureType.REINVEST_PRINCIPAL_AND_INTEREST.getValue());
        when(account.getId()).thenReturn(SAVINGS_ID);
        when(account.isCalendarInherited()).thenReturn(true);
        when(account.reInvest(any())).thenReturn(reinvestedDeposit);
        when(account.getCurrency()).thenReturn(new MonetaryCurrency("USD", 2, null));
        when(savingsAccountDomainService.handleWithdrawal(any(), any(), any(), any(), any(), any(), anyBoolean())).thenReturn(withdrawal);
    }

    /** The group's weekly meeting calendar, a row of m_calendar. */
    private static Calendar groupCalendar() {
        final Calendar calendar = Calendar.createRepeatingCalendar("group_meeting", MEETINGS_START, CalendarType.COLLECTION.getValue(),
                EVERY_MONDAY);
        ReflectionTestUtils.setField(calendar, "id", GROUP_CALENDAR_ID);
        return calendar;
    }
}
