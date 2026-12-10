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
package org.apache.fineract.accounting.reconciliation.service;

import java.math.BigDecimal;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.accounting.reconciliation.service.ReconRules.RawLine;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Component;

/** Reads and writes for bank reconciliation (row 8). */
@Component
@RequiredArgsConstructor
public class ReconStore {

    public record AccountData(Long id, String name, Long glAccountId, String glCode, String glName, Long officeId, String officeName,
            String officeHierarchy, String currencyCode, String bankName, String bankAccountNumber, LocalDate startDate,
            int dateToleranceDays, int statementCount, LocalDate lastStatementDate, BigDecimal lastClosingBalance, int unmatchedLines) {
    }

    public record GlFacts(Long id, String glCode, String name, int type, boolean detail, boolean disabled, boolean manualEntriesAllowed,
            String currencyCode) {
    }

    public record StatementData(Long id, LocalDate statementDate, String reference, BigDecimal openingBalance, BigDecimal closingBalance,
            int lineCount, int matchedLines, String importedBy, LocalDateTime importedAt) {
    }

    public record LineData(Long id, Long statementId, int lineNumber, LocalDate valueDate, BigDecimal amount, String reference,
            String description, Long matchId) {
    }

    /** A journal entry on the account, the amount signed as the account's debit (money in is positive). */
    public record EntryData(Long id, LocalDate date, BigDecimal amount, String reference, String transactionId, String description,
            Long officeId) {
    }

    public record MatchData(Long id, String kind, String note, String matchedBy, LocalDateTime matchedAt) {
    }

    private final JdbcTemplate jdbcTemplate;

    // ---- reference data

    public int decimalPlaces(final String currencyCode) {
        return this.jdbcTemplate.query("select decimal_places from m_organisation_currency where code = ?",
                (rs, n) -> rs.getInt("decimal_places"), currencyCode).stream().findFirst().orElse(2);
    }

    public boolean currencyExists(final String currencyCode) {
        return count("select count(*) from m_organisation_currency where code = ?", currencyCode) > 0;
    }

    public Optional<GlFacts> glAccount(final Long id) {
        return this.jdbcTemplate.query(
                "select id, gl_code, name, classification_enum, account_usage, disabled, manual_journal_entries_allowed, "
                        + "currency_code from acc_gl_account where id = ?",
                (rs, n) -> new GlFacts(rs.getLong("id"), rs.getString("gl_code"), rs.getString("name"), rs.getInt("classification_enum"),
                        rs.getInt("account_usage") == 1, rs.getBoolean("disabled"), rs.getBoolean("manual_journal_entries_allowed"),
                        rs.getString("currency_code")),
                id).stream().findFirst();
    }

    public Optional<String> officeHierarchy(final Long officeId) {
        return this.jdbcTemplate.queryForList("select hierarchy from m_office where id = ?", String.class, officeId).stream().findFirst();
    }

    // ---- accounts

    private static final String ACCOUNT_SELECT = "select ra.*, g.gl_code, g.name as gl_name, o.name as office_name, o.hierarchy, "
            + "(select count(*) from m_recon_statement s where s.account_id = ra.id) as statement_count, "
            + "(select max(s.statement_date) from m_recon_statement s where s.account_id = ra.id) as last_statement_date, "
            + "(select s.closing_balance from m_recon_statement s where s.account_id = ra.id order by s.statement_date desc, s.id desc "
            + "limit 1) as last_closing, "
            + "(select count(*) from m_recon_statement_line l where l.account_id = ra.id and l.match_id is null) as unmatched_lines "
            + "from m_recon_account ra join acc_gl_account g on g.id = ra.gl_account_id left join m_office o on o.id = ra.office_id ";

    public List<AccountData> accounts() {
        return this.jdbcTemplate.query(ACCOUNT_SELECT + "order by ra.name", this::mapAccount);
    }

    public Optional<AccountData> account(final Long id) {
        return this.jdbcTemplate.query(ACCOUNT_SELECT + "where ra.id = ?", this::mapAccount, id).stream().findFirst();
    }

    /** Locks the account row, so statements, matches and postings on one account queue. */
    public Optional<AccountData> lockAccount(final Long id) {
        final List<Long> ids = this.jdbcTemplate.queryForList("select id from m_recon_account where id = ? for update", Long.class, id);
        return ids.isEmpty() ? Optional.empty() : account(id);
    }

