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
package org.apache.fineract.organisation.teller.limit.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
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
import org.apache.fineract.organisation.teller.limit.TellerLimitApprovalStatus;
import org.apache.fineract.organisation.teller.limit.TellerLimitTransactionType;
import org.apache.fineract.organisation.teller.limit.data.TellerCashLimitData;
import org.apache.fineract.organisation.teller.limit.data.TellerLimitApprovalData;
import org.apache.fineract.organisation.teller.limit.service.TellerLimitStore.AccountFacts;
import org.apache.fineract.organisation.teller.limit.service.TellerLimitStore.CashierFacts;
import org.apache.fineract.organisation.teller.limit.service.TellerLimitStore.CommandFacts;
import org.apache.fineract.organisation.teller.limit.service.TellerLimitStore.Limits;
import org.apache.fineract.organisation.teller.transfer.service.CashTransferStore;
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
 * Runs the till limit statements on the PostgreSQL version the InnBucks cell runs: which till a member of staff is
 * working at a given time, the limits, the one-waiting-request key, the guarded decision and the single use of an
 * approval. Nothing else executes this SQL before a cell does.
 *
 * The schema is the minimum the statements read, with the two limit tables as changelog 0246 creates them.
 */
@Testcontainers(disabledWithoutDocker = true)
class TellerLimitSqlPostgreSQLTest {

    @Container
    private static final PostgreSQLContainer<?> DATABASE = new PostgreSQLContainer<>(DockerImageName.parse("postgres:18.3"));

