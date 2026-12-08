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
package org.apache.fineract.portfolio.loanaccount.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.Mockito.when;

import jakarta.persistence.PersistenceException;
import java.sql.SQLException;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.exception.PlatformDataIntegrityException;
import org.apache.fineract.portfolio.loanaccount.domain.Loan;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepository;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepositoryWrapper;
import org.apache.fineract.portfolio.loanaccount.serialization.LoanApplicationValidator;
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
 * A loan application whose account number or external id is already taken has to be refused with a message that names
 * the duplicate, on PostgreSQL as on MySQL.
 *
 * The service learns which unique constraint was violated from the name in the database's error text, and the two
 * databases name the constraints on m_loan differently. The PostgreSQL texts in this test are the ones PostgreSQL 16
 * sent on a running instance, with the values changed to this test's.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class LoanApplicationWritePlatformServiceJpaRepositoryImplDataIntegrityTest {

    private static final Long LOAN_ID = 1L;
    private static final String ACCOUNT_NO = "LNMAN0001";
    private static final String EXTERNAL_ID = "LNEXT0001";

    private static final String DUPLICATE_ACCOUNT_NO = "error.msg.loan.duplicate.accountNo";
    private static final String DUPLICATE_EXTERNAL_ID = "error.msg.loan.duplicate.externalId";
    private static final String UNKNOWN_DATA_INTEGRITY_ISSUE = "error.msg.unknown.data.integrity.issue";

    // PostgreSQL names a unique constraint that the schema does not name: <table>_<column>_key.
    private static final String POSTGRESQL_ACCOUNT_NO_TAKEN = "ERROR: duplicate key value violates unique constraint "
            + "\"m_loan_account_no_key\"\n  Detail: Key (account_no)=(" + ACCOUNT_NO + ") already exists.";
    private static final String POSTGRESQL_EXTERNAL_ID_TAKEN = "ERROR: duplicate key value violates unique constraint "
            + "\"m_loan_external_id_key\"\n  Detail: Key (external_id)=(" + EXTERNAL_ID + ") already exists.";
    private static final String POSTGRESQL_OTHER_VIOLATION = "ERROR: insert or update on table \"m_loan\" violates "
            + "foreign key constraint \"fkb6f935d87179a0cb\"\n  Detail: Key (client_id)=(99999) is not present in table \"m_client\".";

    // The names this service has always looked for on MySQL.
    private static final String MYSQL_ACCOUNT_NO_TAKEN = "Duplicate entry '" + ACCOUNT_NO + "' for key 'loan_account_no_UNIQUE'";
    private static final String MYSQL_EXTERNAL_ID_TAKEN = "Duplicate entry '" + EXTERNAL_ID + "' for key 'loan_externalid_UNIQUE'";

    @Mock
    private LoanApplicationValidator loanApplicationValidator;
    @Mock
    private LoanAssembler loanAssembler;
    @Mock
    private LoanRepositoryWrapper loanRepositoryWrapper;
    @Mock
    private LoanRepository loanRepository;

    @InjectMocks
    private LoanApplicationWritePlatformServiceJpaRepositoryImpl service;

    @Mock
    private JsonCommand command;
    @Mock
    private Loan loan;

    @BeforeEach
    void setUp() {
        when(command.stringValueOfParameterNamed("accountNo")).thenReturn(ACCOUNT_NO);
        when(command.stringValueOfParameterNamed("externalId")).thenReturn(EXTERNAL_ID);
        when(loanAssembler.assembleFrom(command)).thenReturn(loan);
        when(loanRepositoryWrapper.findOneWithNotFoundDetection(LOAN_ID, true)).thenReturn(loan);
    }

    /**
     * The INSERT of the new loan, or the UPDATE of the modified one, is refused by the database with this text. Submit
     * hands the loan over through the wrapper and modify through the repository.
     */
    private void givenTheDatabaseRefusesTheLoanWith(final String databaseErrorText) {
        when(loanRepositoryWrapper.saveAndFlush(loan)).thenThrow(asTheRepositoryReportsIt(databaseErrorText));
        when(loanRepository.saveAndFlush(loan)).thenThrow(asTheRepositoryReportsIt(databaseErrorText));
    }

    /**
     * What the repository throws when the database refuses a statement: Spring's translation of the JPA provider's
     * exception, with the JDBC driver's exception, which carries the database's text, as the root cause.
     */
    private static JpaSystemException asTheRepositoryReportsIt(final String databaseErrorText) {
        final SQLException fromTheDriver = new SQLException(databaseErrorText, "23505");
        return new JpaSystemException(new PersistenceException("Exception [EclipseLink-4002]: " + databaseErrorText, fromTheDriver));
    }

    private PlatformDataIntegrityException refusalOfTheApplication() {
        return catchThrowableOfType(PlatformDataIntegrityException.class, () -> service.submitApplication(command));
    }

    private PlatformDataIntegrityException refusalOfTheModification() {
        return catchThrowableOfType(PlatformDataIntegrityException.class, () -> service.modifyApplication(LOAN_ID, command));
    }

    private static void assertRefusedAsADuplicateAccountNo(final PlatformDataIntegrityException refusal) {
        assertThat(refusal.getGlobalisationMessageCode()).isEqualTo(DUPLICATE_ACCOUNT_NO);
        assertThat(refusal.getDefaultUserMessage()).isEqualTo("Loan with accountNo `" + ACCOUNT_NO + "` already exists");
        assertThat(refusal.getParameterName()).isEqualTo("accountNo");
        assertThat(refusal.getDefaultUserMessageArgs()).containsExactly(ACCOUNT_NO);
    }

    private static void assertRefusedAsADuplicateExternalId(final PlatformDataIntegrityException refusal) {
        assertThat(refusal.getGlobalisationMessageCode()).isEqualTo(DUPLICATE_EXTERNAL_ID);
        assertThat(refusal.getDefaultUserMessage()).isEqualTo("Loan with externalId `" + EXTERNAL_ID + "` already exists");
        assertThat(refusal.getParameterName()).isEqualTo("externalId");
        assertThat(refusal.getDefaultUserMessageArgs()).containsExactly(EXTERNAL_ID);
    }

    @Test
    void anAccountNoTakenOnPostgreSqlIsRefusedAsADuplicateAccountNo() {
        givenTheDatabaseRefusesTheLoanWith(POSTGRESQL_ACCOUNT_NO_TAKEN);

        assertRefusedAsADuplicateAccountNo(refusalOfTheApplication());
    }

    @Test
    void anExternalIdTakenOnPostgreSqlIsRefusedAsADuplicateExternalId() {
        givenTheDatabaseRefusesTheLoanWith(POSTGRESQL_EXTERNAL_ID_TAKEN);

        assertRefusedAsADuplicateExternalId(refusalOfTheApplication());
    }

    @Test
    void aModificationToAnExternalIdTakenOnPostgreSqlIsRefusedAsADuplicateExternalId() {
        givenTheDatabaseRefusesTheLoanWith(POSTGRESQL_EXTERNAL_ID_TAKEN);

        assertRefusedAsADuplicateExternalId(refusalOfTheModification());
    }

    @Test
    void anAccountNoTakenOnMySqlIsStillRefusedAsADuplicateAccountNo() {
        givenTheDatabaseRefusesTheLoanWith(MYSQL_ACCOUNT_NO_TAKEN);

        assertRefusedAsADuplicateAccountNo(refusalOfTheApplication());
    }

    @Test
    void anExternalIdTakenOnMySqlIsStillRefusedAsADuplicateExternalId() {
        givenTheDatabaseRefusesTheLoanWith(MYSQL_EXTERNAL_ID_TAKEN);

        assertRefusedAsADuplicateExternalId(refusalOfTheApplication());
    }

    @Test
    void anotherViolationOnTheSameTableIsStillRefusedAsAnUnknownDataIntegrityIssue() {
        givenTheDatabaseRefusesTheLoanWith(POSTGRESQL_OTHER_VIOLATION);

        final PlatformDataIntegrityException refusal = refusalOfTheApplication();

        assertThat(refusal.getGlobalisationMessageCode()).isEqualTo(UNKNOWN_DATA_INTEGRITY_ISSUE);
        assertThat(refusal.getParameterName()).isNull();
    }
}
