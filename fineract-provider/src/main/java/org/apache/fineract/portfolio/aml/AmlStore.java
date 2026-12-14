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
package org.apache.fineract.portfolio.aml;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

/** Rules, watermarks, cases, hits, notes, reports and declared incomes, and the transaction reads the checks need. */
@Repository
@RequiredArgsConstructor
public class AmlStore {

    static final int DEPOSIT = 1;
    static final int WITHDRAWAL = 2;
    /** Case states in which a new hit joins the case instead of opening another. */
    static final String LIVE = "('OPEN', 'UNDER_WATCH', 'ESCALATION_PENDING')";

    private final JdbcTemplate jdbcTemplate;

    // ----- rules

    public record Rule(Long id, String code, String currency, boolean enabled, String settings, LocalDateTime updatedAt, String updatedBy) {
    }

    private static final String RULE_COLS = "id, code, currency, enabled, settings, updated_at, updated_by";

    private static Rule rule(final ResultSet rs) throws SQLException {
        return new Rule(rs.getLong("id"), rs.getString("code"), rs.getString("currency"), rs.getBoolean("enabled"),
                rs.getString("settings"), rs.getObject("updated_at", LocalDateTime.class), rs.getString("updated_by"));
    }

    public List<Rule> rules() {
        return this.jdbcTemplate.query("select " + RULE_COLS + " from m_aml_rule order by code, currency", (rs, i) -> rule(rs));
    }

    public List<Rule> enabledRules() {
        return this.jdbcTemplate.query("select " + RULE_COLS + " from m_aml_rule where enabled = ? order by code, currency",
                (rs, i) -> rule(rs), true);
    }

    public Optional<Rule> rule(final long id) {
        return this.jdbcTemplate.query("select " + RULE_COLS + " from m_aml_rule where id = ?", (rs, i) -> rule(rs), id).stream()
                .findFirst();
    }

    public boolean ruleExists(final String code, final String currency, final Long exceptId) {
        final Long n = this.jdbcTemplate.queryForObject(
                "select count(*) from m_aml_rule where code = ? and coalesce(currency, '') = ? and id <> ?", Long.class, code,
                currency == null ? "" : currency, exceptId == null ? -1L : exceptId);
        return n != null && n > 0;
    }

    public long insertRule(final String code, final String currency, final boolean enabled, final String settings, final LocalDateTime now,
            final String by) {
        final KeyHolder keys = new GeneratedKeyHolder();
        this.jdbcTemplate.update(c -> {
            final var ps = c.prepareStatement(
                    "insert into m_aml_rule (code, currency, enabled, settings, updated_at, updated_by) values (?, ?, ?, ?, ?, ?)",
                    new String[] { "id" });
            ps.setString(1, code);
            ps.setString(2, currency);
            ps.setBoolean(3, enabled);
            ps.setString(4, settings);
            ps.setObject(5, now);
            ps.setString(6, by);
            return ps;
        }, keys);
        return keys.getKey().longValue();
    }

    public void updateRule(final long id, final String currency, final boolean enabled, final String settings, final LocalDateTime now,
            final String by) {
        this.jdbcTemplate.update(
                "update m_aml_rule set currency = ?, enabled = ?, settings = ?, updated_at = ?, updated_by = ? where id = ?", currency,
                enabled, settings, now, by, id);
    }

    // ----- watermarks

    public long lockWatermark(final String source) {
        final Long n = this.jdbcTemplate.queryForObject("select next_id from m_aml_watermark where source = ? for update", Long.class,
                source);
        return n == null ? 0 : n;
    }

    public void setWatermark(final String source, final long next, final LocalDateTime now) {
        this.jdbcTemplate.update("update m_aml_watermark set next_id = ?, last_run_at = ? where source = ?", next, now, source);
    }

    public List<Object[]> watermarks() {
        return this.jdbcTemplate.query("select source, next_id, last_run_at from m_aml_watermark order by source",
                (rs, i) -> new Object[] { rs.getString(1), rs.getLong(2), rs.getObject(3, LocalDateTime.class) });
    }

    // ----- transactions

    /** A customer deposit or withdrawal on a savings account, with what the checks need. */
    public record Txn(long id, long accountId, long clientId, long officeId, String currency, int type, BigDecimal amount, LocalDate date,
            OffsetDateTime createdAt, boolean cash) {
    }

