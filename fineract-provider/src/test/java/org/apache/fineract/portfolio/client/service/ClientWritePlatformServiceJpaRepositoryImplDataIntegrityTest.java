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
package org.apache.fineract.portfolio.client.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;

import com.google.gson.JsonParser;
import jakarta.persistence.PersistenceException;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;
import org.apache.fineract.infrastructure.businessdate.domain.BusinessDateType;
import org.apache.fineract.infrastructure.configuration.domain.ConfigurationDomainService;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.exception.PlatformDataIntegrityException;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.infrastructure.core.service.ExternalIdFactory;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.organisation.office.domain.Office;
import org.apache.fineract.organisation.office.domain.OfficeRepositoryWrapper;
import org.apache.fineract.portfolio.client.data.ClientDataValidator;
import org.apache.fineract.portfolio.client.domain.Client;
import org.apache.fineract.portfolio.client.domain.ClientRepositoryWrapper;
import org.apache.fineract.useradministration.domain.AppUser;
import org.junit.jupiter.api.AfterEach;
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
 * A client whose account number, external id or mobile number is already taken has to be refused with a message that
 * names the duplicate, on PostgreSQL as on MySQL.
 *
 * The service learns which unique constraint was violated from the name in the database's error text, and the two
 * databases name the constraints on m_client differently. The PostgreSQL texts in this test are the ones PostgreSQL 16
 * sent on a running instance, with the values changed to this test's.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ClientWritePlatformServiceJpaRepositoryImplDataIntegrityTest {

    private static final Long OFFICE_ID = 1L;
    private static final String ACCOUNT_NO = "CLMAN0001";
    private static final String EXTERNAL_ID = "CLEXT0001";
    private static final String MOBILE_NO = "263771000001";

    private static final String DUPLICATE_ACCOUNT_NO = "error.msg.client.duplicate.accountNo";
    private static final String DUPLICATE_EXTERNAL_ID = "error.msg.client.duplicate.externalId";
    private static final String DUPLICATE_MOBILE_NO = "error.msg.client.duplicate.mobileNo";
    private static final String UNKNOWN_DATA_INTEGRITY_ISSUE = "error.msg.client.unknown.data.integrity.issue";

    // PostgreSQL names a unique constraint that the schema does not name: <table>_<column>_key.
    private static final String POSTGRESQL_ACCOUNT_NO_TAKEN = "ERROR: duplicate key value violates unique constraint "
            + "\"m_client_account_no_key\"\n  Detail: Key (account_no)=(" + ACCOUNT_NO + ") already exists.";
    private static final String POSTGRESQL_EXTERNAL_ID_TAKEN = "ERROR: duplicate key value violates unique constraint "
            + "\"m_client_external_id_key\"\n  Detail: Key (external_id)=(" + EXTERNAL_ID + ") already exists.";
    private static final String POSTGRESQL_MOBILE_NO_TAKEN = "ERROR: duplicate key value violates unique constraint "
            + "\"m_client_mobile_no_key\"\n  Detail: Key (mobile_no)=(" + MOBILE_NO + ") already exists.";
    private static final String POSTGRESQL_OTHER_VIOLATION = "ERROR: insert or update on table \"m_client\" violates "
            + "foreign key constraint \"fkce00cab3e0dd567a\"\n  Detail: Key (office_id)=(99999) is not present in table \"m_office\".";

    // The names this service has always looked for on MySQL.
    private static final String MYSQL_ACCOUNT_NO_TAKEN = "Duplicate entry '" + ACCOUNT_NO + "' for key 'account_no_UNIQUE'";
    private static final String MYSQL_EXTERNAL_ID_TAKEN = "Duplicate entry '" + EXTERNAL_ID + "' for key 'external_id'";
    private static final String MYSQL_MOBILE_NO_TAKEN = "Duplicate entry '" + MOBILE_NO + "' for key 'mobile_no_UNIQUE'";

    @Mock
    private PlatformSecurityContext context;
    @Mock
    private ClientRepositoryWrapper clientRepository;
    @Mock
    private OfficeRepositoryWrapper officeRepositoryWrapper;
    @Mock
    private ClientDataValidator fromApiJsonDeserializer;
    @Mock
    private ConfigurationDomainService configurationDomainService;
    @Mock
    private ExternalIdFactory externalIdFactory;

    @InjectMocks
    private ClientWritePlatformServiceJpaRepositoryImpl service;

    @Mock
    private AppUser submittedBy;
    @Mock
    private Office office;

    private final JsonCommand command = JsonCommand.fromJsonElement(null, JsonParser.parseString("{\"officeId\": " + OFFICE_ID
            + ", \"legalFormId\": 1, \"firstname\": \"Tendai\", \"lastname\": \"Moyo\", \"accountNo\": \"" + ACCOUNT_NO
            + "\", \"externalId\": \"" + EXTERNAL_ID + "\", \"mobileNo\": \"" + MOBILE_NO + "\", \"active\": false, \"locale\": \"en\"}"),
            new FromJsonHelper());

    @BeforeEach
    void setUp() {
        ThreadLocalContextUtil.setBusinessDates(new HashMap<>(Map.of(BusinessDateType.BUSINESS_DATE, LocalDate.of(2026, 12, 7))));
        when(context.authenticatedUser()).thenReturn(submittedBy);
        when(officeRepositoryWrapper.findOneWithNotFoundDetection(OFFICE_ID)).thenReturn(office);
    }

    @AfterEach
    void tearDown() {
        ThreadLocalContextUtil.reset();
    }

    /** The INSERT of the new client is refused by the database with this text. */
    private void givenTheDatabaseRefusesTheNewClientWith(final String databaseErrorText) {
        doThrow(asTheRepositoryReportsIt(databaseErrorText)).when(clientRepository).saveAndFlush(any(Client.class));
    }

    /**
     * What the repository throws when the database refuses a statement: Spring's translation of the JPA provider's
     * exception, with the JDBC driver's exception, which carries the database's text, as the root cause.
     */
    private static JpaSystemException asTheRepositoryReportsIt(final String databaseErrorText) {
        final SQLException fromTheDriver = new SQLException(databaseErrorText, "23505");
        return new JpaSystemException(new PersistenceException("Exception [EclipseLink-4002]: " + databaseErrorText, fromTheDriver));
    }

    private PlatformDataIntegrityException refusalOfTheNewClient() {
        return catchThrowableOfType(PlatformDataIntegrityException.class, () -> service.createClient(command));
    }

    @Test
    void anAccountNoTakenOnPostgreSqlIsRefusedAsADuplicateAccountNo() {
        givenTheDatabaseRefusesTheNewClientWith(POSTGRESQL_ACCOUNT_NO_TAKEN);

        final PlatformDataIntegrityException refusal = refusalOfTheNewClient();

        assertThat(refusal.getGlobalisationMessageCode()).isEqualTo(DUPLICATE_ACCOUNT_NO);
        assertThat(refusal.getDefaultUserMessage()).isEqualTo("Client with accountNo `" + ACCOUNT_NO + "` already exists");
        assertThat(refusal.getParameterName()).isEqualTo("accountNo");
        assertThat(refusal.getDefaultUserMessageArgs()).containsExactly(ACCOUNT_NO);
    }

    @Test
    void anExternalIdTakenOnPostgreSqlIsRefusedAsADuplicateExternalId() {
        givenTheDatabaseRefusesTheNewClientWith(POSTGRESQL_EXTERNAL_ID_TAKEN);

        final PlatformDataIntegrityException refusal = refusalOfTheNewClient();

        assertThat(refusal.getGlobalisationMessageCode()).isEqualTo(DUPLICATE_EXTERNAL_ID);
        assertThat(refusal.getParameterName()).isEqualTo("externalId");
        assertThat(refusal.getDefaultUserMessageArgs()).containsExactly(EXTERNAL_ID);
    }

    @Test
    void aMobileNoTakenOnPostgreSqlIsRefusedAsADuplicateMobileNo() {
        givenTheDatabaseRefusesTheNewClientWith(POSTGRESQL_MOBILE_NO_TAKEN);

        final PlatformDataIntegrityException refusal = refusalOfTheNewClient();

        assertThat(refusal.getGlobalisationMessageCode()).isEqualTo(DUPLICATE_MOBILE_NO);
        assertThat(refusal.getParameterName()).isEqualTo("mobileNo");
        assertThat(refusal.getDefaultUserMessageArgs()).containsExactly(MOBILE_NO);
    }

    @Test
    void anAccountNoTakenOnMySqlIsStillRefusedAsADuplicateAccountNo() {
        givenTheDatabaseRefusesTheNewClientWith(MYSQL_ACCOUNT_NO_TAKEN);

        final PlatformDataIntegrityException refusal = refusalOfTheNewClient();

        assertThat(refusal.getGlobalisationMessageCode()).isEqualTo(DUPLICATE_ACCOUNT_NO);
        assertThat(refusal.getParameterName()).isEqualTo("accountNo");
    }

    @Test
    void anExternalIdTakenOnMySqlIsStillRefusedAsADuplicateExternalId() {
        givenTheDatabaseRefusesTheNewClientWith(MYSQL_EXTERNAL_ID_TAKEN);

        final PlatformDataIntegrityException refusal = refusalOfTheNewClient();

        assertThat(refusal.getGlobalisationMessageCode()).isEqualTo(DUPLICATE_EXTERNAL_ID);
        assertThat(refusal.getParameterName()).isEqualTo("externalId");
    }

    @Test
    void aMobileNoTakenOnMySqlIsStillRefusedAsADuplicateMobileNo() {
        givenTheDatabaseRefusesTheNewClientWith(MYSQL_MOBILE_NO_TAKEN);

        final PlatformDataIntegrityException refusal = refusalOfTheNewClient();

        assertThat(refusal.getGlobalisationMessageCode()).isEqualTo(DUPLICATE_MOBILE_NO);
        assertThat(refusal.getParameterName()).isEqualTo("mobileNo");
    }

    @Test
    void anotherViolationOnTheSameTableIsStillRefusedAsAnUnknownDataIntegrityIssue() {
        givenTheDatabaseRefusesTheNewClientWith(POSTGRESQL_OTHER_VIOLATION);

        final PlatformDataIntegrityException refusal = refusalOfTheNewClient();

        assertThat(refusal.getGlobalisationMessageCode()).isEqualTo(UNKNOWN_DATA_INTEGRITY_ISSUE);
        assertThat(refusal.getParameterName()).isNull();
    }
}
