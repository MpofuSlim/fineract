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
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.Mockito.when;

import jakarta.persistence.PersistenceException;
import java.sql.SQLException;
import org.apache.fineract.infrastructure.configuration.domain.ConfigurationDomainService;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.exception.PlatformDataIntegrityException;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.savings.DepositAccountType;
import org.apache.fineract.portfolio.savings.data.DepositAccountDataValidator;
import org.apache.fineract.portfolio.savings.domain.DepositAccountAssembler;
import org.apache.fineract.portfolio.savings.domain.FixedDepositAccount;
import org.apache.fineract.portfolio.savings.domain.FixedDepositAccountRepository;
import org.apache.fineract.portfolio.savings.domain.RecurringDepositAccount;
import org.apache.fineract.portfolio.savings.domain.RecurringDepositAccountRepository;
import org.apache.fineract.useradministration.domain.AppUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.orm.jpa.JpaSystemException;

/**
 * A fixed or recurring deposit application whose account number or external id is already taken has to be refused with
 * a message that names the duplicate, on PostgreSQL as on MySQL.
 *
 * Deposit accounts are rows of m_savings_account. The service learns which unique constraint was violated from the name
 * in the database's error text, and the two databases name the constraints on that table differently. The PostgreSQL
 * texts in this test are the ones PostgreSQL 16 sent on a running instance, with the values changed to this test's.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class DepositApplicationProcessWritePlatformServiceJpaRepositoryImplDataIntegrityTest {

    private static final String ACCOUNT_NO = "FDMAN0001";
    private static final String EXTERNAL_ID = "FDEXT0001";

    private static final String DUPLICATE_ACCOUNT_NO = "error.msg.savingsaccount.duplicate.accountNo";
    private static final String DUPLICATE_EXTERNAL_ID = "error.msg.savingsaccount.duplicate.externalId";
    private static final String UNKNOWN_DATA_INTEGRITY_ISSUE = "error.msg.savingsaccount.unknown.data.integrity.issue";

    // PostgreSQL names a unique constraint that the schema does not name: <table>_<column>_key.
    private static final String POSTGRESQL_ACCOUNT_NO_TAKEN = "ERROR: duplicate key value violates unique constraint "
            + "\"m_savings_account_account_no_key\"\n  Detail: Key (account_no)=(" + ACCOUNT_NO + ") already exists.";
    private static final String POSTGRESQL_EXTERNAL_ID_TAKEN = "ERROR: duplicate key value violates unique constraint "
            + "\"m_savings_account_external_id_key\"\n  Detail: Key (external_id)=(" + EXTERNAL_ID + ") already exists.";
    private static final String POSTGRESQL_OTHER_VIOLATION = "ERROR: null value in column \"entity_id\" of relation "
            + "\"m_calendar_instance\" violates not-null constraint";

    // The names this service has always looked for on MySQL.
    private static final String MYSQL_ACCOUNT_NO_TAKEN = "Duplicate entry '" + ACCOUNT_NO + "' for key 'sa_account_no_UNIQUE'";
    private static final String MYSQL_EXTERNAL_ID_TAKEN = "Duplicate entry '" + EXTERNAL_ID + "' for key 'sa_external_id_UNIQUE'";

    @Mock
    private PlatformSecurityContext context;
    @Mock
    private FixedDepositAccountRepository fixedDepositAccountRepository;
    @Mock
    private RecurringDepositAccountRepository recurringDepositAccountRepository;
    @Mock
    private DepositAccountAssembler depositAccountAssembler;
    @Mock
    private DepositAccountDataValidator depositAccountDataValidator;
    @Mock
    private ConfigurationDomainService configurationDomainService;

    @InjectMocks
    private DepositApplicationProcessWritePlatformServiceJpaRepositoryImpl service;

    @Mock
    private JsonCommand command;
    @Mock
    private FixedDepositAccount fixedDeposit;
    @Mock
    private RecurringDepositAccount recurringDeposit;
    @Mock
    private AppUser submittedBy;

    @BeforeEach
    void setUp() {
        when(command.json()).thenReturn("{}");
        when(command.stringValueOfParameterNamed("accountNo")).thenReturn(ACCOUNT_NO);
        when(command.stringValueOfParameterNamed("externalId")).thenReturn(EXTERNAL_ID);
        when(context.authenticatedUser()).thenReturn(submittedBy);
        when(depositAccountAssembler.assembleFrom(command, submittedBy, DepositAccountType.FIXED_DEPOSIT)).thenReturn(fixedDeposit);
        when(depositAccountAssembler.assembleFrom(command, submittedBy, DepositAccountType.RECURRING_DEPOSIT)).thenReturn(recurringDeposit);
    }

    /**
     * The INSERT of the new account is refused by the database with this text. When the INSERT is sent is not what this
     * test is about, so the repository refuses the account on the call that hands it over, flushing or not.
     */
    private void givenTheDatabaseRefusesTheNewAccountWith(final String databaseErrorText) {
        when(fixedDepositAccountRepository.saveAndFlush(fixedDeposit)).thenThrow(asTheRepositoryReportsIt(databaseErrorText));
        when(recurringDepositAccountRepository.save(recurringDeposit)).thenThrow(asTheRepositoryReportsIt(databaseErrorText));
        when(recurringDepositAccountRepository.saveAndFlush(recurringDeposit)).thenThrow(asTheRepositoryReportsIt(databaseErrorText));
    }

    /**
     * What the repository throws when the database refuses a statement: Spring's translation of the JPA provider's
     * exception, with the JDBC driver's exception, which carries the database's text, as the root cause.
     */
    private static JpaSystemException asTheRepositoryReportsIt(final String databaseErrorText) {
        final SQLException fromTheDriver = new SQLException(databaseErrorText, "23505");
        return new JpaSystemException(new PersistenceException("Exception [EclipseLink-4002]: " + databaseErrorText, fromTheDriver));
    }

    private PlatformDataIntegrityException refusalOfTheFixedDepositApplication() {
        return catchThrowableOfType(PlatformDataIntegrityException.class, () -> service.submitFDApplication(command));
    }

    private PlatformDataIntegrityException refusalOfTheRecurringDepositApplication() {
        return catchThrowableOfType(PlatformDataIntegrityException.class, () -> service.submitRDApplication(command));
    }

    private static void assertRefusedAsADuplicateAccountNo(final PlatformDataIntegrityException refusal) {
        assertThat(refusal.getGlobalisationMessageCode()).isEqualTo(DUPLICATE_ACCOUNT_NO);
        assertThat(refusal.getDefaultUserMessage()).isEqualTo("Savings account with accountNo " + ACCOUNT_NO + " already exists");
        assertThat(refusal.getParameterName()).isEqualTo("accountNo");
        assertThat(refusal.getDefaultUserMessageArgs()).containsExactly(ACCOUNT_NO);
    }

    private static void assertRefusedAsADuplicateExternalId(final PlatformDataIntegrityException refusal) {
        assertThat(refusal.getGlobalisationMessageCode()).isEqualTo(DUPLICATE_EXTERNAL_ID);
        assertThat(refusal.getDefaultUserMessage()).isEqualTo("Savings account with externalId " + EXTERNAL_ID + " already exists");
        assertThat(refusal.getParameterName()).isEqualTo("externalId");
        assertThat(refusal.getDefaultUserMessageArgs()).containsExactly(EXTERNAL_ID);
    }

    @Test
    void aFixedDepositAccountNoTakenOnPostgreSqlIsRefusedAsADuplicateAccountNo() {
        givenTheDatabaseRefusesTheNewAccountWith(POSTGRESQL_ACCOUNT_NO_TAKEN);

        assertRefusedAsADuplicateAccountNo(refusalOfTheFixedDepositApplication());
    }

    @Test
    void aFixedDepositExternalIdTakenOnPostgreSqlIsRefusedAsADuplicateExternalId() {
        givenTheDatabaseRefusesTheNewAccountWith(POSTGRESQL_EXTERNAL_ID_TAKEN);

        assertRefusedAsADuplicateExternalId(refusalOfTheFixedDepositApplication());
    }

    @Test
    void aRecurringDepositAccountNoTakenOnPostgreSqlIsRefusedAsADuplicateAccountNo() {
        givenTheDatabaseRefusesTheNewAccountWith(POSTGRESQL_ACCOUNT_NO_TAKEN);

        assertRefusedAsADuplicateAccountNo(refusalOfTheRecurringDepositApplication());
    }

    @Test
    void aRecurringDepositExternalIdTakenOnPostgreSqlIsRefusedAsADuplicateExternalId() {
        givenTheDatabaseRefusesTheNewAccountWith(POSTGRESQL_EXTERNAL_ID_TAKEN);

        assertRefusedAsADuplicateExternalId(refusalOfTheRecurringDepositApplication());
    }

    @Test
    void anAccountNoTakenOnMySqlIsStillRefusedAsADuplicateAccountNo() {
        givenTheDatabaseRefusesTheNewAccountWith(MYSQL_ACCOUNT_NO_TAKEN);

        assertRefusedAsADuplicateAccountNo(refusalOfTheFixedDepositApplication());
        assertRefusedAsADuplicateAccountNo(refusalOfTheRecurringDepositApplication());
    }

    @Test
    void anExternalIdTakenOnMySqlIsStillRefusedAsADuplicateExternalId() {
        givenTheDatabaseRefusesTheNewAccountWith(MYSQL_EXTERNAL_ID_TAKEN);

        assertRefusedAsADuplicateExternalId(refusalOfTheFixedDepositApplication());
        assertRefusedAsADuplicateExternalId(refusalOfTheRecurringDepositApplication());
    }

    @Test
    void anotherViolationIsStillRefusedAsAnUnknownDataIntegrityIssue() {
        givenTheDatabaseRefusesTheNewAccountWith(POSTGRESQL_OTHER_VIOLATION);

        final PlatformDataIntegrityException refusal = refusalOfTheRecurringDepositApplication();

        assertThat(refusal.getGlobalisationMessageCode()).isEqualTo(UNKNOWN_DATA_INTEGRITY_ISSUE);
        assertThat(refusal.getParameterName()).isNull();
    }
}