    private static final String TXN_SELECT = "select t.id, t.savings_account_id, sa.client_id, t.office_id, sa.currency_code, "
            + "t.transaction_type_enum, t.amount, t.transaction_date, t.created_on_utc, coalesce(pt.is_cash_payment, false) as cash "
            + "from m_savings_account_transaction t join m_savings_account sa on sa.id = t.savings_account_id "
            + "left join m_payment_detail pd on pd.id = t.payment_detail_id left join m_payment_type pt on pt.id = pd.payment_type_id ";

    private static Txn txn(final ResultSet rs) throws SQLException {
        return new Txn(rs.getLong("id"), rs.getLong("savings_account_id"), rs.getLong("client_id"), rs.getLong("office_id"),
                rs.getString("currency_code"), rs.getInt("transaction_type_enum"), rs.getBigDecimal("amount"),
                rs.getObject("transaction_date", LocalDate.class), rs.getObject("created_on_utc", OffsetDateTime.class),
                rs.getBoolean("cash"));
    }

    /**
     * Client deposits and withdrawals from the watermark on, made before the cutoff, oldest first. Reversed ones and
     * those of accounts with no client (group accounts) are left out; they still move the watermark through
     * {@link #lastBefore}.
     */
    public List<Txn> txns(final long from, final OffsetDateTime cutoff, final int limit) {
        return this.jdbcTemplate.query(
                TXN_SELECT + "where t.id >= ? and t.created_on_utc < ? and t.transaction_type_enum in (?, ?) "
                        + "and t.is_reversed = ? and sa.client_id is not null order by t.id limit " + limit,
                (rs, i) -> txn(rs), from, cutoff, DEPOSIT, WITHDRAWAL, false);
    }

    /** The highest transaction id of any kind made before the cutoff, from the watermark on. */
    public Optional<Long> lastBefore(final long from, final OffsetDateTime cutoff) {
        return Optional.ofNullable(this.jdbcTemplate.queryForObject(
                "select max(id) from m_savings_account_transaction where id >= ? and created_on_utc < ?", Long.class, from, cutoff));
    }

    /**
     * The lowest transaction id at or after the cutoff: a lower one may still be committing, so no watermark passes it.
     */
    public Optional<Long> firstFrom(final long from, final OffsetDateTime cutoff) {
        return Optional.ofNullable(this.jdbcTemplate.queryForObject(
                "select min(id) from m_savings_account_transaction where id >= ? and created_on_utc >= ?", Long.class, from, cutoff));
    }

    /**
     * The client's deposits in the currency between the dates, whose amounts lie in [floor, ceiling): count and total.
     */
    public Object[] depositsInBand(final long clientId, final String currency, final LocalDate fromDate, final LocalDate toDate,
            final BigDecimal floor, final BigDecimal ceiling, final boolean cashOnly) {
        return this.jdbcTemplate.queryForObject("select count(*), coalesce(sum(t.amount), 0) from m_savings_account_transaction t "
                + "join m_savings_account sa on sa.id = t.savings_account_id left join m_payment_detail pd on pd.id = t.payment_detail_id "
                + "left join m_payment_type pt on pt.id = pd.payment_type_id where sa.client_id = ? and sa.currency_code = ? "
                + "and t.transaction_type_enum = ? and t.is_reversed = ? and t.transaction_date between ? and ? and t.amount >= ? "
                + "and t.amount < ?" + (cashOnly ? " and pt.is_cash_payment = ?" : ""),
                (rs, i) -> new Object[] { rs.getLong(1), rs.getBigDecimal(2) },
                cashOnly ? new Object[] { clientId, currency, DEPOSIT, false, fromDate, toDate, floor, ceiling, true }
                        : new Object[] { clientId, currency, DEPOSIT, false, fromDate, toDate, floor, ceiling });
    }

    /** Withdrawals from the account made in [from, to): each with the account it went to, when it was a transfer. */
    public List<Object[]> withdrawalsBetween(final long accountId, final OffsetDateTime from, final OffsetDateTime to) {
        return this.jdbcTemplate.query("select t.id, t.amount, d.savings_account_id as to_account from m_savings_account_transaction t "
                + "left join m_account_transfer_transaction x on x.from_savings_transaction_id = t.id and x.is_reversed = ? "
                + "left join m_savings_account_transaction d on d.id = x.to_savings_transaction_id where t.savings_account_id = ? "
                + "and t.transaction_type_enum = ? and t.is_reversed = ? and t.created_on_utc >= ? and t.created_on_utc < ? order by t.id",
                (rs, i) -> new Object[] { rs.getLong(1), rs.getBigDecimal(2), rs.getObject(3) == null ? null : rs.getLong(3) }, false,
                accountId, WITHDRAWAL, false, from, to);
    }

