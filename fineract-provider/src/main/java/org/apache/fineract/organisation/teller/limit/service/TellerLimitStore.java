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

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.domain.JdbcSupport;
import org.apache.fineract.organisation.teller.limit.TellerLimitApprovalStatus;
import org.apache.fineract.organisation.teller.limit.TellerLimitTransactionType;
import org.apache.fineract.organisation.teller.limit.data.TellerCashLimitData;
import org.apache.fineract.organisation.teller.limit.data.TellerLimitApprovalData;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Component;

/**
 * Every statement that reads or writes m_teller_cash_limit and m_teller_limit_approval, and the few facts about tills,
 * accounts and commands the limit rules need. Plain SQL with bound parameters, so it runs unchanged on PostgreSQL and
 * MySQL; dates and times the rules need are computed in Java and bound.
 */
@Component
@RequiredArgsConstructor
public class TellerLimitStore {

    /**
     * The till allocation a staff member is working at a given date and time: three parameters, staff id, date, time.
     * The same rule as the till check at loan disbursal (CashierTransactionDataValidator): the allocation's dates
     * include the date, and its hours include the time unless it is a full-day allocation or has no usable hours. CASE
     * keeps the cast away from a row whose hours are blank, which PostgreSQL would refuse to cast.
     */
    static final String WORKING_NOW = "c.staff_id = ? and ? between c.start_date and c.end_date "
            + "and case when c.full_day = true or coalesce(trim(c.start_time), '') = '' or coalesce(trim(c.end_time), '') = '' "
            + "then true else cast(? as time) between cast(trim(c.start_time) as time) and cast(trim(c.end_time) as time) end";

    private static final String APPROVAL_COLUMNS = "a.id as id, a.teller_id as tellerId, t.name as tellerName, "
            + "a.cashier_id as cashierId, a.staff_id as staffId, s.display_name as staffName, a.office_id as officeId, "
            + "o.name as officeName, a.transaction_type as transactionType, a.account_id as accountId, "
            + "coalesce(sa.account_no, l.account_no) as accountNo, a.currency_code as currencyCode, a.amount as amount, "
            + "a.status as status, a.note as note, a.requested_by as requestedBy, ru.username as requestedByUsername, "
            + "a.requested_on_utc as requestedOnUtc, a.decided_by as decidedBy, du.username as decidedByUsername, "
            + "a.decided_on_utc as decidedOnUtc, a.decision_note as decisionNote, a.used_on_utc as usedOnUtc";

    private static final String APPROVAL_FROM = " from m_teller_limit_approval a join m_office o on o.id = a.office_id "
            + "left join m_tellers t on t.id = a.teller_id left join m_staff s on s.id = a.staff_id "
            + "left join m_savings_account sa on sa.id = a.account_id and a.transaction_type in (1, 2) "
            + "left join m_loan l on l.id = a.account_id and a.transaction_type in (3, 4) "
            + "left join m_appuser ru on ru.id = a.requested_by left join m_appuser du on du.id = a.decided_by ";

    private final JdbcTemplate jdbcTemplate;

    /** A till and the office it stands in. */
    public record TellerFacts(Long tellerId, String name, Long officeId) {
    }

    /** One allocation of a staff member to a till. */
    public record CashierFacts(Long cashierId, Long tellerId, Long staffId, Long officeId) {
    }

    /** The limits of a till in one currency; either may be null. */
    public record Limits(BigDecimal cashLimit, BigDecimal transactionLimit) {
    }

    /** The account a transaction is on. */
    public record AccountFacts(Long accountId, String accountNo, String currencyCode) {
    }

    /** What a command is, as the audit trail names it. */
    public record CommandFacts(String entityName, String actionName) {
    }

    // ---- tills ---------------------------------------------------------------------------------------------------