    private AccountData mapAccount(final ResultSet rs, final int n) throws SQLException {
        final long officeId = rs.getLong("office_id");
        final boolean noOffice = rs.wasNull();
        final Date last = rs.getDate("last_statement_date");
        return new AccountData(rs.getLong("id"), rs.getString("name"), rs.getLong("gl_account_id"), rs.getString("gl_code"),
                rs.getString("gl_name"), noOffice ? null : officeId, rs.getString("office_name"), rs.getString("hierarchy"),
                rs.getString("currency_code"), rs.getString("bank_name"), rs.getString("bank_account_number"),
                rs.getDate("start_date").toLocalDate(), rs.getInt("date_tolerance_days"), rs.getInt("statement_count"),
                last == null ? null : last.toLocalDate(), rs.getBigDecimal("last_closing"), rs.getInt("unmatched_lines"));
    }

    public boolean nameTaken(final String name, final Long exceptId) {
        return count("select count(*) from m_recon_account where lower(name) = lower(?) and id <> ?", name,
                exceptId == null ? -1L : exceptId) > 0;
    }

    /** Whether another reconciliation account already reconciles the same GL account, office and currency. */
    public boolean duplicate(final Long glAccountId, final Long officeId, final String currency, final Long exceptId) {
        final long except = exceptId == null ? -1L : exceptId;
        return officeId == null ? count(
                "select count(*) from m_recon_account where gl_account_id = ? and currency_code = ? and id <> ? and office_id is null",
                glAccountId, currency, except) > 0
                : count("select count(*) from m_recon_account where gl_account_id = ? and currency_code = ? and id <> ? and office_id = ?",
                        glAccountId, currency, except, officeId) > 0;
    }

    public Long insertAccount(final String name, final Long glAccountId, final Long officeId, final String currency, final String bankName,
            final String bankAccountNumber, final LocalDate startDate, final int tolerance, final Long userId, final LocalDateTime now) {
        final KeyHolder keyHolder = new GeneratedKeyHolder();
        this.jdbcTemplate.update(connection -> {
            final PreparedStatement ps = connection.prepareStatement("insert into m_recon_account (name, gl_account_id, office_id, "
                    + "currency_code, bank_name, bank_account_number, start_date, date_tolerance_days, created_by, created_at) "
                    + "values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", new String[] { "id" });
            ps.setString(1, name);
            ps.setLong(2, glAccountId);
            ps.setObject(3, officeId);
            ps.setString(4, currency);
            ps.setString(5, bankName);
            ps.setString(6, bankAccountNumber);
            ps.setDate(7, Date.valueOf(startDate));
            ps.setInt(8, tolerance);
            ps.setObject(9, userId);
            ps.setTimestamp(10, Timestamp.valueOf(now));
            return ps;
        }, keyHolder);
        return Objects.requireNonNull(keyHolder.getKey()).longValue();
    }

    public void updateAccount(final AccountData a, final LocalDateTime now) {
        this.jdbcTemplate.update(
                "update m_recon_account set name = ?, gl_account_id = ?, office_id = ?, currency_code = ?, bank_name = ?, "
                        + "bank_account_number = ?, start_date = ?, date_tolerance_days = ?, updated_at = ? where id = ?",
                a.name(), a.glAccountId(), a.officeId(), a.currencyCode(), a.bankName(), a.bankAccountNumber(), a.startDate(),
                a.dateToleranceDays(), Timestamp.valueOf(now), a.id());
    }

    public void deleteAccount(final Long id) {
        this.jdbcTemplate.update("delete from m_recon_account where id = ?", id);
    }

    // ---- statements

    public List<StatementData> statements(final Long accountId) {
        return this.jdbcTemplate
                .query("select s.*, u.username, (select count(*) from m_recon_statement_line l where l.statement_id = s.id) "
                        + "as line_count, (select count(*) from m_recon_statement_line l where l.statement_id = s.id and l.match_id is not null) "
                        + "as matched_lines from m_recon_statement s left join m_appuser u on u.id = s.imported_by where s.account_id = ? "
                        + "order by s.statement_date, s.id", this::mapStatement, accountId);
    }