    /**
     * The date of the last client deposit or withdrawal on the account before this transaction, else its activation
     * date.
     */
    public Optional<LocalDate> lastActivityBefore(final long accountId, final long txnId) {
        final LocalDate last = this.jdbcTemplate.queryForObject(
                "select max(transaction_date) from m_savings_account_transaction "
                        + "where savings_account_id = ? and id < ? and transaction_type_enum in (?, ?) and is_reversed = ?",
                LocalDate.class, accountId, txnId, DEPOSIT, WITHDRAWAL, false);
        if (last != null) {
            return Optional.of(last);
        }
        return Optional.ofNullable(this.jdbcTemplate.queryForObject("select activatedon_date from m_savings_account where id = ?",
                LocalDate.class, accountId));
    }

    /** All deposits to the client's accounts in the currency between the dates. */
    public BigDecimal depositsBetween(final long clientId, final String currency, final LocalDate fromDate, final LocalDate toDate) {
        return this.jdbcTemplate.queryForObject(
                "select coalesce(sum(t.amount), 0) from m_savings_account_transaction t "
                        + "join m_savings_account sa on sa.id = t.savings_account_id where sa.client_id = ? and sa.currency_code = ? "
                        + "and t.transaction_type_enum = ? and t.is_reversed = ? and t.transaction_date between ? and ?",
                BigDecimal.class, clientId, currency, DEPOSIT, false, fromDate, toDate);
    }

    // ----- identities

    /** Clients that are not closed or rejected: id, display name, mobile. */
    public List<Object[]> clientMobiles() {
        return this.jdbcTemplate.query(
                "select id, display_name, mobile_no from m_client where status_enum in (100, 300, 303, 304) and mobile_no is not null",
                (rs, i) -> new Object[] { rs.getLong(1), rs.getString(2), rs.getString(3) });
    }