    /**
     * @return the till, or empty when it does not exist or stands outside the office hierarchy given
     */
    public Optional<TellerFacts> findTeller(final Long tellerId, final String officeHierarchy) {
        final List<TellerFacts> found = this.jdbcTemplate.query(
                "select t.id as tellerId, t.name as tellerName, t.office_id as officeId from m_tellers t "
                        + "join m_office o on o.id = t.office_id where t.id = ? and o.hierarchy like ?",
                (rs, rowNum) -> new TellerFacts(rs.getLong("tellerId"), rs.getString("tellerName"), rs.getLong("officeId")), tellerId,
                officeHierarchy + "%");
        return found.stream().findFirst();
    }

    /**
     * @return the allocation, or empty when the till has none by that id
     */
    public Optional<CashierFacts> findCashier(final Long tellerId, final Long cashierId) {
        final List<CashierFacts> found = this.jdbcTemplate.query(
                "select c.id as cashierId, c.teller_id as tellerId, c.staff_id as staffId, t.office_id as officeId from m_cashiers c "
                        + "join m_tellers t on t.id = c.teller_id where c.id = ? and c.teller_id = ?",
                TellerLimitStore::cashier, cashierId, tellerId);
        return found.stream().findFirst();
    }

    /**
     * Takes the allocation's row lock for the rest of the transaction, so two movements of cash into one till are
     * checked against its cash limit one after the other.
     *
     * @return the allocation, or empty when there is none by that id
     */
    public Optional<CashierFacts> lockCashier(final Long cashierId) {
        final List<Long> locked = this.jdbcTemplate.queryForList("select c.id from m_cashiers c where c.id = ? for update", Long.class,
                cashierId);
        if (locked.isEmpty()) {
            return Optional.empty();
        }
        final List<CashierFacts> found = this.jdbcTemplate.query(
                "select c.id as cashierId, c.teller_id as tellerId, c.staff_id as staffId, t.office_id as officeId from m_cashiers c "
                        + "join m_tellers t on t.id = c.teller_id where c.id = ?",
                TellerLimitStore::cashier, cashierId);
        return found.stream().findFirst();
    }

    /**
     * @return the till allocation the staff member is working at that date and time, or empty when they are working
     *         none
     */
    public Optional<CashierFacts> workingTill(final Long staffId, final LocalDate date, final LocalTime time) {
        final List<CashierFacts> found = this.jdbcTemplate.query(
                "select c.id as cashierId, c.teller_id as tellerId, c.staff_id as staffId, t.office_id as officeId from m_cashiers c "
                        + "join m_tellers t on t.id = c.teller_id where " + WORKING_NOW + " order by c.id",
                TellerLimitStore::cashier, staffId, date, time);
        return found.stream().findFirst();
    }

    /**
     * @return whether the staff member is working that till allocation at that date and time
     */
    public boolean worksTill(final Long staffId, final Long cashierId, final LocalDate date, final LocalTime time) {
        final Integer found = this.jdbcTemplate.queryForObject("select count(*) from m_cashiers c where c.id = ? and " + WORKING_NOW,
                Integer.class, cashierId, staffId, date, time);
        return found != null && found > 0;
    }

    private static CashierFacts cashier(final ResultSet rs, final int rowNum) throws SQLException {
        return new CashierFacts(rs.getLong("cashierId"), rs.getLong("tellerId"), rs.getLong("staffId"), rs.getLong("officeId"));
    }

    // ---- limits --------------------------------------------------------------------------------------------------

    public List<TellerCashLimitData> limits(final Long tellerId) {
        return this.jdbcTemplate.query(
                "select l.currency_code as currencyCode, l.cash_limit as cashLimit, l.transaction_limit as transactionLimit, "
                        + "l.updated_on_utc as updatedOnUtc, u.username as updatedByUsername from m_teller_cash_limit l "
                        + "left join m_appuser u on u.id = l.updated_by where l.teller_id = ? order by l.currency_code",
                (rs, rowNum) -> new TellerCashLimitData(rs.getString("currencyCode"), rs.getBigDecimal("cashLimit"),
                        rs.getBigDecimal("transactionLimit"), JdbcSupport.getOffsetDateTime(rs, "updatedOnUtc"),
                        rs.getString("updatedByUsername")),
                tellerId);
    }

