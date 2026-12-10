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
package org.apache.fineract.accounting.fiscal.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.accounting.fiscal.service.FiscalRules.PeriodSpec;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Component;

/** What fiscal years and periods read and write (row 30). */
@Component
@RequiredArgsConstructor
public class FiscalStore {

    public record YearData(Long id, String name, LocalDate startDate, LocalDate endDate, String periodScheme, String status,
            String createdBy, LocalDateTime createdAt, LocalDateTime updatedAt, String closedBy, LocalDateTime closedAt) {
    }

    public record PeriodData(Long id, Long fiscalYearId, int periodNumber, String name, LocalDate startDate, LocalDate endDate,
            String status, String closedBy, LocalDateTime closedAt, int officesClosed) {
    }

    public record EntryData(Long id, Long officeId, String officeName, String currencyCode, String stage, String transactionId,
            Long retainedEarningsAccountId, String retainedEarningsGlCode, BigDecimal income, BigDecimal expenses, BigDecimal netProfit,
            String postedBy, LocalDateTime postedAt) {
    }

    public record OfficeRow(Long id, String name) {
    }

    /** One office's net for the year on one income or expense account, in one currency: credits less debits. */
    public record NetRow(Long officeId, String currencyCode, Long accountId, int type, BigDecimal net) {
    }

    public record FiscalClosureRow(Long id, Long officeId, String officeName, Long glClosureId) {
    }

    private final JdbcTemplate jdbcTemplate;

    // ---- years

    private static final String YEAR_SELECT = "select y.*, cu.username as created_username, xu.username as closed_username "
            + "from m_fiscal_year y left join m_appuser cu on cu.id = y.created_by left join m_appuser xu on xu.id = y.closed_by ";

    public List<YearData> years() {
        return this.jdbcTemplate.query(YEAR_SELECT + "order by y.start_date", this::mapYear);
    }

    public Optional<YearData> year(final Long id) {
        return this.jdbcTemplate.query(YEAR_SELECT + "where y.id = ?", this::mapYear, id).stream().findFirst();
    }

    /** Locks the year's row for the rest of the transaction, so two commands on one year run one after the other. */
    public Optional<YearData> lockYear(final Long id) {
        final List<Long> ids = this.jdbcTemplate.queryForList("select id from m_fiscal_year where id = ? for update", Long.class, id);
        return ids.isEmpty() ? Optional.empty() : year(id);
    }

    public Optional<YearData> yearContaining(final LocalDate date) {
        return this.jdbcTemplate.query(YEAR_SELECT + "where y.start_date <= ? and y.end_date >= ?", this::mapYear, date, date).stream()
                .findFirst();
    }

    /** The year ending the day before date, if any: the year before. */
    public Optional<YearData> yearEndingOn(final LocalDate date) {
        return this.jdbcTemplate.query(YEAR_SELECT + "where y.end_date = ?", this::mapYear, date).stream().findFirst();
    }

    public Optional<YearData> yearStartingOn(final LocalDate date) {
        return this.jdbcTemplate.query(YEAR_SELECT + "where y.start_date = ?", this::mapYear, date).stream().findFirst();
    }

    public boolean overlaps(final LocalDate start, final LocalDate end, final Long exceptId) {
        final Integer n = this.jdbcTemplate.queryForObject(
                "select count(*) from m_fiscal_year where start_date <= ? and end_date >= ? and id <> ?", Integer.class, end, start,
                exceptId == null ? -1L : exceptId);
        return n != null && n > 0;
    }

    public Optional<LocalDate> latestEnd() {
        return Optional.ofNullable(this.jdbcTemplate.queryForObject("select max(end_date) from m_fiscal_year", LocalDate.class));
    }

    public Optional<LocalDate> earliestStart() {
        return Optional.ofNullable(this.jdbcTemplate.queryForObject("select min(start_date) from m_fiscal_year", LocalDate.class));
    }

    public boolean nameTaken(final String name, final Long exceptId) {
        final Integer n = this.jdbcTemplate.queryForObject("select count(*) from m_fiscal_year where lower(name) = lower(?) and id <> ?",
                Integer.class, name, exceptId == null ? -1L : exceptId);
        return n != null && n > 0;
    }

    public Long insertYear(final String name, final LocalDate start, final LocalDate end, final String scheme, final Long userId,
            final LocalDateTime now) {
        final KeyHolder keyHolder = new GeneratedKeyHolder();
        this.jdbcTemplate.update(connection -> {
            final PreparedStatement ps = connection.prepareStatement("insert into m_fiscal_year (name, start_date, end_date, "
                    + "period_scheme, status, created_by, created_at) values (?, ?, ?, ?, ?, ?, ?)", new String[] { "id" });
            ps.setString(1, name);
            ps.setObject(2, start);
            ps.setObject(3, end);
            ps.setString(4, scheme);
            ps.setString(5, FiscalRules.OPEN);
            ps.setObject(6, userId);
            ps.setObject(7, now);
            return ps;
        }, keyHolder);
        return Objects.requireNonNull(keyHolder.getKey()).longValue();
    }