    /** Identifier numbers of those clients: client id, display name, document type, number. */
    public List<Object[]> clientIdNumbers() {
        return this.jdbcTemplate.query(
                "select c.id, c.display_name, coalesce(cv.code_value, 'ID'), ci.document_key from m_client_identifier ci "
                        + "join m_client c on c.id = ci.client_id left join m_code_value cv on cv.id = ci.document_type_id "
                        + "where c.status_enum in (100, 300, 303, 304)",
                (rs, i) -> new Object[] { rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4) });
    }

    // ----- declared income

    public record DeclaredIncome(long clientId, BigDecimal monthlyAmount, String currency, String source, LocalDate declaredOn,
            LocalDateTime updatedAt, String updatedBy) {
    }

    public Optional<DeclaredIncome> declaredIncome(final long clientId) {
        return this.jdbcTemplate
                .query("select client_id, monthly_amount, currency, source, declared_on, updated_at, updated_by "
                        + "from m_client_declared_income where client_id = ?",
                        (rs, i) -> new DeclaredIncome(rs.getLong(1), rs.getBigDecimal(2), rs.getString(3), rs.getString(4),
                                rs.getObject(5, LocalDate.class), rs.getObject(6, LocalDateTime.class), rs.getString(7)),
                        clientId)
                .stream().findFirst();
    }

    public void saveDeclaredIncome(final DeclaredIncome d) {
        if (this.jdbcTemplate.update(
                "update m_client_declared_income set monthly_amount = ?, currency = ?, source = ?, declared_on = ?, "
                        + "updated_at = ?, updated_by = ? where client_id = ?",
                d.monthlyAmount(), d.currency(), d.source(), d.declaredOn(), d.updatedAt(), d.updatedBy(), d.clientId()) == 0) {
            this.jdbcTemplate.update(
                    "insert into m_client_declared_income (client_id, monthly_amount, currency, source, declared_on, "
                            + "updated_at, updated_by) values (?, ?, ?, ?, ?, ?, ?)",
                    d.clientId(), d.monthlyAmount(), d.currency(), d.source(), d.declaredOn(), d.updatedAt(), d.updatedBy());
        }
    }

    // ----- cases and hits

    public record Hit(String hitKey, Long clientId, Long accountId, Long transactionId, BigDecimal amount, LocalDateTime occurredAt,
            String detail) {
    }

    public boolean hitExists(final String ruleCode, final String hitKey) {
        final Long n = this.jdbcTemplate.queryForObject("select count(*) from m_aml_case_hit where rule_code = ? and hit_key = ?",
                Long.class, ruleCode, hitKey);
        return n != null && n > 0;
    }

    /** The live case for this rule and subject, locked: new hits join it. */
    public Optional<Long> lockLiveCase(final String ruleCode, final String subjectKey) {
        return this.jdbcTemplate.query(
                "select id from m_aml_case where rule_code = ? and subject_key = ? and status in " + LIVE + " order by id for update",
                (rs, i) -> rs.getLong(1), ruleCode, subjectKey).stream().findFirst();
    }

    public long openCase(final String ruleCode, final String currency, final Long clientId, final String subjectKey, final String subject,
            final String summary, final LocalDateTime now) {
        final KeyHolder keys = new GeneratedKeyHolder();
        this.jdbcTemplate.update(c -> {
            final var ps = c.prepareStatement(
                    "insert into m_aml_case (rule_code, currency, client_id, subject_key, subject, summary, status, "
                            + "opened_at, last_hit_at, hit_count, total_amount) values (?, ?, ?, ?, ?, ?, 'OPEN', ?, ?, 0, 0)",
                    new String[] { "id" });
            ps.setString(1, ruleCode);
            ps.setString(2, currency);
            ps.setObject(3, clientId);
            ps.setString(4, subjectKey);
            ps.setString(5, cut(subject, 200));
            ps.setString(6, cut(summary, 1000));
            ps.setObject(7, now);
            ps.setObject(8, now);
            return ps;
        }, keys);
        return keys.getKey().longValue();
    }

    /**
     * Adds the hit to the case. The caller has checked {@link #hitExists} under the watermark lock; the unique key on
     * (rule_code, hit_key) is the backstop, and a duplicate rolls the whole batch back rather than being swallowed (on
     * PostgreSQL a failed statement aborts the transaction, so catching it here would only fail the next one).
     */
    public boolean addHit(final long caseId, final String ruleCode, final Hit h, final String summary, final LocalDateTime now) {
        this.jdbcTemplate.update(
                "insert into m_aml_case_hit (case_id, rule_code, hit_key, client_id, savings_account_id, transaction_id, "
                        + "amount, occurred_at, detail) values (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                caseId, ruleCode, cut(h.hitKey(), 120), h.clientId(), h.accountId(), h.transactionId(), h.amount(), h.occurredAt(),
                cut(h.detail(), 500));
        this.jdbcTemplate.update("update m_aml_case set hit_count = hit_count + 1, total_amount = total_amount + ?, last_hit_at = ?, "
                + "summary = ? where id = ?", h.amount() == null ? BigDecimal.ZERO : h.amount(), now, cut(summary, 1000), caseId);
        return true;
    }

    public record CaseRow(Long id, String ruleCode, String currency, Long clientId, String clientName, String subject, String summary,
            String status, LocalDateTime openedAt, LocalDateTime lastHitAt, int hitCount, BigDecimal totalAmount, LocalDate watchUntil,
            Long escalationRequestedById, String escalationRequestedBy, LocalDateTime escalationRequestedAt, String decision,
            String decidedBy, LocalDateTime decidedAt, String decisionNote, Long reportId) {
    }

    private static final String CASE_SELECT = "select a.id, a.rule_code, a.currency, a.client_id, c.display_name, a.subject, a.summary, "
            + "a.status, a.opened_at, a.last_hit_at, a.hit_count, a.total_amount, a.watch_until, a.escalation_requested_by_id, "
            + "a.escalation_requested_by, a.escalation_requested_at, a.decision, a.decided_by, a.decided_at, a.decision_note, a.report_id "
            + "from m_aml_case a left join m_client c on c.id = a.client_id ";

    private static CaseRow caseRow(final ResultSet rs) throws SQLException {
        return new CaseRow(rs.getLong("id"), rs.getString("rule_code"), rs.getString("currency"), longOrNull(rs, "client_id"),
                rs.getString("display_name"), rs.getString("subject"), rs.getString("summary"), rs.getString("status"),
                rs.getObject("opened_at", LocalDateTime.class), rs.getObject("last_hit_at", LocalDateTime.class), rs.getInt("hit_count"),
                rs.getBigDecimal("total_amount"), rs.getObject("watch_until", LocalDate.class),
                longOrNull(rs, "escalation_requested_by_id"), rs.getString("escalation_requested_by"),
                rs.getObject("escalation_requested_at", LocalDateTime.class), rs.getString("decision"), rs.getString("decided_by"),
                rs.getObject("decided_at", LocalDateTime.class), rs.getString("decision_note"), longOrNull(rs, "report_id"));
    }

    public Optional<CaseRow> caseRow(final long id) {
        return this.jdbcTemplate.query(CASE_SELECT + "where a.id = ?", (rs, i) -> caseRow(rs), id).stream().findFirst();
    }

    public Optional<CaseRow> lockCase(final long id) {
        this.jdbcTemplate.query("select id from m_aml_case where id = ? for update", (rs, i) -> rs.getLong(1), id);
        return caseRow(id);
    }

    public record Page(long totalFilteredRecords, List<CaseRow> pageItems) {
    }

    public Page cases(final String status, final String ruleCode, final Long clientId, final int offset, final int limit) {
        final StringBuilder where = new StringBuilder("where 1 = 1");
        final List<Object> args = new ArrayList<>();
        if ("open".equals(status)) {
            where.append(" and a.status in ").append(LIVE);
        } else if (status != null && !"all".equals(status)) {
            where.append(" and a.status = ?");
            args.add(status);
        }
        if (ruleCode != null) {
            where.append(" and a.rule_code = ?");
            args.add(ruleCode);
        }
        if (clientId != null) {
            where.append(" and (a.client_id = ? or exists (select 1 from m_aml_case_hit h where h.case_id = a.id and h.client_id = ?))");
            args.add(clientId);
            args.add(clientId);
        }
        final Long total = this.jdbcTemplate.queryForObject("select count(*) from m_aml_case a " + where, Long.class, args.toArray());
        final List<CaseRow> rows = this.jdbcTemplate.query(CASE_SELECT + where + " order by a.id desc limit " + limit + " offset " + offset,
                (rs, i) -> caseRow(rs), args.toArray());
        return new Page(total == null ? 0 : total, rows);
    }

    public List<Object[]> openCounts() {
        return this.jdbcTemplate.query(
                "select rule_code, status, count(*) from m_aml_case where status in " + LIVE
                        + " group by rule_code, status order by rule_code, status",
                (rs, i) -> new Object[] { rs.getString(1), rs.getString(2), rs.getLong(3) });
    }

    public record HitRow(Long id, Long clientId, String clientName, Long accountId, String accountNo, Long transactionId, BigDecimal amount,
            LocalDateTime occurredAt, String detail) {
    }

    public List<HitRow> hits(final long caseId) {
        return this.jdbcTemplate.query(
                "select h.id, h.client_id, c.display_name, h.savings_account_id, sa.account_no, h.transaction_id, "
                        + "h.amount, h.occurred_at, h.detail from m_aml_case_hit h left join m_client c on c.id = h.client_id "
                        + "left join m_savings_account sa on sa.id = h.savings_account_id where h.case_id = ? order by h.id",
                (rs, i) -> new HitRow(rs.getLong(1), longOrNull(rs, "client_id"), rs.getString(3), longOrNull(rs, "savings_account_id"),
                        rs.getString(5), longOrNull(rs, "transaction_id"), rs.getBigDecimal(7), rs.getObject(8, LocalDateTime.class),
                        rs.getString(9)),
                caseId);
    }

    public record NoteRow(Long id, LocalDateTime createdAt, String createdBy, String action, String note) {
    }

    public List<NoteRow> notes(final long caseId) {
        return this.jdbcTemplate.query("select id, created_at, created_by, action, note from m_aml_case_note where case_id = ? order by id",
                (rs, i) -> new NoteRow(rs.getLong(1), rs.getObject(2, LocalDateTime.class), rs.getString(3), rs.getString(4),
                        rs.getString(5)),
                caseId);
    }

    public void addNote(final long caseId, final LocalDateTime now, final Long byId, final String by, final String action,
            final String note) {
        this.jdbcTemplate.update(
                "insert into m_aml_case_note (case_id, created_at, created_by_id, created_by, action, note) " + "values (?, ?, ?, ?, ?, ?)",
                caseId, now, byId, cut(by, 100), action, cut(note, 1000));
    }

    /** Moves the case from one state to another; false when it was no longer in the expected state. */
    public boolean setStatus(final long caseId, final String from, final String to) {
        return this.jdbcTemplate.update("update m_aml_case set status = ? where id = ? and status = ?", to, caseId, from) > 0;
    }

    public void watch(final long caseId, final LocalDate until) {
        this.jdbcTemplate.update("update m_aml_case set watch_until = ? where id = ?", until, caseId);
    }

    public void requestEscalation(final long caseId, final LocalDateTime now, final Long byId, final String by) {
        this.jdbcTemplate.update("update m_aml_case set escalation_requested_by_id = ?, escalation_requested_by = ?, "
                + "escalation_requested_at = ? where id = ?", byId, cut(by, 100), now, caseId);
    }

    public void decide(final long caseId, final String decision, final LocalDateTime now, final Long byId, final String by,
            final String note, final Long reportId) {
        this.jdbcTemplate
                .update("update m_aml_case set decision = ?, decided_at = ?, decided_by_id = ?, decided_by = ?, decision_note = ?, "
                        + "report_id = ? where id = ?", decision, now, byId, cut(by, 100), cut(note, 1000), reportId, caseId);
    }

    /** Clients the case is about: its own client and every client named by a hit. */
    public List<Long> caseClients(final long caseId) {
        return this.jdbcTemplate.queryForList("select client_id from m_aml_case where id = ? and client_id is not null union "
                + "select client_id from m_aml_case_hit where case_id = ? and client_id is not null", Long.class, caseId, caseId);
    }

    /**
     * Whether the user is one of these clients: the same email, or the same mobile as the user's staff record.
     * Best-effort: it catches a person working their own case, not every relationship. (Self-service users no longer
     * exist in this Fineract: upstream removed the module, FINERACT-2480.)
     */
    public boolean isUserOneOf(final long userId, final List<Long> clientIds) {
        if (clientIds.isEmpty()) {
            return false;
        }
        final String in = String.join(", ", clientIds.stream().map(id -> "?").toList());
        final List<Object[]> clients = this.jdbcTemplate.query(
                "select c.id, c.email_address, c.mobile_no from m_client c where c.id in (" + in + ")",
                (rs, i) -> new Object[] { rs.getLong(1), rs.getString(2), rs.getString(3) }, new ArrayList<Object>(clientIds).toArray());
        final List<Object[]> user = this.jdbcTemplate.query(
                "select u.email, s.mobile_no from m_appuser u left join m_staff s on s.id = u.staff_id where u.id = ?",
                (rs, i) -> new Object[] { rs.getString(1), rs.getString(2) }, userId);
        if (user.isEmpty()) {
            return false;
        }
        final String email = (String) user.get(0)[0];
        final String mobile = AmlRules.normalMobile((String) user.get(0)[1]);
        for (final Object[] c : clients) {
            if (!clientIds.contains((Long) c[0])) {
                continue;
            }
            if (email != null && !email.isBlank() && email.equalsIgnoreCase((String) c[1])) {
                return true;
            }
            if (mobile != null && mobile.equals(AmlRules.normalMobile((String) c[2]))) {
                return true;
            }
        }
        return false;
    }

    // ----- reports

    public long insertReport(final String type, final long caseId, final String content, final LocalDateTime now, final String by) {
        final KeyHolder keys = new GeneratedKeyHolder();
        this.jdbcTemplate.update(c -> {
            final var ps = c.prepareStatement("insert into m_aml_report (report_type, case_id, status, content, created_at, created_by) "
                    + "values (?, ?, 'DRAFT', ?, ?, ?)", new String[] { "id" });
            ps.setString(1, type);
            ps.setLong(2, caseId);
            ps.setString(3, content);
            ps.setObject(4, now);
            ps.setString(5, cut(by, 100));
            return ps;
        }, keys);
        return keys.getKey().longValue();
    }

    public record ReportRow(Long id, String reportType, Long caseId, String status, LocalDateTime createdAt, String createdBy,
            String content, LocalDateTime filedAt, String filedBy, String fiuReference, LocalDate filedOn) {
    }

    private static final String REPORT_SELECT = "select id, report_type, case_id, status, created_at, created_by, content, filed_at, "
            + "filed_by, fiu_reference, filed_on from m_aml_report ";

    private static ReportRow report(final ResultSet rs, final boolean withContent) throws SQLException {
        return new ReportRow(rs.getLong("id"), rs.getString("report_type"), rs.getLong("case_id"), rs.getString("status"),
                rs.getObject("created_at", LocalDateTime.class), rs.getString("created_by"), withContent ? rs.getString("content") : null,
                rs.getObject("filed_at", LocalDateTime.class), rs.getString("filed_by"), rs.getString("fiu_reference"),
                rs.getObject("filed_on", LocalDate.class));
    }

    public List<ReportRow> reports(final String status) {
        return status == null ? this.jdbcTemplate.query(REPORT_SELECT + "order by id desc", (rs, i) -> report(rs, false))
                : this.jdbcTemplate.query(REPORT_SELECT + "where status = ? order by id desc", (rs, i) -> report(rs, false), status);
    }

    public Optional<ReportRow> report(final long id) {
        return this.jdbcTemplate.query(REPORT_SELECT + "where id = ?", (rs, i) -> report(rs, true), id).stream().findFirst();
    }

    public boolean markFiled(final long id, final LocalDateTime now, final String by, final String fiuReference, final LocalDate filedOn) {
        return this.jdbcTemplate.update("update m_aml_report set status = 'FILED', filed_at = ?, filed_by = ?, fiu_reference = ?, "
                + "filed_on = ? where id = ? and status = 'DRAFT'", now, cut(by, 100), cut(fiuReference, 100), filedOn, id) > 0;
    }

    /** Cash deposits and withdrawals on the day in the currency, with client and account. */
    public List<Object[]> cashOn(final LocalDate day, final String currency) {
        return this.jdbcTemplate.query(
                "select t.id, sa.client_id, c.display_name, c.external_id, sa.id, sa.account_no, t.transaction_type_enum, "
                        + "t.amount, t.created_on_utc, o.name from m_savings_account_transaction t "
                        + "join m_savings_account sa on sa.id = t.savings_account_id join m_client c on c.id = sa.client_id "
                        + "join m_office o on o.id = t.office_id join m_payment_detail pd on pd.id = t.payment_detail_id "
                        + "join m_payment_type pt on pt.id = pd.payment_type_id where t.transaction_date = ? and sa.currency_code = ? "
                        + "and pt.is_cash_payment = ? and t.transaction_type_enum in (?, ?) and t.is_reversed = ? order by sa.client_id, t.id",
                (rs, i) -> new Object[] { rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getString(4), rs.getLong(5), rs.getString(6),
                        rs.getInt(7), rs.getBigDecimal(8), rs.getObject(9, OffsetDateTime.class), rs.getString(10) },
                day, currency, true, DEPOSIT, WITHDRAWAL, false);
    }

    /** What an STR draft says about a client. */
    public Optional<Object[]> clientFacts(final long clientId) {
        return this.jdbcTemplate.query(
                "select c.id, c.display_name, c.external_id, c.mobile_no, c.email_address, c.date_of_birth, o.name "
                        + "from m_client c join m_office o on o.id = c.office_id where c.id = ?",
                (rs, i) -> new Object[] { rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5),
                        rs.getObject(6, LocalDate.class), rs.getString(7) },
                clientId).stream().findFirst();
    }

    /** The client's office hierarchy (".1.4."), or empty when the client does not exist. */
    public Optional<String> clientOfficeHierarchy(final long clientId) {
        return this.jdbcTemplate.query("select o.hierarchy from m_client c join m_office o on o.id = c.office_id where c.id = ?",
                (rs, i) -> rs.getString(1), clientId).stream().findFirst();
    }

    public List<Object[]> clientIdentifiers(final long clientId) {
        return this.jdbcTemplate.query(
                "select coalesce(cv.code_value, 'ID'), ci.document_key from m_client_identifier ci "
                        + "left join m_code_value cv on cv.id = ci.document_type_id where ci.client_id = ? order by ci.id",
                (rs, i) -> new Object[] { rs.getString(1), rs.getString(2) }, clientId);
    }

    // -----

    private static Long longOrNull(final ResultSet rs, final String col) throws SQLException {
        final Object o = rs.getObject(col);
        return o instanceof Number n ? n.longValue() : null;
    }

    static String cut(final String s, final int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max);
    }

    static LocalDateTime utc(final OffsetDateTime t) {
        return t == null ? null : t.withOffsetSameInstant(ZoneOffset.UTC).toLocalDateTime();
    }
}
