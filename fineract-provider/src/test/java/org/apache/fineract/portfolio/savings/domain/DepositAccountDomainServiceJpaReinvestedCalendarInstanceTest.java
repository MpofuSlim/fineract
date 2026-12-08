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
 * Closing a matured recurring deposit with the deposit reinvested links a calendar to the new deposit. The calendar
 * instance it saves has to belong to the new deposit, whether the closed account inherited its group's meeting
 * calendar or had its own.
 *
 * Everything that later reads the new deposit's calendar looks it up by the new deposit's id: reading the account, and
 * closing it in turn with the deposit reinvested.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class DepositAccountDomainServiceJpaReinvestedCalendarInstanceTest {

    private static final Long CLOSED_ACCOUNT_ID = 7L;
    private static final Long REINVESTED_DEPOSIT_ID = 8L;
    private static final Long CALENDAR_ID = 1L;
    private static final LocalDate MEETINGS_START = LocalDate.of(2026, 1, 5);
    private static final LocalDate CLOSED_ON = LocalDate.of(2027, 1, 4);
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
    /** Used only if the service loads the inherited calendar by id; it answers with the same calendar. */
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
    void reinvestingAnInheritedCalendarDepositLinksTheGroupCalendarToTheReinvestedDeposit() {
        final Calendar groupCalendar = calendar("group_meeting");
        givenAMaturedRecurringDepositIsClosedWithReinvestment(true, groupCalendar);

        service.handleRDAccountClosure(account, null, user, command, new HashMap<>());

        final CalendarInstance saved = savedCalendarInstance();
        assertThat(saved.getEntityTypeId()).isEqualTo(CalendarEntityType.SAVINGS.getValue());
        assertThat(saved.getEntityId()).as("entity_id of the new calendar instance: the reinvested deposit's id")
                .isEqualTo(REINVESTED_DEPOSIT_ID);
        assertThat(saved.getCalendar().getId()).as("the group's meeting calendar").isEqualTo(CALENDAR_ID);
    }

    @Test
    void reinvestingAnOwnCalendarDepositLinksANewCalendarToTheReinvestedDeposit() {
        givenAMaturedRecurringDepositIsClosedWithReinvestment(false, calendar("recurring_savings_" + CLOSED_ACCOUNT_ID));

        service.handleRDAccountClosure(account, null, user, command, new HashMap<>());

        final CalendarInstance saved = savedCalendarInstance();
        assertThat(saved.getEntityTypeId()).isEqualTo(CalendarEntityType.SAVINGS.getValue());
        assertThat(saved.getEntityId()).as("entity_id of the new calendar instance: the reinvested deposit's id")
                .isEqualTo(REINVESTED_DEPOSIT_ID);
        assertThat(saved.getCalendar().getTitle()).isEqualTo("recurring_savings_" + REINVESTED_DEPOSIT_ID);
    }

    private void givenAMaturedRecurringDepositIsClosedWithReinvestment(final boolean calendarInherited, final Calendar calendar) {
        when(command.extractLocale()).thenReturn(Locale.ENGLISH);
        when(command.dateFormat()).thenReturn("dd MMMM yyyy");
        when(command.localDateValueOfParameterNamed(SavingsApiConstants.closedOnDateParamName)).thenReturn(CLOSED_ON);
        when(command.integerValueOfParameterNamed(DepositsApiConstants.onAccountClosureIdParamName))
                .thenReturn(DepositAccountOnClosureType.REINVEST_PRINCIPAL_AND_INTEREST.getValue());
        when(account.getId()).thenReturn(CLOSED_ACCOUNT_ID);
        when(account.isCalendarInherited()).thenReturn(calendarInherited);
        when(account.reInvest(any())).thenReturn(reinvestedDeposit);
        when(account.getCurrency()).thenReturn(new MonetaryCurrency("USD", 2, null));
        when(reinvestedDeposit.getId()).thenReturn(REINVESTED_DEPOSIT_ID);
        when(reinvestedDeposit.isCalendarInherited()).thenReturn(calendarInherited);
        when(reinvestedDeposit.depositStartDate()).thenReturn(CLOSED_ON);
        when(savingsAccountDomainService.handleWithdrawal(any(), any(), any(), any(), any(), any(), anyBoolean())).thenReturn(withdrawal);

        // The closed account's calendar instance, as created when the account was submitted.
        when(calendarInstanceRepository.findByEntityIdAndEntityTypeIdAndCalendarTypeId(CLOSED_ACCOUNT_ID,
                CalendarEntityType.SAVINGS.getValue(), CalendarType.COLLECTION.getValue()))
                .thenReturn(CalendarInstance.from(calendar, CLOSED_ACCOUNT_ID, CalendarEntityType.SAVINGS.getValue()));
        when(calendarRepository.findById(CALENDAR_ID)).thenReturn(Optional.of(calendar));
    }

    private CalendarInstance savedCalendarInstance() {
        final ArgumentCaptor<CalendarInstance> saved = ArgumentCaptor.forClass(CalendarInstance.class);
        verify(calendarInstanceRepository).save(saved.capture());
        return saved.getValue();
    }

    /** A weekly calendar on Mondays, a row of m_calendar. */
    private static Calendar calendar(final String title) {
        final Calendar calendar = Calendar.createRepeatingCalendar(title, MEETINGS_START, CalendarType.COLLECTION.getValue(),
                EVERY_MONDAY);
        ReflectionTestUtils.setField(calendar, "id", CALENDAR_ID);
        return calendar;
    }
}
