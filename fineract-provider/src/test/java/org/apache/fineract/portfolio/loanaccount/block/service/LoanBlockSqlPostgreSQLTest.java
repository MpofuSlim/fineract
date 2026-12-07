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
package org.apache.fineract.portfolio.loanaccount.block.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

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
import org.apache.fineract.portfolio.loanaccount.block.LoanBlockSide;
import org.apache.fineract.portfolio.loanaccount.block.data.LoanBlockData;
import org.apache.fineract.portfolio.loanaccount.block.data.LoanBlockSummaryData;
import org.apache.fineract.portfolio.loanaccount.block.exception.LoanBlockLoanNotFoundException;
import org.apache.fineract.portfolio.loanaccount.block.service.LoanBlockStore.StandingBlock;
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
 * Runs the loan block SQL on the PostgreSQL version the InnBucks cell runs: the one-standing-block-per-side key, the
 * office scoping, and the arrears rule's two set statements. Nothing else executes this SQL before a cell does.
 *
 * The schema is the minimum the statements read, with m_loan_block as changelog 0242 creates it.
 */
@Testcontainers(disabledWithoutDocker = true)
class LoanBlockSqlPostgreSQLTest {

    @Container
    private static final PostgreSQLContainer<?> DATABASE = new PostgreSQLContainer<>(DockerImageName.parse("postgres:18.3"));

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 7);
    private static final OffsetDateTime NOW = OffsetDateTime.of(2026, 12, 7, 8, 15, 30, 0, ZoneOffset.UTC);
    private static final long USER = 70L;
    private static final long OTHER_USER = 71L;

    private static final long HEAD_OFFICE = 1L;
    private static final long BRANCH = 2L;
    private static final long OTHER_BRANCH = 3L;

    private static DataSource dataSource;

    private JdbcTemplate jdbc;
    private LoanBlockStore store;
    private PlatformSecurityContext context;
    private LoanBlockReadPlatformServiceImpl readService;

    @BeforeEach
    void setUp() {
        ThreadLocalContextUtil.setTenant(new FineractPlatformTenant(1L, "default", "Default", "Africa/Harare", null));
        if (dataSource == null) {
            dataSource = new SingleConnectionDataSource(DATABASE.getJdbcUrl(), DATABASE.getUsername(), DATABASE.getPassword(), true);
        }
        this.jdbc = new JdbcTemplate(dataSource);
        createSchema();

        this.store = new LoanBlockStore(this.jdbc);

        final DatabaseTypeResolver resolver = mock(DatabaseTypeResolver.class);
        when(resolver.databaseType()).thenReturn(DatabaseType.POSTGRESQL);
        when(resolver.isPostgreSQL()).thenReturn(true);
        final DatabaseSpecificSQLGenerator sqlGenerator = new DatabaseSpecificSQLGenerator(resolver, mock(RoutingDataSource.class));
        this.context = mock(PlatformSecurityContext.class);
        signInAt(".");
        this.readService = new LoanBlockReadPlatformServiceImpl(this.context, this.store, this.jdbc,
                new PaginationHelper(sqlGenerator, resolver), sqlGenerator);
    }

    @AfterEach
    void tearDown() {
        ThreadLocalContextUtil.reset();
    }

    // ---- which loans a caller can reach ---------------------------------------------------------------------------

    @Test
    void aLoanIsFoundThroughItsClientsOfficeOrItsGroupsOffice() {
        clientLoan(31, 300, 11, BRANCH);
        groupLoan(32, 300, 21, OTHER_BRANCH);

        assertThat(this.store.findLoan(31L, ".")).hasValueSatisfying(loan -> {
            assertThat(loan.accountNo()).isEqualTo("000000031");
            assertThat(loan.statusId()).isEqualTo(300);
            assertThat(loan.clientId()).isEqualTo(11L);
            assertThat(loan.groupId()).isNull();
            assertThat(loan.officeId()).isEqualTo(BRANCH);
        });
        assertThat(this.store.findLoan(32L, ".")).hasValueSatisfying(loan -> {
            assertThat(loan.clientId()).isNull();
            assertThat(loan.groupId()).isEqualTo(21L);
            assertThat(loan.officeId()).isEqualTo(OTHER_BRANCH);
        });
    }

    @Test
    void aBranchUserReachesOnlyTheirOwnBranchsLoans() {
        clientLoan(31, 300, 11, BRANCH);

        assertThat(this.store.findLoan(31L, ".2.")).isPresent();
        assertThat(this.store.findLoan(31L, ".3.")).isEmpty();
        assertThat(this.store.findLoan(999L, ".")).isEmpty();

        signInAt(".3.");
        assertThatThrownBy(() -> this.readService.retrieveForLoan(31L)).isInstanceOf(LoanBlockLoanNotFoundException.class);
    }

    // ---- one standing block per side -------------------------------------------------------------------------------

    @Test
    void aSideHoldsOneStandingBlockHoweverManyAreReleased() {
        clientLoan(31, 300, 11, BRANCH);

        this.store.insert(31L, LoanBlockSide.DEBIT, false, "first", TODAY, NOW, USER);
        assertThat(this.store.isBlocked(31L, LoanBlockSide.DEBIT)).isTrue();
        assertThat(this.store.isBlocked(31L, LoanBlockSide.CREDIT)).isFalse();

        // the database refuses a second standing block on the same side, whatever the application checked first
        assertThatThrownBy(() -> this.store.insert(31L, LoanBlockSide.DEBIT, true, "second", TODAY, NOW, null))
                .isInstanceOf(DuplicateKeyException.class);

        // the other side is free
        this.store.insert(31L, LoanBlockSide.CREDIT, false, "credit", TODAY, NOW, USER);

        final StandingBlock debit = this.store.standingBlocks(31L).get(0);
        assertThat(debit.side()).isEqualTo(LoanBlockSide.DEBIT);
        assertThat(this.store.release(debit.id(), "lifted", TODAY, NOW, OTHER_USER)).isEqualTo(1);
        // releasing it again changes nothing
        assertThat(this.store.release(debit.id(), "lifted twice", TODAY.plusDays(1), NOW, USER)).isZero();
        assertThat(this.store.isBlocked(31L, LoanBlockSide.DEBIT)).isFalse();

        // and the side can be blocked again, any number of times
        this.store.insert(31L, LoanBlockSide.DEBIT, false, "again", TODAY, NOW, USER);
        this.store.release(this.store.standingBlocks(31L).get(0).id(), "lifted again", TODAY, NOW, USER);
        this.store.insert(31L, LoanBlockSide.DEBIT, false, "third time", TODAY, NOW, USER);

        assertThat(this.store.standingBlocks(31L)).extracting(StandingBlock::side).containsExactly(LoanBlockSide.DEBIT,
                LoanBlockSide.CREDIT);
    }

    @Test
    void theHistoryShowsStandingBlocksFirstAndWhoDidWhat() {
        clientLoan(31, 300, 11, BRANCH);
        this.store.insert(31L, LoanBlockSide.DEBIT, false, "Court order 44/26", TODAY.minusDays(3), NOW.minusDays(3), USER);
        this.store.release(this.store.standingBlocks(31L).get(0).id(), "Order lifted", TODAY.minusDays(1), NOW.minusDays(1), OTHER_USER);
        this.store.insert(31L, LoanBlockSide.CREDIT, false, "Estate claim", TODAY, NOW, OTHER_USER);

        final LoanBlockSummaryData summary = this.readService.retrieveForLoan(31L);

        assertThat(summary.isDebitBlocked()).isFalse();
        assertThat(summary.isCreditBlocked()).isTrue();
        assertThat(summary.getStatus().getId()).isEqualTo(500L);
        assertThat(summary.getBlocks()).hasSize(2);

        final LoanBlockData standing = summary.getBlocks().get(0);
        assertThat(standing.isActive()).isTrue();
        assertThat(standing.getSide().getValue()).isEqualTo("Credit");
        assertThat(standing.getReasonForBlock()).isEqualTo("Estate claim");
        assertThat(standing.getBlockedByUsername()).isEqualTo("auditor");
        assertThat(standing.getBlockedOnDate()).isEqualTo(TODAY);
        assertThat(standing.getBlockedAt().toInstant()).isEqualTo(NOW.toInstant());
        assertThat(standing.getReleasedOnDate()).isNull();
        assertThat(standing.getReleasedAt()).isNull();
        assertThat(standing.getReleasedByUserId()).isNull();
        // the loan and client are for the bank-wide list only
        assertThat(standing.getLoanAccountNo()).isNull();

        final LoanBlockData released = summary.getBlocks().get(1);
        assertThat(released.isActive()).isFalse();
        assertThat(released.getReasonForBlock()).isEqualTo("Court order 44/26");
        assertThat(released.getBlockedByUserId()).isEqualTo(USER);
        assertThat(released.getBlockedByUsername()).isEqualTo("credit.control");
        assertThat(released.getReasonForUnblock()).isEqualTo("Order lifted");
        assertThat(released.getReleasedOnDate()).isEqualTo(TODAY.minusDays(1));
        assertThat(released.getReleasedByUsername()).isEqualTo("auditor");
    }

    @Test
    void aLoanNeverBlockedReadsAsNotBlocked() {
        clientLoan(31, 300, 11, BRANCH);

        final LoanBlockSummaryData summary = this.readService.retrieveForLoan(31L);

        assertThat(summary.isDebitBlocked()).isFalse();
        assertThat(summary.isCreditBlocked()).isFalse();
        assertThat(summary.getStatus().getId()).isZero();
        assertThat(summary.getBlocks()).isEmpty();
    }

    // ---- the arrears rule -----------------------------------------------------------------------------------------

    @Test
    void theRuleBlocksDebitsOnActiveLoansOverdueSinceTheCutoffAndLiftsThemWhenTheyCatchUp() {
        final LocalDate cutoff = TODAY.minusDays(90);
        clientLoan(31, 300, 11, BRANCH);
        overdueSince(31, cutoff.minusDays(10)); // in arrears 100 days: blocked
        clientLoan(32, 300, 12, BRANCH);
        overdueSince(32, cutoff); // exactly 90 days: blocked
        clientLoan(33, 300, 13, BRANCH);
        overdueSince(33, cutoff.plusDays(1)); // 89 days: not yet
        clientLoan(34, 600, 14, BRANCH);
        overdueSince(34, cutoff.minusDays(200)); // closed: never
        clientLoan(35, 300, 15, BRANCH);
        overdueSince(35, cutoff.minusDays(30));
        this.store.insert(35L, LoanBlockSide.DEBIT, false, "Fraud investigation", TODAY.minusDays(5), NOW, USER); // a
                                                                                                                  // person's
                                                                                                                  // block
        clientLoan(36, 300, 16, BRANCH);
        overdueSince(36, cutoff.minusDays(5));
        this.store.insert(36L, LoanBlockSide.CREDIT, false, "Estate claim", TODAY, NOW, USER); // the other side only
        clientLoan(37, 300, 17, BRANCH); // no arrears row at all

        final int blocked = this.store.blockDebitsOnLoansOverdueSince(cutoff, "In arrears for 90 days or more (credit policy)", TODAY, NOW);

        assertThat(blocked).isEqualTo(3);
        assertThat(automaticDebitBlocks()).containsExactly(31L, 32L, 36L);
        assertThat(this.store.isBlocked(33L, LoanBlockSide.DEBIT)).isFalse();
        assertThat(this.store.isBlocked(34L, LoanBlockSide.DEBIT)).isFalse();
        assertThat(this.store.isBlocked(37L, LoanBlockSide.DEBIT)).isFalse();
        // the person's block on 35 is still the only one there, and still theirs
        assertThat(this.store.standingBlocks(35L)).containsExactly(new StandingBlockOf(LoanBlockSide.DEBIT, false).on(this.store, 35L));

        // run again the same day: nothing new
        assertThat(this.store.blockDebitsOnLoansOverdueSince(cutoff, "again", TODAY, NOW)).isZero();

        // 31 pays up (no arrears row), 32 partly (overdue since a later date), 36 is closed
        this.jdbc.update("delete from m_loan_arrears_aging where loan_id = 31");
        this.jdbc.update("update m_loan_arrears_aging set overdue_since_date_derived = ? where loan_id = 32", cutoff.plusDays(20));
        this.jdbc.update("update m_loan set loan_status_id = 600 where id = 36");
        // and 35's arrears are cleared too: the rule must leave the person's block alone
        this.jdbc.update("delete from m_loan_arrears_aging where loan_id = 35");

        final int released = this.store.releaseAutomaticBlocksNoLongerDue(cutoff, "No longer in arrears beyond the limit",
                TODAY.plusDays(1), NOW.plusDays(1));

        assertThat(released).isEqualTo(3);
        assertThat(automaticDebitBlocks()).isEmpty();
        assertThat(this.store.isBlocked(35L, LoanBlockSide.DEBIT)).isTrue();
        assertThat(this.store.isBlocked(36L, LoanBlockSide.CREDIT)).isTrue();

        final LoanBlockData lifted = this.store.history(31L).get(0);
        assertThat(lifted.isActive()).isFalse();
        assertThat(lifted.isAutomatic()).isTrue();
        assertThat(lifted.getBlockedByUserId()).isNull();
        assertThat(lifted.getReasonForUnblock()).isEqualTo("No longer in arrears beyond the limit");
        assertThat(lifted.getReleasedOnDate()).isEqualTo(TODAY.plusDays(1));
        assertThat(lifted.getReleasedByUserId()).isNull();
    }

    @Test
    void aLoanStillOverdueKeepsItsAutomaticBlock() {
        final LocalDate cutoff = TODAY.minusDays(90);
        clientLoan(31, 300, 11, BRANCH);
        overdueSince(31, cutoff.minusDays(10));
        this.store.blockDebitsOnLoansOverdueSince(cutoff, "rule", TODAY, NOW);

        assertThat(this.store.releaseAutomaticBlocksNoLongerDue(cutoff.plusDays(1), "x", TODAY.plusDays(1), NOW)).isZero();
        assertThat(automaticDebitBlocks()).containsExactly(31L);
    }

    @Test
    void switchingTheRuleOffLiftsItsBlocksAndOnlyItsBlocks() {
        final LocalDate cutoff = TODAY.minusDays(90);
        clientLoan(31, 300, 11, BRANCH);
        overdueSince(31, cutoff.minusDays(10));
        clientLoan(32, 300, 12, BRANCH);
        this.store.insert(32L, LoanBlockSide.DEBIT, false, "Fraud investigation", TODAY, NOW, USER);
        this.store.blockDebitsOnLoansOverdueSince(cutoff, "rule", TODAY, NOW);

        assertThat(this.store.releaseAllAutomaticBlocks("The arrears rule is switched off", TODAY, NOW)).isEqualTo(1);

        assertThat(this.store.isBlocked(31L, LoanBlockSide.DEBIT)).isFalse();
        assertThat(this.store.isBlocked(32L, LoanBlockSide.DEBIT)).isTrue();
    }

    // ---- the bank-wide list -----------------------------------------------------------------------------------------

    @Test
    void theListShowsStandingBlocksOfTheCallersOfficesNewestFirst() {
        clientLoan(31, 300, 11, BRANCH);
        clientLoan(32, 300, 12, OTHER_BRANCH);
        groupLoan(33, 300, 21, BRANCH);
        this.store.insert(31L, LoanBlockSide.DEBIT, false, "Fraud investigation", TODAY, NOW, USER);
        this.store.insert(32L, LoanBlockSide.CREDIT, false, "Estate claim", TODAY, NOW, USER);
        this.store.insert(33L, LoanBlockSide.DEBIT, true, "In arrears", TODAY, NOW, null);
        this.store.insert(31L, LoanBlockSide.CREDIT, false, "released one", TODAY, NOW, USER);
        this.store.release(this.store.standingBlocks(31L).get(1).id(), "lifted", TODAY, NOW, USER);

        final Page<LoanBlockData> all = this.readService.retrieveStandingBlocks(null, null, null, null);
        assertThat(all.getTotalFilteredRecords()).isEqualTo(3);
        assertThat(all.getPageItems()).extracting(LoanBlockData::getLoanId).containsExactly(33L, 32L, 31L);
        final LoanBlockData first = all.getPageItems().get(2);
        assertThat(first.getLoanAccountNo()).isEqualTo("000000031");
        assertThat(first.getClientId()).isEqualTo(11L);
        assertThat(first.getClientName()).isEqualTo("Client 11");
        assertThat(first.getOfficeId()).isEqualTo(BRANCH);
        assertThat(first.getOfficeName()).isEqualTo("Branch");
        // a group loan has no client
        assertThat(all.getPageItems().get(0).getClientId()).isNull();
        assertThat(all.getPageItems().get(0).getOfficeName()).isEqualTo("Branch");

        assertThat(this.readService.retrieveStandingBlocks(LoanBlockSide.DEBIT, null, null, null).getPageItems())
                .extracting(LoanBlockData::getLoanId).containsExactly(33L, 31L);
        assertThat(this.readService.retrieveStandingBlocks(null, true, null, null).getPageItems()).extracting(LoanBlockData::getLoanId)
                .containsExactly(33L);
        assertThat(this.readService.retrieveStandingBlocks(LoanBlockSide.DEBIT, false, null, null).getPageItems())
                .extracting(LoanBlockData::getLoanId).containsExactly(31L);

        // a page of one, with the total still the whole result
        final Page<LoanBlockData> second = this.readService.retrieveStandingBlocks(null, null, 1, 1);
        assertThat(second.getTotalFilteredRecords()).isEqualTo(3);
        assertThat(second.getPageItems()).extracting(LoanBlockData::getLoanId).containsExactly(32L);

        signInAt(".3.");
        assertThat(this.readService.retrieveStandingBlocks(null, null, null, null).getPageItems()).extracting(LoanBlockData::getLoanId)
                .containsExactly(32L);
    }

    @Test
    void theListIsNeverUnbounded() {
        assertThat(LoanBlockReadPlatformServiceImpl.pageSize(null)).isEqualTo(50);
        assertThat(LoanBlockReadPlatformServiceImpl.pageSize(0)).isEqualTo(50);
        assertThat(LoanBlockReadPlatformServiceImpl.pageSize(-5)).isEqualTo(50);
        assertThat(LoanBlockReadPlatformServiceImpl.pageSize(20)).isEqualTo(20);
        assertThat(LoanBlockReadPlatformServiceImpl.pageSize(100000)).isEqualTo(200);
    }

    // ---- fixtures
    // ----------------------------------------------------------------------------------------------------

    /** A standing block's side and kind, looked up by id so two records can be compared whole. */
    private record StandingBlockOf(LoanBlockSide side, boolean automatic) {

        StandingBlock on(final LoanBlockStore store, final long loanId) {
            final Long id = store.standingBlocks(loanId).stream().filter(block -> block.side() == this.side).findFirst().orElseThrow().id();
            return new StandingBlock(id, this.side, this.automatic);
        }
    }

    private List<Long> automaticDebitBlocks() {
        return this.jdbc.queryForList(
                "select loan_id from m_loan_block where active_key = 1 and is_automatic = true and block_side = 1 order by loan_id",
                Long.class);
    }

    private void signInAt(final String hierarchy) {
        final Office office = mock(Office.class);
        when(office.getHierarchy()).thenReturn(hierarchy);
        final AppUser user = mock(AppUser.class);
        when(user.getOffice()).thenReturn(office);
        when(this.context.authenticatedUser()).thenReturn(user);
    }

    private void clientLoan(final long loanId, final int status, final long clientId, final long officeId) {
        this.jdbc.update("insert into m_client (id, office_id, display_name) values (?, ?, ?)", clientId, officeId, "Client " + clientId);
        this.jdbc.update("insert into m_loan (id, account_no, client_id, group_id, loan_status_id) values (?, ?, ?, null, ?)", loanId,
                String.format("%09d", loanId), clientId, status);
    }

    private void groupLoan(final long loanId, final int status, final long groupId, final long officeId) {
        this.jdbc.update("insert into m_group (id, office_id, display_name) values (?, ?, ?)", groupId, officeId, "Group " + groupId);
        this.jdbc.update("insert into m_loan (id, account_no, client_id, group_id, loan_status_id) values (?, ?, null, ?, ?)", loanId,
                String.format("%09d", loanId), groupId, status);
    }

    private void overdueSince(final long loanId, final LocalDate since) {
        this.jdbc.update("insert into m_loan_arrears_aging (loan_id, overdue_since_date_derived) values (?, ?)", loanId, since);
    }

    private void createSchema() {
        for (final String table : List.of("m_loan_block", "m_loan_arrears_aging", "m_loan", "m_group", "m_client", "m_appuser",
                "m_office")) {
            this.jdbc.execute("DROP TABLE IF EXISTS " + table);
        }
        this.jdbc.execute("CREATE TABLE m_office (id BIGINT PRIMARY KEY, name VARCHAR(100), hierarchy VARCHAR(100))");
        this.jdbc.execute("CREATE TABLE m_appuser (id BIGINT PRIMARY KEY, username VARCHAR(100))");
        this.jdbc.execute("CREATE TABLE m_client (id BIGINT PRIMARY KEY, office_id BIGINT, display_name VARCHAR(100))");
        this.jdbc.execute("CREATE TABLE m_group (id BIGINT PRIMARY KEY, office_id BIGINT, display_name VARCHAR(100))");
        this.jdbc.execute("CREATE TABLE m_loan (id BIGINT PRIMARY KEY, account_no VARCHAR(20), client_id BIGINT, group_id BIGINT,"
                + " loan_status_id SMALLINT)");
        this.jdbc.execute("CREATE TABLE m_loan_arrears_aging (loan_id BIGINT PRIMARY KEY, overdue_since_date_derived DATE)");
        // as changelog 0242 creates it on PostgreSQL
        this.jdbc.execute("CREATE TABLE m_loan_block (id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, loan_id BIGINT NOT NULL"
                + " REFERENCES m_loan (id), block_side SMALLINT NOT NULL, active_key SMALLINT, is_automatic BOOLEAN DEFAULT FALSE NOT NULL,"
                + " reason_for_block VARCHAR(500) NOT NULL, blocked_on_date DATE NOT NULL,"
                + " blocked_on_utc TIMESTAMP WITH TIME ZONE NOT NULL, blocked_by BIGINT REFERENCES m_appuser (id),"
                + " reason_for_unblock VARCHAR(500), released_on_date DATE, released_on_utc TIMESTAMP WITH TIME ZONE,"
                + " released_by BIGINT REFERENCES m_appuser (id),"
                + " CONSTRAINT uk_m_loan_block_one_active_per_side UNIQUE (loan_id, block_side, active_key))");

        this.jdbc.update("insert into m_office (id, name, hierarchy) values (?, 'Head Office', '.'), (?, 'Branch', '.2.'), "
                + "(?, 'Other Branch', '.3.')", HEAD_OFFICE, BRANCH, OTHER_BRANCH);
        this.jdbc.update("insert into m_appuser (id, username) values (?, 'credit.control'), (?, 'auditor')", USER, OTHER_USER);
    }
}
