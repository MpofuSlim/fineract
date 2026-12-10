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
package org.apache.fineract.accounting.budget.service;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Component;

/** What budgets read and write (row 41). */
@Component
@RequiredArgsConstructor
public class BudgetStore {

    public record BudgetData(Long id, String name, int version, Long revisionOf, Long fiscalYearId, String fiscalYearName,
            String currencyCode, String status, BigDecimal varianceThresholdPercent, String note, int lineCount, String createdBy,
            LocalDateTime createdAt, LocalDateTime updatedAt, String approvedBy, LocalDateTime approvedAt) {
    }

    public record LineData(Long id, Long glAccountId, String glCode, String glName, int accountType, Long officeId, String officeName,
            String officeHierarchy, String note, List<BigDecimal> amounts) {
    }

    /** A line to write: its account, office (null: the whole bank), note and an amount per period, in order. */
    public record NewLine(Long glAccountId, Long officeId, String note, List<BigDecimal> amounts) {
    }

    public record PeriodRow(int number, String name, LocalDate startDate, LocalDate endDate) {
    }

    /** One account's debits less credits in one office and period. */
    public record ActualRow(Long accountId, Long officeId, int periodNumber, BigDecimal debitsLessCredits) {
    }

    public record AccountFacts(Long id, String glCode, String name, int type, boolean detail, boolean offBalanceSheet,
            String currencyCode) {
    }

    private final JdbcTemplate jdbcTemplate;

    public int decimalPlaces(final String currencyCode) {
        return this.jdbcTemplate.query("select decimal_places from m_organisation_currency where code = ?",
                (rs, n) -> rs.getInt("decimal_places"), currencyCode).stream().findFirst().orElse(2);
    }

    public boolean currencyExists(final String currencyCode) {
        final Integer n = this.jdbcTemplate.queryForObject("select count(*) from m_organisation_currency where code = ?", Integer.class,
                currencyCode);
        return n != null && n > 0;
    }

    public Optional<String> fiscalYearName(final Long id) {
        return this.jdbcTemplate.query("select name from m_fiscal_year where id = ?", (rs, n) -> rs.getString("name"), id).stream()
                .findFirst();
    }

    public List<PeriodRow> periods(final Long fiscalYearId) {
        return this.jdbcTemplate.query(
                "select period_number, name, start_date, end_date from m_fiscal_period where fiscal_year_id = ? "
                        + "order by period_number",
                (rs, n) -> new PeriodRow(rs.getInt("period_number"), rs.getString("name"), rs.getObject("start_date", LocalDate.class),
                        rs.getObject("end_date", LocalDate.class)),
                fiscalYearId);
    }

    public Optional<AccountFacts> account(final Long id) {
        return this.jdbcTemplate.query(
                "select id, gl_code, name, classification_enum, account_usage, off_balance_sheet, currency_code "
                        + "from acc_gl_account where id = ?",
                (rs, n) -> new AccountFacts(rs.getLong("id"), rs.getString("gl_code"), rs.getString("name"),
                        rs.getInt("classification_enum"), rs.getInt("account_usage") == 1, rs.getBoolean("off_balance_sheet"),
                        rs.getString("currency_code")),
                id).stream().findFirst();
    }

    public Optional<String> officeHierarchy(final Long officeId) {
        return this.jdbcTemplate.query("select hierarchy from m_office where id = ?", (rs, n) -> rs.getString("hierarchy"), officeId)
                .stream().findFirst();
    }

    // ---- budgets

    private static final String BUDGET_SELECT = "select b.*, y.name as fiscal_year_name, cu.username as created_username, "
            + "au.username as approved_username, (select count(*) from m_budget_line l where l.budget_id = b.id) as line_count "
            + "from m_budget b join m_fiscal_year y on y.id = b.fiscal_year_id left join m_appuser cu on cu.id = b.created_by "
            + "left join m_appuser au on au.id = b.approved_by ";

    public Optional<BudgetData> budget(final Long id) {
        return this.jdbcTemplate.query(BUDGET_SELECT + "where b.id = ?", this::mapBudget, id).stream().findFirst();
    }

    public Optional<BudgetData> lockBudget(final Long id) {
        final List<Long> ids = this.jdbcTemplate.queryForList("select id from m_budget where id = ? for update", Long.class, id);
        return ids.isEmpty() ? Optional.empty() : budget(id);
    }