    public Optional<Limits> limitsOf(final Long tellerId, final String currencyCode) {
        final List<Limits> found = this.jdbcTemplate.query(
                "select cash_limit, transaction_limit from m_teller_cash_limit where teller_id = ? and currency_code = ?",
                (rs, rowNum) -> new Limits(rs.getBigDecimal("cash_limit"), rs.getBigDecimal("transaction_limit")), tellerId, currencyCode);
        return found.stream().findFirst();
    }

    /** The currencies the organisation works in, in code order. */
    public List<String> organisationCurrencies() {
        return this.jdbcTemplate.queryForList("select code from m_organisation_currency order by code", String.class);
    }

    /**
     * Takes the till's row lock for the rest of the transaction, so two requests setting one till's limits run one
     * after the other and neither writes a currency's row the other is about to write.
     */
    public void lockTeller(final Long tellerId) {
        this.jdbcTemplate.queryForList("select t.id from m_tellers t where t.id = ? for update", Long.class, tellerId);
    }

    /**
     * Writes one currency's limits, whether the till had any in that currency or not. The caller holds the till's lock
     * (lockTeller), so the row cannot appear between the update that found none and the insert.
     */
    public void saveLimits(final Long tellerId, final String currencyCode, final BigDecimal cashLimit, final BigDecimal transactionLimit,
            final OffsetDateTime at, final Long userId) {
        if (updateLimits(tellerId, currencyCode, cashLimit, transactionLimit, at, userId) > 0) {
            return;
        }
        this.jdbcTemplate.update(
                "insert into m_teller_cash_limit (teller_id, currency_code, cash_limit, transaction_limit, "
                        + "updated_on_utc, updated_by) values (?, ?, ?, ?, ?, ?)",
                tellerId, currencyCode, cashLimit, transactionLimit, at, userId);
    }

    private int updateLimits(final Long tellerId, final String currencyCode, final BigDecimal cashLimit, final BigDecimal transactionLimit,
            final OffsetDateTime at, final Long userId) {
        return this.jdbcTemplate.update(
                "update m_teller_cash_limit set cash_limit = ?, transaction_limit = ?, updated_on_utc = ?, "
                        + "updated_by = ? where teller_id = ? and currency_code = ?",
                cashLimit, transactionLimit, at, userId, tellerId, currencyCode);
    }

    /**
     * Removes the till's limits in every currency not named.
     *
     * @return the number of currencies whose limits were removed
     */
    public int deleteLimitsExcept(final Long tellerId, final Collection<String> currencyCodes) {
        if (currencyCodes.isEmpty()) {
            return this.jdbcTemplate.update("delete from m_teller_cash_limit where teller_id = ?", tellerId);
        }
        final List<Object> arguments = new ArrayList<>();
        arguments.add(tellerId);
        arguments.addAll(currencyCodes);
        final String placeholders = String.join(", ", currencyCodes.stream().map(code -> "?").toList());
        return this.jdbcTemplate.update(
                "delete from m_teller_cash_limit where teller_id = ? and currency_code not in (" + placeholders + ")", arguments.toArray());
    }

    // ---- accounts and commands -----------------------------------------------------------------------------------

    public Optional<AccountFacts> findAccount(final TellerLimitTransactionType type, final Long accountId) {
        final String sql = type.isLoan()
                ? "select l.id as accountId, l.account_no as accountNo, l.currency_code as currencyCode from m_loan l where l.id = ?"
                : "select s.id as accountId, s.account_no as accountNo, s.currency_code as currencyCode from m_savings_account s "
                        + "where s.id = ?";
        final List<AccountFacts> found = this.jdbcTemplate.query(sql,
                (rs, rowNum) -> new AccountFacts(rs.getLong("accountId"), rs.getString("accountNo"), rs.getString("currencyCode")),
                accountId);
        return found.stream().findFirst();
    }

