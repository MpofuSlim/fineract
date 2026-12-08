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
package org.apache.fineract.portfolio.account.bulk.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import javax.sql.DataSource;
import org.apache.fineract.infrastructure.core.domain.FineractPlatformTenant;
import org.apache.fineract.infrastructure.core.service.Page;
import org.apache.fineract.infrastructure.core.service.PaginationHelper;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.apache.fineract.infrastructure.core.service.database.DatabaseSpecificSQLGenerator;
import org.apache.fineract.infrastructure.core.service.database.DatabaseType;
import org.apache.fineract.infrastructure.core.service.database.DatabaseTypeResolver;
import org.apache.fineract.infrastructure.core.service.database.RoutingDataSource;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.organisation.office.domain.Office;
import org.apache.fineract.portfolio.account.PortfolioAccountType;
import org.apache.fineract.portfolio.account.bulk.data.BulkTransferData;
import org.apache.fineract.portfolio.account.bulk.data.BulkTransferItemData;
import org.apache.fineract.portfolio.account.bulk.exception.BulkTransferNotFoundException;
import org.apache.fineract.portfolio.account.bulk.service.BulkTransferStore.SourceFacts;
import org.apache.fineract.portfolio.account.bulk.service.BulkTransferStore.TargetFacts;
import org.apache.fineract.useradministration.domain.AppUser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

/**
 * Runs the bulk transfer statements on the PostgreSQL version the InnBucks cell runs: the paying account's lock, its
 * office through its client or group, the accounts paid, a batch written once per reference, its payments read back
 * with whether each was undone, and the list. Nothing else executes this SQL before a cell does.
 *
 * The schema is the minimum the statements read, with m_bulk_transfer and m_bulk_transfer_item as changelog 0249
 * creates them.
 */
@Testcontainers(disabledWithoutDocker = true)
class BulkTransferSqlPostgreSQLTest {

    @Container
    private static final PostgreSQLContainer<?> DATABASE = new PostgreSQLContainer<>(DockerImageName.parse("postgres:18.3"));