    public void updateYear(final Long id, final String name, final LocalDate end, final String scheme, final LocalDateTime now) {
        this.jdbcTemplate.update("update m_fiscal_year set name = ?, end_date = ?, period_scheme = ?, updated_at = ? where id = ?", name,
                end, scheme, now, id);
    }

    public void setYearStatus(final Long id, final String status, final Long userId, final LocalDateTime now) {
        this.jdbcTemplate.update("update m_fiscal_year set status = ?, closed_by = ?, closed_at = ? where id = ?", status, userId, now, id);
    }

    public void deleteYear(final Long id) {
        this.jdbcTemplate.update("delete from m_fiscal_period where fiscal_year_id = ?", id);
        this.jdbcTemplate.update("delete from m_fiscal_year where id = ?", id);
    }

    private YearData mapYear(final ResultSet rs, final int n) throws SQLException {
        return new YearData(rs.getLong("id"), rs.getString("name"), rs.getObject("start_date", LocalDate.class),
                rs.getObject("end_date", LocalDate.class), rs.getString("period_scheme"), rs.getString("status"),
                rs.getString("created_username"), rs.getObject("created_at", LocalDateTime.class),
                rs.getObject("updated_at", LocalDateTime.class), rs.getString("closed_username"),
                rs.getObject("closed_at", LocalDateTime.class));
    }

    // ---- periods

    public void replacePeriods(final Long yearId, final List<PeriodSpec> periods) {
        this.jdbcTemplate.update("delete from m_fiscal_period where fiscal_year_id = ?", yearId);
        for (final PeriodSpec p : periods) {
            this.jdbcTemplate.update("insert into m_fiscal_period (fiscal_year_id, period_number, name, start_date, end_date, status) "
                    + "values (?, ?, ?, ?, ?, ?)", yearId, p.number(), p.name(), p.startDate(), p.endDate(), FiscalRules.OPEN);
        }
    }

    public List<PeriodData> periods(final Long yearId) {
        return this.jdbcTemplate.query("select p.*, u.username, (select count(*) from m_fiscal_closure c where c.fiscal_period_id = p.id) "
                + "as offices_closed from m_fiscal_period p left join m_appuser u on u.id = p.closed_by where p.fiscal_year_id = ? "
                + "order by p.period_number", this::mapPeriod, yearId);
    }

    public Optional<PeriodData> periodContaining(final LocalDate date) {
        return this.jdbcTemplate.query("select p.*, u.username, (select count(*) from m_fiscal_closure c where c.fiscal_period_id = p.id) "
                + "as offices_closed from m_fiscal_period p left join m_appuser u on u.id = p.closed_by where p.start_date <= ? "
                + "and p.end_date >= ?", this::mapPeriod, date, date).stream().findFirst();
    }

    public void setPeriodStatus(final Long periodId, final String status, final Long userId, final LocalDateTime now) {
        this.jdbcTemplate.update("update m_fiscal_period set status = ?, closed_by = ?, closed_at = ? where id = ?", status, userId, now,
                periodId);
    }

    public int closedPeriodCount(final Long yearId) {
        final Integer n = this.jdbcTemplate.queryForObject("select count(*) from m_fiscal_period where fiscal_year_id = ? and status = ?",
                Integer.class, yearId, FiscalRules.CLOSED);
        return n == null ? 0 : n;
    }

    private PeriodData mapPeriod(final ResultSet rs, final int n) throws SQLException {
        return new PeriodData(rs.getLong("id"), rs.getLong("fiscal_year_id"), rs.getInt("period_number"), rs.getString("name"),
                rs.getObject("start_date", LocalDate.class), rs.getObject("end_date", LocalDate.class), rs.getString("status"),
                rs.getString("username"), rs.getObject("closed_at", LocalDateTime.class), rs.getInt("offices_closed"));
    }

    // ---- offices and closures

    public List<OfficeRow> offices() {
        return this.jdbcTemplate.query("select id, name from m_office order by hierarchy",
                (rs, n) -> new OfficeRow(rs.getLong("id"), rs.getString("name")));
    }

    /** The last day an office's books are closed up to, by any closure. */
    public Optional<LocalDate> latestClosure(final Long officeId) {
        return Optional.ofNullable(this.jdbcTemplate.queryForObject("select max(closing_date) from acc_gl_closure where office_id = ?",
                LocalDate.class, officeId));
    }

