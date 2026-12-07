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

import com.google.gson.JsonArray;
import org.apache.fineract.infrastructure.accountnumberformat.domain.AccountNumberFormat;
import org.apache.fineract.infrastructure.accountnumberformat.domain.AccountNumberFormatRepositoryWrapper;
import org.apache.fineract.infrastructure.accountnumberformat.domain.EntityAccountType;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.dataqueries.data.EntityTables;
import org.apache.fineract.infrastructure.dataqueries.data.StatusEnum;
import org.apache.fineract.infrastructure.dataqueries.service.EntityDatatableChecksWritePlatformService;
import org.apache.fineract.infrastructure.event.business.domain.savings.SavingsCreateBusinessEvent;
import org.apache.fineract.infrastructure.event.business.service.BusinessEventNotifierService;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.account.service.AccountNumberGenerator;
import org.apache.fineract.portfolio.savings.SavingsApiConstants;
import org.apache.fineract.portfolio.savings.data.SavingsAccountDataValidator;
import org.apache.fineract.portfolio.savings.domain.SavingsAccount;
import org.apache.fineract.portfolio.savings.domain.SavingsAccountAssembler;
import org.apache.fineract.portfolio.savings.domain.SavingsAccountRepositoryWrapper;
import org.apache.fineract.useradministration.domain.AppUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

/**
 * A savings application has to answer with the id of the account it created, whether the account number was generated
 * or came in the request.
 *
 * The id is an IDENTITY column: the database assigns it in the INSERT, and JPA sends the INSERT when the persistence
 * context is flushed, not when save() is called. The repository in this test behaves the same way, so a create path
 * that reads the id before anything has flushed gets null here, as it does on a running instance.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class SavingsApplicationProcessWritePlatformServiceJpaRepositoryImplTest {

    private static final Long SAVINGS_ID = 7L;
    private static final Long OFFICE_ID = 1L;
    private static final Long CLIENT_ID = 6L;
    private static final Long PRODUCT_ID = 3L;

    @Mock
    private PlatformSecurityContext context;
    @Mock
    private SavingsAccountRepositoryWrapper savingAccountRepository;
    @Mock
    private SavingsAccountAssembler savingAccountAssembler;
    @Mock
    private SavingsAccountDataValidator savingsAccountDataValidator;
    @Mock
    private AccountNumberGenerator accountNumberGenerator;
    @Mock
    private AccountNumberFormatRepositoryWrapper accountNumberFormatRepository;
    @Mock
    private BusinessEventNotifierService businessEventNotifierService;
    @Mock
    private EntityDatatableChecksWritePlatformService entityDatatableChecksWritePlatformService;

    @InjectMocks
    private SavingsApplicationProcessWritePlatformServiceJpaRepositoryImpl service;

    @Mock
    private JsonCommand command;
    @Mock
    private SavingsAccount account;
    @Mock
    private AppUser submittedBy;
    @Mock
    private AccountNumberFormat accountNumberFormat;

    /** The account has been handed to JPA and its INSERT has not been sent yet. */
    private boolean insertPending;
    /** The id the database gave the account: null until the INSERT has been sent. */
    private Long assignedId;

    @BeforeEach
    void setUp() {
        when(command.json()).thenReturn("{}");
        when(context.authenticatedUser()).thenReturn(submittedBy);
        when(savingAccountAssembler.assembleFrom(command, submittedBy)).thenReturn(account);
        when(account.getId()).thenAnswer(invocation -> assignedId);
        when(account.officeId()).thenReturn(OFFICE_ID);
        when(account.clientId()).thenReturn(CLIENT_ID);
        when(account.groupId()).thenReturn(null);
        when(account.productId()).thenReturn(PRODUCT_ID);

        // save() registers the new account and sends nothing.
        when(savingAccountRepository.save(account)).thenAnswer(invocation -> {
            insertPending = true;
            return account;
        });
        // saveAndFlush() sends the INSERT, which is what gives the account its id.
        when(savingAccountRepository.saveAndFlush(account)).thenAnswer(invocation -> {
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

    @Test
    void submitApplicationWithASuppliedAccountNumberAnswersWithTheNewAccountId() {
        when(account.isAccountNumberRequiresAutoGeneration()).thenReturn(false);

        final CommandProcessingResult result = service.submitApplication(command);

        assertThat(result.getResourceId()).isEqualTo(SAVINGS_ID);
        assertThat(result.getSavingsId()).isEqualTo(SAVINGS_ID);
        assertThat(result.getOfficeId()).isEqualTo(OFFICE_ID);
        assertThat(result.getClientId()).isEqualTo(CLIENT_ID);
        verify(accountNumberGenerator, never()).generate(any(SavingsAccount.class), any());
        verify(account, never()).updateAccountNo(any());
        verify(businessEventNotifierService).notifyPostBusinessEvent(any(SavingsCreateBusinessEvent.class));
    }

    @Test
    void submitApplicationWithASuppliedAccountNumberStoresAndChecksDatatablesAgainstTheNewAccountId() {
        final JsonArray datatables = new JsonArray();
        when(account.isAccountNumberRequiresAutoGeneration()).thenReturn(false);
        when(command.parameterExists(SavingsApiConstants.datatables)).thenReturn(true);
        when(command.arrayOfParameterNamed(SavingsApiConstants.datatables)).thenReturn(datatables);

        service.submitApplication(command);

        verify(entityDatatableChecksWritePlatformService).saveDatatables(StatusEnum.CREATE.getValue(), EntityTables.SAVINGS.getName(),
                SAVINGS_ID, PRODUCT_ID, datatables);
        verify(entityDatatableChecksWritePlatformService).runTheCheckForProduct(SAVINGS_ID, EntityTables.SAVINGS.getName(),
                StatusEnum.CREATE.getValue(), EntityTables.SAVINGS.getForeignKeyColumnNameOnDatatable(), PRODUCT_ID);
    }

    @Test
    void submitApplicationWithoutAnAccountNumberGeneratesOneFromTheNewAccountId() {
        when(account.isAccountNumberRequiresAutoGeneration()).thenReturn(true);

        final CommandProcessingResult result = service.submitApplication(command);

        verify(account).updateAccountNo("000000007");
        assertThat(result.getResourceId()).isEqualTo(SAVINGS_ID);
        assertThat(result.getSavingsId()).isEqualTo(SAVINGS_ID);
    }
}
