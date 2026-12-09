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
package org.apache.fineract.portfolio.accountalert.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.domain.JdbcSupport;
import org.apache.fineract.infrastructure.security.service.OfficeScope;
import org.apache.fineract.portfolio.accountalert.data.AccountAlertData;
import org.apache.fineract.portfolio.accountalert.data.AccountConditionData;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Component;

/** Account alerts, their acknowledgements, and the special conditions read live from accounts and clients (row 136). */
@Component
@RequiredArgsConstructor
public class AccountAlertStore {

    static final String SETTING = "account-alert-acknowledgement-minutes";
    static final int ACTIVE_STATUS = 300;

    /** A new alert: exactly one of clientId, savingsAccountId and loanId. */
    public record NewAlert(Long clientId, Long savingsAccountId, Long loanId, Integer alertTypeId, String severity, String message,
            LocalDate startDate, LocalDate endDate, boolean requiresAcknowledgement, Long userId) {
    }

    /** What an alert is put on: its office (null for an unknown one) and the client holding it. */
    public record TargetFacts(Long officeId, Long holderClientId) {
    }

    /** The clients, savings accounts and loans whose alerts a teller should see together. */
    public record Targets(Set<Long> clientIds, Set<Long> savingsIds, Set<Long> loanIds) {

        boolean isEmpty() {
            return this.clientIds.isEmpty() && this.savingsIds.isEmpty() && this.loanIds.isEmpty();
        }
    }

    /** The office an alert belongs to: its client's, or its account holder's (a client's or a group's). */
    static final String OFFICE = "coalesce((select oc.office_id from m_client oc where oc.id = a.client_id), "
            + "(select coalesce(osc.office_id, osg.office_id) from m_savings_account os left join m_client osc on osc.id = os.client_id "
            + "left join m_group osg on osg.id = os.group_id where os.id = a.savings_account_id), "
            + "(select coalesce(olc.office_id, olg.office_id) from m_loan ol left join m_client olc on olc.id = ol.client_id "
            + "left join m_group olg on olg.id = ol.group_id where ol.id = a.loan_id))";

    private static final String SELECT = "select a.id, a.client_id, coalesce(cl.display_name, sac.display_name, lnc.display_name) as client_name, "
            + "a.savings_account_id, sa.account_no as savings_account_no, a.loan_id, ln.account_no as loan_account_no, "
            + "coalesce(a.client_id, sa.client_id, ln.client_id) as holder_client_id, " + OFFICE + " as office_id, "
            + "a.alert_type_cv_id, cv.code_value as alert_type_name, a.severity, a.message, a.start_date, a.end_date, "
            + "a.requires_acknowledgement, a.status, a.revision, cu.username as created_by_name, a.created_at, "
            + "uu.username as updated_by_name, a.updated_at, xu.username as closed_by_name, a.closed_at, a.close_reason "
            + "from m_account_alert a left join m_client cl on cl.id = a.client_id "
            + "left join m_savings_account sa on sa.id = a.savings_account_id left join m_client sac on sac.id = sa.client_id "
            + "left join m_loan ln on ln.id = a.loan_id left join m_client lnc on lnc.id = ln.client_id "
            + "left join m_code_value cv on cv.id = a.alert_type_cv_id left join m_appuser cu on cu.id = a.created_by "
            + "left join m_appuser uu on uu.id = a.updated_by left join m_appuser xu on xu.id = a.closed_by ";

    private static final String IN_EFFECT = "a.status = 'ACTIVE' and (a.start_date is null or a.start_date <= ?) "
            + "and (a.end_date is null or a.end_date >= ?)";

    private final JdbcTemplate jdbcTemplate;

    static LocalDateTime now() {
        return LocalDateTime.now(ZoneOffset.UTC);
    }

    private static RowMapper<AccountAlertData> mapper(final LocalDate today) {
        return (rs, rowNum) -> {
            final String status = rs.getString("status");
            final LocalDate start = JdbcSupport.getLocalDate(rs, "start_date");
            final LocalDate end = JdbcSupport.getLocalDate(rs, "end_date");
            final boolean inEffect = AccountAlertData.ACTIVE.equals(status) && (start == null || !start.isAfter(today))
                    && (end == null || !end.isBefore(today));
            return new AccountAlertData(rs.getLong("id"), JdbcSupport.getLong(rs, "client_id"), rs.getString("client_name"),
                    JdbcSupport.getLong(rs, "savings_account_id"), rs.getString("savings_account_no"), JdbcSupport.getLong(rs, "loan_id"),
                    rs.getString("loan_account_no"), JdbcSupport.getLong(rs, "holder_client_id"), JdbcSupport.getLong(rs, "office_id"),
                    JdbcSupport.getInteger(rs, "alert_type_cv_id"), rs.getString("alert_type_name"), rs.getString("severity"),
                    rs.getString("message"), start, end, rs.getBoolean("requires_acknowledgement"), status, rs.getInt("revision"), inEffect,
                    rs.getString("created_by_name"), rs.getObject("created_at", LocalDateTime.class), rs.getString("updated_by_name"),
                    rs.getObject("updated_at", LocalDateTime.class), rs.getString("closed_by_name"),
                    rs.getObject("closed_at", LocalDateTime.class), rs.getString("close_reason"), null, null);
        };
    }