    private static final OffsetDateTime NOW = OffsetDateTime.of(2026, 12, 7, 8, 15, 30, 0, ZoneOffset.UTC);
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 7);
    private static final long BRANCH = 2L;
    private static final long OTHER_BRANCH = 3L;
    private static final long TELLER = 3L;
    private static final long STAFF = 9L;
    private static final long CASHIER = 15L;
    private static final long USER = 21L;
    private static final long CHIEF = 4L;
    private static final long SAVINGS = 12L;
    private static final long LOAN = 12L;
    private static final AccountFacts SAVINGS_ACCOUNT = new AccountFacts(SAVINGS, "000000012", "USD");
    private static final CashierFacts TILL = new CashierFacts(CASHIER, TELLER, STAFF, BRANCH);

    private static DataSource dataSource;

    private JdbcTemplate jdbc;
    private TellerLimitStore store;

    @BeforeEach
    void setUp() {
        ThreadLocalContextUtil.setTenant(new FineractPlatformTenant(1L, "default", "Default", "Africa/Harare", null));
        if (dataSource == null) {
            dataSource = new SingleConnectionDataSource(DATABASE.getJdbcUrl(), DATABASE.getUsername(), DATABASE.getPassword(), true);
        }
        this.jdbc = new JdbcTemplate(dataSource);
        createSchema();
        this.store = new TellerLimitStore(this.jdbc);
    }

    @AfterEach
    void tearDown() {
        ThreadLocalContextUtil.reset();
    }

    // ---- which till a member of staff is working -------------------------------------------------------------------

    @Test
    void aFullDayAllocationCoversAnyTimeOnItsDates() {
        assertThat(this.store.workingTill(STAFF, TODAY, LocalTime.of(3, 0))).contains(TILL);
        assertThat(this.store.workingTill(STAFF, TODAY.plusDays(30), LocalTime.of(23, 59))).contains(TILL);
        // the day before it starts, the day after it ends, and somebody else
        assertThat(this.store.workingTill(STAFF, TODAY.minusDays(1), LocalTime.NOON)).isEmpty();
        assertThat(this.store.workingTill(STAFF, TODAY.plusDays(31), LocalTime.NOON)).isEmpty();
        assertThat(this.store.workingTill(10L, TODAY, LocalTime.NOON)).isEmpty();
    }

    @Test
    void anAllocationWithHoursCoversOnlyThoseHours() {
        this.jdbc.update("update m_cashiers set full_day = false, start_time = '8:00', end_time = '16:30' where id = ?", CASHIER);

        assertThat(this.store.workingTill(STAFF, TODAY, LocalTime.of(8, 0))).contains(TILL);
        assertThat(this.store.workingTill(STAFF, TODAY, LocalTime.of(16, 30))).contains(TILL);
        assertThat(this.store.workingTill(STAFF, TODAY, LocalTime.of(7, 59, 59))).isEmpty();
        assertThat(this.store.workingTill(STAFF, TODAY, LocalTime.of(16, 30, 1))).isEmpty();
    }

    @Test
    void anAllocationWithoutUsableHoursCountsAsTheWholeDay() {
        // what a full-day allocation stores, and what an old row may hold
        for (final String hours : new String[] { " ", "", null }) {
            this.jdbc.update("update m_cashiers set full_day = false, start_time = ?, end_time = ? where id = ?", hours, hours, CASHIER);
            assertThat(this.store.workingTill(STAFF, TODAY, LocalTime.of(3, 0))).as("hours [%s]", hours).contains(TILL);
        }
    }

    @Test
    void anAllocationIsFoundAndLockedByItsId() {
        assertThat(this.store.findCashier(TELLER, CASHIER)).contains(TILL);
        assertThat(this.store.findCashier(4L, CASHIER)).isEmpty();
        assertThat(this.store.lockCashier(CASHIER)).contains(TILL);
        assertThat(this.store.lockCashier(99L)).isEmpty();
        // a till's own lock, taken before its limits are replaced; a till that does not exist is nothing to lock
        this.store.lockTeller(TELLER);
        this.store.lockTeller(99L);
    }

    @Test
    void aTillIsFoundOnlyInsideTheCallersOffices() {
        assertThat(this.store.findTeller(TELLER, ".")).isPresent();
        assertThat(this.store.findTeller(TELLER, ".2.").orElseThrow().officeId()).isEqualTo(BRANCH);
        assertThat(this.store.findTeller(TELLER, ".3.")).isEmpty();
        assertThat(this.store.findTeller(99L, ".")).isEmpty();
    }

    // ---- limits ----------------------------------------------------------------------------------------------------

    @Test
    void limitsAreWrittenChangedAndRemovedCurrencyByCurrency() {
        this.store.saveLimits(TELLER, "USD", new BigDecimal("50000"), new BigDecimal("2000"), NOW, CHIEF);
        this.store.saveLimits(TELLER, "ZWG", null, new BigDecimal("75000.50"), NOW, CHIEF);

        final List<TellerCashLimitData> written = this.store.limits(TELLER);
        assertThat(written).extracting(TellerCashLimitData::getCurrencyCode).containsExactly("USD", "ZWG");
        assertThat(written.get(0).getCashLimit()).isEqualByComparingTo("50000");
        assertThat(written.get(0).getUpdatedByUsername()).isEqualTo("chief.teller");
        assertThat(written.get(0).getUpdatedAt()).isAtSameInstantAs(NOW);
        assertThat(written.get(1).getCashLimit()).isNull();
        assertThat(this.store.limitsOf(TELLER, "ZWG")).contains(new Limits(null, new BigDecimal("75000.500000")));
        assertThat(this.store.limitsOf(TELLER, "EUR")).isEmpty();

        // the same currency again changes its row, it does not add one
        this.store.saveLimits(TELLER, "USD", new BigDecimal("60000"), null, NOW.plusMinutes(5), USER);
        assertThat(this.jdbc.queryForObject("select count(*) from m_teller_cash_limit where teller_id = ?", Integer.class, TELLER))
                .isEqualTo(2);
        assertThat(this.store.limitsOf(TELLER, "USD").orElseThrow().cashLimit()).isEqualByComparingTo("60000");
        assertThat(this.store.limitsOf(TELLER, "USD").orElseThrow().transactionLimit()).isNull();

        // only the currencies named are kept; another till's limits are never touched
        this.jdbc.update("insert into m_tellers (id, office_id, name) values (4, ?, 'Till 4')", BRANCH);
        this.store.saveLimits(4L, "ZWG", new BigDecimal("1"), null, NOW, CHIEF);
        assertThat(this.store.deleteLimitsExcept(TELLER, List.of("USD"))).isEqualTo(1);
        assertThat(this.store.limits(TELLER)).extracting(TellerCashLimitData::getCurrencyCode).containsExactly("USD");
        assertThat(this.store.deleteLimitsExcept(TELLER, List.of())).isEqualTo(1);
        assertThat(this.store.limits(TELLER)).isEmpty();
        assertThat(this.store.limits(4L)).hasSize(1);
        assertThat(this.store.organisationCurrencies()).containsExactly("USD", "ZWG");
    }

    // ---- approvals -------------------------------------------------------------------------------------------------

    @Test
    void oneRequestWaitsForTheSameTransactionAndItCanBeAskedAgainOnceDecided() {
        final Long first = request(TellerLimitTransactionType.SAVINGS_WITHDRAWAL, "5000");

        assertThat(this.store.waitingApprovalId(CASHIER, TellerLimitTransactionType.SAVINGS_WITHDRAWAL, SAVINGS, new BigDecimal("5000.00")))
                .contains(first);
        assertThatThrownBy(() -> request(TellerLimitTransactionType.SAVINGS_WITHDRAWAL, "5000.000"))
                .isInstanceOf(DuplicateKeyException.class);
        // another amount, or another kind of transaction on the same account, is another request
        assertThat(request(TellerLimitTransactionType.SAVINGS_WITHDRAWAL, "5000.01")).isNotEqualTo(first);
        assertThat(request(TellerLimitTransactionType.SAVINGS_DEPOSIT, "5000")).isNotEqualTo(first);

        assertThat(this.store.decide(first, TellerLimitApprovalStatus.REJECTED, "Signature differs", CHIEF, NOW)).isEqualTo(1);
        assertThat(request(TellerLimitTransactionType.SAVINGS_WITHDRAWAL, "5000")).isNotEqualTo(first);
    }

    @Test
    void aRequestIsDecidedOnce() {
        final Long id = request(TellerLimitTransactionType.SAVINGS_WITHDRAWAL, "5000");

        assertThat(this.store.decide(id, TellerLimitApprovalStatus.APPROVED, null, CHIEF, NOW)).isEqualTo(1);
        assertThat(this.store.decide(id, TellerLimitApprovalStatus.REJECTED, "Changed my mind", CHIEF, NOW.plusMinutes(1))).isZero();

        final TellerLimitApprovalData decided = this.store.findApproval(id, ".", 30, NOW.plusMinutes(1)).orElseThrow();
        assertThat(decided.getStatus().getCode()).isEqualTo("approved");
        assertThat(decided.getDecidedByUsername()).isEqualTo("chief.teller");
        assertThat(decided.getDecidedAt()).isAtSameInstantAs(NOW);
        assertThat(decided.getDecisionNote()).isNull();
        assertThat(decided.getValidUntil()).isAtSameInstantAs(NOW.plusMinutes(30));
    }

    @Test
    void anApprovalLetsExactlyOneMatchingTransactionThrough() {
        final Long id = request(TellerLimitTransactionType.SAVINGS_WITHDRAWAL, "5000");
        final OffsetDateTime cutoff = NOW.minusMinutes(30);

        // waiting is not approved
        assertThat(use(TellerLimitTransactionType.SAVINGS_WITHDRAWAL, SAVINGS, "5000", cutoff)).isEmpty();
        this.store.decide(id, TellerLimitApprovalStatus.APPROVED, "ID checked", CHIEF, NOW);

        // nothing but the transaction approved: not another amount, account, kind, or till allocation
        assertThat(use(TellerLimitTransactionType.SAVINGS_WITHDRAWAL, SAVINGS, "5000.01", cutoff)).isEmpty();
        assertThat(use(TellerLimitTransactionType.SAVINGS_WITHDRAWAL, 13L, "5000", cutoff)).isEmpty();
        assertThat(use(TellerLimitTransactionType.SAVINGS_DEPOSIT, SAVINGS, "5000", cutoff)).isEmpty();
        assertThat(this.store.useApproval(16L, TellerLimitTransactionType.SAVINGS_WITHDRAWAL, SAVINGS, new BigDecimal("5000"), cutoff, NOW))
                .isEmpty();

        // the amount is matched as a number, however it is written
        assertThat(use(TellerLimitTransactionType.SAVINGS_WITHDRAWAL, SAVINGS, "5000.000000", cutoff)).contains(id);
        assertThat(use(TellerLimitTransactionType.SAVINGS_WITHDRAWAL, SAVINGS, "5000", cutoff)).isEmpty();

        final TellerLimitApprovalData used = this.store.findApproval(id, ".", 30, NOW.plusMinutes(2)).orElseThrow();
        assertThat(used.getStatus().getCode()).isEqualTo("used");
        assertThat(used.getUsedAt()).isAtSameInstantAs(NOW.plusMinutes(1));
    }

    @Test
    void anApprovalNotUsedInTimeLapses() {
        final Long id = request(TellerLimitTransactionType.LOAN_DISBURSEMENT, "9000");
        this.store.decide(id, TellerLimitApprovalStatus.APPROVED, null, CHIEF, NOW);

        // asked 31 minutes later with half an hour allowed: approved before the cutoff, so not usable
        assertThat(use(TellerLimitTransactionType.LOAN_DISBURSEMENT, LOAN, "9000", NOW.plusMinutes(1))).isEmpty();
        final TellerLimitApprovalData lapsed = this.store.findApproval(id, ".", 30, NOW.plusMinutes(31)).orElseThrow();
        assertThat(lapsed.getStatus().getCode()).isEqualTo("lapsed");
        assertThat(lapsed.getAccountNo()).isEqualTo("L-000000012");
        // and still usable exactly at the cutoff
        assertThat(use(TellerLimitTransactionType.LOAN_DISBURSEMENT, LOAN, "9000", NOW)).contains(id);
    }

    @Test
    void aRequestIsReadWithItsTillItsAccountAndItsPeopleAndOnlyInsideTheCallersOffices() {
        final Long id = request(TellerLimitTransactionType.SAVINGS_WITHDRAWAL, "5000");

        final TellerLimitApprovalData waiting = this.store.findApproval(id, ".2.", 30, NOW).orElseThrow();
        assertThat(waiting.getTellerName()).isEqualTo("Till 3");
        assertThat(waiting.getStaffName()).isEqualTo("Moyo, Tendai");
        assertThat(waiting.getOfficeName()).isEqualTo("Harare Branch");
        assertThat(waiting.getTransactionType().getCode()).isEqualTo("savingsWithdrawal");
        assertThat(waiting.getAccountNo()).isEqualTo("000000012");
        assertThat(waiting.getCurrencyCode()).isEqualTo("USD");
        assertThat(waiting.getAmount()).isEqualByComparingTo("5000");
        assertThat(waiting.getStatus().getCode()).isEqualTo("pending");
        assertThat(waiting.getNote()).isEqualTo("School fees");
        assertThat(waiting.getRequestedByUsername()).isEqualTo("t.moyo");
        assertThat(waiting.getRequestedAt()).isAtSameInstantAs(NOW);
        assertThat(waiting.getDecidedAt()).isNull();
        assertThat(waiting.getValidUntil()).isNull();

        assertThat(this.store.findApproval(id, ".3.", 30, NOW)).isEmpty();
        assertThat(this.store.findApproval(999L, ".", 30, NOW)).isEmpty();
    }

    @Test
    void theQueueIsNarrowedByStatusOfficeTillAndAllocation() {
        final Long waiting = request(TellerLimitTransactionType.SAVINGS_WITHDRAWAL, "5000");
        final Long approved = request(TellerLimitTransactionType.SAVINGS_WITHDRAWAL, "6000");
        final Long lapsed = request(TellerLimitTransactionType.SAVINGS_WITHDRAWAL, "7000");
        final Long rejected = request(TellerLimitTransactionType.SAVINGS_WITHDRAWAL, "8000");
        this.store.decide(approved, TellerLimitApprovalStatus.APPROVED, null, CHIEF, NOW);
        this.store.decide(lapsed, TellerLimitApprovalStatus.APPROVED, null, CHIEF, NOW.minusMinutes(31));
        this.store.decide(rejected, TellerLimitApprovalStatus.REJECTED, "No", CHIEF, NOW);
        // one in another branch, which a branch user never sees
        this.jdbc.update("insert into m_teller_limit_approval (cashier_id, teller_id, office_id, staff_id, transaction_type, account_id, "
                + "currency_code, amount, status, pending_key, note, requested_by, requested_on_utc) "
                + "values (30, 8, ?, 10, 1, 12, 'USD', 100, 100, 1, 'elsewhere', ?, ?)", OTHER_BRANCH, USER, NOW);

        final TellerLimitReadPlatformServiceImpl asBranch = readServiceAt(".2.");
        assertThat(ids(asBranch.retrieveApprovals(null, null, null, null, null, null))).containsExactly(rejected, lapsed, approved,
                waiting);
        assertThat(ids(asBranch.retrieveApprovals("pending", null, null, null, null, null))).containsExactly(waiting);
        assertThat(ids(asBranch.retrieveApprovals("approved", null, null, null, null, null))).containsExactly(approved);
        assertThat(ids(asBranch.retrieveApprovals("lapsed", null, null, null, null, null))).containsExactly(lapsed);
        assertThat(ids(asBranch.retrieveApprovals("rejected", null, null, null, null, null))).containsExactly(rejected);
        assertThat(ids(asBranch.retrieveApprovals("used", null, null, null, null, null))).isEmpty();
        assertThat(asBranch.retrieveApprovals("lapsed", null, null, null, null, null).getPageItems().get(0).getStatus().getCode())
                .isEqualTo("lapsed");
        assertThat(ids(asBranch.retrieveApprovals(null, BRANCH, TELLER, CASHIER, null, null))).hasSize(4);
        assertThat(ids(asBranch.retrieveApprovals(null, null, 99L, null, null, null))).isEmpty();
        assertThat(ids(asBranch.retrieveApprovals(null, null, null, 99L, null, null))).isEmpty();

        // paged, newest first, with the full count
        final Page<TellerLimitApprovalData> page = asBranch.retrieveApprovals(null, null, null, null, 1, 2);
        assertThat(ids(page)).containsExactly(lapsed, approved);
        assertThat(page.getTotalFilteredRecords()).isEqualTo(4);

        // head office sees the other branch's as well
        assertThat(readServiceAt(".").retrieveApprovals(null, null, null, null, null, null).getTotalFilteredRecords()).isEqualTo(5);
        assertThat(ids(readServiceAt(".").retrieveApprovals(null, OTHER_BRANCH, null, null, null, null))).hasSize(1);
    }

    // ---- accounts and commands -------------------------------------------------------------------------------------

    @Test
    void anAccountIsLookedUpInTheTableItsTransactionTypeLivesIn() {
        assertThat(this.store.findAccount(TellerLimitTransactionType.SAVINGS_DEPOSIT, SAVINGS)).contains(SAVINGS_ACCOUNT);
        assertThat(this.store.findAccount(TellerLimitTransactionType.LOAN_REPAYMENT, LOAN))
                .contains(new AccountFacts(LOAN, "L-000000012", "ZWG"));
        assertThat(this.store.findAccount(TellerLimitTransactionType.SAVINGS_WITHDRAWAL, 99L)).isEmpty();
        assertThat(this.store.findAccount(TellerLimitTransactionType.LOAN_DISBURSEMENT, 99L)).isEmpty();
    }

    @Test
    void aCommandIsReadByItsAuditEntry() {
        this.jdbc.update(
                "insert into m_portfolio_command_source (id, entity_name, action_name) values (77, 'SAVINGSACCOUNT', 'WITHDRAWAL')");

        assertThat(this.store.findCommand(77L)).contains(new CommandFacts("SAVINGSACCOUNT", "WITHDRAWAL"));
        assertThat(this.store.findCommand(78L)).isEmpty();
    }

    // ---- stand-ins -------------------------------------------------------------------------------------------------

    private Long request(final TellerLimitTransactionType type, final String amount) {
        final AccountFacts account = type.isLoan() ? new AccountFacts(LOAN, "L-000000012", "ZWG") : SAVINGS_ACCOUNT;
        return this.store.insertApproval(TILL, type, account, new BigDecimal(amount), "School fees", USER, NOW);
    }

    private Optional<Long> use(final TellerLimitTransactionType type, final long accountId, final String amount,
            final OffsetDateTime cutoff) {
        return this.store.useApproval(CASHIER, type, accountId, new BigDecimal(amount), cutoff, NOW.plusMinutes(1));
    }

    private static List<Long> ids(final Page<TellerLimitApprovalData> page) {
        return page.getPageItems().stream().map(TellerLimitApprovalData::getId).toList();
    }

    private TellerLimitReadPlatformServiceImpl readServiceAt(final String hierarchy) {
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
        final TellerLimitApprovalValidity validity = mock(TellerLimitApprovalValidity.class);
        when(validity.minutes()).thenReturn(30L);
        return new TellerLimitReadPlatformServiceImpl(context, this.store, mock(TellerCashPositionReader.class), validity,
                mock(CashTransferStore.class), this.jdbc, new PaginationHelper(sqlGenerator, resolver), sqlGenerator) {

            @Override
            OffsetDateTime now() {
                return NOW;
            }
        };
    }

    private void createSchema() {
        for (final String table : List.of("m_teller_limit_approval", "m_teller_cash_limit", "m_cashiers", "m_tellers", "m_staff",
                "m_savings_account", "m_loan", "m_organisation_currency", "m_portfolio_command_source", "m_appuser", "m_office")) {
            this.jdbc.execute("drop table if exists " + table + " cascade");
        }
        this.jdbc.execute("create table m_office (id bigint primary key, hierarchy varchar(100), name varchar(100))");
        this.jdbc.execute("create table m_appuser (id bigint primary key, username varchar(100))");
        this.jdbc.execute("create table m_staff (id bigint primary key, display_name varchar(100))");
        this.jdbc.execute("create table m_tellers (id bigint primary key, office_id bigint not null, name varchar(100))");
        this.jdbc.execute("create table m_cashiers (id bigint primary key, staff_id bigint, teller_id bigint, start_date date not null, "
                + "end_date date not null, full_day boolean, start_time varchar(10), end_time varchar(10))");
        this.jdbc.execute("create table m_savings_account (id bigint primary key, account_no varchar(20), currency_code varchar(3))");
        this.jdbc.execute("create table m_loan (id bigint primary key, account_no varchar(20), currency_code varchar(3))");
        this.jdbc.execute("create table m_organisation_currency (id bigint primary key, code varchar(3))");
        this.jdbc.execute(
                "create table m_portfolio_command_source (id bigint primary key, entity_name varchar(50), action_name varchar(50))");
        this.jdbc.execute("create table m_teller_cash_limit (id bigint generated by default as identity primary key, "
                + "teller_id bigint not null references m_tellers (id) on delete cascade, currency_code varchar(3) not null, "
                + "cash_limit decimal(19, 6), transaction_limit decimal(19, 6), updated_on_utc timestamp with time zone not null, "
                + "updated_by bigint not null references m_appuser (id), "
                + "constraint uk_m_teller_cash_limit_teller_currency unique (teller_id, currency_code))");
        this.jdbc.execute("create table m_teller_limit_approval (id bigint generated by default as identity primary key, "
                + "cashier_id bigint not null, teller_id bigint not null, office_id bigint not null, staff_id bigint not null, "
                + "transaction_type smallint not null, account_id bigint not null, currency_code varchar(3) not null, "
                + "amount decimal(19, 6) not null, status smallint not null, pending_key smallint, note varchar(500) not null, "
                + "requested_by bigint not null references m_appuser (id), requested_on_utc timestamp with time zone not null, "
                + "decided_by bigint references m_appuser (id), decided_on_utc timestamp with time zone, decision_note varchar(500), "
                + "used_on_utc timestamp with time zone, constraint uk_m_teller_limit_approval_one_pending "
                + "unique (cashier_id, transaction_type, account_id, amount, pending_key))");

        this.jdbc.update("insert into m_office (id, hierarchy, name) values (1, '.', 'Head Office'), (?, '.2.', 'Harare Branch'), "
                + "(?, '.3.', 'Bulawayo Branch')", BRANCH, OTHER_BRANCH);
        this.jdbc.update("insert into m_appuser (id, username) values (?, 't.moyo'), (?, 'chief.teller')", USER, CHIEF);
        this.jdbc.update("insert into m_staff (id, display_name) values (?, 'Moyo, Tendai'), (10, 'Ncube, Sipho')", STAFF);
        this.jdbc.update("insert into m_tellers (id, office_id, name) values (?, ?, 'Till 3')", TELLER, BRANCH);
        this.jdbc.update("insert into m_cashiers (id, staff_id, teller_id, start_date, end_date, full_day, start_time, end_time) "
                + "values (?, ?, ?, ?, ?, true, ' ', ' ')", CASHIER, STAFF, TELLER, TODAY, TODAY.plusDays(30));
        this.jdbc.update("insert into m_savings_account (id, account_no, currency_code) values (?, '000000012', 'USD')", SAVINGS);
        this.jdbc.update("insert into m_loan (id, account_no, currency_code) values (?, 'L-000000012', 'ZWG')", LOAN);
        this.jdbc.update("insert into m_organisation_currency (id, code) values (1, 'ZWG'), (2, 'USD')");
    }
}