    public void insertFiscalClosure(final Long yearId, final Long periodId, final Long officeId, final Long glClosureId) {
        this.jdbcTemplate.update(
                "insert into m_fiscal_closure (fiscal_year_id, fiscal_period_id, office_id, gl_closure_id) " + "values (?, ?, ?, ?)",
                yearId, periodId, officeId, glClosureId);
    }

    public List<FiscalClosureRow> periodClosures(final Long periodId) {
        return this.jdbcTemplate.query(
                "select c.id, c.office_id, o.name, c.gl_closure_id from m_fiscal_closure c "
                        + "join m_office o on o.id = c.office_id where c.fiscal_period_id = ? order by o.hierarchy",
                (rs, n) -> new FiscalClosureRow(rs.getLong("id"), rs.getLong("office_id"), rs.getString("name"),
                        rs.getLong("gl_closure_id")),
                periodId);
    }

    public void deleteFiscalClosure(final Long id) {
        this.jdbcTemplate.update("delete from m_fiscal_closure where id = ?", id);
    }

    public boolean hasFiscalClosures(final Long yearId) {
        final Integer n = this.jdbcTemplate.queryForObject("select count(*) from m_fiscal_closure where fiscal_year_id = ?", Integer.class,
                yearId);
        return n != null && n > 0;
    }

    // ---- year end

    /** Every office's net per income and expense account and currency for entries dated from start to end. */
    public List<NetRow> incomeAndExpenseNets(final LocalDate start, final LocalDate end) {
        return this.jdbcTemplate.query("select je.office_id, je.currency_code, je.account_id, a.classification_enum, "
                + "sum(case when je.type_enum = 1 then je.amount else -je.amount end) as net from acc_gl_journal_entry je "
                + "join acc_gl_account a on a.id = je.account_id where a.classification_enum in (?, ?) and a.off_balance_sheet = false "
                + "and je.entry_date >= ? and je.entry_date <= ? group by je.office_id, je.currency_code, je.account_id, "
                + "a.classification_enum order by je.office_id, je.currency_code, je.account_id",
                (rs, n) -> new NetRow(rs.getLong("office_id"), rs.getString("currency_code"), rs.getLong("account_id"),
                        rs.getInt("classification_enum"), rs.getBigDecimal("net")),
                FiscalRules.INCOME, FiscalRules.EXPENSE, start, end);
    }

    public void insertYearEntry(final Long yearId, final Long officeId, final String currencyCode, final String stage,
            final String transactionId, final Long retainedEarningsAccountId, final BigDecimal income, final BigDecimal expenses,
            final BigDecimal netProfit, final Long userId, final LocalDateTime now) {
        this.jdbcTemplate.update("insert into m_fiscal_year_entry (fiscal_year_id, office_id, currency_code, stage, transaction_id, "
                + "retained_earnings_account_id, income, expenses, net_profit, posted_by, posted_at) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                yearId, officeId, currencyCode, stage, transactionId, retainedEarningsAccountId, income, expenses, netProfit, userId, now);
    }

    public List<EntryData> yearEntries(final Long yearId) {
        return this.jdbcTemplate.query("select e.*, o.name as office_name, a.gl_code, u.username, coalesce(c.decimal_places, 2) as places "
                + "from m_fiscal_year_entry e join m_office o on o.id = e.office_id "
                + "join acc_gl_account a on a.id = e.retained_earnings_account_id "
                + "left join m_organisation_currency c on c.code = e.currency_code left join m_appuser u on u.id = e.posted_by "
                + "where e.fiscal_year_id = ? order by e.id", (rs, n) -> {
                    final int places = rs.getInt("places");
                    return new EntryData(rs.getLong("id"), rs.getLong("office_id"), rs.getString("office_name"),
                            rs.getString("currency_code"), rs.getString("stage"), rs.getString("transaction_id"),
                            rs.getLong("retained_earnings_account_id"), rs.getString("gl_code"), money(rs.getBigDecimal("income"), places),
                            money(rs.getBigDecimal("expenses"), places), money(rs.getBigDecimal("net_profit"), places),
                            rs.getString("username"), rs.getObject("posted_at", LocalDateTime.class));
                }, yearId);
    }

    public int decimalPlaces(final String currencyCode) {
        return this.jdbcTemplate.query("select decimal_places from m_organisation_currency where code = ?",
                (rs, n) -> rs.getInt("decimal_places"), currencyCode).stream().findFirst().orElse(2);
    }

    private static BigDecimal money(final BigDecimal amount, final int places) {
        return amount == null ? null : amount.setScale(places, RoundingMode.HALF_UP);
    }

    public boolean hasYearEntries(final Long yearId) {
        final Integer n = this.jdbcTemplate.queryForObject("select count(*) from m_fiscal_year_entry where fiscal_year_id = ?",
                Integer.class, yearId);
        return n != null && n > 0;
    }
}