    public Optional<AccountAlertData> findOne(final Long alertId, final LocalDate today) {
        return this.jdbcTemplate.query(SELECT + "where a.id = ?", mapper(today), alertId).stream().findFirst();
    }

    /**
     * Alerts put on exactly the client, account or loan given (any that are given), newest first, in the user's
     * offices.
     */
    public List<AccountAlertData> find(final Long clientId, final Long savingsId, final Long loanId, final String status, final int limit,
            final int offset, final String officePattern, final LocalDate today) {
        final StringBuilder sql = new StringBuilder(SELECT).append("where 1 = 1");
        final List<Object> args = new ArrayList<>();
        if (clientId != null) {
            sql.append(" and a.client_id = ?");
            args.add(clientId);
        }
        if (savingsId != null) {
            sql.append(" and a.savings_account_id = ?");
            args.add(savingsId);
        }
        if (loanId != null) {
            sql.append(" and a.loan_id = ?");
            args.add(loanId);
        }
        if (status != null) {
            sql.append(" and a.status = ?");
            args.add(status);
        }
        sql.append(OfficeScope.within(OFFICE));
        args.add(officePattern);
        sql.append(" order by a.id desc limit ? offset ?");
        args.add(limit);
        args.add(offset);
        return this.jdbcTemplate.query(sql.toString(), mapper(today), args.toArray());
    }

    /** The alerts in effect today on any of the targets, most severe first, then newest. */
    public List<AccountAlertData> inEffect(final Targets targets, final LocalDate today) {
        if (targets.isEmpty()) {
            return List.of();
        }
        final List<Object> args = new ArrayList<>(List.of(today, today));
        final String where = targetCondition(targets, args);
        return this.jdbcTemplate.query(
                SELECT + "where " + IN_EFFECT + " and " + where + " order by case when a.severity = 'WARNING' then 0 else 1 end, a.id desc",
                mapper(today), args.toArray());
    }

    /**
     * The alerts in effect today on any of the targets that require acknowledgement and that the user has not
     * acknowledged (for their current revision) between from and to.
     */
    public List<Long> unacknowledged(final Targets targets, final LocalDate today, final Long userId, final LocalDateTime from,
            final LocalDateTime to) {
        if (targets.isEmpty()) {
            return List.of();
        }
        final List<Object> args = new ArrayList<>(List.of(today, today));
        final String where = targetCondition(targets, args);
        args.add(userId);
        args.add(from);
        args.add(to);
        return this.jdbcTemplate.queryForList("select a.id from m_account_alert a where " + IN_EFFECT
                + " and a.requires_acknowledgement = true and " + where + " and not exists (select 1 from m_account_alert_ack k "
                + "where k.alert_id = a.id and k.revision = a.revision and k.appuser_id = ? and k.acknowledged_at >= ? "
                + "and k.acknowledged_at <= ?) order by a.id", Long.class, args.toArray());
    }

    /** When the user last acknowledged each alert, for its current revision. */
    public Map<Long, LocalDateTime> lastAcknowledged(final Collection<Long> alertIds, final Long userId) {
        final Map<Long, LocalDateTime> found = new HashMap<>();
        if (alertIds.isEmpty() || userId == null) {
            return found;
        }
        final List<Object> args = new ArrayList<>(alertIds);
        args.add(userId);
        this.jdbcTemplate.query("select k.alert_id, max(k.acknowledged_at) as last_at from m_account_alert_ack k "
                + "join m_account_alert a on a.id = k.alert_id and a.revision = k.revision where k.alert_id in (" + marks(alertIds.size())
                + ") and k.appuser_id = ? group by k.alert_id", rs -> {
                    found.put(rs.getLong("alert_id"), rs.getObject("last_at", LocalDateTime.class));
                }, args.toArray());
        return found;
    }

