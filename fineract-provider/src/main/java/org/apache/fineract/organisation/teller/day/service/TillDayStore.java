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

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.domain.JdbcSupport;
import org.apache.fineract.organisation.teller.day.TillDayStatus;
import org.apache.fineract.organisation.teller.day.data.TillDayData;
import org.springframework.jdbc.core.ArgumentPreparedStatementSetter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Component;

/**
 * Every statement that reads or writes m_cashier_day and m_cashier_day_balance, the till's side of an authorised
 * difference in m_cashier_transactions, and the one question the close asks of the audit trail. Plain SQL with bound
 * parameters, so it runs unchanged on PostgreSQL and MySQL.
 */
@Component
@RequiredArgsConstructor
public class TillDayStore {

    /** Cash a till took in, and paid out, as the till summary counts it. */
    static final int CASHIER_TXN_CASH_IN = 103;
    static final int CASHIER_TXN_CASH_OUT = 104;
    /** What a till's own rows for an authorised difference are marked with. */
    static final String CASHIER_TXN_ENTITY = "till day";
    /** A command recorded and not yet approved by a checker. */
    private static final int COMMAND_AWAITING_APPROVAL = 2;

    private static final String DAY_FACTS = "select d.id, d.cashier_id, d.teller_id, d.office_id, o.hierarchy, d.staff_id, "
            + "d.business_date, d.status, d.opened_by, d.closed_by from m_cashier_day d join m_office o on o.id = d.office_id ";

    private static final String DAY_COLUMNS = "d.id as id, d.teller_id as tellerId, t.name as tellerName, d.cashier_id as cashierId, "
            + "d.staff_id as staffId, s.display_name as staffName, d.office_id as officeId, o.name as officeName, "
            + "d.business_date as businessDate, d.status as status, d.opened_by as openedBy, ou.username as openedByUsername, "
            + "d.opened_on_utc as openedOnUtc, d.open_note as openNote, d.closed_by as closedBy, cu.username as closedByUsername, "
            + "d.closed_on_utc as closedOnUtc, d.close_note as closeNote, d.decided_by as decidedBy, du.username as decidedByUsername, "
            + "d.decided_on_utc as decidedOnUtc, d.decision_note as decisionNote";

    private static final String DAY_FROM = " from m_cashier_day d join m_office o on o.id = d.office_id "
            + "left join m_tellers t on t.id = d.teller_id left join m_staff s on s.id = d.staff_id "
            + "left join m_appuser ou on ou.id = d.opened_by left join m_appuser cu on cu.id = d.closed_by "
            + "left join m_appuser du on du.id = d.decided_by ";

    private final JdbcTemplate jdbcTemplate;

    /** What the rules need to know of a day, with the hierarchy of its office. */
    public record DayFacts(Long id, Long cashierId, Long tellerId, Long officeId, String officeHierarchy, Long staffId,
            LocalDate businessDate, TillDayStatus status, Long openedBy, Long closedBy) {

        /** Whether a user of the office with that hierarchy acts for the day's office: theirs, or one under it. */
        public boolean within(final String userHierarchy) {
            return this.officeHierarchy != null && userHierarchy != null && this.officeHierarchy.startsWith(userHierarchy);
        }
    }

    /**
     * A day's cash in one currency as stored; everything but the opening cash is null until the cashier has counted.
     */
    public record BalanceFacts(String currencyCode, BigDecimal openingCash, BigDecimal expectedCash, BigDecimal declaredCash,
            BigDecimal difference) {
    }

    // ---- days ------------------------------------------------------------------------------------------------------

    public Optional<DayFacts> findDay(final Long dayId) {
        return this.jdbcTemplate.query(DAY_FACTS + "where d.id = ?", TillDayStore::dayFacts, dayId).stream().findFirst();
    }

    /**
     * @return the day of a till allocation on a business date, or empty when it opened none
     */
    public Optional<DayFacts> findDayOn(final Long cashierId, final LocalDate businessDate) {
        return this.jdbcTemplate
                .query(DAY_FACTS + "where d.cashier_id = ? and d.business_date = ?", TillDayStore::dayFacts, cashierId, businessDate)
                .stream().findFirst();
    }

    /**
     * @return the earliest day of a member of staff that is not closed, on whichever till, or empty when they have none
     */
    public Optional<DayFacts> unclosedDayOfStaff(final Long staffId) {
        return this.jdbcTemplate.query(DAY_FACTS + "where d.staff_id = ? and d.open_key = 1 order by d.business_date, d.id",
                TillDayStore::dayFacts, staffId).stream().findFirst();
    }