    public Optional<CommandFacts> findCommand(final Long commandId) {
        final List<CommandFacts> found = this.jdbcTemplate.query(
                "select entity_name, action_name from m_portfolio_command_source where id = ?",
                (rs, rowNum) -> new CommandFacts(rs.getString("entity_name"), rs.getString("action_name")), commandId);
        return found.stream().findFirst();
    }

    // ---- approvals -----------------------------------------------------------------------------------------------

    /**
     * Records a request, waiting for a decision. The unique key allows one waiting request for the same transaction; a
     * second is refused by the database (DuplicateKeyException).
     *
     * @return the id of the request
     */
    public Long insertApproval(final CashierFacts cashier, final TellerLimitTransactionType type, final AccountFacts account,
            final BigDecimal amount, final String note, final Long userId, final OffsetDateTime at) {
        this.jdbcTemplate.update(
                "insert into m_teller_limit_approval (cashier_id, teller_id, office_id, staff_id, transaction_type, account_id, "
                        + "currency_code, amount, status, pending_key, note, requested_by, requested_on_utc) "
                        + "values (?, ?, ?, ?, ?, ?, ?, ?, ?, 1, ?, ?, ?)",
                cashier.cashierId(), cashier.tellerId(), cashier.officeId(), cashier.staffId(), type.getValue(), account.accountId(),
                account.currencyCode(), amount, TellerLimitApprovalStatus.PENDING.getValue(), note, userId, at);
        // the unique key makes this the row just written
        return waitingApprovalId(cashier.cashierId(), type, account.accountId(), amount).orElseThrow();
    }

    public Optional<Long> waitingApprovalId(final Long cashierId, final TellerLimitTransactionType type, final Long accountId,
            final BigDecimal amount) {
        final List<Long> found = this.jdbcTemplate.queryForList(
                "select id from m_teller_limit_approval where cashier_id = ? and transaction_type = ? and account_id = ? and amount = ? "
                        + "and pending_key = 1",
                Long.class, cashierId, type.getValue(), accountId, amount);
        return found.stream().findFirst();
    }

    /**
     * @return how many requests of a till allocation still wait for a decision
     */
    public int countWaitingApprovals(final Long cashierId) {
        final Integer found = this.jdbcTemplate.queryForObject(
                "select count(*) from m_teller_limit_approval where cashier_id = ? and pending_key = 1", Integer.class, cashierId);
        return found == null ? 0 : found;
    }

    /**
     * Decides a waiting request. Guarded on its status, so a request someone else decided a moment ago is left as they
     * decided it.
     *
     * @return 1 when this call decided it, 0 when it was no longer waiting
     */
    public int decide(final Long approvalId, final TellerLimitApprovalStatus decision, final String note, final Long userId,
            final OffsetDateTime at) {
        return this.jdbcTemplate.update(
                "update m_teller_limit_approval set status = ?, pending_key = null, decided_by = ?, decided_on_utc = ?, "
                        + "decision_note = ? where id = ? and status = ?",
                decision.getValue(), userId, at, note, approvalId, TellerLimitApprovalStatus.PENDING.getValue());
    }

    /**
     * Uses up one approval that covers exactly this transaction: the same till allocation, kind of transaction, account
     * and amount, approved no earlier than the time given. Guarded on its status, so one approval lets one transaction
     * through whatever two requests do at once.
     *
     * @return the id of the approval used, or empty when none covers the transaction
     */
    public Optional<Long> useApproval(final Long cashierId, final TellerLimitTransactionType type, final Long accountId,
            final BigDecimal amount, final OffsetDateTime approvedNotBefore, final OffsetDateTime at) {
        final List<Long> candidates = this.jdbcTemplate.queryForList(
                "select id from m_teller_limit_approval where cashier_id = ? and transaction_type = ? and account_id = ? and amount = ? "
                        + "and status = ? and decided_on_utc >= ? order by id",
                Long.class, cashierId, type.getValue(), accountId, amount, TellerLimitApprovalStatus.APPROVED.getValue(),
                approvedNotBefore);
        for (final Long id : candidates) {
            final int used = this.jdbcTemplate.update(
                    "update m_teller_limit_approval set status = ?, used_on_utc = ? where id = ? and status = ?",
                    TellerLimitApprovalStatus.USED.getValue(), at, id, TellerLimitApprovalStatus.APPROVED.getValue());
            if (used > 0) {
                return Optional.of(id);
            }
        }
        return Optional.empty();
    }