    public Long insert(final NewAlert alert) {
        final KeyHolder keyHolder = new GeneratedKeyHolder();
        this.jdbcTemplate.update(connection -> {
            final PreparedStatement ps = connection.prepareStatement(
                    "insert into m_account_alert (client_id, savings_account_id, loan_id, alert_type_cv_id, severity, message, start_date, "
                            + "end_date, requires_acknowledgement, status, revision, created_by, created_at) "
                            + "values (?, ?, ?, ?, ?, ?, ?, ?, ?, 'ACTIVE', 1, ?, ?)",
                    new String[] { "id" });
            setLong(ps, 1, alert.clientId());
            setLong(ps, 2, alert.savingsAccountId());
            setLong(ps, 3, alert.loanId());
            ps.setInt(4, alert.alertTypeId());
            ps.setString(5, alert.severity());
            ps.setString(6, alert.message());
            setDate(ps, 7, alert.startDate());
            setDate(ps, 8, alert.endDate());
            ps.setBoolean(9, alert.requiresAcknowledgement());
            setLong(ps, 10, alert.userId());
            ps.setObject(11, now());
            return ps;
        }, keyHolder);
        return Objects.requireNonNull(keyHolder.getKey()).longValue();
    }

    /**
     * Changes what an active alert says; a change to its content (newRevision) asks everyone to acknowledge it again.
     */
    public boolean update(final Long alertId, final Integer alertTypeId, final String severity, final String message,
            final LocalDate startDate, final LocalDate endDate, final boolean requiresAcknowledgement, final boolean newRevision,
            final Long userId) {
        return this.jdbcTemplate.update(
                "update m_account_alert set alert_type_cv_id = ?, severity = ?, message = ?, start_date = ?, "
                        + "end_date = ?, requires_acknowledgement = ?, revision = revision + ?, updated_by = ?, updated_at = ? "
                        + "where id = ? and status = 'ACTIVE'",
                alertTypeId, severity, message, startDate, endDate, requiresAcknowledgement, newRevision ? 1 : 0, userId, now(),
                alertId) == 1;
    }

    public boolean close(final Long alertId, final Long userId, final String reason) {
        return this.jdbcTemplate.update("update m_account_alert set status = 'CLOSED', closed_by = ?, closed_at = ?, close_reason = ? "
                + "where id = ? and status = 'ACTIVE'", userId, now(), reason, alertId) == 1;
    }

    public LocalDateTime acknowledge(final Long alertId, final int revision, final Long userId) {
        final LocalDateTime at = now();
        this.jdbcTemplate.update("insert into m_account_alert_ack (alert_id, revision, appuser_id, acknowledged_at) values (?, ?, ?, ?)",
                alertId, revision, userId, at);
        return at;
    }

    /** Whether the value is an active value of the AccountAlertType code. */
    public boolean isAlertType(final Integer codeValueId) {
        return codeValueId != null && !this.jdbcTemplate
                .queryForList("select cv.id from m_code_value cv join m_code c on c.id = cv.code_id "
                        + "where cv.id = ? and c.code_name = 'AccountAlertType' and cv.is_active = true", Long.class, codeValueId)
                .isEmpty();
    }

    /** Whether the payment type is cash. An unknown one is not (the posting fails on it anyway). */
    public boolean isCashPaymentType(final Long paymentTypeId) {
        final List<Boolean> found = this.jdbcTemplate.queryForList("select is_cash_payment from m_payment_type where id = ?", Boolean.class,
                paymentTypeId);
        return !found.isEmpty() && Boolean.TRUE.equals(found.get(0));
    }

    /** How long an acknowledgement counts, in minutes; empty when nothing waits for acknowledgements. */
    public OptionalInt acknowledgementMinutes() {
        final List<Map<String, Object>> rows = this.jdbcTemplate.queryForList("select value, enabled from c_configuration where name = ?",
                SETTING);
        if (rows.isEmpty() || !Boolean.TRUE.equals(rows.get(0).get("enabled")) || rows.get(0).get("value") == null) {
            return OptionalInt.empty();
        }
        final int minutes = ((Number) rows.get(0).get("value")).intValue();
        return minutes > 0 ? OptionalInt.of(minutes) : OptionalInt.empty();
    }

    public Optional<TargetFacts> clientFacts(final Long clientId) {
        return this.jdbcTemplate.query("select office_id, id from m_client where id = ?", facts(), clientId).stream().findFirst();
    }

    public Optional<TargetFacts> savingsFacts(final Long savingsId) {
        return this.jdbcTemplate.query(
                "select coalesce(c.office_id, g.office_id) as office_id, s.client_id as id from m_savings_account s "
                        + "left join m_client c on c.id = s.client_id left join m_group g on g.id = s.group_id where s.id = ?",
                facts(), savingsId).stream().findFirst();
    }

