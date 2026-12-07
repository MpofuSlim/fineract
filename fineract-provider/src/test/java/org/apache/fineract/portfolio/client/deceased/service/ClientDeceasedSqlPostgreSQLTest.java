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
package org.apache.fineract.portfolio.client.deceased.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import javax.sql.DataSource;
import org.apache.fineract.infrastructure.businessdate.domain.BusinessDateType;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.domain.FineractPlatformTenant;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.infrastructure.core.service.Page;
import org.apache.fineract.infrastructure.core.service.PaginationHelper;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.apache.fineract.infrastructure.core.service.database.DatabaseSpecificSQLGenerator;
import org.apache.fineract.infrastructure.core.service.database.DatabaseType;
import org.apache.fineract.infrastructure.core.service.database.DatabaseTypeResolver;
import org.apache.fineract.infrastructure.core.service.database.RoutingDataSource;
import org.apache.fineract.infrastructure.event.business.service.BusinessEventNotifierService;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.organisation.office.domain.Office;
import org.apache.fineract.portfolio.client.deceased.data.ClientDeceasedAccountData;
import org.apache.fineract.portfolio.client.deceased.data.ClientDeceasedFlagData;
import org.apache.fineract.portfolio.client.deceased.data.ClientDeceasedSummaryData;
import org.apache.fineract.portfolio.client.deceased.exception.ClientDeceasedException;
import org.apache.fineract.portfolio.client.deceased.exception.ClientDeceasedStateException;
import org.apache.fineract.portfolio.client.exception.ClientNotFoundException;
import org.apache.fineract.portfolio.loanaccount.block.LoanBlockSide;
import org.apache.fineract.portfolio.loanaccount.block.service.LoanBlockStore;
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
 * Runs the deceased flag on the PostgreSQL version the InnBucks cell runs: what a flag blocks and what removing it
 * gives back, the one-standing-flag key, the office scoping, and the two row locks that keep a flag and a new account
 * from passing each other. Nothing else executes this SQL before a cell does.
 *
 * The schema is the minimum the statements read, with the flag's two tables as changelog 0243 creates them and
 * m_loan_block as changelog 0242 does.
 */
@Testcontainers(disabledWithoutDocker = true)
class ClientDeceasedSqlPostgreSQLTest {