    /**
     * @param validMinutes
     *            how long an approval stays usable, to say until when and whether it has lapsed
     * @param now
     *            the time to judge that against
     * @return the request, or empty when it does not exist or belongs to an office outside the hierarchy given
     */
    public Optional<TellerLimitApprovalData> findApproval(final Long approvalId, final String officeHierarchy, final long validMinutes,
            final OffsetDateTime now) {
        final List<TellerLimitApprovalData> found = this.jdbcTemplate.query(
                "select " + APPROVAL_COLUMNS + APPROVAL_FROM + "where a.id = ? and o.hierarchy like ?",
                new ApprovalMapper(validMinutes, now), approvalId, officeHierarchy + "%");
        return found.stream().findFirst();
    }

    /** The list's select, up to and including its office filter; the caller adds further filters, order and paging. */
    String approvalsListSql(final String calcFoundRows) {
        return "select " + calcFoundRows + " " + APPROVAL_COLUMNS + APPROVAL_FROM + "where o.hierarchy like ?";
    }

    RowMapper<TellerLimitApprovalData> approvalMapper(final long validMinutes, final OffsetDateTime now) {
        return new ApprovalMapper(validMinutes, now);
    }

    private static final class ApprovalMapper implements RowMapper<TellerLimitApprovalData> {

        private final long validMinutes;
        private final OffsetDateTime now;

        private ApprovalMapper(final long validMinutes, final OffsetDateTime now) {
            this.validMinutes = validMinutes;
            this.now = now;
        }

        @Override
        public TellerLimitApprovalData mapRow(final ResultSet rs, final int rowNum) throws SQLException {
            final OffsetDateTime decidedAt = JdbcSupport.getOffsetDateTime(rs, "decidedOnUtc");
            TellerLimitApprovalStatus status = TellerLimitApprovalStatus.fromInt(rs.getInt("status"));
            OffsetDateTime validUntil = null;
            if (status == TellerLimitApprovalStatus.APPROVED && decidedAt != null) {
                validUntil = decidedAt.plusMinutes(this.validMinutes);
                if (validUntil.isBefore(this.now)) {
                    status = TellerLimitApprovalStatus.LAPSED;
                }
            }
            return TellerLimitApprovalData.builder() //
                    .id(rs.getLong("id")) //
                    .tellerId(rs.getLong("tellerId")) //
                    .tellerName(rs.getString("tellerName")) //
                    .cashierId(rs.getLong("cashierId")) //
                    .staffId(rs.getLong("staffId")) //
                    .staffName(rs.getString("staffName")) //
                    .officeId(rs.getLong("officeId")) //
                    .officeName(rs.getString("officeName")) //
                    .transactionType(TellerLimitTransactionType.fromInt(rs.getInt("transactionType")).toData()) //
                    .accountId(rs.getLong("accountId")) //
                    .accountNo(rs.getString("accountNo")) //
                    .currencyCode(rs.getString("currencyCode")) //
                    .amount(rs.getBigDecimal("amount")) //
                    .status(status.toData()) //
                    .note(rs.getString("note")) //
                    .requestedByUserId(JdbcSupport.getLong(rs, "requestedBy")) //
                    .requestedByUsername(rs.getString("requestedByUsername")) //
                    .requestedAt(JdbcSupport.getOffsetDateTime(rs, "requestedOnUtc")) //
                    .decidedByUserId(JdbcSupport.getLong(rs, "decidedBy")) //
                    .decidedByUsername(rs.getString("decidedByUsername")) //
                    .decidedAt(decidedAt) //
                    .decisionNote(rs.getString("decisionNote")) //
                    .validUntil(validUntil) //
                    .usedAt(JdbcSupport.getOffsetDateTime(rs, "usedOnUtc")) //
                    .build();
        }
    }
}