    public Optional<StatementData> statement(final Long accountId, final Long statementId) {
        return this.jdbcTemplate.query(
                "select s.*, u.username, (select count(*) from m_recon_statement_line l where l.statement_id = s.id) "
                        + "as line_count, (select count(*) from m_recon_statement_line l where l.statement_id = s.id and l.match_id is not null) "
                        + "as matched_lines from m_recon_statement s left join m_appuser u on u.id = s.imported_by where s.account_id = ? and s.id = ?",
                this::mapStatement, accountId, statementId).stream().findFirst();
    }

    private StatementData mapStatement(final ResultSet rs, final int n) throws SQLException {
        return new StatementData(rs.getLong("id"), rs.getDate("statement_date").toLocalDate(), rs.getString("reference"),
                rs.getBigDecimal("opening_balance"), rs.getBigDecimal("closing_balance"), rs.getInt("line_count"),
                rs.getInt("matched_lines"), rs.getString("username"), rs.getTimestamp("imported_at").toLocalDateTime());
    }

    public Optional<StatementData> lastStatement(final Long accountId) {
        final List<StatementData> all = statements(accountId);
        return all.isEmpty() ? Optional.empty() : Optional.of(all.get(all.size() - 1));
    }

    public boolean statementReferenceTaken(final Long accountId, final String reference) {
        return count("select count(*) from m_recon_statement where account_id = ? and lower(reference) = lower(?)", accountId,
                reference) > 0;
    }