    private static final OffsetDateTime NOW = OffsetDateTime.of(2026, 12, 7, 9, 15, 2, 0, ZoneOffset.UTC);
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 7);
    private static final long BRANCH = 2L;
    private static final long OTHER_BRANCH = 3L;
    private static final long PAYER = 12L;
    private static final long GROUP_ACCOUNT = 13L;
    private static final long FAR_PAYER = 14L;
    private static final long USER = 21L;

    private static DataSource dataSource;

    private JdbcTemplate jdbc;
    private BulkTransferStore store;

    @BeforeEach
    void setUp() {
        ThreadLocalContextUtil.setTenant(new FineractPlatformTenant(1L, "default", "Default", "Africa/Harare", null));
        if (dataSource == null) {
            dataSource = new SingleConnectionDataSource(DATABASE.getJdbcUrl(), DATABASE.getUsername(), DATABASE.getPassword(), true);
        }
        this.jdbc = new JdbcTemplate(dataSource);
        createSchema();
        this.store = new BulkTransferStore(this.jdbc);
    }

    @AfterEach
    void tearDown() {
        ThreadLocalContextUtil.reset();
    }

    // ---- accounts --------------------------------------------------------------------------------------------------

    @Test
    void thePayingAccountIsLockedAndFoundWithItsOfficeThroughItsClientOrGroup() {
        assertThat(this.store.lockSavingsAccount(PAYER)).isTrue();
        assertThat(this.store.lockSavingsAccount(999L)).isFalse();

        final SourceFacts payer = this.store.findSource(PAYER).orElseThrow();
        assertThat(payer).isEqualTo(new SourceFacts(PAYER, "000000012", "USD", 5L, BRANCH, ".2."));
        assertThat(payer.within(".")).isTrue();
        assertThat(payer.within(".2.")).isTrue();
        assertThat(payer.within(".3.")).isFalse();
        // a group's account has its office through the group, and no client
        assertThat(this.store.findSource(GROUP_ACCOUNT))
                .contains(new SourceFacts(GROUP_ACCOUNT, "000000013", "USD", null, OTHER_BRANCH, ".3."));
        assertThat(this.store.findSource(999L)).isEmpty();
    }

    @Test
    void anAccountPaidIsASavingsAccountOrALoanByItsOwnId() {
        assertThat(this.store.findTarget(PortfolioAccountType.SAVINGS, 88L)).contains(new TargetFacts(88L, "000000088", "USD", 6L));
        assertThat(this.store.findTarget(PortfolioAccountType.LOAN, 88L)).contains(new TargetFacts(88L, "L00000088", "ZWG", 8L));
        assertThat(this.store.findTarget(PortfolioAccountType.LOAN, 91L)).isEmpty();
        assertThat(this.store.findTarget(PortfolioAccountType.SAVINGS, GROUP_ACCOUNT))
                .hasValueSatisfying(target -> assertThat(target.clientId()).isNull());
    }

    // ---- batches ---------------------------------------------------------------------------------------------------

    @Test
    void aBatchIsWrittenOncePerReferenceOfItsPayingAccount() {
        final Long batch = payroll(PAYER, "PAYROLL-2026-12");

        assertThat(this.store.findByReference(PAYER, "PAYROLL-2026-12")).contains(batch);
        assertThat(this.store.findByReference(PAYER, "PAYROLL-2026-11")).isEmpty();
        assertThat(this.store.findByReference(FAR_PAYER, "PAYROLL-2026-12")).isEmpty();
        assertThatThrownBy(() -> payroll(PAYER, "PAYROLL-2026-12")).isInstanceOf(DuplicateKeyException.class);
        // another account may use the same reference
        payroll(FAR_PAYER, "PAYROLL-2026-12");
    }

    @Test
    void aBatchIsReadWithEachPaymentTheAccountItPaidAndWhetherItWasUndone() {
        final Long batch = payroll(PAYER, "PAYROLL-2026-12");
        this.jdbc.update("insert into m_account_transfer_details (id) values (301), (302)");
        this.jdbc
                .update("insert into m_account_transfer_transaction (id, account_transfer_details_id, is_reversed) values (1, 301, false), "
                        + "(2, 302, true)");
        this.store.insertItem(batch, 2, PortfolioAccountType.LOAN, 88L, new BigDecimal("150"), null, 302L);
        this.store.insertItem(batch, 1, PortfolioAccountType.SAVINGS, 88L, new BigDecimal("1200"), "December salary", 301L);
        assertThatThrownBy(() -> this.store.insertItem(batch, 3, PortfolioAccountType.SAVINGS, 89L, BigDecimal.ONE, null, 301L))
                .isInstanceOf(DuplicateKeyException.class);

        final BulkTransferData read = this.store.findBatch(batch, ".2.").orElseThrow();
        assertThat(read.getReference()).isEqualTo("PAYROLL-2026-12");
        assertThat(read.getDescription()).isEqualTo("Staff salaries");
        assertThat(read.getFromAccountNo()).isEqualTo("000000012");
        assertThat(read.getOfficeName()).isEqualTo("Harare Branch");
        assertThat(read.getTotalAmount()).isEqualByComparingTo("1350");
        assertThat(read.getTransferCount()).isEqualTo(2);
        assertThat(read.getTransferDate()).isEqualTo(TODAY);
        assertThat(read.getCreatedByUsername()).isEqualTo("payroll.officer");
        assertThat(read.getCreatedAt()).isAtSameInstantAs(NOW);
        assertThat(this.store.findBatch(batch, ".3.")).isEmpty();

        final List<BulkTransferItemData> items = this.store.items(batch);
        assertThat(items).extracting(BulkTransferItemData::getLegNo).containsExactly(1, 2);
        assertThat(items.get(0).getToAccountNo()).isEqualTo("000000088");
        assertThat(items.get(0).getToAccountType().getCode()).isEqualTo("accountType.savings");
        assertThat(items.get(0).getDescription()).isEqualTo("December salary");
        assertThat(items.get(0).getAccountTransferId()).isEqualTo(301L);
        assertThat(items.get(0).getReversed()).isFalse();
        // the same id as a loan is the loan's number
        assertThat(items.get(1).getToAccountNo()).isEqualTo("L00000088");
        assertThat(items.get(1).getToAccountType().getValue()).isEqualTo("Loan");
        assertThat(items.get(1).getReversed()).isTrue();
    }

    @Test
    void batchesAreListedNewestFirstInTheCallersOfficesFilteredAndPaged() {
        final Long first = payroll(PAYER, "A");
        final Long second = payroll(PAYER, "B");
        final Long far = payroll(FAR_PAYER, "C");

        final BulkTransferReadPlatformServiceImpl branch = readServiceAt(".2.");
        assertThat(ids(branch.retrieveAll(null, null, null))).containsExactly(second, first);
        assertThat(ids(branch.retrieveAll(FAR_PAYER, null, null))).isEmpty();
        final Page<BulkTransferData> page = branch.retrieveAll(PAYER, 1, 1);
        assertThat(ids(page)).containsExactly(first);
        assertThat(page.getTotalFilteredRecords()).isEqualTo(2);
        assertThat(page.getPageItems().get(0).getTransfers()).isNull();

        assertThat(ids(readServiceAt(".").retrieveAll(null, null, null))).containsExactly(far, second, first);
        assertThat(readServiceAt(".2.").retrieveOne(first).getTransfers()).isEmpty();
        assertThatThrownBy(() -> readServiceAt(".2.").retrieveOne(far)).isInstanceOf(BulkTransferNotFoundException.class);
    }

    // ---- stand-ins -------------------------------------------------------------------------------------------------

    private Long payroll(final long payer, final String reference) {
        final long office = payer == FAR_PAYER ? OTHER_BRANCH : BRANCH;
        return this.store.insertBatch(reference, "Staff salaries", payer, office, "USD", new BigDecimal("1350"), 2, TODAY, USER, NOW);
    }

    private static List<Long> ids(final Page<BulkTransferData> page) {
        return page.getPageItems().stream().map(BulkTransferData::getId).toList();
    }

    private BulkTransferReadPlatformServiceImpl readServiceAt(final String hierarchy) {
        final Office office = mock(Office.class);
        when(office.getHierarchy()).thenReturn(hierarchy);
        final AppUser user = mock(AppUser.class);
        when(user.getOffice()).thenReturn(office);
        final PlatformSecurityContext context = mock(PlatformSecurityContext.class);
        when(context.authenticatedUser()).thenReturn(user);
        final DatabaseTypeResolver resolver = mock(DatabaseTypeResolver.class);
        when(resolver.databaseType()).thenReturn(DatabaseType.POSTGRESQL);
        when(resolver.isPostgreSQL()).thenReturn(true);
        final DatabaseSpecificSQLGenerator sqlGenerator = new DatabaseSpecificSQLGenerator(resolver, mock(RoutingDataSource.class));
        return new BulkTransferReadPlatformServiceImpl(context, this.store, this.jdbc, new PaginationHelper(sqlGenerator, resolver),
                sqlGenerator);
    }

    private void createSchema() {
        for (final String table : List.of("m_bulk_transfer_item", "m_bulk_transfer", "m_account_transfer_transaction",
                "m_account_transfer_details", "m_loan", "m_savings_account", "m_group", "m_client", "m_appuser", "m_office")) {
            this.jdbc.execute("drop table if exists " + table + " cascade");
        }
        this.jdbc.execute("create table m_office (id bigint primary key, hierarchy varchar(100), name varchar(100))");
        this.jdbc.execute("create table m_appuser (id bigint primary key, username varchar(100))");
        this.jdbc.execute("create table m_client (id bigint primary key, office_id bigint not null)");
        this.jdbc.execute("create table m_group (id bigint primary key, office_id bigint not null)");
        this.jdbc.execute("create table m_savings_account (id bigint primary key, account_no varchar(20) not null, "
                + "currency_code varchar(3) not null, client_id bigint, group_id bigint)");
        this.jdbc.execute("create table m_loan (id bigint primary key, account_no varchar(20) not null, currency_code varchar(3) not null, "
                + "client_id bigint)");
        this.jdbc.execute("create table m_account_transfer_details (id bigint primary key)");
        this.jdbc.execute("create table m_account_transfer_transaction (id bigint primary key, account_transfer_details_id bigint, "
                + "is_reversed boolean not null)");
        this.jdbc.execute("create table m_bulk_transfer (id bigint generated by default as identity primary key, "
                + "reference varchar(50) not null, description varchar(500), "
                + "from_savings_account_id bigint not null references m_savings_account (id), office_id bigint not null references m_office (id), "
                + "currency_code varchar(3) not null, total_amount decimal(19, 6) not null, transfer_count int not null, "
                + "transfer_date date not null, created_by bigint not null references m_appuser (id), "
                + "created_on_utc timestamp with time zone not null, "
                + "constraint uk_m_bulk_transfer_account_reference unique (from_savings_account_id, reference))");
        this.jdbc.execute("create table m_bulk_transfer_item (id bigint generated by default as identity primary key, "
                + "bulk_transfer_id bigint not null references m_bulk_transfer (id), leg_no int not null, to_account_type smallint not null, "
                + "to_account_id bigint not null, amount decimal(19, 6) not null, description varchar(100), "
                + "account_transfer_details_id bigint not null references m_account_transfer_details (id), "
                + "constraint uk_m_bulk_transfer_item_leg unique (bulk_transfer_id, leg_no), "
                + "constraint uk_m_bulk_transfer_item_transfer unique (account_transfer_details_id))");

        this.jdbc.update("insert into m_office (id, hierarchy, name) values (1, '.', 'Head Office'), (?, '.2.', 'Harare Branch'), "
                + "(?, '.3.', 'Bulawayo Branch')", BRANCH, OTHER_BRANCH);
        this.jdbc.update("insert into m_appuser (id, username) values (?, 'payroll.officer')", USER);
        this.jdbc.update("insert into m_client (id, office_id) values (5, ?), (6, ?), (8, ?), (9, ?)", BRANCH, BRANCH, BRANCH,
                OTHER_BRANCH);
        this.jdbc.update("insert into m_group (id, office_id) values (30, ?)", OTHER_BRANCH);
        this.jdbc.update("insert into m_savings_account (id, account_no, currency_code, client_id, group_id) values "
                + "(?, '000000012', 'USD', 5, null), (?, '000000013', 'USD', null, 30), (?, '000000014', 'USD', 9, null), "
                + "(88, '000000088', 'USD', 6, null)", PAYER, GROUP_ACCOUNT, FAR_PAYER);
        this.jdbc.update("insert into m_loan (id, account_no, currency_code, client_id) values (88, 'L00000088', 'ZWG', 8)");
    }
}