    @Container
    private static final PostgreSQLContainer<?> DATABASE = new PostgreSQLContainer<>(DockerImageName.parse("postgres:18.3"));

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 7);
    private static final OffsetDateTime NOW = OffsetDateTime.of(2026, 12, 7, 8, 15, 30, 0, ZoneOffset.UTC);
    private static final long USER = 70L;
    private static final long BRANCH = 2L;
    private static final long OTHER_BRANCH = 3L;
    private static final long CLIENT = 12L;
    private static final String BLOCK_REASON = ClientDeceasedWritePlatformServiceImpl.BLOCK_REASON;
    private static final String FLAG_JSON = "{\"note\":\"Certificate 44/26 seen\",\"dateOfDeath\":\"2026-11-30\","
            + "\"dateFormat\":\"yyyy-MM-dd\",\"locale\":\"en\"}";
    private static final String UNFLAG_JSON = "{\"reasonForUnflag\":\"Wrong client of the same name\"}";

    private static DataSource dataSource;

    private final List<SingleConnectionDataSource> otherSessions = new ArrayList<>();
    private JdbcTemplate jdbc;
    private DatabaseSpecificSQLGenerator sqlGenerator;
    private PlatformSecurityContext context;
    private ClientDeceasedStore store;
    private LoanBlockStore loanBlockStore;
    private ClientDeceasedWritePlatformServiceImpl writeService;
    private ClientDeceasedReadPlatformServiceImpl readService;

    @BeforeEach
    void setUp() {
        setThreadContext();
        if (dataSource == null) {
            dataSource = new SingleConnectionDataSource(DATABASE.getJdbcUrl(), DATABASE.getUsername(), DATABASE.getPassword(), true);
        }
        this.jdbc = new JdbcTemplate(dataSource);
        createSchema();

        final DatabaseTypeResolver resolver = mock(DatabaseTypeResolver.class);
        when(resolver.databaseType()).thenReturn(DatabaseType.POSTGRESQL);
        when(resolver.isPostgreSQL()).thenReturn(true);
        this.sqlGenerator = new DatabaseSpecificSQLGenerator(resolver, mock(RoutingDataSource.class));
        this.context = mock(PlatformSecurityContext.class);
        signInAt(".");

        this.store = new ClientDeceasedStore(this.jdbc, this.sqlGenerator);
        this.loanBlockStore = new LoanBlockStore(this.jdbc);
        this.writeService = writeServiceOn(this.jdbc);
        this.readService = new ClientDeceasedReadPlatformServiceImpl(this.context, this.store, this.jdbc,
                new PaginationHelper(this.sqlGenerator, resolver), this.sqlGenerator);

        client(CLIENT, BRANCH, LocalDate.of(1950, 3, 14));
    }

    @AfterEach
    void tearDown() throws SQLException {
        for (final SingleConnectionDataSource session : this.otherSessions) {
            session.getConnection().rollback();
            session.destroy();
        }
        ThreadLocalContextUtil.reset();
    }

    // ---- what a flag blocks ----------------------------------------------------------------------------------------

    @Test
    void aFlagFullyBlocksEverySavingsTypeAccountThatIsNotFinished() {
        savings(31, CLIENT, 300, 0, null, 100); // active savings
        savings(32, CLIENT, 300, 600, "Court order 44/26", 100); // active, debits blocked by a person
        savings(33, CLIENT, 100, 0, null, 100); // application, not yet approved
        savings(34, CLIENT, 200, 0, null, 200); // fixed deposit, approved and not yet activated
        savings(35, CLIENT, 800, 0, null, 200); // fixed deposit, matured and not yet paid out
        savings(36, CLIENT, 300, 200, null, 100); // dormant
        savings(37, CLIENT, 300, 400, "Fraud case 2026-114", 100); // already fully blocked by a person
        savings(38, CLIENT, 600, 0, null, 100); // closed
        savings(39, CLIENT, 500, 0, null, 100); // rejected
        savings(40, CLIENT, 400, 0, null, 100); // withdrawn by the applicant
        savings(41, CLIENT, 700, 0, null, 200); // fixed deposit closed before maturity
        client(13, BRANCH, null);
        savings(50, 13, 300, 0, null, 100); // somebody else's

        final CommandProcessingResult result = this.writeService.flag(CLIENT, command(FLAG_JSON));

        assertThat(result.getChanges()).containsEntry("savingsAccountsBlocked", 6).containsEntry("loansBlocked", 0);
        for (final long blocked : List.of(31L, 32L, 33L, 34L, 35L, 36L)) {
            assertThat(savingsState(blocked)).as("account %s", blocked).isEqualTo("400|" + BLOCK_REASON + "|2");
        }
        // one a person had fully blocked keeps their reason, and the rest are not touched at all
        assertThat(savingsState(37)).isEqualTo("400|Fraud case 2026-114|1");
        for (final long untouched : List.of(38L, 39L, 40L, 41L, 50L)) {
            assertThat(savingsState(untouched)).as("account %s", untouched).isEqualTo("0|null|1");
        }
        // what each held before is on record, for the day the flag is removed
        assertThat(this.jdbc.queryForList("select account_id || '|' || prior_sub_status || '|' || coalesce(prior_reason_for_block, '-') "
                + "from m_client_deceased_flag_account where account_type = 1 order by account_id", String.class))
                .containsExactly("31|0|-", "32|600|Court order 44/26", "33|0|-", "34|0|-", "35|0|-", "36|200|-");
    }

    @Test
    void aFlagBlocksTheDebitsOfEveryLoanThatIsNotFinishedAndNeverItsCredits() {
        loan(41, CLIENT, 300); // active
        loan(42, CLIENT, 100); // application
        loan(43, CLIENT, 300); // active, debits blocked by the arrears rule
        this.loanBlockStore.insert(43L, LoanBlockSide.DEBIT, true, "90 days in arrears", TODAY, NOW, null);
        loan(44, CLIENT, 300); // active, debits blocked by a person
        this.loanBlockStore.insert(44L, LoanBlockSide.DEBIT, false, "Fraud case 2026-114", TODAY, NOW, USER);
        loan(45, CLIENT, 700); // overpaid: a refund is still owed
        loan(46, CLIENT, 600); // closed
        loan(47, CLIENT, 500); // rejected
        loan(48, CLIENT, 601); // written off

        final CommandProcessingResult result = this.writeService.flag(CLIENT, command(FLAG_JSON));

        assertThat(result.getChanges()).containsEntry("loansBlocked", 4);
        for (final long loanId : List.of(41L, 42L, 43L, 44L, 45L)) {
            assertThat(this.loanBlockStore.isBlocked(loanId, LoanBlockSide.DEBIT)).as("loan %s debits", loanId).isTrue();
            // repayments still come in: from the estate, an insurer, a guarantor
            assertThat(this.loanBlockStore.isBlocked(loanId, LoanBlockSide.CREDIT)).as("loan %s credits", loanId).isFalse();
        }
        for (final long loanId : List.of(46L, 47L, 48L)) {
            assertThat(this.loanBlockStore.isBlocked(loanId, LoanBlockSide.DEBIT)).as("loan %s debits", loanId).isFalse();
        }
        // the arrears rule's block was replaced by one it will not lift; the person's block is still the person's
        assertThat(standingDebitBlock(43)).isEqualTo("false|" + BLOCK_REASON);
        assertThat(standingDebitBlock(44)).isEqualTo("false|Fraud case 2026-114");
        assertThat(this.jdbc.queryForList("select account_id from m_client_deceased_flag_account where account_type = 2 order by 1",
                Long.class)).containsExactly(41L, 42L, 43L, 45L);
    }

    // ---- what removing it gives back -------------------------------------------------------------------------------

    @Test
    void removingAFlagPutsBackExactlyWhatTheFlagChangedAndStillStands() {
        savings(31, CLIENT, 300, 0, null, 100);
        savings(32, CLIENT, 300, 600, "Court order 44/26", 100);
        savings(33, CLIENT, 300, 0, null, 100);
        savings(34, CLIENT, 300, 0, null, 100);
        loan(41, CLIENT, 300);
        loan(42, CLIENT, 300);
        loan(44, CLIENT, 300);
        this.loanBlockStore.insert(44L, LoanBlockSide.DEBIT, false, "Fraud case 2026-114", TODAY, NOW, USER);
        this.writeService.flag(CLIENT, command(FLAG_JSON));

        // since the flag: account 33 was unblocked to pay out the estate, account 34 unblocked and blocked again by a
        // person in their own words, and loan 42's debit block lifted by a person
        this.jdbc.update("update m_savings_account set sub_status_enum = 0, reason_for_block = null where id = 33");
        this.jdbc.update("update m_savings_account set sub_status_enum = 400, reason_for_block = 'Estate dispute' where id = 34");
        this.loanBlockStore.release(this.loanBlockStore.standingBlocks(42L).get(0).id(), "Refund to the estate", TODAY, NOW, USER);

        final CommandProcessingResult result = this.writeService.unflag(CLIENT, command(UNFLAG_JSON));

        assertThat(result.getChanges()).containsEntry("deceased", false).containsEntry("savingsAccountsUnblocked", 2)
                .containsEntry("loansUnblocked", 1);
        assertThat(savingsState(31)).isEqualTo("0|null|3");
        // back to the debit block a person had placed before the flag, reason and all
        assertThat(savingsState(32)).isEqualTo("600|Court order 44/26|3");
        assertThat(savingsState(33)).startsWith("0|null|");
        assertThat(savingsState(34)).startsWith("400|Estate dispute|");
        assertThat(this.loanBlockStore.isBlocked(41L, LoanBlockSide.DEBIT)).isFalse();
        assertThat(this.loanBlockStore.isBlocked(42L, LoanBlockSide.DEBIT)).isFalse();
        // the block a person placed before the flag was never the flag's
        assertThat(standingDebitBlock(44)).isEqualTo("false|Fraud case 2026-114");
        assertThat(this.store.isDeceased(CLIENT)).isFalse();
        assertThat(this.jdbc.queryForObject("select reason_for_unflag || '|' || unflagged_by || '|' || unflagged_on_date "
                + "from m_client_deceased_flag where client_id = ?", String.class, CLIENT))
                .isEqualTo("Wrong client of the same name|70|2026-12-07");
    }

    // ---- one standing flag -----------------------------------------------------------------------------------------

    @Test
    void aClientHoldsOneStandingFlagHoweverManyWereRemoved() {
        this.writeService.flag(CLIENT, command(FLAG_JSON));
        assertThat(this.store.isDeceased(CLIENT)).isTrue();

        assertThatThrownBy(() -> this.writeService.flag(CLIENT, command(FLAG_JSON))).isInstanceOfSatisfying(
                ClientDeceasedStateException.class,
                e -> assertThat(e.getGlobalisationMessageCode()).isEqualTo("error.msg.client.deceased.already.flagged"));
        // and the database refuses a second standing flag whatever the application checked first
        assertThatThrownBy(() -> this.store.insertFlag(CLIENT, null, "again", TODAY, NOW, USER)).isInstanceOf(DuplicateKeyException.class);

        this.writeService.unflag(CLIENT, command(UNFLAG_JSON));
        assertThatThrownBy(() -> this.writeService.unflag(CLIENT, command(UNFLAG_JSON))).isInstanceOfSatisfying(
                ClientDeceasedStateException.class,
                e -> assertThat(e.getGlobalisationMessageCode()).isEqualTo("error.msg.client.deceased.not.flagged"));

        // a client can be flagged again, any number of times
        this.writeService.flag(CLIENT, command(FLAG_JSON));
        this.writeService.unflag(CLIENT, command(UNFLAG_JSON));
        this.writeService.flag(CLIENT, command("{\"note\":\"Reported by phone\"}"));

        final ClientDeceasedSummaryData summary = this.readService.retrieveForClient(CLIENT);
        assertThat(summary.isDeceased()).isTrue();
        assertThat(summary.getDateOfDeath()).isNull();
        assertThat(summary.getFlags()).extracting(ClientDeceasedFlagData::isActive).containsExactly(true, false, false);
    }

    @Test
    void anUpdateCorrectsTheStandingFlagOnly() {
        savings(31, CLIENT, 300, 0, null, 100);
        this.writeService.flag(CLIENT, command("{\"note\":\"Reported by phone\"}"));

        final CommandProcessingResult result = this.writeService.update(CLIENT, command(
                "{\"note\":\"Certificate 44/26 seen\",\"dateOfDeath\":\"2026-11-30\",\"dateFormat\":\"yyyy-MM-dd\",\"locale\":\"en\"}"));

        assertThat(result.getChanges()).containsOnlyKeys("dateOfDeath", "note");
        final ClientDeceasedSummaryData summary = this.readService.retrieveForClient(CLIENT);
        assertThat(summary.getDateOfDeath()).isEqualTo(LocalDate.of(2026, 11, 30));
        assertThat(summary.getFlags().get(0).getNote()).isEqualTo("Certificate 44/26 seen");
        // no account moved
        assertThat(savingsState(31)).isEqualTo("400|" + BLOCK_REASON + "|2");
    }

    // ---- reading ---------------------------------------------------------------------------------------------------

    @Test
    void aClientsFlagListsItsAccountsAndWhetherEachBlockStillStands() {
        savings(31, CLIENT, 300, 0, null, 100);
        savings(34, CLIENT, 300, 0, null, 200);
        loan(41, CLIENT, 300);
        loan(42, CLIENT, 300);
        this.writeService.flag(CLIENT, command(FLAG_JSON));
        // a person releases one account and one loan to settle the estate
        this.jdbc.update("update m_savings_account set sub_status_enum = 0, reason_for_block = null where id = 34");
        this.loanBlockStore.release(this.loanBlockStore.standingBlocks(42L).get(0).id(), "Refund to the estate", TODAY, NOW, USER);

        final ClientDeceasedSummaryData summary = this.readService.retrieveForClient(CLIENT);

        assertThat(summary.isDeceased()).isTrue();
        assertThat(summary.getDateOfDeath()).isEqualTo(LocalDate.of(2026, 11, 30));
        final ClientDeceasedFlagData flag = summary.getFlags().get(0);
        assertThat(flag.getNote()).isEqualTo("Certificate 44/26 seen");
        assertThat(flag.getFlaggedOnDate()).isEqualTo(TODAY);
        assertThat(flag.getFlaggedByUserId()).isEqualTo(USER);
        assertThat(flag.getFlaggedByUsername()).isEqualTo("branch.supervisor");
        assertThat(flag.getAccounts())
                .extracting(account -> account.getAccountType().getValue() + " " + account.getAccountNo() + " "
                        + (account.getDepositType() == null ? "-" : account.getDepositType().getId()) + " " + account.isBlockStanding())
                .containsExactly("Savings 000000031 100 true", "Savings 000000034 200 false", "Loan 000000041 - true",
                        "Loan 000000042 - false");
        assertThat(flag.getAccounts()).extracting(ClientDeceasedAccountData::getAccountId).containsExactly(31L, 34L, 41L, 42L);
    }

    @Test
    void aClientNeverFlaggedReadsAsNotDeceased() {
        final ClientDeceasedSummaryData summary = this.readService.retrieveForClient(CLIENT);

        assertThat(summary.isDeceased()).isFalse();
        assertThat(summary.getDateOfDeath()).isNull();
        assertThat(summary.getFlags()).isEmpty();
    }

    @Test
    void aBranchUserReachesOnlyTheirOwnBranchsClients() {
        client(13, OTHER_BRANCH, null);
        this.writeService.flag(CLIENT, command(FLAG_JSON));
        this.writeService.flag(13L, command(FLAG_JSON));

        signInAt(".3.");
        assertThatThrownBy(() -> this.readService.retrieveForClient(CLIENT)).isInstanceOf(ClientNotFoundException.class);
        assertThatThrownBy(() -> this.writeService.unflag(CLIENT, command(UNFLAG_JSON))).isInstanceOf(ClientNotFoundException.class);
        assertThatThrownBy(() -> this.writeService.flag(999L, command(FLAG_JSON))).isInstanceOf(ClientNotFoundException.class);
        assertThat(this.readService.retrieveStandingFlags(null, null).getPageItems()).extracting(ClientDeceasedFlagData::getClientId)
                .containsExactly(13L);

        signInAt(".");
        final Page<ClientDeceasedFlagData> all = this.readService.retrieveStandingFlags(null, null);
        assertThat(all.getTotalFilteredRecords()).isEqualTo(2);
        assertThat(all.getPageItems()).extracting(
                flag -> flag.getClientId() + " " + flag.getClientAccountNo() + " " + flag.getClientName() + " " + flag.getOfficeName())
                .containsExactly("13 000000013 Client 13 Other Branch", "12 000000012 Client 12 Branch");
    }

    @Test
    void theListIsPagedAndLeavesOutRemovedFlags() {
        for (long id = 20; id < 25; id++) {
            client(id, BRANCH, null);
            this.writeService.flag(id, command(FLAG_JSON));
        }
        this.writeService.unflag(22L, command(UNFLAG_JSON));

        final Page<ClientDeceasedFlagData> page = this.readService.retrieveStandingFlags(1, 2);

        assertThat(page.getTotalFilteredRecords()).isEqualTo(4);
        assertThat(page.getPageItems()).extracting(ClientDeceasedFlagData::getClientId).containsExactly(23L, 21L);
        assertThat(ClientDeceasedReadPlatformServiceImpl.pageSize(null)).isEqualTo(50);
        assertThat(ClientDeceasedReadPlatformServiceImpl.pageSize(100000)).isEqualTo(200);
    }

    // ---- a flag and a new account never pass each other ------------------------------------------------------------

    @Test
    void aStepForTheClientWaitsForAFlagBeingPlacedAndIsThenRefused() throws Exception {
        final JdbcTemplate flagging = otherSession();
        final JdbcTemplate approving = otherSession();
        // the flag is placed but its transaction is still open
        writeServiceOn(flagging).flag(CLIENT, command(FLAG_JSON));

        final ClientDeceasedGuard guard = new ClientDeceasedGuard(mock(BusinessEventNotifierService.class),
                new ClientDeceasedStore(approving, this.sqlGenerator));
        final CompletableFuture<Void> step = CompletableFuture.runAsync(() -> guard.refuseIfDeceased(CLIENT));

        // without the row lock it would read "not flagged" here and go through
        assertThatThrownBy(() -> step.get(700, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
        flagging.getDataSource().getConnection().commit();
        assertThatThrownBy(() -> step.get(20, TimeUnit.SECONDS)).isInstanceOf(ExecutionException.class)
                .hasCauseInstanceOf(ClientDeceasedException.class);
    }

    @Test
    void aFlagWaitsForAnAccountBeingOpenedAndThenBlocksIt() throws Exception {
        final JdbcTemplate opening = otherSession();
        final JdbcTemplate flagging = otherSession();
        // an account is opened and activated for the client, in a transaction still open: the foreign key alone holds
        // the client's row
        opening.update("insert into m_savings_account (id, account_no, client_id, status_enum, deposit_type_enum) "
                + "values (31, '000000031', ?, 300, 100)", CLIENT);

        final CompletableFuture<CommandProcessingResult> flag = CompletableFuture.supplyAsync(() -> {
            setThreadContext();
            try {
                return writeServiceOn(flagging).flag(CLIENT, command(FLAG_JSON));
            } finally {
                ThreadLocalContextUtil.reset();
            }
        });

        // without the row lock the flag would finish here, having seen no account to block
        assertThatThrownBy(() -> flag.get(700, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
        opening.getDataSource().getConnection().commit();
        assertThat(flag.get(20, TimeUnit.SECONDS).getChanges()).containsEntry("savingsAccountsBlocked", 1);
        flagging.getDataSource().getConnection().commit();
        assertThat(savingsState(31)).isEqualTo("400|" + BLOCK_REASON + "|2");
    }

    @Test
    void aFlagWaitsForAStepThatInsertsNothingToo() throws Exception {
        final JdbcTemplate approving = otherSession();
        final JdbcTemplate flagging = otherSession();
        loan(41, CLIENT, 100);
        // an approval has passed the check and has not committed: it holds the client's row through the guard alone
        new ClientDeceasedGuard(mock(BusinessEventNotifierService.class), new ClientDeceasedStore(approving, this.sqlGenerator))
                .refuseIfDeceased(CLIENT);
        approving.update("update m_loan set loan_status_id = 200 where id = 41");

        final CompletableFuture<CommandProcessingResult> flag = CompletableFuture.supplyAsync(() -> {
            setThreadContext();
            try {
                return writeServiceOn(flagging).flag(CLIENT, command(FLAG_JSON));
            } finally {
                ThreadLocalContextUtil.reset();
            }
        });

        assertThatThrownBy(() -> flag.get(700, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
        approving.getDataSource().getConnection().commit();
        assertThat(flag.get(20, TimeUnit.SECONDS).getChanges()).containsEntry("loansBlocked", 1);
        flagging.getDataSource().getConnection().commit();
        assertThat(this.loanBlockStore.isBlocked(41L, LoanBlockSide.DEBIT)).isTrue();
    }

    @Test
    void stepsForOneClientDoNotWaitForEachOther() throws Exception {
        final JdbcTemplate first = otherSession();
        final JdbcTemplate second = otherSession();
        new ClientDeceasedGuard(mock(BusinessEventNotifierService.class), new ClientDeceasedStore(first, this.sqlGenerator))
                .refuseIfDeceased(CLIENT);

        final ClientDeceasedGuard other = new ClientDeceasedGuard(mock(BusinessEventNotifierService.class),
                new ClientDeceasedStore(second, this.sqlGenerator));
        // the lock is shared: two accounts being opened for one client at once must not queue, let alone deadlock
        CompletableFuture.runAsync(() -> other.refuseIfDeceased(CLIENT)).get(20, TimeUnit.SECONDS);
    }

    // ---- helpers ---------------------------------------------------------------------------------------------------

    private static void setThreadContext() {
        ThreadLocalContextUtil.setTenant(new FineractPlatformTenant(1L, "default", "Default", "Africa/Harare", null));
        ThreadLocalContextUtil.setBusinessDates(new HashMap<>(Map.of(BusinessDateType.BUSINESS_DATE, TODAY)));
    }

    /** A second database session with its own open transaction, committed by the test when it chooses. */
    private JdbcTemplate otherSession() {
        final SingleConnectionDataSource session = new SingleConnectionDataSource(DATABASE.getJdbcUrl(), DATABASE.getUsername(),
                DATABASE.getPassword(), true);
        session.setAutoCommit(false);
        this.otherSessions.add(session);
        return new JdbcTemplate(session);
    }

    private ClientDeceasedWritePlatformServiceImpl writeServiceOn(final JdbcTemplate session) {
        return new ClientDeceasedWritePlatformServiceImpl(this.context, new ClientDeceasedStore(session, this.sqlGenerator),
                new LoanBlockStore(session), new ClientDeceasedCommandValidator(new FromJsonHelper()));
    }

    private void signInAt(final String hierarchy) {
        final Office office = mock(Office.class);
        when(office.getHierarchy()).thenReturn(hierarchy);
        final AppUser user = mock(AppUser.class);
        when(user.getOffice()).thenReturn(office);
        when(user.getId()).thenReturn(USER);
        when(this.context.authenticatedUser()).thenReturn(user);
    }

    private static JsonCommand command(final String json) {
        final JsonCommand command = mock(JsonCommand.class);
        when(command.json()).thenReturn(json);
        when(command.stringValueOfParameterNamed("dateOfDeath")).thenReturn("2026-11-30");
        return command;
    }

    private void client(final long id, final long officeId, final LocalDate dateOfBirth) {
        this.jdbc.update("insert into m_client (id, account_no, office_id, display_name, date_of_birth) values (?, ?, ?, ?, ?)", id,
                String.format("%09d", id), officeId, "Client " + id, dateOfBirth);
    }

    private void savings(final long id, final long clientId, final int status, final int subStatus, final String reasonForBlock,
            final int depositType) {
        this.jdbc.update(
                "insert into m_savings_account (id, account_no, client_id, status_enum, sub_status_enum, reason_for_block, "
                        + "deposit_type_enum) values (?, ?, ?, ?, ?, ?, ?)",
                id, String.format("%09d", id), clientId, status, subStatus, reasonForBlock, depositType);
    }

    private void loan(final long id, final long clientId, final int status) {
        this.jdbc.update("insert into m_loan (id, account_no, client_id, loan_status_id) values (?, ?, ?, ?)", id,
                String.format("%09d", id), clientId, status);
    }

    /** sub-status | reason for block | version */
    private String savingsState(final long id) {
        return this.jdbc.queryForObject("select sub_status_enum || '|' || coalesce(reason_for_block, 'null') || '|' || version "
                + "from m_savings_account where id = ?", String.class, id);
    }

    /** automatic | reason, of the debit block standing on a loan */
    private String standingDebitBlock(final long loanId) {
        return this.jdbc.queryForObject("select is_automatic || '|' || reason_for_block from m_loan_block where loan_id = ? "
                + "and block_side = 1 and active_key = 1", String.class, loanId);
    }

    private void createSchema() {
        for (final String table : List.of("m_client_deceased_flag_account", "m_client_deceased_flag", "m_loan_block", "m_loan",
                "m_savings_account", "m_client", "m_appuser", "m_office")) {
            this.jdbc.execute("DROP TABLE IF EXISTS " + table);
        }
        this.jdbc.execute("CREATE TABLE m_office (id BIGINT PRIMARY KEY, name VARCHAR(100), hierarchy VARCHAR(100))");
        this.jdbc.execute("CREATE TABLE m_appuser (id BIGINT PRIMARY KEY, username VARCHAR(100))");
        this.jdbc.execute("CREATE TABLE m_client (id BIGINT PRIMARY KEY, account_no VARCHAR(20), office_id BIGINT,"
                + " display_name VARCHAR(100), date_of_birth DATE)");
        this.jdbc.execute("CREATE TABLE m_savings_account (id BIGINT PRIMARY KEY, account_no VARCHAR(20),"
                + " client_id BIGINT REFERENCES m_client (id), status_enum SMALLINT NOT NULL,"
                + " sub_status_enum SMALLINT DEFAULT 0 NOT NULL, reason_for_block VARCHAR(256), deposit_type_enum SMALLINT,"
                + " version INT DEFAULT 1 NOT NULL)");
        this.jdbc.execute("CREATE TABLE m_loan (id BIGINT PRIMARY KEY, account_no VARCHAR(20), client_id BIGINT REFERENCES m_client (id),"
                + " group_id BIGINT, loan_status_id SMALLINT)");
        // as changelog 0242 creates it on PostgreSQL
        this.jdbc.execute("CREATE TABLE m_loan_block (id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, loan_id BIGINT NOT NULL"
                + " REFERENCES m_loan (id), block_side SMALLINT NOT NULL, active_key SMALLINT, is_automatic BOOLEAN DEFAULT FALSE NOT NULL,"
                + " reason_for_block VARCHAR(500) NOT NULL, blocked_on_date DATE NOT NULL,"
                + " blocked_on_utc TIMESTAMP WITH TIME ZONE NOT NULL, blocked_by BIGINT REFERENCES m_appuser (id),"
                + " reason_for_unblock VARCHAR(500), released_on_date DATE, released_on_utc TIMESTAMP WITH TIME ZONE,"
                + " released_by BIGINT REFERENCES m_appuser (id),"
                + " CONSTRAINT uk_m_loan_block_one_active_per_side UNIQUE (loan_id, block_side, active_key))");
        // as changelog 0243 creates them on PostgreSQL
        this.jdbc.execute("CREATE TABLE m_client_deceased_flag (id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,"
                + " client_id BIGINT NOT NULL REFERENCES m_client (id), active_key SMALLINT, date_of_death DATE,"
                + " note VARCHAR(500) NOT NULL, flagged_on_date DATE NOT NULL, flagged_on_utc TIMESTAMP WITH TIME ZONE NOT NULL,"
                + " flagged_by BIGINT NOT NULL REFERENCES m_appuser (id), reason_for_unflag VARCHAR(500), unflagged_on_date DATE,"
                + " unflagged_on_utc TIMESTAMP WITH TIME ZONE, unflagged_by BIGINT REFERENCES m_appuser (id),"
                + " CONSTRAINT uk_m_client_deceased_flag_one_active UNIQUE (client_id, active_key))");
        this.jdbc.execute("CREATE TABLE m_client_deceased_flag_account (id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,"
                + " flag_id BIGINT NOT NULL REFERENCES m_client_deceased_flag (id), account_type SMALLINT NOT NULL,"
                + " account_id BIGINT NOT NULL, prior_sub_status SMALLINT, prior_reason_for_block VARCHAR(256),"
                + " loan_block_id BIGINT REFERENCES m_loan_block (id),"
                + " CONSTRAINT uk_m_client_deceased_flag_account UNIQUE (flag_id, account_type, account_id))");

        this.jdbc.update("insert into m_office (id, name, hierarchy) values (1, 'Head Office', '.'), (?, 'Branch', '.2.'), "
                + "(?, 'Other Branch', '.3.')", BRANCH, OTHER_BRANCH);
        this.jdbc.update("insert into m_appuser (id, username) values (?, 'branch.supervisor')", USER);
    }
}