    private static DayFacts dayFacts(final ResultSet rs, final int rowNum) throws SQLException {
        return new DayFacts(rs.getLong("id"), rs.getLong("cashier_id"), rs.getLong("teller_id"), rs.getLong("office_id"),
                rs.getString("hierarchy"), rs.getLong("staff_id"), JdbcSupport.getLocalDate(rs, "business_date"),
                TillDayStatus.fromInt(rs.getInt("status")), JdbcSupport.getLong(rs, "opened_by"), JdbcSupport.getLong(rs, "closed_by"));
    }

    /**
     * Records a day as open. The unique keys allow one day per till allocation and date, and one day of a till
     * allocation at a time that is not closed.
     *
     * @return its id
     */
    public Long insertDay(final Long cashierId, final Long tellerId, final Long officeId, final Long staffId, final LocalDate businessDate,
            final Long userId, final OffsetDateTime at, final String note) {
        final Object[] arguments = { cashierId, tellerId, officeId, staffId, businessDate, TillDayStatus.OPEN.getValue(), userId, at,
                note };
        final KeyHolder keyHolder = new GeneratedKeyHolder();
        this.jdbcTemplate.update(connection -> {
            final PreparedStatement statement = connection.prepareStatement(
                    "insert into m_cashier_day (cashier_id, teller_id, office_id, staff_id, business_date, status, "
                            + "open_key, opened_by, opened_on_utc, open_note) values (?, ?, ?, ?, ?, ?, 1, ?, ?, ?)",
                    new String[] { "id" });
            new ArgumentPreparedStatementSetter(arguments).setValues(statement);
            return statement;
        }, keyHolder);
        final Number id = keyHolder.getKey();
        if (id == null) {
            throw new IllegalStateException("The database returned no id for the till day just written");
        }
        return id.longValue();
    }

    /**
     * The cashier has counted. Guarded on the day being open, so a count someone else finished a moment ago stands.
     *
     * @param status
     *            CLOSED when the count agreed with the till, AWAITING_AUTHORISATION when it did not
     * @return 1 when this call took the count, 0 when the day was no longer open
     */
    public int endCount(final Long dayId, final TillDayStatus status, final Long userId, final OffsetDateTime at, final String note) {
        return this.jdbcTemplate.update(
                "update m_cashier_day set status = ?, open_key = ?, closed_by = ?, closed_on_utc = ?, close_note = ?, decided_by = null, "
                        + "decided_on_utc = null, decision_note = null where id = ? and status = ?",
                status.getValue(), status == TillDayStatus.CLOSED ? null : 1, userId, at, note, dayId, TillDayStatus.OPEN.getValue());
    }

    /**
     * Someone has decided on a difference. Guarded on the day waiting for that decision.
     *
     * @param status
     *            CLOSED when the difference was authorised, OPEN when the count was sent back
     * @return 1 when this call decided it, 0 when the day was no longer waiting
     */
    public int decide(final Long dayId, final TillDayStatus status, final Long userId, final OffsetDateTime at, final String note) {
        return this.jdbcTemplate.update(
                "update m_cashier_day set status = ?, open_key = ?, decided_by = ?, decided_on_utc = ?, decision_note = ? "
                        + "where id = ? and status = ?",
                status.getValue(), status == TillDayStatus.CLOSED ? null : 1, userId, at, note, dayId,
                TillDayStatus.AWAITING_AUTHORISATION.getValue());
    }

    /** Takes a count that was sent back off the day: who counted, and what they declared. */
    public void clearCount(final Long dayId) {
        this.jdbcTemplate.update("update m_cashier_day set closed_by = null, closed_on_utc = null, close_note = null where id = ?", dayId);
        this.jdbcTemplate.update(
                "update m_cashier_day_balance set expected_cash = null, declared_cash = null, difference = null where cashier_day_id = ?",
                dayId);
    }

    // ---- the day's cash --------------------------------------------------------------------------------------------

    public void insertOpening(final Long dayId, final String currencyCode, final BigDecimal openingCash) {
        this.jdbcTemplate.update("insert into m_cashier_day_balance (cashier_day_id, currency_code, opening_cash) values (?, ?, ?)", dayId,
                currencyCode, openingCash);
    }

    /**
     * Writes what the cashier counted in one currency beside what the till should hold. A currency the day was not
     * opened in gets a row with nothing as its opening cash.
     */
    public void saveCount(final Long dayId, final String currencyCode, final BigDecimal expected, final BigDecimal declared,
            final BigDecimal difference) {
        final int updated = this.jdbcTemplate.update(
                "update m_cashier_day_balance set expected_cash = ?, declared_cash = ?, "
                        + "difference = ? where cashier_day_id = ? and currency_code = ?",
                expected, declared, difference, dayId, currencyCode);
        if (updated == 0) {
            this.jdbcTemplate.update("insert into m_cashier_day_balance (cashier_day_id, currency_code, opening_cash, expected_cash, "
                    + "declared_cash, difference) values (?, ?, 0, ?, ?, ?)", dayId, currencyCode, expected, declared, difference);
        }
    }

