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
package org.apache.fineract.organisation.teller.day.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.apache.fineract.infrastructure.core.domain.FineractPlatformTenant;
import org.apache.fineract.infrastructure.core.exception.UnrecognizedQueryParamException;
import org.apache.fineract.infrastructure.core.service.Page;
import org.apache.fineract.infrastructure.core.service.PaginationHelper;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.apache.fineract.infrastructure.core.service.database.DatabaseSpecificSQLGenerator;
import org.apache.fineract.infrastructure.core.service.database.DatabaseType;
import org.apache.fineract.infrastructure.core.service.database.DatabaseTypeResolver;
import org.apache.fineract.infrastructure.core.service.database.RoutingDataSource;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.organisation.office.domain.Office;
import org.apache.fineract.organisation.teller.day.TillDayStatus;
import org.apache.fineract.organisation.teller.day.data.TillDayBalanceData;
import org.apache.fineract.organisation.teller.day.data.TillDayData;
import org.apache.fineract.organisation.teller.day.exception.TillDayNotFoundException;
import org.apache.fineract.organisation.teller.day.service.TillDayStore.BalanceFacts;
import org.apache.fineract.organisation.teller.day.service.TillDayStore.DayFacts;
import org.apache.fineract.organisation.teller.limit.service.TellerCashPositionReader;
import org.apache.fineract.organisation.teller.limit.service.TellerLimitStore;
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
 * Runs the till day statements on the PostgreSQL version the InnBucks cell runs: a day written, found, counted and
 * decided on once each; the keys that allow one day a date and one unclosed day at a time; the day's cash in each
 * currency; the till's side of an authorised difference; the commands still waiting for a checker; and the list and
 * read endpoints. Nothing else executes this SQL before a cell does.
 *
 * The schema is the minimum the statements read, with m_cashier_day and m_cashier_day_balance as changelog 0248 creates
 * them.
 */
@Testcontainers(disabledWithoutDocker = true)
class TillDaySqlPostgreSQLTest {

    @Container
    private static final PostgreSQLContainer<?> DATABASE = new PostgreSQLContainer<>(DockerImageName.parse("postgres:18.3"));

