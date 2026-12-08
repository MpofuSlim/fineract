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
package org.apache.fineract.portfolio.savings.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.util.Optional;
import java.util.Set;
import org.apache.fineract.infrastructure.accountnumberformat.domain.AccountNumberFormatRepositoryWrapper;
import org.apache.fineract.infrastructure.configuration.domain.ConfigurationDomainService;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.event.business.service.BusinessEventNotifierService;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.account.service.AccountNumberGenerator;
import org.apache.fineract.portfolio.calendar.domain.Calendar;
import org.apache.fineract.portfolio.calendar.domain.CalendarEntityType;
import org.apache.fineract.portfolio.calendar.domain.CalendarInstance;
import org.apache.fineract.portfolio.calendar.domain.CalendarInstanceRepository;
import org.apache.fineract.portfolio.calendar.domain.CalendarRepository;
import org.apache.fineract.portfolio.calendar.domain.CalendarType;
import org.apache.fineract.portfolio.client.domain.Client;
import org.apache.fineract.portfolio.group.domain.Group;
import org.apache.fineract.portfolio.savings.DepositAccountType;
import org.apache.fineract.portfolio.savings.DepositsApiConstants;
import org.apache.fineract.portfolio.savings.data.DepositAccountDataValidator;
import org.apache.fineract.portfolio.savings.domain.DepositAccountAssembler;
import org.apache.fineract.portfolio.savings.domain.RecurringDepositAccount;
import org.apache.fineract.portfolio.savings.domain.RecurringDepositAccountRepository;
import org.apache.fineract.portfolio.savings.domain.SavingsAccountRepositoryWrapper;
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
 * A recurring deposit that inherits its group's meeting calendar has to link that calendar's row, not a copy of it.
 *
 * The group's calendar instance is looked up through a {@code @Cacheable} repository method. With Ehcache on, the
 * answer can be an instance read by an earlier request, whose calendar JPA does not manage in this request's
 * transaction. The calendar relation of a calendar instance cascades PERSIST, so saving a new instance that points at
 * such a calendar writes the calendar again as a new row. The new instance has to point at the calendar as this
 * transaction loads it.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class DepositApplicationProcessInheritedCalendarTest {

    private static final Long SAVINGS_ID = 7L;
    private static final Long GROUP_ID = 4L;
    private static final Long GROUP_CALENDAR_ID = 1L;
    private static final LocalDate MEETINGS_START = LocalDate.of(2026, 1, 5);
    private static final String EVERY_MONDAY = "FREQ=WEEKLY;BYDAY=MO";

    @Mock
    private PlatformSecurityContext context;
    @Mock
    private SavingsAccountRepositoryWrapper savingAccountRepository;
    @Mock
    private RecurringDepositAccountRepository recurringDepositAccountRepository;
    @Mock
    private DepositAccountAssembler depositAccountAssembler;
    @Mock
    private DepositAccountDataValidator depositAccountDataValidator;
    @Mock
    private AccountNumberGenerator accountNumberGenerator;
    @Mock
    private CalendarInstanceRepository calendarInstanceRepository;
    @Mock
    private ConfigurationDomainService configurationDomainService;
    @Mock
    private AccountNumberFormatRepositoryWrapper accountNumberFormatRepository;
    @Mock
    private BusinessEventNotifierService businessEventNotifierService;
    @Mock
    private CalendarRepository calendarRepository;

    @InjectMocks
    private DepositApplicationProcessWritePlatformServiceJpaRepositoryImpl service;

    @Mock
    private JsonCommand command;
    @Mock
    private AppUser submittedBy;
    @Mock
    private RecurringDepositAccount account;
    @Mock
    private Client client;
    @Mock
    private Group group;

    @Test
    void submitRDApplicationLinksTheGroupCalendarAsThisTransactionLoadsIt() {
        final Calendar groupCalendar = groupCalendar();
        final Calendar cachedGroupCalendar = groupCalendar();
        givenARecurringDepositOfAGroupMemberThatInheritsTheGroupCalendar();
        when(calendarInstanceRepository.findByEntityIdAndEntityTypeIdAndCalendarTypeId(GROUP_ID, CalendarEntityType.GROUPS.getValue(),
                CalendarType.COLLECTION.getValue()))
                .thenReturn(CalendarInstance.from(cachedGroupCalendar, GROUP_ID, CalendarEntityType.GROUPS.getValue()));
        when(calendarRepository.findById(GROUP_CALENDAR_ID)).thenReturn(Optional.of(groupCalendar));

        service.submitRDApplication(command);

        final ArgumentCaptor<CalendarInstance> saved = ArgumentCaptor.forClass(CalendarInstance.class);
        verify(calendarInstanceRepository).save(saved.capture());
        assertThat(saved.getValue().getEntityId()).isEqualTo(SAVINGS_ID);
        assertThat(saved.getValue().getEntityTypeId()).isEqualTo(CalendarEntityType.SAVINGS.getValue());
        assertThat(saved.getValue().getCalendar()).as("calendar of the new instance: the group's, as this transaction loads it")
                .isSameAs(groupCalendar);
    }

    private void givenARecurringDepositOfAGroupMemberThatInheritsTheGroupCalendar() {
        when(command.json()).thenReturn("{}");
        when(command.booleanPrimitiveValueOfParameterNamed(DepositsApiConstants.isCalendarInheritedParamName)).thenReturn(true);
        when(context.authenticatedUser()).thenReturn(submittedBy);
        when(depositAccountAssembler.assembleFrom(command, submittedBy, DepositAccountType.RECURRING_DEPOSIT)).thenReturn(account);
        when(account.getId()).thenReturn(SAVINGS_ID);
        when(account.getClient()).thenReturn(client);
        when(client.getGroups()).thenReturn(Set.of(group));
        when(group.getId()).thenReturn(GROUP_ID);
    }

    /** The group's weekly meeting calendar, a row of m_calendar. */
    private static Calendar groupCalendar() {
        final Calendar calendar = Calendar.createRepeatingCalendar("group_meeting", MEETINGS_START, CalendarType.COLLECTION.getValue(),
                EVERY_MONDAY);
        ReflectionTestUtils.setField(calendar, "id", GROUP_CALENDAR_ID);
        return calendar;
    }
}
