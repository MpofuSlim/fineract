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
package org.apache.fineract.accounting.fx;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.domain.JdbcSupport;
import org.apache.fineract.infrastructure.security.service.OfficeScope;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Component;

/**
 * Exchange rates, accounting rates, FX position accounts, conversions and revaluation runs, and the facts about savings
 * accounts and GL accounts they need.
 */
@Component
@RequiredArgsConstructor
public class FxStore {

    private final JdbcTemplate jdbcTemplate;

    static LocalDateTime now() {
        return LocalDateTime.now(ZoneOffset.UTC);
    }

    // ----- exchange rates: 1 unit of base = rate units of quote

    public record ExchangeRate(Long id, String baseCurrency, String quoteCurrency, LocalDateTime effectiveAt, BigDecimal buyRate,
            BigDecimal sellRate, BigDecimal midRate, String source, String createdBy, LocalDateTime createdAt) {
    }

    private static final String RATE_COLUMNS = "r.id, r.base_currency, r.quote_currency, r.effective_at, r.buy_rate, r.sell_rate, r.mid_rate, "
            + "r.source, u.username as created_by, r.created_at from m_exchange_rate r left join m_appuser u on u.id = r.created_by ";

    private static ExchangeRate rate(final ResultSet rs) throws SQLException {
        return new ExchangeRate(rs.getLong("id"), rs.getString("base_currency"), rs.getString("quote_currency"),
                rs.getObject("effective_at", LocalDateTime.class), rs.getBigDecimal("buy_rate"), rs.getBigDecimal("sell_rate"),
                rs.getBigDecimal("mid_rate"), rs.getString("source"), rs.getString("created_by"),
                rs.getObject("created_at", LocalDateTime.class));
    }