    public List<BudgetData> budgets(final Long fiscalYearId, final String status, final String name) {
        final StringBuilder sql = new StringBuilder(BUDGET_SELECT).append("where 1 = 1");
        final List<Object> args = new ArrayList<>();
        if (fiscalYearId != null) {
            sql.append(" and b.fiscal_year_id = ?");
            args.add(fiscalYearId);
        }
        if (status != null) {
            sql.append(" and b.status = ?");
            args.add(status);
        }
        if (name != null) {
            sql.append(" and lower(b.name) = lower(?)");
            args.add(name);
        }
        sql.append(" order by y.start_date desc, b.name, b.version");
        return this.jdbcTemplate.query(sql.toString(), this::mapBudget, args.toArray());
    }

    public boolean nameTaken(final String name) {
        final Integer n = this.jdbcTemplate.queryForObject("select count(*) from m_budget where lower(name) = lower(?)", Integer.class,
                name);
        return n != null && n > 0;
    }

    public int latestVersion(final String name) {
        final Integer v = this.jdbcTemplate.queryForObject("select max(version) from m_budget where name = ?", Integer.class, name);
        return v == null ? 0 : v;
    }

    public boolean hasDraftVersion(final String name) {
        final Integer n = this.jdbcTemplate.queryForObject("select count(*) from m_budget where name = ? and status = ?", Integer.class,
                name, BudgetRules.DRAFT);
        return n != null && n > 0;
    }