    public Optional<TargetFacts> loanFacts(final Long loanId) {
        return this.jdbcTemplate.query(
                "select coalesce(c.office_id, g.office_id) as office_id, l.client_id as id from m_loan l "
                        + "left join m_client c on c.id = l.client_id left join m_group g on g.id = l.group_id where l.id = ?",
                facts(), loanId).stream().findFirst();
    }

    private static RowMapper<TargetFacts> facts() {
        return (rs, rowNum) -> new TargetFacts(JdbcSupport.getLong(rs, "office_id"), JdbcSupport.getLong(rs, "id"));
    }

    /** A savings account: it, its holder, and everyone else on it (joint holders, signatories, attorneys, mandates). */
    public Targets forSavings(final Long savingsId, final Long holderClientId) {
        final Set<Long> clients = new LinkedHashSet<>();
        if (holderClientId != null) {
            clients.add(holderClientId);
        }
        clients.addAll(this.jdbcTemplate.queryForList(
                "select client_id from m_savings_account_party where savings_account_id = ? and is_active = true", Long.class, savingsId));
        return new Targets(clients, Set.of(savingsId), Set.of());
    }

    /** A loan: it and its client. */
    public Targets forLoan(final Long loanId, final Long clientId) {
        return new Targets(clientId == null ? Set.of() : Set.of(clientId), Set.of(), Set.of(loanId));
    }

    /** A client: the client, the savings accounts they hold or are a party to, and their loans. */
    public Targets forClient(final Long clientId) {
        final Set<Long> savings = new LinkedHashSet<>(
                this.jdbcTemplate.queryForList("select id from m_savings_account where client_id = ?", Long.class, clientId));
        savings.addAll(this.jdbcTemplate.queryForList(
                "select savings_account_id from m_savings_account_party where client_id = ? and is_active = true", Long.class, clientId));
        final Set<Long> loans = new LinkedHashSet<>(
                this.jdbcTemplate.queryForList("select id from m_loan where client_id = ?", Long.class, clientId));
        return new Targets(Set.of(clientId), savings, loans);
    }

    /**
     * The special conditions on the targets. activeAccountsOnly: leave out accounts and loans that are not active (a
     * client's closed accounts are history, not a condition to act on).
     */
    public List<AccountConditionData> conditions(final Targets targets, final boolean activeAccountsOnly) {
        final List<AccountConditionData> conditions = new ArrayList<>();
        if (!targets.clientIds().isEmpty()) {
            this.jdbcTemplate.query("select id, display_name, status_enum from m_client where id in (" + marks(targets.clientIds().size())
                    + ") order by id", rs -> {
                        if (rs.getInt("status_enum") != ACTIVE_STATUS) {
                            conditions.add(AccountConditionData.client("CLIENT_NOT_ACTIVE",
                                    "Client " + rs.getString("display_name") + " is not active.", rs.getLong("id")));
                        }
                    }, targets.clientIds().toArray());
        }
        if (!targets.savingsIds().isEmpty()) {
            this.jdbcTemplate.query("select id, account_no, status_enum, sub_status_enum, coalesce(on_hold_funds_derived, 0) as hold, "
                    + "coalesce(account_balance_derived, 0) as balance, currency_code from m_savings_account where id in ("
                    + marks(targets.savingsIds().size()) + ") order by id", rs -> {
                        savingsConditions(rs, activeAccountsOnly, conditions);
                    }, targets.savingsIds().toArray());
        }
        if (!targets.loanIds().isEmpty()) {
            this.jdbcTemplate.query("select l.id, l.account_no, l.loan_status_id, l.is_npa, l.currency_code, "
                    + "coalesce(ag.total_overdue_derived, 0) as overdue, ag.overdue_since_date_derived as overdue_since from m_loan l "
                    + "left join m_loan_arrears_aging ag on ag.loan_id = l.id where l.id in (" + marks(targets.loanIds().size())
                    + ") order by l.id", rs -> {
                        if (activeAccountsOnly && rs.getInt("loan_status_id") != ACTIVE_STATUS) {
                            return;
                        }
                        final Long loanId = rs.getLong("id");
                        final String accountNo = rs.getString("account_no");
                        final BigDecimal overdue = rs.getBigDecimal("overdue");
                        if (overdue != null && overdue.signum() > 0) {
                            final LocalDate since = JdbcSupport.getLocalDate(rs, "overdue_since");
                            conditions.add(AccountConditionData.loan("LOAN_OVERDUE", "Loan " + accountNo + " is overdue: "
                                    + money(rs.getString("currency_code"), overdue) + (since == null ? "" : " since " + since) + ".",
                                    loanId));
                        }
                        if (rs.getBoolean("is_npa")) {
                            conditions.add(
                                    AccountConditionData.loan("LOAN_NON_PERFORMING", "Loan " + accountNo + " is non-performing.", loanId));
                        }
                    }, targets.loanIds().toArray());
        }
        return conditions;
    }