    public List<BalanceFacts> balances(final Long dayId) {
        return this.jdbcTemplate.query(
                "select b.currency_code, b.opening_cash, b.expected_cash, b.declared_cash, b.difference from m_cashier_day_balance b "
                        + "where b.cashier_day_id = ? order by b.currency_code",
                (rs, rowNum) -> new BalanceFacts(rs.getString("currency_code"), rs.getBigDecimal("opening_cash"),
                        rs.getBigDecimal("expected_cash"), rs.getBigDecimal("declared_cash"), rs.getBigDecimal("difference")),
                dayId);
    }

    /**
     * Writes an authorised difference where the till summary reads it, so the till holds what was counted: cash out for
     * a shortage, cash in for an excess.
     */
    public void insertCashierTransaction(final Long cashierId, final int txnType, final BigDecimal amount, final LocalDate date,
            final LocalDateTime createdAt, final Long dayId, final String note, final String currencyCode) {
        this.jdbcTemplate.update(
                "insert into m_cashier_transactions (cashier_id, txn_type, txn_amount, txn_date, created_date, entity_type, entity_id, "
                        + "txn_note, currency_code) values (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                cashierId, txnType, amount, date, createdAt, CASHIER_TXN_ENTITY, dayId, note, currencyCode);
    }

    // ---- unfinished business ---------------------------------------------------------------------------------------

    /**
     * @return how many commands made by the users of a member of staff are recorded and still wait for a checker
     */
    public int countCommandsAwaitingApproval(final Long staffId) {
        final Integer found = this.jdbcTemplate.queryForObject(
                "select count(*) from m_portfolio_command_source c "
                        + "join m_appuser u on u.id = c.maker_id where u.staff_id = ? and c.status = ?",
                Integer.class, staffId, COMMAND_AWAITING_APPROVAL);
        return found == null ? 0 : found;
    }

    // ---- reading ---------------------------------------------------------------------------------------------------

    /**
     * @return the day without its balances, or empty when it does not exist or is in an office the hierarchy does not
     *         cover
     */
    public Optional<TillDayData> findDayData(final Long dayId, final String userHierarchy) {
        return this.jdbcTemplate.query("select " + DAY_COLUMNS + DAY_FROM + "where d.id = ? and o.hierarchy like ?", new DayMapper(), dayId,
                userHierarchy + "%").stream().findFirst();
    }

    /** The list's select, up to and including its office filter; the caller adds further filters, order and paging. */
    String daysListSql(final String calcFoundRows) {
        return "select " + calcFoundRows + " " + DAY_COLUMNS + DAY_FROM + "where o.hierarchy like ?";
    }

    RowMapper<TillDayData> dayMapper() {
        return new DayMapper();
    }

    private static final class DayMapper implements RowMapper<TillDayData> {

        @Override
        public TillDayData mapRow(final ResultSet rs, final int rowNum) throws SQLException {
            return TillDayData.builder() //
                    .id(rs.getLong("id")) //
                    .tellerId(rs.getLong("tellerId")) //
                    .tellerName(rs.getString("tellerName")) //
                    .cashierId(rs.getLong("cashierId")) //
                    .staffId(rs.getLong("staffId")) //
                    .staffName(rs.getString("staffName")) //
                    .officeId(rs.getLong("officeId")) //
                    .officeName(rs.getString("officeName")) //
                    .businessDate(JdbcSupport.getLocalDate(rs, "businessDate")) //
                    .status(TillDayStatus.fromInt(rs.getInt("status")).toData()) //
                    .openedByUserId(JdbcSupport.getLong(rs, "openedBy")) //
                    .openedByUsername(rs.getString("openedByUsername")) //
                    .openedAt(JdbcSupport.getOffsetDateTime(rs, "openedOnUtc")) //
                    .openNote(rs.getString("openNote")) //
                    .closedByUserId(JdbcSupport.getLong(rs, "closedBy")) //
                    .closedByUsername(rs.getString("closedByUsername")) //
                    .closedAt(JdbcSupport.getOffsetDateTime(rs, "closedOnUtc")) //
                    .closeNote(rs.getString("closeNote")) //
                    .decidedByUserId(JdbcSupport.getLong(rs, "decidedBy")) //
                    .decidedByUsername(rs.getString("decidedByUsername")) //
                    .decidedAt(JdbcSupport.getOffsetDateTime(rs, "decidedOnUtc")) //
                    .decisionNote(rs.getString("decisionNote")) //
                    .build();
        }
    }
}