    private static final OffsetDateTime NOW = OffsetDateTime.of(2026, 12, 7, 6, 2, 11, 0, ZoneOffset.UTC);
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 7);
    private static final long BRANCH = 2L;
    private static final long OTHER_BRANCH = 3L;
    private static final long CASHIER = 15L;
    private static final long OTHER_CASHIER = 16L;
    private static final long FAR_CASHIER = 17L;
    private static final long STAFF = 9L;
    private static final long USER = 21L;
    private static final long CHIEF = 4L;

    private static DataSource dataSource;

    private JdbcTemplate jdbc;
    private TillDayStore store;

    @BeforeEach
    void setUp() {
        ThreadLocalContextUtil.setTenant(new FineractPlatformTenant(1L, "default", "Default", "Africa/Harare", null));
        if (dataSource == null) {
            dataSource = new SingleConnectionDataSource(DATABASE.getJdbcUrl(), DATABASE.getUsername(), DATABASE.getPassword(), true);
        }
        this.jdbc = new JdbcTemplate(dataSource);
        createSchema();
        this.store = new TillDayStore(this.jdbc);
    }

    @AfterEach
    void tearDown() {
        ThreadLocalContextUtil.reset();
    }

    // ---- days ------------------------------------------------------------------------------------------------------

    @Test
    void aDayIsWrittenOpenAndFoundByIdByDateAndAsItsCashiersUnclosedDay() {
        final Long dayId = open(CASHIER, 3L, BRANCH, STAFF, TODAY);

        final DayFacts day = this.store.findDay(dayId).orElseThrow();
        assertThat(day).isEqualTo(new DayFacts(dayId, CASHIER, 3L, BRANCH, ".2.", STAFF, TODAY, TillDayStatus.OPEN, USER, null));
        assertThat(day.within(".")).isTrue();
        assertThat(day.within(".2.")).isTrue();
        assertThat(day.within(".3.")).isFalse();
        assertThat(this.store.findDayOn(CASHIER, TODAY)).contains(day);
        assertThat(this.store.findDayOn(CASHIER, TODAY.minusDays(1))).isEmpty();
        assertThat(this.store.findDayOn(OTHER_CASHIER, TODAY)).isEmpty();
        assertThat(this.store.unclosedDayOfStaff(STAFF)).contains(day);
        assertThat(this.store.unclosedDayOfStaff(10L)).isEmpty();
        assertThat(this.store.findDay(999L)).isEmpty();
    }

    @Test
    void aTillHasOneDayADateAndOneUnclosedDayAtATime() {
        final Long dayId = open(CASHIER, 3L, BRANCH, STAFF, TODAY);

        assertThatThrownBy(() -> open(CASHIER, 3L, BRANCH, STAFF, TODAY)).isInstanceOf(DuplicateKeyException.class);
        // tomorrow, while today is not closed
        assertThatThrownBy(() -> open(CASHIER, 3L, BRANCH, STAFF, TODAY.plusDays(1))).isInstanceOf(DuplicateKeyException.class);
        // waiting for authorisation is not closed either
        assertThat(this.store.endCount(dayId, TillDayStatus.AWAITING_AUTHORISATION, USER, NOW, null)).isEqualTo(1);
        assertThatThrownBy(() -> open(CASHIER, 3L, BRANCH, STAFF, TODAY.plusDays(1))).isInstanceOf(DuplicateKeyException.class);

        // another till the same day is its own
        open(OTHER_CASHIER, 4L, BRANCH, 10L, TODAY);

        // once today is closed, tomorrow can be opened
        assertThat(this.store.decide(dayId, TillDayStatus.CLOSED, CHIEF, NOW, null)).isEqualTo(1);
        final Long tomorrow = open(CASHIER, 3L, BRANCH, STAFF, TODAY.plusDays(1));
        assertThat(this.store.unclosedDayOfStaff(STAFF)).hasValueSatisfying(day -> assertThat(day.id()).isEqualTo(tomorrow));
    }

    @Test
    void theStaffsEarliestUnclosedDayIsTheOneToFinishFirst() {
        final Long first = open(CASHIER, 3L, BRANCH, STAFF, TODAY.minusDays(2));
        // the same member of staff moved to another till, whose day is still open too
        open(OTHER_CASHIER, 4L, BRANCH, STAFF, TODAY.minusDays(1));

        assertThat(this.store.unclosedDayOfStaff(STAFF)).hasValueSatisfying(day -> assertThat(day.id()).isEqualTo(first));
    }

    @Test
    void theCashIsCountedOnceAndOnlyOnAnOpenDay() {
        final Long dayId = open(CASHIER, 3L, BRANCH, STAFF, TODAY);

        assertThat(this.store.endCount(dayId, TillDayStatus.AWAITING_AUTHORISATION, USER, NOW.plusHours(9), "Counted twice")).isEqualTo(1);
        // a second count, by anyone, finds the day no longer open and changes nothing
        assertThat(this.store.endCount(dayId, TillDayStatus.CLOSED, CHIEF, NOW.plusHours(10), "Mine")).isZero();

        final Map<String, Object> row = this.jdbc
                .queryForMap("select status, open_key, closed_by, closed_on_utc, close_note from m_cashier_day where id = ?", dayId);
        assertThat(row.get("status")).isEqualTo(200);
        assertThat(row.get("open_key")).isEqualTo(1);
        assertThat(row.get("closed_by")).isEqualTo(USER);
        assertThat(row.get("close_note")).isEqualTo("Counted twice");
    }

    @Test
    void aDifferenceIsDecidedOnceAndASentBackCountCanBeTakenAgain() {
        final Long dayId = open(CASHIER, 3L, BRANCH, STAFF, TODAY);
        // nothing to decide on an open day
        assertThat(this.store.decide(dayId, TillDayStatus.CLOSED, CHIEF, NOW, null)).isZero();

        this.store.endCount(dayId, TillDayStatus.AWAITING_AUTHORISATION, USER, NOW, "First count");
        assertThat(this.store.decide(dayId, TillDayStatus.OPEN, CHIEF, NOW.plusMinutes(5), "Count the 20s again")).isEqualTo(1);
        assertThat(this.store.decide(dayId, TillDayStatus.CLOSED, CHIEF, NOW.plusMinutes(6), null)).isZero();
        this.store.clearCount(dayId);
        final Map<String, Object> sentBack = this.jdbc.queryForMap(
                "select status, open_key, closed_by, close_note, decided_by, decision_note from m_cashier_day where id = ?", dayId);
        assertThat(sentBack.get("status")).isEqualTo(100);
        assertThat(sentBack.get("open_key")).isEqualTo(1);
        assertThat(sentBack.get("closed_by")).isNull();
        assertThat(sentBack.get("close_note")).isNull();
        // why it was sent back stays until the next count
        assertThat(sentBack.get("decided_by")).isEqualTo(CHIEF);
        assertThat(sentBack.get("decision_note")).isEqualTo("Count the 20s again");

        // counted again: the earlier decision is cleared; then authorised, which closes the day for good
        this.store.endCount(dayId, TillDayStatus.AWAITING_AUTHORISATION, USER, NOW.plusMinutes(20), "Second count");
        assertThat(this.jdbc.queryForObject("select decided_by from m_cashier_day where id = ?", Long.class, dayId)).isNull();
        assertThat(this.store.decide(dayId, TillDayStatus.CLOSED, CHIEF, NOW.plusMinutes(25), "Agreed with the cashier")).isEqualTo(1);
        assertThat(this.store.findDay(dayId).orElseThrow().status()).isEqualTo(TillDayStatus.CLOSED);
        assertThat(this.jdbc.queryForObject("select open_key from m_cashier_day where id = ?", Integer.class, dayId)).isNull();
        assertThat(this.store.unclosedDayOfStaff(STAFF)).isEmpty();
    }

    // ---- the day's cash --------------------------------------------------------------------------------------------

    @Test
    void theDaysCashIsItsOpeningThenTheCountInEachCurrency() {
        final Long dayId = open(CASHIER, 3L, BRANCH, STAFF, TODAY);
        this.store.insertOpening(dayId, "USD", new BigDecimal("10000"));
        this.store.insertOpening(dayId, "ZWG", BigDecimal.ZERO);

        this.store.saveCount(dayId, "USD", new BigDecimal("12480"), new BigDecimal("12460"), new BigDecimal("-20"));
        // a currency the day was not opened in gets a row of its own, opened at nothing
        this.store.saveCount(dayId, "EUR", BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO);

        final List<BalanceFacts> balances = this.store.balances(dayId);
        assertThat(balances).extracting(BalanceFacts::currencyCode).containsExactly("EUR", "USD", "ZWG");
        assertThat(balances.get(0).openingCash()).isEqualByComparingTo("0");
        final BalanceFacts usd = balances.get(1);
        assertThat(usd.openingCash()).isEqualByComparingTo("10000");
        assertThat(usd.expectedCash()).isEqualByComparingTo("12480");
        assertThat(usd.declaredCash()).isEqualByComparingTo("12460");
        assertThat(usd.difference()).isEqualByComparingTo("-20");
        assertThat(balances.get(2).expectedCash()).isNull();

        // a count sent back leaves only the opening cash
        this.store.clearCount(dayId);
        assertThat(this.store.balances(dayId)).allSatisfy(balance -> {
            assertThat(balance.expectedCash()).isNull();
            assertThat(balance.declaredCash()).isNull();
            assertThat(balance.difference()).isNull();
        });
        assertThat(this.store.balances(dayId).get(1).openingCash()).isEqualByComparingTo("10000");
        assertThat(this.store.balances(999L)).isEmpty();
    }

    @Test
    void anAuthorisedDifferenceIsWrittenWhereTheTillSummaryReadsIt() {
        final Long dayId = open(CASHIER, 3L, BRANCH, STAFF, TODAY);

        this.store.insertCashierTransaction(CASHIER, TillDayStore.CASHIER_TXN_CASH_OUT, new BigDecimal("20"), TODAY,
                LocalDateTime.of(2026, 12, 7, 17, 40), dayId, "Till day " + dayId + " cash shortage", "USD");

        final Map<String, Object> row = this.jdbc.queryForMap(
                "select cashier_id, txn_type, txn_amount, txn_date, entity_type, entity_id, txn_note, currency_code from m_cashier_transactions");
        assertThat(row.get("cashier_id")).isEqualTo(CASHIER);
        assertThat(row.get("txn_type")).isEqualTo(104);
        assertThat((BigDecimal) row.get("txn_amount")).isEqualByComparingTo("20");
        assertThat(row.get("entity_type")).isEqualTo("till day");
        assertThat(row.get("entity_id")).isEqualTo(dayId);
        assertThat(row.get("currency_code")).isEqualTo("USD");
    }

    @Test
    void theCommandsStillWaitingForACheckerAreThoseOfTheStaffsUsers() {
        this.jdbc.update("insert into m_portfolio_command_source (id, maker_id, status) values (1, ?, 2), (2, ?, 2), (3, ?, 1), (4, ?, 2), "
                + "(5, ?, 3)", USER, USER, USER, CHIEF, USER);

        assertThat(this.store.countCommandsAwaitingApproval(STAFF)).isEqualTo(2);
        assertThat(this.store.countCommandsAwaitingApproval(10L)).isZero();
    }

    // ---- reading ---------------------------------------------------------------------------------------------------

    @Test
    void aDayIsReadInTheCallersOfficesWithWhoDidWhat() {
        final Long dayId = open(CASHIER, 3L, BRANCH, STAFF, TODAY);
        this.store.endCount(dayId, TillDayStatus.AWAITING_AUTHORISATION, USER, NOW.plusHours(9), "Counted twice");
        this.store.decide(dayId, TillDayStatus.CLOSED, CHIEF, NOW.plusHours(10), "Agreed with the cashier");

        final TillDayData day = this.store.findDayData(dayId, ".2.").orElseThrow();
        assertThat(day.getTellerName()).isEqualTo("Till 1");
        assertThat(day.getStaffName()).isEqualTo("Moyo, Tendai");
        assertThat(day.getOfficeName()).isEqualTo("Harare Branch");
        assertThat(day.getBusinessDate()).isEqualTo(TODAY);
        assertThat(day.getStatus().getCode()).isEqualTo("closed");
        assertThat(day.getOpenedByUsername()).isEqualTo("t.moyo");
        assertThat(day.getOpenedAt()).isAtSameInstantAs(NOW);
        assertThat(day.getOpenNote()).isEqualTo("Float from the vault");
        assertThat(day.getClosedByUsername()).isEqualTo("t.moyo");
        assertThat(day.getClosedAt()).isAtSameInstantAs(NOW.plusHours(9));
        assertThat(day.getDecidedByUsername()).isEqualTo("chief.teller");
        assertThat(day.getDecisionNote()).isEqualTo("Agreed with the cashier");

        assertThat(this.store.findDayData(dayId, ".")).isPresent();
        assertThat(this.store.findDayData(dayId, ".3.")).isEmpty();
    }

    @Test
    void anOpenDayIsReadWithWhatTheTillShouldHoldNowAndWhatStandsInTheWayOfClosingIt() {
        final Long dayId = open(CASHIER, 3L, BRANCH, STAFF, TODAY);
        this.store.insertOpening(dayId, "USD", new BigDecimal("10000"));

        final TillDayReadPlatformServiceImpl reader = readServiceAt(".2.");
        final TillDayData day = reader.retrieveDay(dayId);

        assertThat(day.getBalances()).extracting(TillDayBalanceData::getCurrencyCode).containsExactly("USD", "ZWG");
        assertThat(day.getBalances().get(0).getOpeningCash()).isEqualByComparingTo("10000");
        assertThat(day.getBalances().get(0).getExpectedCash()).isEqualByComparingTo("12480");
        assertThat(day.getBalances().get(0).getDeclaredCash()).isNull();
        // a currency the day was not opened in opened at nothing
        assertThat(day.getBalances().get(1).getOpeningCash()).isEqualByComparingTo("0");
        assertThat(day.getTransfersInTransit()).isEqualTo(1);
        assertThat(day.getPendingLimitApprovals()).isZero();
        assertThat(day.getCommandsAwaitingApproval()).isZero();

        assertThatThrownBy(() -> readServiceAt(".3.").retrieveDay(dayId)).isInstanceOf(TillDayNotFoundException.class);
    }

    @Test
    void aCountedDayIsReadWithTheFiguresTheCountWasSetAgainst() {
        final Long dayId = open(CASHIER, 3L, BRANCH, STAFF, TODAY);
        this.store.insertOpening(dayId, "USD", new BigDecimal("10000"));
        this.store.saveCount(dayId, "USD", new BigDecimal("12480"), new BigDecimal("12460"), new BigDecimal("-20"));
        this.store.endCount(dayId, TillDayStatus.AWAITING_AUTHORISATION, USER, NOW, null);

        final TillDayData day = readServiceAt(".2.").retrieveDay(dayId);

        assertThat(day.getBalances()).hasSize(1);
        assertThat(day.getBalances().get(0).getExpectedCash()).isEqualByComparingTo("12480");
        assertThat(day.getBalances().get(0).getDifference()).isEqualByComparingTo("-20");
        assertThat(day.getTransfersInTransit()).isNull();
    }

    @Test
    void daysAreListedNewestFirstInTheCallersOfficesAndFilteredAndPaged() {
        final Long first = open(CASHIER, 3L, BRANCH, STAFF, TODAY.minusDays(1));
        this.store.endCount(first, TillDayStatus.CLOSED, USER, NOW, null);
        final Long second = open(CASHIER, 3L, BRANCH, STAFF, TODAY);
        this.store.endCount(second, TillDayStatus.AWAITING_AUTHORISATION, USER, NOW, null);
        final Long other = open(OTHER_CASHIER, 4L, BRANCH, 10L, TODAY);
        final Long far = open(FAR_CASHIER, 5L, OTHER_BRANCH, 11L, TODAY);

        final TillDayReadPlatformServiceImpl branch = readServiceAt(".2.");
        assertThat(ids(branch.retrieveDays(null, null, null, null, null, null))).containsExactly(other, second, first);
        assertThat(branch.retrieveDays(null, null, null, null, null, null).getTotalFilteredRecords()).isEqualTo(3);
        assertThat(ids(branch.retrieveDays("awaitingAuthorisation", null, null, null, null, null))).containsExactly(second);
        assertThat(ids(branch.retrieveDays("CLOSED", null, null, null, null, null))).containsExactly(first);
        assertThat(ids(branch.retrieveDays(null, null, null, CASHIER, null, null))).containsExactly(second, first);
        assertThat(ids(branch.retrieveDays(null, null, 4L, null, null, null))).containsExactly(other);
        assertThat(ids(branch.retrieveDays(null, OTHER_BRANCH, null, null, null, null))).isEmpty();
        final Page<TillDayData> page = branch.retrieveDays(null, null, null, null, 1, 1);
        assertThat(ids(page)).containsExactly(second);
        assertThat(page.getTotalFilteredRecords()).isEqualTo(3);
        // the list carries no balances
        assertThat(page.getPageItems().get(0).getBalances()).isNull();

        assertThat(ids(readServiceAt(".").retrieveDays(null, null, null, null, null, null))).containsExactly(far, other, second, first);
        assertThatThrownBy(() -> branch.retrieveDays("pending", null, null, null, null, null))
                .isInstanceOf(UnrecognizedQueryParamException.class);
    }

    // ---- stand-ins -------------------------------------------------------------------------------------------------

    private Long open(final long cashierId, final long tellerId, final long officeId, final long staffId, final LocalDate date) {
        return this.store.insertDay(cashierId, tellerId, officeId, staffId, date, USER, NOW, "Float from the vault");
    }

    private static List<Long> ids(final Page<TillDayData> page) {
        return page.getPageItems().stream().map(TillDayData::getId).toList();
    }

    private TillDayReadPlatformServiceImpl readServiceAt(final String hierarchy) {
        final Office office = mock(Office.class);
        when(office.getHierarchy()).thenReturn(hierarchy);
        final AppUser user = mock(AppUser.class);
        when(user.getOffice()).thenReturn(office);
        final PlatformSecurityContext context = mock(PlatformSecurityContext.class);
        when(context.authenticatedUser()).thenReturn(user);
        final CashTransferStore transferStore = mock(CashTransferStore.class);
        when(transferStore.organisationCurrencies()).thenReturn(List.of("USD", "ZWG"));
        when(transferStore.countInTransitOfTill(anyLong())).thenReturn(1);
        final TellerCashPositionReader positionReader = mock(TellerCashPositionReader.class);
        when(positionReader.netCash(CASHIER, "USD")).thenReturn(new BigDecimal("12480"));
        when(positionReader.netCash(CASHIER, "ZWG")).thenReturn(BigDecimal.ZERO);
        final DatabaseTypeResolver resolver = mock(DatabaseTypeResolver.class);
        when(resolver.databaseType()).thenReturn(DatabaseType.POSTGRESQL);
        when(resolver.isPostgreSQL()).thenReturn(true);
        final DatabaseSpecificSQLGenerator sqlGenerator = new DatabaseSpecificSQLGenerator(resolver, mock(RoutingDataSource.class));
        return new TillDayReadPlatformServiceImpl(context, this.store, mock(TellerLimitStore.class), transferStore, positionReader,
                this.jdbc, new PaginationHelper(sqlGenerator, resolver), sqlGenerator);
    }

    private void createSchema() {
        for (final String table : List.of("m_cashier_day_balance", "m_cashier_day", "m_cashier_transactions", "m_portfolio_command_source",
                "m_tellers", "m_staff", "m_appuser", "m_office")) {
            this.jdbc.execute("drop table if exists " + table + " cascade");
        }
        this.jdbc.execute("create table m_office (id bigint primary key, hierarchy varchar(100), name varchar(100))");
        this.jdbc.execute("create table m_appuser (id bigint primary key, username varchar(100), staff_id bigint)");
        this.jdbc.execute("create table m_staff (id bigint primary key, display_name varchar(100))");
        this.jdbc.execute("create table m_tellers (id bigint primary key, office_id bigint not null, name varchar(100))");
        this.jdbc.execute("create table m_portfolio_command_source (id bigint primary key, maker_id bigint not null, status smallint)");
        this.jdbc.execute("create table m_cashier_transactions (id bigint generated by default as identity primary key, "
                + "cashier_id bigint not null, txn_type smallint not null, txn_amount decimal(19, 6) not null, txn_date date not null, "
                + "created_date timestamp not null, entity_type varchar(50), entity_id bigint, txn_note varchar(200), "
                + "currency_code varchar(3))");
        this.jdbc.execute("create table m_cashier_day (id bigint generated by default as identity primary key, cashier_id bigint not null, "
                + "teller_id bigint not null, office_id bigint not null references m_office (id), staff_id bigint not null, "
                + "business_date date not null, status smallint not null, open_key smallint, "
                + "opened_by bigint not null references m_appuser (id), opened_on_utc timestamp with time zone not null, "
                + "open_note varchar(500), closed_by bigint references m_appuser (id), closed_on_utc timestamp with time zone, "
                + "close_note varchar(500), decided_by bigint references m_appuser (id), decided_on_utc timestamp with time zone, "
                + "decision_note varchar(500), constraint uk_m_cashier_day_cashier_date unique (cashier_id, business_date), "
                + "constraint uk_m_cashier_day_one_open unique (cashier_id, open_key))");
        this.jdbc.execute("create table m_cashier_day_balance (id bigint generated by default as identity primary key, "
                + "cashier_day_id bigint not null references m_cashier_day (id) on delete cascade, currency_code varchar(3) not null, "
                + "opening_cash decimal(19, 6) default 0 not null, expected_cash decimal(19, 6), declared_cash decimal(19, 6), "
                + "difference decimal(19, 6), constraint uk_m_cashier_day_balance_day_currency unique (cashier_day_id, currency_code))");

        this.jdbc.update("insert into m_office (id, hierarchy, name) values (1, '.', 'Head Office'), (?, '.2.', 'Harare Branch'), "
                + "(?, '.3.', 'Bulawayo Branch')", BRANCH, OTHER_BRANCH);
        this.jdbc.update("insert into m_appuser (id, username, staff_id) values (?, 't.moyo', ?), (?, 'chief.teller', 12)", USER, STAFF,
                CHIEF);
        this.jdbc.update("insert into m_staff (id, display_name) values (?, 'Moyo, Tendai'), (10, 'Ncube, Sipho'), (11, 'Dube, Rudo')",
                STAFF);
        this.jdbc.update("insert into m_tellers (id, office_id, name) values (3, ?, 'Till 1'), (4, ?, 'Till 2'), (5, ?, 'Till 9')", BRANCH,
                BRANCH, OTHER_BRANCH);
    }
}