    private static void savingsConditions(final ResultSet rs, final boolean activeAccountsOnly, final List<AccountConditionData> conditions)
            throws SQLException {
        final int status = rs.getInt("status_enum");
        if (activeAccountsOnly && status != ACTIVE_STATUS) {
            return;
        }
        final Long savingsId = rs.getLong("id");
        final String account = "Account " + rs.getString("account_no");
        final String currency = rs.getString("currency_code");
        if (status != ACTIVE_STATUS) {
            conditions.add(
                    AccountConditionData.savings("ACCOUNT_NOT_ACTIVE", AccountAlertData.WARNING, account + " is not active.", savingsId));
        }
        switch (rs.getInt("sub_status_enum")) {
            case 100 -> conditions.add(AccountConditionData.savings("ACCOUNT_INACTIVE", AccountAlertData.INFO,
                    account + " is inactive: it has had no transactions for a while.", savingsId));
            case 200 -> conditions
                    .add(AccountConditionData.savings("ACCOUNT_DORMANT", AccountAlertData.WARNING, account + " is dormant.", savingsId));
            case 300 -> conditions
                    .add(AccountConditionData.savings("ACCOUNT_ESCHEAT", AccountAlertData.WARNING, account + " is escheated.", savingsId));
            case 400 -> conditions.add(AccountConditionData.savings("ACCOUNT_BLOCKED", AccountAlertData.WARNING,
                    account + " is blocked: nothing may be paid in or out.", savingsId));
            case 500 -> conditions.add(AccountConditionData.savings("CREDITS_BLOCKED", AccountAlertData.WARNING,
                    account + " is blocked for credits: nothing may be paid in.", savingsId));
            case 600 -> conditions.add(AccountConditionData.savings("DEBITS_BLOCKED", AccountAlertData.WARNING,
                    account + " is blocked for debits: nothing may be paid out.", savingsId));
            default -> {
                // no sub-status
            }
        }
        final BigDecimal hold = rs.getBigDecimal("hold");
        if (hold != null && hold.signum() > 0) {
            conditions.add(AccountConditionData.savings("FUNDS_ON_HOLD", AccountAlertData.INFO,
                    money(currency, hold) + " of " + account.toLowerCase(java.util.Locale.ROOT) + " is on hold.", savingsId));
        }
        final BigDecimal balance = rs.getBigDecimal("balance");
        if (balance != null && balance.signum() < 0) {
            conditions.add(AccountConditionData.savings("OVERDRAWN", AccountAlertData.WARNING,
                    account + " is overdrawn by " + money(currency, balance.negate()) + ".", savingsId));
        }
    }

    private static String money(final String currency, final BigDecimal amount) {
        return (currency == null ? "" : currency + " ") + amount.setScale(2, RoundingMode.HALF_UP).toPlainString();
    }

    /** The condition naming any of the targets; adds its arguments in order. */
    private static String targetCondition(final Targets targets, final List<Object> args) {
        final List<String> parts = new ArrayList<>();
        if (!targets.clientIds().isEmpty()) {
            parts.add("a.client_id in (" + marks(targets.clientIds().size()) + ")");
            args.addAll(targets.clientIds());
        }
        if (!targets.savingsIds().isEmpty()) {
            parts.add("a.savings_account_id in (" + marks(targets.savingsIds().size()) + ")");
            args.addAll(targets.savingsIds());
        }
        if (!targets.loanIds().isEmpty()) {
            parts.add("a.loan_id in (" + marks(targets.loanIds().size()) + ")");
            args.addAll(targets.loanIds());
        }
        return "(" + String.join(" or ", parts) + ")";
    }

    private static String marks(final int count) {
        return String.join(", ", java.util.Collections.nCopies(count, "?"));
    }

    private static void setDate(final PreparedStatement ps, final int index, final LocalDate value) throws SQLException {
        if (value == null) {
            ps.setNull(index, Types.DATE);
        } else {
            ps.setDate(index, java.sql.Date.valueOf(value));
        }
    }

    private static void setLong(final PreparedStatement ps, final int index, final Long value) throws SQLException {
        if (value == null) {
            ps.setNull(index, Types.BIGINT);
        } else {
            ps.setLong(index, value);
        }
    }
}