    public Long insertBudget(final String name, final int version, final Long revisionOf, final Long fiscalYearId, final String currency,
            final BigDecimal threshold, final String note, final Long userId, final LocalDateTime now) {
        final KeyHolder keyHolder = new GeneratedKeyHolder();
        this.jdbcTemplate.update(connection -> {
            final PreparedStatement ps = connection.prepareStatement("insert into m_budget (name, version, revision_of, fiscal_year_id, "
                    + "currency_code, status, variance_threshold_percent, note, created_by, created_at) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    new String[] { "id" });
            ps.setString(1, name);
            ps.setInt(2, version);
            ps.setObject(3, revisionOf);
            ps.setLong(4, fiscalYearId);
            ps.setString(5, currency);
            ps.setString(6, BudgetRules.DRAFT);
            ps.setBigDecimal(7, threshold);
            ps.setString(8, note);
            ps.setObject(9, userId);
            ps.setObject(10, now);
            return ps;
        }, keyHolder);
        return Objects.requireNonNull(keyHolder.getKey()).longValue();
    }

    public void updateBudget(final Long id, final BigDecimal threshold, final String note, final LocalDateTime now) {
        this.jdbcTemplate.update("update m_budget set variance_threshold_percent = ?, note = ?, updated_at = ? where id = ?", threshold,
                note, now, id);
    }

    public void setStatus(final Long id, final String status) {
        this.jdbcTemplate.update("update m_budget set status = ? where id = ?", status, id);
    }

    public void approve(final Long id, final Long userId, final LocalDateTime now) {
        this.jdbcTemplate.update("update m_budget set status = ?, approved_by = ?, approved_at = ? where id = ?", BudgetRules.APPROVED,
                userId, now, id);
    }

    public void deleteBudget(final Long id) {
        this.jdbcTemplate.update("delete from m_budget_amount where line_id in (select id from m_budget_line where budget_id = ?)", id);
        this.jdbcTemplate.update("delete from m_budget_line where budget_id = ?", id);
        this.jdbcTemplate.update("delete from m_budget where id = ?", id);
    }

    private BudgetData mapBudget(final ResultSet rs, final int n) throws SQLException {
        final long revisionOf = rs.getLong("revision_of");
        return new BudgetData(rs.getLong("id"), rs.getString("name"), rs.getInt("version"), rs.wasNull() ? null : revisionOf,
                rs.getLong("fiscal_year_id"), rs.getString("fiscal_year_name"), rs.getString("currency_code"), rs.getString("status"),
                rs.getBigDecimal("variance_threshold_percent"), rs.getString("note"), rs.getInt("line_count"),
                rs.getString("created_username"), rs.getObject("created_at", LocalDateTime.class),
                rs.getObject("updated_at", LocalDateTime.class), rs.getString("approved_username"),
                rs.getObject("approved_at", LocalDateTime.class));
    }

    // ---- lines

    /** The budget's lines in order of account code and office, each with its amounts by period number. */
    public List<LineData> lines(final Long budgetId) {
        final Map<Long, LineData> lines = new LinkedHashMap<>();
        this.jdbcTemplate.query("select l.id, l.gl_account_id, a.gl_code, a.name as gl_name, a.classification_enum, l.office_id, "
                + "o.name as office_name, o.hierarchy, l.note from m_budget_line l join acc_gl_account a on a.id = l.gl_account_id "
                + "left join m_office o on o.id = l.office_id where l.budget_id = ? order by a.gl_code, o.hierarchy", rs -> {
                    final long officeId = rs.getLong("office_id");
                    final boolean wholeBank = rs.wasNull();
                    lines.put(rs.getLong("id"),
                            new LineData(rs.getLong("id"), rs.getLong("gl_account_id"), rs.getString("gl_code"), rs.getString("gl_name"),
                                    rs.getInt("classification_enum"), wholeBank ? null : officeId, rs.getString("office_name"),
                                    rs.getString("hierarchy"), rs.getString("note"), new ArrayList<>()));
                }, budgetId);
        this.jdbcTemplate.query("select m.line_id, m.amount from m_budget_amount m join m_budget_line l on l.id = m.line_id "
                + "where l.budget_id = ? order by m.line_id, m.period_number", rs -> {
                    final LineData line = lines.get(rs.getLong("line_id"));
                    if (line != null) {
                        line.amounts().add(rs.getBigDecimal("amount"));
                    }
                }, budgetId);
        return new ArrayList<>(lines.values());
    }

    public void replaceLines(final Long budgetId, final List<NewLine> lines) {
        this.jdbcTemplate.update("delete from m_budget_amount where line_id in (select id from m_budget_line where budget_id = ?)",
                budgetId);
        this.jdbcTemplate.update("delete from m_budget_line where budget_id = ?", budgetId);
        for (final NewLine line : lines) {
            final KeyHolder keyHolder = new GeneratedKeyHolder();
            this.jdbcTemplate.update(connection -> {
                final PreparedStatement ps = connection.prepareStatement(
                        "insert into m_budget_line (budget_id, gl_account_id, office_id, note) values (?, ?, ?, ?)", new String[] { "id" });
                ps.setLong(1, budgetId);
                ps.setLong(2, line.glAccountId());
                ps.setObject(3, line.officeId());
                ps.setString(4, line.note());
                return ps;
            }, keyHolder);
            final long lineId = Objects.requireNonNull(keyHolder.getKey()).longValue();
            final List<Object[]> amounts = new ArrayList<>();
            for (int i = 0; i < line.amounts().size(); i++) {
                amounts.add(new Object[] { lineId, i + 1, line.amounts().get(i) });
            }
            this.jdbcTemplate.batchUpdate("insert into m_budget_amount (line_id, period_number, amount) values (?, ?, ?)", amounts);
        }
    }

    // ---- actuals

    /**
     * Debits less credits per account, office and fiscal period for the budget's accounts, in its currency, leaving out
     * the fiscal year-end closing entries (row 30), which would otherwise bring every income and expense to nothing.
     */
    public List<ActualRow> actuals(final Long budgetId, final Long fiscalYearId, final String currency, final int fromPeriod,
            final int toPeriod) {
        return this.jdbcTemplate.query("select je.account_id, je.office_id, p.period_number, "
                + "sum(case when je.type_enum = 2 then je.amount else -je.amount end) as dlc from acc_gl_journal_entry je "
                + "join m_fiscal_period p on p.fiscal_year_id = ? and je.entry_date >= p.start_date and je.entry_date <= p.end_date "
                + "where je.currency_code = ? and p.period_number >= ? and p.period_number <= ? "
                + "and je.account_id in (select l.gl_account_id from m_budget_line l where l.budget_id = ?) "
                + "and not exists (select 1 from m_fiscal_year_entry fe where fe.transaction_id = je.transaction_id) "
                + "group by je.account_id, je.office_id, p.period_number",
                (rs, n) -> new ActualRow(rs.getLong("account_id"), rs.getLong("office_id"), rs.getInt("period_number"),
                        rs.getBigDecimal("dlc")),
                fiscalYearId, currency, fromPeriod, toPeriod, budgetId);
    }
}