    public Long insertExchangeRate(final String base, final String quote, final LocalDateTime effectiveAt, final BigDecimal buy,
            final BigDecimal sell, final BigDecimal mid, final String source, final Long by) {
        return insert(
                "insert into m_exchange_rate (base_currency, quote_currency, effective_at, buy_rate, sell_rate, mid_rate, source, "
                        + "created_by, created_at) values (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                base, quote, effectiveAt, buy, sell, mid, source, by, now());
    }

    public List<ExchangeRate> exchangeRates(final String base, final String quote, final int limit) {
        final StringBuilder where = new StringBuilder("where 1 = 1");
        final List<Object> args = new ArrayList<>();
        if (base != null) {
            where.append(" and r.base_currency = ?");
            args.add(base);
        }
        if (quote != null) {
            where.append(" and r.quote_currency = ?");
            args.add(quote);
        }
        return this.jdbcTemplate.query(
                "select " + RATE_COLUMNS + where + " order by r.effective_at desc, r.id desc limit " + Math.max(1, Math.min(limit, 1000)),
                (rs, n) -> rate(rs), args.toArray());
    }

    /** The rate of a pair in force at a time: the latest that took effect by then. */
    public Optional<ExchangeRate> rateInForce(final String base, final String quote, final LocalDateTime at) {
        return this.jdbcTemplate
                .query("select " + RATE_COLUMNS + "where r.base_currency = ? and r.quote_currency = ? and r.effective_at <= ? "
                        + "order by r.effective_at desc, r.id desc limit 1", (rs, n) -> rate(rs), base, quote, at)
                .stream().findFirst();
    }

    /** The rates in force now, one per pair. */
    public List<ExchangeRate> currentRates(final LocalDateTime at) {
        return this.jdbcTemplate.query("select " + RATE_COLUMNS + "where r.id in (select max(x.id) from m_exchange_rate x where "
                + "x.effective_at = (select max(y.effective_at) from m_exchange_rate y where y.base_currency = x.base_currency and "
                + "y.quote_currency = x.quote_currency and y.effective_at <= ?) group by x.base_currency, x.quote_currency) "
                + "order by r.base_currency, r.quote_currency", (rs, n) -> rate(rs), at);
    }

    public Optional<LocalDateTime> latestEffectiveAt(final String base, final String quote) {
        return Optional.ofNullable(this.jdbcTemplate.queryForObject(
                "select max(effective_at) from m_exchange_rate where base_currency = ? " + "and quote_currency = ?", LocalDateTime.class,
                base, quote));
    }

    public boolean pairExists(final String base, final String quote) {
        return !this.jdbcTemplate.queryForList("select id from m_exchange_rate where base_currency = ? and quote_currency = ? limit 1",
                Long.class, base, quote).isEmpty();
    }

    // ----- accounting rates: 1 unit of the currency = rate units of the base currency, from a date

    public record AccountingRate(Long id, String currencyCode, LocalDate rateDate, BigDecimal rate, String createdBy,
            LocalDateTime createdAt) {
    }

    public Long insertAccountingRate(final String currency, final LocalDate date, final BigDecimal rate, final Long by) {
        return insert("insert into m_accounting_rate (currency_code, rate_date, rate, created_by, created_at) values (?, ?, ?, ?, ?)",
                currency, date, rate, by, now());
    }

    public List<AccountingRate> accountingRates(final String currency, final int limit) {
        return this.jdbcTemplate.query(
                "select a.id, a.currency_code, a.rate_date, a.rate, u.username as created_by, a.created_at from "
                        + "m_accounting_rate a left join m_appuser u on u.id = a.created_by"
                        + (currency == null ? "" : " where a.currency_code = ?") + " order by a.currency_code, a.rate_date desc limit "
                        + Math.max(1, Math.min(limit, 2000)),
                (rs, n) -> new AccountingRate(rs.getLong("id"), rs.getString("currency_code"), JdbcSupport.getLocalDate(rs, "rate_date"),
                        rs.getBigDecimal("rate"), rs.getString("created_by"), rs.getObject("created_at", LocalDateTime.class)),
                currency == null ? new Object[0] : new Object[] { currency });
    }

    /** The accounting rate in force on a date, or empty when the currency has none yet. */
    public Optional<BigDecimal> accountingRate(final String currency, final LocalDate date) {
        return this.jdbcTemplate.queryForList(
                "select rate from m_accounting_rate where currency_code = ? and rate_date <= ? order by " + "rate_date desc limit 1",
                BigDecimal.class, currency, date).stream().findFirst();
    }

    public Optional<LocalDate> latestAccountingRateDate(final String currency) {
        return Optional.ofNullable(this.jdbcTemplate.queryForObject("select max(rate_date) from m_accounting_rate where currency_code = ?",
                LocalDate.class, currency));
    }

    public Optional<LocalDate> firstAccountingRateDate(final String currency) {
        return Optional.ofNullable(this.jdbcTemplate.queryForObject("select min(rate_date) from m_accounting_rate where currency_code = ?",
                LocalDate.class, currency));
    }

    public boolean anyAccountingRate() {
        return !this.jdbcTemplate.queryForList("select id from m_accounting_rate limit 1", Long.class).isEmpty();
    }

    /** The latest accounting closure of any office. */
    public Optional<LocalDate> latestClosure() {
        return Optional.ofNullable(
                this.jdbcTemplate.queryForObject("select max(closing_date) from acc_gl_closure where is_deleted = false", LocalDate.class));
    }

    // ----- currencies and GL accounts

    public Optional<Integer> currencyDecimals(final String code) {
        return this.jdbcTemplate.queryForList("select decimal_places from m_organisation_currency where code = ?", Integer.class, code)
                .stream().findFirst();
    }

    public record GlFacts(Long id, String name, String glCode, int classification, int usage, boolean disabled, boolean offBalanceSheet,
            String currencyCode) {
    }

    public Optional<GlFacts> gl(final Long id) {
        return this.jdbcTemplate.query(
                "select id, name, gl_code, classification_enum, account_usage, disabled, off_balance_sheet, "
                        + "currency_code from acc_gl_account where id = ?",
                (rs, n) -> new GlFacts(rs.getLong("id"), rs.getString("name"), rs.getString("gl_code"), rs.getInt("classification_enum"),
                        rs.getInt("account_usage"), rs.getBoolean("disabled"), rs.getBoolean("off_balance_sheet"),
                        rs.getString("currency_code")),
                id).stream().findFirst();
    }

    public List<GlFacts> glsWithCurrency() {
        return this.jdbcTemplate.query(
                "select id, name, gl_code, classification_enum, account_usage, disabled, off_balance_sheet, "
                        + "currency_code from acc_gl_account where currency_code is not null order by gl_code",
                (rs, n) -> new GlFacts(rs.getLong("id"), rs.getString("name"), rs.getString("gl_code"), rs.getInt("classification_enum"),
                        rs.getInt("account_usage"), rs.getBoolean("disabled"), rs.getBoolean("off_balance_sheet"),
                        rs.getString("currency_code")));
    }

    /**
     * The currencies, other than the one given, that a GL account has entries in or is mapped to products in. A
     * revaluation's base-currency adjustments don't count: an account bound to a currency still takes them.
     */
    public List<String> otherCurrenciesOf(final Long glId, final String currency) {
        return this.jdbcTemplate.queryForList(
                "select distinct c from (select currency_code as c from acc_gl_journal_entry where account_id = ? "
                        + "and (transaction_id is null or transaction_id not like 'REVAL%') union select p.currency_code from acc_product_mapping m join m_savings_product p on m.product_type = 2 and "
                        + "p.id = m.product_id where m.gl_account_id = ? union select p.currency_code from acc_product_mapping m join "
                        + "m_product_loan p on m.product_type = 1 and p.id = m.product_id where m.gl_account_id = ?) x where c <> ? order by c",
                String.class, glId, glId, glId, currency);
    }

    public void setGlCurrency(final Long glId, final String currency) {
        this.jdbcTemplate.update("update acc_gl_account set currency_code = ? where id = ?", currency, glId);
    }

    // ----- FX position accounts

    public record PositionAccount(String currencyCode, Long glAccountId, String glName, String glCode, String updatedBy,
            LocalDateTime updatedAt) {
    }

    public List<PositionAccount> positionAccounts() {
        return this.jdbcTemplate.query(
                "select p.currency_code, p.gl_account_id, g.name, g.gl_code, u.username as updated_by, p.updated_at "
                        + "from m_fx_position_account p join acc_gl_account g on g.id = p.gl_account_id left join m_appuser u on "
                        + "u.id = p.updated_by order by p.currency_code",
                (rs, n) -> new PositionAccount(rs.getString("currency_code"), rs.getLong("gl_account_id"), rs.getString("name"),
                        rs.getString("gl_code"), rs.getString("updated_by"), rs.getObject("updated_at", LocalDateTime.class)));
    }

    public Optional<Long> positionGl(final String currency) {
        return this.jdbcTemplate
                .queryForList("select gl_account_id from m_fx_position_account where currency_code = ?", Long.class, currency).stream()
                .findFirst();
    }

    public void setPositionGl(final String currency, final Long glId, final Long by) {
        if (this.jdbcTemplate.update(
                "update m_fx_position_account set gl_account_id = ?, updated_by = ?, updated_at = ? where currency_code = ?", glId, by,
                now(), currency) == 0) {
            this.jdbcTemplate.update(
                    "insert into m_fx_position_account (currency_code, gl_account_id, updated_by, updated_at) values " + "(?, ?, ?, ?)",
                    currency, glId, by, now());
        }
    }

    /** The currencies an account is the FX position account of. */
    public List<String> positionCurrenciesOf(final Long glId) {
        return this.jdbcTemplate.queryForList(
                "select currency_code from m_fx_position_account where gl_account_id = ? order by currency_code", String.class, glId);
    }

    public void deletePositionGl(final String currency) {
        this.jdbcTemplate.update("delete from m_fx_position_account where currency_code = ?", currency);
    }

    // ----- savings accounts

    /**
     * A savings account, with the GL account a savings-to-savings transfer passes through: the organisation's liability
     * transfer financial activity account.
     */
    public record SavingsFacts(Long id, String accountNo, Long officeId, String currencyCode, Long productId, int accountingType,
            Long suspenseGlId) {
    }

    public Optional<SavingsFacts> savings(final Long savingsId) {
        return this.jdbcTemplate.query("select s.id, s.account_no, coalesce(c.office_id, g.office_id) as office_id, s.currency_code, "
                + "s.product_id, p.accounting_type, (select a.gl_account_id from acc_gl_financial_activity_account a where "
                + "a.financial_activity_type = 200) as suspense_gl from m_savings_account s join m_savings_product p on p.id = s.product_id left join m_client c on "
                + "c.id = s.client_id left join m_group g on g.id = s.group_id where s.id = ?",
                (rs, n) -> new SavingsFacts(rs.getLong("id"), rs.getString("account_no"), JdbcSupport.getLong(rs, "office_id"),
                        rs.getString("currency_code"), rs.getLong("product_id"), rs.getInt("accounting_type"),
                        JdbcSupport.getLong(rs, "suspense_gl")),
                savingsId).stream().findFirst();
    }

    // ----- conversions

    public record Conversion(Long id, Long fromSavingsId, Long toSavingsId, String fromCurrency, String toCurrency, BigDecimal fromAmount,
            BigDecimal toAmount, String side, BigDecimal rate, BigDecimal midRate, BigDecimal midToAmount, BigDecimal spread,
            BigDecimal spreadBase, String baseCurrency, Long exchangeRateId, Long withdrawalTransactionId, Long depositTransactionId,
            String transactionId, LocalDate transactionDate, String note, String createdBy, LocalDateTime createdAt, Long rateOverrideId) {
    }

    public record NewConversion(Long fromSavingsId, Long toSavingsId, String fromCurrency, String toCurrency, BigDecimal fromAmount,
            BigDecimal toAmount, String side, BigDecimal rate, BigDecimal midRate, BigDecimal midToAmount, BigDecimal spread,
            BigDecimal spreadBase, String baseCurrency, Long exchangeRateId, Long withdrawalTransactionId, Long depositTransactionId,
            LocalDate transactionDate, String note, Long createdBy, Long rateOverrideId) {
    }

    public Long insertConversion(final NewConversion c) {
        return insert(
                "insert into m_fx_conversion (from_savings_id, to_savings_id, from_currency, to_currency, from_amount, to_amount, side, "
                        + "rate, mid_rate, mid_to_amount, spread, spread_base, base_currency, exchange_rate_id, withdrawal_txn_id, deposit_txn_id, "
                        + "transaction_date, note, created_by, created_at, rate_override_id) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                c.fromSavingsId(), c.toSavingsId(), c.fromCurrency(), c.toCurrency(), c.fromAmount(), c.toAmount(), c.side(), c.rate(),
                c.midRate(), c.midToAmount(), c.spread(), c.spreadBase(), c.baseCurrency(), c.exchangeRateId(), c.withdrawalTransactionId(),
                c.depositTransactionId(), c.transactionDate(), c.note(), c.createdBy(), now(), c.rateOverrideId());
    }

    public void setConversionTransaction(final Long id, final String transactionId) {
        this.jdbcTemplate.update("update m_fx_conversion set transaction_id = ? where id = ?", transactionId, id);
    }

    private static final String CONVERSION_COLUMNS = "x.id, x.from_savings_id, x.to_savings_id, x.from_currency, x.to_currency, "
            + "x.from_amount, x.to_amount, x.side, x.rate, x.mid_rate, x.mid_to_amount, x.spread, x.spread_base, x.base_currency, "
            + "x.exchange_rate_id, x.withdrawal_txn_id, x.deposit_txn_id, x.transaction_id, x.transaction_date, x.note, "
            + "u.username as created_by, x.created_at, x.rate_override_id from m_fx_conversion x left join m_appuser u on u.id = x.created_by ";

    private static Conversion conversion(final ResultSet rs) throws SQLException {
        return new Conversion(rs.getLong("id"), rs.getLong("from_savings_id"), rs.getLong("to_savings_id"), rs.getString("from_currency"),
                rs.getString("to_currency"), rs.getBigDecimal("from_amount"), rs.getBigDecimal("to_amount"), rs.getString("side"),
                rs.getBigDecimal("rate"), rs.getBigDecimal("mid_rate"), rs.getBigDecimal("mid_to_amount"), rs.getBigDecimal("spread"),
                rs.getBigDecimal("spread_base"), rs.getString("base_currency"), JdbcSupport.getLong(rs, "exchange_rate_id"),
                JdbcSupport.getLong(rs, "withdrawal_txn_id"), JdbcSupport.getLong(rs, "deposit_txn_id"), rs.getString("transaction_id"),
                JdbcSupport.getLocalDate(rs, "transaction_date"), rs.getString("note"), rs.getString("created_by"),
                rs.getObject("created_at", LocalDateTime.class), JdbcSupport.getLong(rs, "rate_override_id"));
    }

    public Optional<Conversion> conversion(final Long id) {
        return this.jdbcTemplate.query("select " + CONVERSION_COLUMNS + "where x.id = ?", (rs, n) -> conversion(rs), id).stream()
                .findFirst();
    }

    /** The office of the savings account {@code savingsIdColumn} names: its client's, else its group's. */
    private static String savingsOffice(final String savingsIdColumn) {
        return "(select coalesce(sc.office_id, sg.office_id) from m_savings_account ss left join m_client sc on sc.id = ss.client_id "
                + "left join m_group sg on sg.id = ss.group_id where ss.id = " + savingsIdColumn + ")";
    }

    /**
     * The offices of a conversion's two accounts, for {@link OfficeScope#sees(Long)}: a user sees a conversion when
     * either account is in their office tree.
     */
    public List<Long> conversionOffices(final Conversion conversion) {
        return this.jdbcTemplate.queryForList("select " + savingsOffice("?") + " union select " + savingsOffice("?"), Long.class,
                conversion.fromSavingsId(), conversion.toSavingsId());
    }

    /**
     * Conversions with either account in the offices {@code officePattern} matches (see {@link OfficeScope}), newest
     * first.
     */
    public List<Conversion> conversions(final Long savingsId, final LocalDate from, final LocalDate to, final int limit,
            final String officePattern) {
        final StringBuilder where = new StringBuilder("where (1 = 1").append(OfficeScope.within(savingsOffice("x.from_savings_id")))
                .append(" or 1 = 1").append(OfficeScope.within(savingsOffice("x.to_savings_id"))).append(")");
        final List<Object> args = new ArrayList<>();
        args.add(officePattern);
        args.add(officePattern);
        if (savingsId != null) {
            where.append(" and (x.from_savings_id = ? or x.to_savings_id = ?)");
            args.add(savingsId);
            args.add(savingsId);
        }
        if (from != null) {
            where.append(" and x.transaction_date >= ?");
            args.add(from);
        }
        if (to != null) {
            where.append(" and x.transaction_date <= ?");
            args.add(to);
        }
        return this.jdbcTemplate.query(
                "select " + CONVERSION_COLUMNS + where + " order by x.id desc limit " + Math.max(1, Math.min(limit, 1000)),
                (rs, n) -> conversion(rs), args.toArray());
    }

    /** Spread earned per pair and side over a period, with its base-currency equivalent. */
    public record SpreadSummary(String fromCurrency, String toCurrency, String side, long conversions, BigDecimal fromAmount,
            BigDecimal toAmount, BigDecimal spread, BigDecimal spreadBase) {
    }

    public List<SpreadSummary> spreadSummary(final LocalDate from, final LocalDate to) {
        return this.jdbcTemplate.query(
                "select from_currency, to_currency, side, count(*) as n, sum(from_amount) as fa, sum(to_amount) as ta, "
                        + "sum(spread) as s, sum(spread_base) as sb from m_fx_conversion where transaction_date >= ? and transaction_date <= ? "
                        + "group by from_currency, to_currency, side order by from_currency, to_currency, side",
                (rs, n) -> new SpreadSummary(rs.getString("from_currency"), rs.getString("to_currency"), rs.getString("side"),
                        rs.getLong("n"), rs.getBigDecimal("fa"), rs.getBigDecimal("ta"), rs.getBigDecimal("s"), rs.getBigDecimal("sb")),
                from, to);
    }

    // ----- revaluations

    public record RevaluationRun(Long id, LocalDate asOfDate, String baseCurrency, Long gainGlAccountId, Long lossGlAccountId,
            String transactionId, int lineCount, BigDecimal totalGain, BigDecimal totalLoss, String note, String createdBy,
            LocalDateTime createdAt, LocalDateTime reversedAt, String reversedBy) {
    }

    public record RevaluationLine(Long officeId, String officeName, Long glAccountId, String glCode, String glName, String currencyCode,
            BigDecimal foreignBalance, BigDecimal closingRate, BigDecimal historicalBase, BigDecimal priorAdjustments,
            BigDecimal targetBase, BigDecimal difference) {
    }

    public Long insertRun(final LocalDate asOf, final String base, final Long gainGl, final Long lossGl, final int lines,
            final BigDecimal gain, final BigDecimal loss, final String note, final Long by) {
        return insert(
                "insert into m_revaluation_run (as_of_date, base_currency, gain_gl_account_id, loss_gl_account_id, line_count, "
                        + "total_gain, total_loss, note, created_by, created_at) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                asOf, base, gainGl, lossGl, lines, gain, loss, note, by, now());
    }

    public void setRunTransaction(final Long runId, final String transactionId) {
        this.jdbcTemplate.update("update m_revaluation_run set transaction_id = ? where id = ?", transactionId, runId);
    }

    public void insertLine(final Long runId, final RevaluationLine line) {
        this.jdbcTemplate.update("insert into m_revaluation_line (run_id, office_id, gl_account_id, currency_code, foreign_balance, "
                + "closing_rate, historical_base, prior_adjustments, target_base, difference) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", runId,
                line.officeId(), line.glAccountId(), line.currencyCode(), line.foreignBalance(), line.closingRate(), line.historicalBase(),
                line.priorAdjustments(), line.targetBase(), line.difference());
    }

    private static final String RUN_COLUMNS = "r.id, r.as_of_date, r.base_currency, r.gain_gl_account_id, r.loss_gl_account_id, "
            + "r.transaction_id, r.line_count, r.total_gain, r.total_loss, r.note, u.username as created_by, r.created_at, r.reversed_at, "
            + "v.username as reversed_by from m_revaluation_run r left join m_appuser u on u.id = r.created_by left join m_appuser v on "
            + "v.id = r.reversed_by ";

    private static RevaluationRun run(final ResultSet rs) throws SQLException {
        return new RevaluationRun(rs.getLong("id"), JdbcSupport.getLocalDate(rs, "as_of_date"), rs.getString("base_currency"),
                rs.getLong("gain_gl_account_id"), rs.getLong("loss_gl_account_id"), rs.getString("transaction_id"), rs.getInt("line_count"),
                rs.getBigDecimal("total_gain"), rs.getBigDecimal("total_loss"), rs.getString("note"), rs.getString("created_by"),
                rs.getObject("created_at", LocalDateTime.class), rs.getObject("reversed_at", LocalDateTime.class),
                rs.getString("reversed_by"));
    }

    public List<RevaluationRun> runs(final int limit) {
        return this.jdbcTemplate.query(
                "select " + RUN_COLUMNS + "order by r.as_of_date desc, r.id desc limit " + Math.max(1, Math.min(limit, 500)),
                (rs, n) -> run(rs));
    }

    public Optional<RevaluationRun> run(final Long id) {
        return this.jdbcTemplate.query("select " + RUN_COLUMNS + "where r.id = ?", (rs, n) -> run(rs), id).stream().findFirst();
    }

    public Optional<RevaluationRun> latestLiveRun() {
        return this.jdbcTemplate
                .query("select " + RUN_COLUMNS + "where r.reversed_at is null order by r.as_of_date desc, r.id desc limit 1",
                        (rs, n) -> run(rs))
                .stream().findFirst();
    }

    public List<RevaluationLine> lines(final Long runId) {
        return this.jdbcTemplate.query("select l.office_id, o.name as office_name, l.gl_account_id, g.gl_code, g.name as gl_name, "
                + "l.currency_code, l.foreign_balance, l.closing_rate, l.historical_base, l.prior_adjustments, l.target_base, l.difference "
                + "from m_revaluation_line l join m_office o on o.id = l.office_id join acc_gl_account g on g.id = l.gl_account_id "
                + "where l.run_id = ? order by l.office_id, g.gl_code, l.currency_code",
                (rs, n) -> new RevaluationLine(rs.getLong("office_id"), rs.getString("office_name"), rs.getLong("gl_account_id"),
                        rs.getString("gl_code"), rs.getString("gl_name"), rs.getString("currency_code"),
                        rs.getBigDecimal("foreign_balance"), rs.getBigDecimal("closing_rate"), rs.getBigDecimal("historical_base"),
                        rs.getBigDecimal("prior_adjustments"), rs.getBigDecimal("target_base"), rs.getBigDecimal("difference")),
                runId);
    }

    public void markRunReversed(final Long runId, final Long by) {
        this.jdbcTemplate.update("update m_revaluation_run set reversed_at = ?, reversed_by = ? where id = ?", now(), by, runId);
    }

    /** What earlier live runs have already adjusted, per office, GL account and currency. */
    public BigDecimal priorAdjustments(final Long officeId, final Long glId, final String currency) {
        final BigDecimal sum = this.jdbcTemplate.queryForObject(
                "select sum(l.difference) from m_revaluation_line l join m_revaluation_run r on "
                        + "r.id = l.run_id where r.reversed_at is null and l.office_id = ? and l.gl_account_id = ? and l.currency_code = ?",
                BigDecimal.class, officeId, glId, currency);
        return sum == null ? BigDecimal.ZERO : sum;
    }

    /** What every live run has adjusted, per office, GL account and currency. */
    public java.util.Map<Translation.Key, BigDecimal> priorAdjustments() {
        final java.util.Map<Translation.Key, BigDecimal> adjusted = new java.util.HashMap<>();
        this.jdbcTemplate.query(
                "select l.office_id, l.gl_account_id, l.currency_code, sum(l.difference) as d from m_revaluation_line l join "
                        + "m_revaluation_run r on r.id = l.run_id where r.reversed_at is null group by l.office_id, l.gl_account_id, l.currency_code",
                rs -> {
                    adjusted.put(new Translation.Key(rs.getLong("office_id"), rs.getLong("gl_account_id"), rs.getString("currency_code")),
                            rs.getBigDecimal("d"));
                });
        return adjusted;
    }

    public java.util.Map<Long, String> officeNames() {
        final java.util.Map<Long, String> names = new java.util.HashMap<>();
        this.jdbcTemplate.query("select id, name from m_office", rs -> {
            names.put(rs.getLong("id"), rs.getString("name"));
        });
        return names;
    }

    /**
     * The net (debits minus credits) of an office's GL account in a currency, per entry date, up to a date: what the
     * historical base equivalent is built from.
     */
    public record DailyNet(Long officeId, Long glAccountId, String currencyCode, LocalDate entryDate, BigDecimal net) {
    }

    public List<DailyNet> dailyNets(final String excludedCurrency, final LocalDate asOf, final List<Integer> classifications,
            final String onlyCurrency, final Long officeId) {
        final StringBuilder where = new StringBuilder("where je.entry_date <= ? and je.currency_code <> ? and g.off_balance_sheet = false");
        final List<Object> args = new ArrayList<>(List.of(asOf, excludedCurrency));
        if (classifications != null && !classifications.isEmpty()) {
            where.append(" and g.classification_enum in (").append(String.join(",", classifications.stream().map(String::valueOf).toList()))
                    .append(")");
        }
        if (onlyCurrency != null) {
            where.append(" and je.currency_code = ?");
            args.add(onlyCurrency);
        }
        if (officeId != null) {
            where.append(" and je.office_id = ?");
            args.add(officeId);
        }
        return this.jdbcTemplate.query(
                "select je.office_id, je.account_id, je.currency_code, je.entry_date, sum(case when je.type_enum = 2 "
                        + "then je.amount else -je.amount end) as net from acc_gl_journal_entry je join acc_gl_account g on g.id = je.account_id "
                        + where
                        + " group by je.office_id, je.account_id, je.currency_code, je.entry_date order by je.office_id, je.account_id, "
                        + "je.currency_code, je.entry_date",
                (rs, n) -> new DailyNet(rs.getLong("office_id"), rs.getLong("account_id"), rs.getString("currency_code"),
                        JdbcSupport.getLocalDate(rs, "entry_date"), rs.getBigDecimal("net")),
                args.toArray());
    }

    /** Every accounting rate of a currency, oldest first: to look up the one in force on each day in memory. */
    public List<AccountingRate> accountingRateHistory(final String currency) {
        return this.jdbcTemplate.query(
                "select id, currency_code, rate_date, rate, null as created_by, created_at from m_accounting_rate where "
                        + "currency_code = ? order by rate_date",
                (rs, n) -> new AccountingRate(rs.getLong("id"), rs.getString("currency_code"), JdbcSupport.getLocalDate(rs, "rate_date"),
                        rs.getBigDecimal("rate"), null, rs.getObject("created_at", LocalDateTime.class)),
                currency);
    }

    /** Per office, GL account and currency: debits and credits up to a date, every classification. */
    public record Balance(Long officeId, Long glAccountId, String glCode, String glName, int classification, String currencyCode,
            BigDecimal debits, BigDecimal credits) {
    }

    public List<Balance> balances(final LocalDate asOf, final Long officeId) {
        final List<Object> args = new ArrayList<>(List.of(asOf));
        final String officeFilter = officeId == null ? "" : " and je.office_id = ?";
        if (officeId != null) {
            args.add(officeId);
        }
        return this.jdbcTemplate.query("select je.office_id, je.account_id, g.gl_code, g.name, g.classification_enum, je.currency_code, "
                + "sum(case when je.type_enum = 2 then je.amount else 0 end) as debits, sum(case when je.type_enum = 1 then je.amount else 0 "
                + "end) as credits from acc_gl_journal_entry je join acc_gl_account g on g.id = je.account_id where je.entry_date <= ? and "
                + "g.off_balance_sheet = false" + officeFilter + " group by je.office_id, je.account_id, g.gl_code, g.name, "
                + "g.classification_enum, je.currency_code order by g.gl_code, je.office_id, je.currency_code",
                (rs, n) -> new Balance(rs.getLong("office_id"), rs.getLong("account_id"), rs.getString("gl_code"), rs.getString("name"),
                        rs.getInt("classification_enum"), rs.getString("currency_code"), rs.getBigDecimal("debits"),
                        rs.getBigDecimal("credits")),
                args.toArray());
    }

    /** Whether an office has a closure covering a date. */
    public boolean closed(final Long officeId, final LocalDate date) {
        return !this.jdbcTemplate
                .queryForList("select id from acc_gl_closure where office_id = ? and is_deleted = false and closing_date >= ? " + "limit 1",
                        Long.class, officeId, date)
                .isEmpty();
    }

    private Long insert(final String sql, final Object... args) {
        final KeyHolder keys = new GeneratedKeyHolder();
        this.jdbcTemplate.update(connection -> {
            final PreparedStatement statement = connection.prepareStatement(sql, new String[] { "id" });
            for (int i = 0; i < args.length; i++) {
                statement.setObject(i + 1, args[i]);
            }
            return statement;
        }, keys);
        final Number key = keys.getKey();
        return key == null ? null : key.longValue();
    }
}