    public Long insertStatement(final Long accountId, final LocalDate date, final String reference, final BigDecimal opening,
            final BigDecimal closing, final List<RawLine> lines, final Long userId, final LocalDateTime now) {
        final KeyHolder keyHolder = new GeneratedKeyHolder();
        this.jdbcTemplate.update(connection -> {
            final PreparedStatement ps = connection.prepareStatement(
                    "insert into m_recon_statement (account_id, statement_date, reference, "
                            + "opening_balance, closing_balance, imported_by, imported_at) values (?, ?, ?, ?, ?, ?, ?)",
                    new String[] { "id" });
            ps.setLong(1, accountId);
            ps.setDate(2, Date.valueOf(date));
            ps.setString(3, reference);
            ps.setBigDecimal(4, opening);
            ps.setBigDecimal(5, closing);
            ps.setObject(6, userId);
            ps.setTimestamp(7, Timestamp.valueOf(now));
            return ps;
        }, keyHolder);
        final Long id = Objects.requireNonNull(keyHolder.getKey()).longValue();
        final List<Object[]> rows = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            final RawLine l = lines.get(i);
            rows.add(new Object[] { id, accountId, i + 1, l.valueDate(), l.amount(), l.reference(), l.description() });
        }
        this.jdbcTemplate.batchUpdate("insert into m_recon_statement_line (statement_id, account_id, line_number, value_date, amount, "
                + "reference, description) values (?, ?, ?, ?, ?, ?, ?)", rows);
        return id;
    }

    public void deleteStatement(final Long statementId) {
        this.jdbcTemplate.update("delete from m_recon_statement where id = ?", statementId);
    }

    // ---- lines and entries

    private static final String LINE_SELECT = "select id, statement_id, line_number, value_date, amount, reference, description, match_id "
            + "from m_recon_statement_line ";

    public List<LineData> statementLines(final Long statementId) {
        return this.jdbcTemplate.query(LINE_SELECT + "where statement_id = ? order by line_number", this::mapLine, statementId);
    }

    public List<LineData> unmatchedLines(final Long accountId, final LocalDate asOf) {
        return asOf == null
                ? this.jdbcTemplate.query(LINE_SELECT + "where account_id = ? and match_id is null order by value_date, id", this::mapLine,
                        accountId)
                : this.jdbcTemplate.query(
                        LINE_SELECT + "where account_id = ? and match_id is null and value_date <= ? order by value_date, id",
                        this::mapLine, accountId, asOf);
    }

    public List<LineData> lines(final Long accountId, final Collection<Long> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        return this.jdbcTemplate.query(LINE_SELECT + "where account_id = ? and id in (" + placeholders(ids.size()) + ")", this::mapLine,
                args(accountId, ids));
    }

    public List<LineData> matchLines(final Long matchId) {
        return this.jdbcTemplate.query(LINE_SELECT + "where match_id = ? order by value_date, id", this::mapLine, matchId);
    }

    private LineData mapLine(final ResultSet rs, final int n) throws SQLException {
        final long matchId = rs.getLong("match_id");
        final boolean unmatched = rs.wasNull();
        return new LineData(rs.getLong("id"), rs.getLong("statement_id"), rs.getInt("line_number"), rs.getDate("value_date").toLocalDate(),
                rs.getBigDecimal("amount"), rs.getString("reference"), rs.getString("description"), unmatched ? null : matchId);
    }

    /**
     * The account's journal entries that a statement can match: on its GL account, in its currency (and office, when it
     * has one), from its start date, neither reversed nor a reversal, and not matched yet.
     */
    private static final String ENTRY_SELECT = "select je.id, je.entry_date, je.office_id, je.ref_num, je.transaction_id, je.description, "
            + "case when je.type_enum = 2 then je.amount else -je.amount end as signed from acc_gl_journal_entry je "
            + "where je.account_id = ? and je.currency_code = ? and je.entry_date >= ? "
            + "and je.reversed = false and not exists (select 1 from acc_gl_journal_entry o where o.reversal_id = je.id) "
            + "and not exists (select 1 from m_recon_match_entry me where me.journal_entry_id = je.id) ";

    public List<EntryData> unmatchedEntries(final AccountData a, final LocalDate asOf) {
        final List<Object> args = new ArrayList<>(List.of(a.glAccountId(), a.currencyCode(), a.startDate()));
        final StringBuilder sql = new StringBuilder(ENTRY_SELECT).append(officeCondition(a, args));
        if (asOf != null) {
            sql.append(" and je.entry_date <= ?");
            args.add(asOf);
        }
        return this.jdbcTemplate.query(sql.append(" order by je.entry_date, je.id").toString(), this::mapEntry, args.toArray());
    }

    private static String officeCondition(final AccountData a, final List<Object> args) {
        if (a.officeId() == null) {
            return "";
        }
        args.add(a.officeId());
        return " and je.office_id = ?";
    }

    public List<EntryData> unmatchedEntries(final AccountData a, final Collection<Long> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        final List<Object> args = new ArrayList<>(List.of(a.glAccountId(), a.currencyCode(), a.startDate()));
        final String office = officeCondition(a, args);
        args.addAll(ids);
        return this.jdbcTemplate.query(ENTRY_SELECT + office + " and je.id in (" + placeholders(ids.size()) + ")", this::mapEntry,
                args.toArray());
    }

    public List<EntryData> matchEntries(final Long matchId) {
        return this.jdbcTemplate.query(
                "select je.id, je.entry_date, je.office_id, je.ref_num, je.transaction_id, je.description, "
                        + "case when je.type_enum = 2 then je.amount else -je.amount end as signed from acc_gl_journal_entry je "
                        + "join m_recon_match_entry me on me.journal_entry_id = je.id where me.match_id = ? order by je.entry_date, je.id",
                this::mapEntry, matchId);
    }

    private EntryData mapEntry(final ResultSet rs, final int n) throws SQLException {
        return new EntryData(rs.getLong("id"), rs.getDate("entry_date").toLocalDate(), rs.getBigDecimal("signed"), rs.getString("ref_num"),
                rs.getString("transaction_id"), rs.getString("description"), rs.getLong("office_id"));
    }

    // ---- matches

    public Long insertMatch(final Long accountId, final String kind, final String note, final Long userId, final LocalDateTime now) {
        final KeyHolder keyHolder = new GeneratedKeyHolder();
        this.jdbcTemplate.update(connection -> {
            final PreparedStatement ps = connection.prepareStatement(
                    "insert into m_recon_match (account_id, kind, note, matched_by, matched_at) values (?, ?, ?, ?, ?)",
                    new String[] { "id" });
            ps.setLong(1, accountId);
            ps.setString(2, kind);
            ps.setString(3, note);
            ps.setObject(4, userId);
            ps.setTimestamp(5, Timestamp.valueOf(now));
            return ps;
        }, keyHolder);
        return Objects.requireNonNull(keyHolder.getKey()).longValue();
    }

    /** Links the lines and entries to the match; the lines must still be unmatched (a race finds them taken: 0). */
    public int link(final Long matchId, final Collection<Long> lineIds, final Collection<Long> entryIds) {
        int lines = 0;
        for (final Long lineId : lineIds) {
            lines += this.jdbcTemplate.update("update m_recon_statement_line set match_id = ? where id = ? and match_id is null", matchId,
                    lineId);
        }
        this.jdbcTemplate.batchUpdate("insert into m_recon_match_entry (match_id, journal_entry_id) values (?, ?)",
                entryIds.stream().map(e -> new Object[] { matchId, e }).toList());
        return lines;
    }

    public Optional<MatchData> match(final Long accountId, final Long matchId) {
        return this.jdbcTemplate.query(
                "select m.id, m.kind, m.note, u.username, m.matched_at from m_recon_match m left join m_appuser u "
                        + "on u.id = m.matched_by where m.account_id = ? and m.id = ?",
                (rs, n) -> new MatchData(rs.getLong("id"), rs.getString("kind"), rs.getString("note"), rs.getString("username"),
                        rs.getTimestamp("matched_at").toLocalDateTime()),
                accountId, matchId).stream().findFirst();
    }

    public List<MatchData> matches(final Long accountId, final LocalDate from, final LocalDate to) {
        final List<Object> args = new ArrayList<>(List.of(accountId));
        final StringBuilder sql = new StringBuilder("select m.id, m.kind, m.note, u.username, m.matched_at from m_recon_match m "
                + "left join m_appuser u on u.id = m.matched_by where m.account_id = ?");
        if (from != null) {
            sql.append(" and m.matched_at >= ?");
            args.add(Timestamp.valueOf(from.atStartOfDay()));
        }
        if (to != null) {
            sql.append(" and m.matched_at < ?");
            args.add(Timestamp.valueOf(to.plusDays(1).atStartOfDay()));
        }
        return this.jdbcTemplate.query(sql.append(" order by m.id desc limit 500").toString(), (rs, n) -> new MatchData(rs.getLong("id"),
                rs.getString("kind"), rs.getString("note"), rs.getString("username"), rs.getTimestamp("matched_at").toLocalDateTime()),
                args.toArray());
    }

    public void deleteMatch(final Long matchId) {
        this.jdbcTemplate.update("update m_recon_statement_line set match_id = null where match_id = ?", matchId);
        this.jdbcTemplate.update("delete from m_recon_match where id = ?", matchId);
    }

    // ---- balances

    /** The GL account's balance up to a date, debits less credits, in the account's currency (and office). */
    public BigDecimal ledgerBalance(final AccountData a, final LocalDate asOf) {
        final BigDecimal b = a.officeId() == null
                ? this.jdbcTemplate.queryForObject(
                        "select coalesce(sum(case when type_enum = 2 then amount else -amount end), 0) "
                                + "from acc_gl_journal_entry where account_id = ? and currency_code = ? and entry_date <= ?",
                        BigDecimal.class, a.glAccountId(), a.currencyCode(), asOf)
                : this.jdbcTemplate.queryForObject("select coalesce(sum(case when type_enum = 2 then amount else -amount end), 0) "
                        + "from acc_gl_journal_entry where account_id = ? and currency_code = ? and office_id = ? and entry_date <= ?",
                        BigDecimal.class, a.glAccountId(), a.currencyCode(), a.officeId(), asOf);
        return b == null ? BigDecimal.ZERO : b;
    }

    /** The closing balance of the last statement dated on or before a date. */
    public Optional<StatementData> statementAsOf(final Long accountId, final LocalDate asOf) {
        return statements(accountId).stream().filter(s -> !s.statementDate().isAfter(asOf)).reduce((a, b) -> b);
    }

    // ---- helpers

    private static String placeholders(final int n) {
        return IntStream.range(0, n).mapToObj(i -> "?").collect(Collectors.joining(", "));
    }

    private static Object[] args(final Long first, final Collection<Long> rest) {
        final List<Object> args = new ArrayList<>();
        args.add(first);
        args.addAll(rest);
        return args.toArray();
    }

    private int count(final String sql, final Object... args) {
        final Integer n = this.jdbcTemplate.queryForObject(sql, Integer.class, args);
        return n == null ? 0 : n;
    }
}
