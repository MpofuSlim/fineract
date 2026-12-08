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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.util.Optional;
import java.util.Set;
import org.apache.fineract.infrastructure.accountnumberformat.domain.AccountNumberFormat;
import org.apache.fineract.infrastructure.accountnumberformat.domain.AccountNumberFormatRepositoryWrapper;
import org.apache.fineract.infrastructure.accountnumberformat.domain.EntityAccountType;
import org.apache.fineract.infrastructure.configuration.domain.ConfigurationDomainService;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.event.business.domain.deposit.RecurringDepositAccountCreateBusinessEvent;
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
import org.apache.fineract.portfolio.common.domain.PeriodFrequencyType;
import org.apache.fineract.portfolio.group.domain.Group;
import org.apache.fineract.portfolio.savings.DepositAccountType;
import org.apache.fineract.portfolio.savings.DepositsApiConstants;
import org.apache.fineract.portfolio.savings.data.DepositAccountDataValidator;
import org.apache.fineract.portfolio.savings.domain.DepositAccountAssembler;
import org.apache.fineract.portfolio.savings.domain.RecurringDepositAccount;
import org.apache.fineract.portfolio.savings.domain.RecurringDepositAccountRepository;
import org.apache.fineract.portfolio.savings.domain.SavingsAccount;
import org.apache.fineract.portfolio.savings.domain.SavingsAccountRepositoryWrapper;
import org.apache.fineract.useradministration.domain.AppUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.mockito.stubbing.Answer;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * A recurring deposit application has to answer with the id of the account it created, and link the account's calendar
 * to that id, whether the account number was generated or came in the request.
 *
 * The id is an IDENTITY column: the database assigns it in the INSERT, and JPA sends the INSERT when the persistence
 * context is flushed, not when save() is called. The repositories in this test behave the same way, so a create path
 * that reads the id before anything has flushed gets null here, as it does on a running instance.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class DepositApplicationProcessWritePlatformServiceJpaRepositoryImplTest {

    private static final Long SAVINGS_ID = 7L;
    private static final Long OFFICE_ID = 1L;
    private static final Long CLIENT_ID = 6L;
    private static final Long GROUP_ID = 4L;
    private static final Long GROUP_CALENDAR_ID = 1L;
    private static final LocalDate FIRST_DEPOSIT_ON = LocalDate.of(2026, 9, 1);
    private static final String EVERY_TUESDAY = "FREQ=WEEKLY;BYDAY=TU";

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
    private CalendarRepository calendarRepository;
    @Mock
    private ConfigurationDomainService configurationDomainService;
    @Mock
    private AccountNumberFormatRepositoryWrapper accountNumberFormatRepository;
    @Mock
    private BusinessEventNotifierService businessEventNotifierService;

    @InjectMocks
    private DepositApplicationProcessWritePlatformServiceJpaRepositoryImpl service;

    @Mock
    private JsonCommand command;
    @Mock
    private RecurringDepositAccount account;
    @Mock
    private AppUser submittedBy;
    @Mock
    private AccountNumberFormat accountNumberFormat;
    @Mock
    private Client client;
    @Mock
    private Group group;

    /** The account has been handed to JPA and its INSERT has not been sent yet. */
    private boolean insertPending;
    /** The id the database gave the account: null until the INSERT has been sent. */
    private Long assignedId;

    @BeforeEach
    void setUp() {
        when(command.json()).thenReturn("{}");
        when(context.authenticatedUser()).thenReturn(submittedBy);
        when(depositAccountAssembler.assembleFrom(command, submittedBy, DepositAccountType.RECURRING_DEPOSIT)).thenReturn(account);
        when(account.getId()).thenAnswer(invocation -> assignedId);
        when(account.officeId()).thenReturn(OFFICE_ID);
        when(account.clientId()).thenReturn(CLIENT_ID);
        when(account.groupId()).thenReturn(null);
        when(account.depositStartDate()).thenReturn(FIRST_DEPOSIT_ON);

        // The request asks for a deposit every month.
        when(command.integerValueSansLocaleOfParameterNamed(DepositsApiConstants.recurringFrequencyTypeParamName))
                .thenReturn(PeriodFrequencyType.MONTHS.getValue());
        when(command.integerValueSansLocaleOfParameterNamed(DepositsApiConstants.recurringFrequencyParamName)).thenReturn(1);

        // save() registers the new account and sends nothing.
        when(recurringDepositAccountRepository.save(account)).thenAnswer(invocation -> {
            insertPending = true;
            return account;
        });
        // saveAndFlush() sends the INSERT, which is what gives the account its id.
        when(recurringDepositAccountRepository.saveAndFlush(account)).thenAnswer(invocation -> {
            insertPending = true;
            flush();
            return account;
        });
        // A query flushes what is pending before it runs (flush mode AUTO). Looking up the number format is the query
        // the generated-number path runs before it reads the id.
        when(accountNumberFormatRepository.findByAccountType(EntityAccountType.SAVINGS)).thenAnswer(invocation -> {
            flush();
            return accountNumberFormat;
        });
        // As the real generator does, this reads the id and fails without one.
        when(accountNumberGenerator.generate(account, accountNumberFormat))
                .thenAnswer(invocation -> String.format("%09d", account.getId().longValue()));
    }

    private void flush() {
        if (insertPending) {
            assignedId = SAVINGS_ID;
            insertPending = false;
        }
    }

    /** The calendar instance the service handed to its repository, which is the row written to m_calendar_instance. */
    private CalendarInstance savedCalendarInstance() {
        final ArgumentCaptor<CalendarInstance> saved = ArgumentCaptor.forClass(CalendarInstance.class);
        verify(calendarInstanceRepository).save(saved.capture());
        return saved.getValue();
    }

    /**
     * The client is in one group, and that group has a meeting calendar.
     *
     * @param answeredFromCache
     *            false: finding the group's calendar is a query, so it flushes what is pending before it runs, as the
     *            number format lookup does. true: the lookup is answered from the cache the repository method declares
     *            (it is {@code @Cacheable}), so no query runs and nothing is flushed.
     */
    private Calendar givenTheClientsGroupHasAMeetingCalendar(final boolean answeredFromCache) {
        final Integer groups = CalendarEntityType.GROUPS.getValue();
        final Integer collection = CalendarType.COLLECTION.getValue();
        final Calendar groupCalendar = Calendar.createRepeatingCalendar("group_meeting", FIRST_DEPOSIT_ON, collection, EVERY_TUESDAY);
        ReflectionTestUtils.setField(groupCalendar, "id", GROUP_CALENDAR_ID);
        // The service links the calendar as its own transaction loads it, by id.
        when(calendarRepository.findById(GROUP_CALENDAR_ID)).thenReturn(Optional.of(groupCalendar));
        when(command.booleanPrimitiveValueOfParameterNamed(DepositsApiConstants.isCalendarInheritedParamName)).thenReturn(true);
        when(account.getClient()).thenReturn(client);
        when(client.getGroups()).thenReturn(Set.of(group));
        when(group.getParent()).thenReturn(null);
        when(group.getId()).thenReturn(GROUP_ID);
        final Answer<CalendarInstance> lookup = invocation -> {
            if (!answeredFromCache) {
                flush();
            }
            return CalendarInstance.from(groupCalendar, GROUP_ID, groups);
        };
        when(calendarInstanceRepository.findByEntityIdAndEntityTypeIdAndCalendarTypeId(GROUP_ID, groups, collection)).thenAnswer(lookup);
        return groupCalendar;
    }

    @Test
    void submitRDApplicationWithASuppliedAccountNumberAnswersWithTheNewAccountId() {
        when(account.isAccountNumberRequiresAutoGeneration()).thenReturn(false);

        final CommandProcessingResult result = service.submitRDApplication(command);

        assertThat(result.getResourceId()).isEqualTo(SAVINGS_ID);
        assertThat(result.getSavingsId()).isEqualTo(SAVINGS_ID);
        assertThat(result.getOfficeId()).isEqualTo(OFFICE_ID);
        assertThat(result.getClientId()).isEqualTo(CLIENT_ID);
        verify(accountNumberGenerator, never()).generate(any(SavingsAccount.class), any());
        verify(account, never()).updateAccountNo(any());
        verify(businessEventNotifierService).notifyPostBusinessEvent(any(RecurringDepositAccountCreateBusinessEvent.class));
    }

    @Test
    void submitRDApplicationWithASuppliedAccountNumberLinksItsOwnCalendarToTheNewAccountId() {
        when(account.isAccountNumberRequiresAutoGeneration()).thenReturn(false);

        service.submitRDApplication(command);

        final CalendarInstance calendarInstance = savedCalendarInstance();
        assertThat(calendarInstance.getEntityId()).isEqualTo(SAVINGS_ID);
        assertThat(calendarInstance.getEntityTypeId()).isEqualTo(CalendarEntityType.SAVINGS.getValue());
        assertThat(calendarInstance.getCalendar().getTitle()).isEqualTo("recurring_savings_7");
        assertThat(calendarInstance.getCalendar().getRecurrence()).isEqualTo("FREQ=MONTHLY");
    }

    @Test
    void submitRDApplicationWithASuppliedAccountNumberAndAnInheritedCalendarAnswersWithTheNewAccountId() {
        when(account.isAccountNumberRequiresAutoGeneration()).thenReturn(false);
        givenTheClientsGroupHasAMeetingCalendar(false);

        final CommandProcessingResult result = service.submitRDApplication(command);

        assertThat(result.getResourceId()).isEqualTo(SAVINGS_ID);
        assertThat(result.getSavingsId()).isEqualTo(SAVINGS_ID);
    }

    @Test
    void submitRDApplicationWithASuppliedAccountNumberAndAnInheritedCalendarLinksTheGroupCalendarToTheNewAccountId() {
        when(account.isAccountNumberRequiresAutoGeneration()).thenReturn(false);
        final Calendar groupCalendar = givenTheClientsGroupHasAMeetingCalendar(false);

        service.submitRDApplication(command);

        final CalendarInstance calendarInstance = savedCalendarInstance();
        assertThat(calendarInstance.getEntityId()).isEqualTo(SAVINGS_ID);
        assertThat(calendarInstance.getEntityTypeId()).isEqualTo(CalendarEntityType.SAVINGS.getValue());
        assertThat(calendarInstance.getCalendar()).isSameAs(groupCalendar);
    }

    @Test
    void submitRDApplicationWithASuppliedAccountNumberLinksACachedGroupCalendarToTheNewAccountId() {
        when(account.isAccountNumberRequiresAutoGeneration()).thenReturn(false);
        final Calendar groupCalendar = givenTheClientsGroupHasAMeetingCalendar(true);

        service.submitRDApplication(command);

        final CalendarInstance calendarInstance = savedCalendarInstance();
        assertThat(calendarInstance.getEntityId()).isEqualTo(SAVINGS_ID);
        assertThat(calendarInstance.getEntityTypeId()).isEqualTo(CalendarEntityType.SAVINGS.getValue());
        assertThat(calendarInstance.getCalendar()).isSameAs(groupCalendar);
    }

    @Test
    void submitRDApplicationWithoutAnAccountNumberGeneratesOneFromTheNewAccountId() {
        when(account.isAccountNumberRequiresAutoGeneration()).thenReturn(true);

        final CommandProcessingResult result = service.submitRDApplication(command);

        verify(account).updateAccountNo("000000007");
        assertThat(result.getResourceId()).isEqualTo(SAVINGS_ID);
        assertThat(result.getSavingsId()).isEqualTo(SAVINGS_ID);
        final CalendarInstance calendarInstance = savedCalendarInstance();
        assertThat(calendarInstance.getEntityId()).isEqualTo(SAVINGS_ID);
        assertThat(calendarInstance.getCalendar().getTitle()).isEqualTo("recurring_savings_7");
    }
}
