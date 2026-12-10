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
package org.apache.fineract.accounting.securities.service;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.domain.JdbcSupport;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Component;

/** Treasury bills and bonds (row 168): the securities, the books they are held in, trades, positions and postings. */
@Component
@RequiredArgsConstructor
public class SecurityStore {

    private final JdbcTemplate jdbcTemplate;

    public int decimalPlaces(final String currencyCode) {
        return this.jdbcTemplate.query("select decimal_places from m_organisation_currency where code = ?",
                (rs, n) -> rs.getInt("decimal_places"), currencyCode).stream().findFirst().orElse(2);
    }

    public boolean currencyExists(final String currencyCode) {
        return !this.jdbcTemplate.queryForList("select code from m_organisation_currency where code = ?", String.class, currencyCode)
                .isEmpty();
    }

    public boolean officeExists(final Long officeId) {
        return !this.jdbcTemplate.queryForList("select id from m_office where id = ?", Long.class, officeId).isEmpty();
    }

    // ---- securities

    public record SecurityData(Long id, String code, String name, String securityType, String issuer, String currencyCode,
            LocalDate issueDate, LocalDate maturityDate, BigDecimal couponRate, Integer couponFrequency, String dayCount, boolean active,
            String createdBy, LocalDateTime createdAt) {

        public boolean bond() {
            return SecurityRules.BOND.equals(this.securityType);
        }
    }

    public boolean codeTaken(final String code, final Long exceptId) {
        return !this.jdbcTemplate.queryForList("select id from m_security where lower(code) = lower(?) and id <> ?", Long.class, code,
                exceptId == null ? -1L : exceptId).isEmpty();
    }

    public Long insertSecurity(final SecurityData s, final Long by, final LocalDateTime at) {
        return insert(
                "insert into m_security (code, name, security_type, issuer, currency_code, issue_date, maturity_date, coupon_rate, "
                        + "coupon_frequency, day_count, is_active, created_by, created_at) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                s.code(), s.name(), s.securityType(), s.issuer(), s.currencyCode(), s.issueDate(), s.maturityDate(), s.couponRate(),
                s.couponFrequency(), s.dayCount(), s.active(), by, at);
    }

    public void updateSecurity(final Long id, final String name, final String issuer, final boolean active, final LocalDateTime at) {
        this.jdbcTemplate.update("update m_security set name = ?, issuer = ?, is_active = ?, updated_at = ? where id = ?", name, issuer,
                active, at, id);
    }

    private static final String SECURITY_SELECT = "select s.*, u.username from m_security s left join m_appuser u on u.id = s.created_by ";

    private static SecurityData security(final ResultSet rs) throws SQLException {
        return new SecurityData(rs.getLong("id"), rs.getString("code"), rs.getString("name"), rs.getString("security_type"),
                rs.getString("issuer"), rs.getString("currency_code"), JdbcSupport.getLocalDate(rs, "issue_date"),
                JdbcSupport.getLocalDate(rs, "maturity_date"), rs.getBigDecimal("coupon_rate"),
                JdbcSupport.getInteger(rs, "coupon_frequency"), rs.getString("day_count"), rs.getBoolean("is_active"),
                rs.getString("username"), rs.getObject("created_at", LocalDateTime.class));
    }

    public Optional<SecurityData> security(final Long id) {
        return this.jdbcTemplate.query(SECURITY_SELECT + "where s.id = ?", (rs, n) -> security(rs), id).stream().findFirst();
    }

    public List<SecurityData> securities(final String type, final String currency, final Boolean active) {
        final StringBuilder where = new StringBuilder("where 1 = 1");
        final List<Object> args = new ArrayList<>();
        if (type != null) {
            where.append(" and s.security_type = ?");
            args.add(type);
        }
        if (currency != null) {
            where.append(" and s.currency_code = ?");
            args.add(currency);
        }
        if (active != null) {
            where.append(" and s.is_active = ?");
            args.add(active);
        }
        return this.jdbcTemplate.query(SECURITY_SELECT + where + " order by s.maturity_date, s.code", (rs, n) -> security(rs),
                args.toArray());
    }

    // ---- books

    public record BookData(Long id, String name, Long officeId, String officeName, String currencyCode, Long investmentAccountId,
            Long interestReceivableAccountId, Long interestIncomeAccountId, Long gainAccountId, Long lossAccountId,
            Long settlementAccountId, String createdBy, LocalDateTime createdAt) {
    }

    public boolean bookNameTaken(final String name, final Long exceptId) {
        return !this.jdbcTemplate.queryForList("select id from m_security_book where lower(name) = lower(?) and id <> ?", Long.class, name,
                exceptId == null ? -1L : exceptId).isEmpty();
    }

    public Long insertBook(final BookData b, final Long by, final LocalDateTime at) {
        return insert(
                "insert into m_security_book (name, office_id, currency_code, investment_account_id, interest_receivable_account_id, "
                        + "interest_income_account_id, gain_account_id, loss_account_id, settlement_account_id, created_by, created_at) "
                        + "values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                b.name(), b.officeId(), b.currencyCode(), b.investmentAccountId(), b.interestReceivableAccountId(),
                b.interestIncomeAccountId(), b.gainAccountId(), b.lossAccountId(), b.settlementAccountId(), by, at);
    }

    public void updateBook(final BookData b, final LocalDateTime at) {
        this.jdbcTemplate.update("update m_security_book set name = ?, investment_account_id = ?, interest_receivable_account_id = ?, "
                + "interest_income_account_id = ?, gain_account_id = ?, loss_account_id = ?, settlement_account_id = ?, updated_at = ? "
                + "where id = ?", b.name(), b.investmentAccountId(), b.interestReceivableAccountId(), b.interestIncomeAccountId(),
                b.gainAccountId(), b.lossAccountId(), b.settlementAccountId(), at, b.id());
    }

    /** Whether the book has anything its accounts carry: a position held, or a trade not yet closed. */
    public boolean bookInUse(final Long bookId) {
        return !this.jdbcTemplate.queryForList(
                "select id from m_security_position where book_id = ? and (status = ? or carrying_amount <> 0 "
                        + "or accrued_interest <> 0) union all select id from m_security_trade where book_id = ? and status in (?, ?)",
                Long.class, bookId, SecurityRules.OPEN, bookId, SecurityRules.CAPTURED, SecurityRules.VERIFIED).isEmpty();
    }

    private static final String BOOK_SELECT = "select b.*, o.name as office_name, u.username from m_security_book b "
            + "join m_office o on o.id = b.office_id left join m_appuser u on u.id = b.created_by ";

    private static BookData book(final ResultSet rs) throws SQLException {
        return new BookData(rs.getLong("id"), rs.getString("name"), rs.getLong("office_id"), rs.getString("office_name"),
                rs.getString("currency_code"), rs.getLong("investment_account_id"), rs.getLong("interest_receivable_account_id"),
                rs.getLong("interest_income_account_id"), rs.getLong("gain_account_id"), rs.getLong("loss_account_id"),
                rs.getLong("settlement_account_id"), rs.getString("username"), rs.getObject("created_at", LocalDateTime.class));
    }

    public Optional<BookData> book(final Long id, final String officePattern) {
        return this.jdbcTemplate.query(BOOK_SELECT + "where b.id = ? and o.hierarchy like ?", (rs, n) -> book(rs), id, officePattern)
                .stream().findFirst();
    }

    public List<BookData> books(final String officePattern) {
        return this.jdbcTemplate.query(BOOK_SELECT + "where o.hierarchy like ? order by b.name", (rs, n) -> book(rs), officePattern);
    }

    // ---- trades

    public record TradeData(Long id, String reference, Long bookId, String bookName, Long officeId, Long securityId, String securityCode,
            String securityName, String currencyCode, Long counterpartyId, String counterpartyName, String side, BigDecimal nominal,
            BigDecimal price, BigDecimal consideration, BigDecimal accruedInterest, BigDecimal settlementAmount, LocalDate tradeDate,
            LocalDate settlementDate, Long settlementAccountId, String status, BigDecimal carryingReleased, BigDecimal gainLoss,
            String note, Long capturedById, String capturedBy, LocalDateTime capturedAt, String verifiedBy, LocalDateTime verifiedAt,
            String settledBy, LocalDateTime settledAt, String cancelReason, String cancelledBy, LocalDateTime cancelledAt) {
    }

    public record NewTrade(Long bookId, Long securityId, Long counterpartyId, String side, BigDecimal nominal, BigDecimal price,
            BigDecimal consideration, BigDecimal accruedInterest, BigDecimal settlementAmount, LocalDate tradeDate,
            LocalDate settlementDate, Long settlementAccountId, String note, Long capturedBy, LocalDateTime capturedAt) {
    }

    public record TradeFilter(String status, Long bookId, Long securityId, String side) {
    }

    public static String reference(final long id) {
        return String.format("SEC%06d", id);
    }

    public Long insertTrade(final NewTrade t) {
        return insert("insert into m_security_trade (book_id, security_id, counterparty_id, side, nominal, price, consideration, "
                + "accrued_interest, settlement_amount, trade_date, settlement_date, settlement_account_id, status, note, captured_by, "
                + "captured_at) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", t.bookId(), t.securityId(), t.counterpartyId(),
                t.side(), t.nominal(), t.price(), t.consideration(), t.accruedInterest(), t.settlementAmount(), t.tradeDate(),
                t.settlementDate(), t.settlementAccountId(), SecurityRules.CAPTURED, t.note(), t.capturedBy(), t.capturedAt());
    }

    private static final String TRADE_SELECT = "select t.*, b.name as book_name, b.office_id, s.code as security_code, "
            + "s.name as security_name, s.currency_code, c.name as counterparty_name, cu.username as captured_by_name, "
            + "vu.username as verified_by_name, su.username as settled_by_name, xu.username as cancelled_by_name from m_security_trade t "
            + "join m_security_book b on b.id = t.book_id join m_office o on o.id = b.office_id join m_security s on s.id = t.security_id "
            + "left join m_mm_counterparty c on c.id = t.counterparty_id left join m_appuser cu on cu.id = t.captured_by "
            + "left join m_appuser vu on vu.id = t.verified_by left join m_appuser su on su.id = t.settled_by "
            + "left join m_appuser xu on xu.id = t.cancelled_by ";

    private static TradeData trade(final ResultSet rs) throws SQLException {
        final long id = rs.getLong("id");
        return new TradeData(id, reference(id), rs.getLong("book_id"), rs.getString("book_name"), rs.getLong("office_id"),
                rs.getLong("security_id"), rs.getString("security_code"), rs.getString("security_name"), rs.getString("currency_code"),
                JdbcSupport.getLong(rs, "counterparty_id"), rs.getString("counterparty_name"), rs.getString("side"),
                rs.getBigDecimal("nominal"), rs.getBigDecimal("price"), rs.getBigDecimal("consideration"),
                rs.getBigDecimal("accrued_interest"), rs.getBigDecimal("settlement_amount"), JdbcSupport.getLocalDate(rs, "trade_date"),
                JdbcSupport.getLocalDate(rs, "settlement_date"), rs.getLong("settlement_account_id"), rs.getString("status"),
                rs.getBigDecimal("carrying_released"), rs.getBigDecimal("gain_loss"), rs.getString("note"),
                JdbcSupport.getLong(rs, "captured_by"), rs.getString("captured_by_name"), rs.getObject("captured_at", LocalDateTime.class),
                rs.getString("verified_by_name"), rs.getObject("verified_at", LocalDateTime.class), rs.getString("settled_by_name"),
                rs.getObject("settled_at", LocalDateTime.class), rs.getString("cancel_reason"), rs.getString("cancelled_by_name"),
                rs.getObject("cancelled_at", LocalDateTime.class));
    }

    public Optional<TradeData> trade(final Long id, final String officePattern) {
        return this.jdbcTemplate.query(TRADE_SELECT + "where t.id = ? and o.hierarchy like ?", (rs, n) -> trade(rs), id, officePattern)
                .stream().findFirst();
    }

    /** The trade, its row locked so two changes to it queue. */
    public Optional<TradeData> lockTrade(final Long id, final String officePattern) {
        final List<Long> locked = this.jdbcTemplate.queryForList("select id from m_security_trade where id = ? for update", Long.class, id);
        return locked.isEmpty() ? Optional.empty() : trade(id, officePattern);
    }

    public List<TradeData> trades(final TradeFilter filter, final String officePattern, final int limit) {
        final StringBuilder where = new StringBuilder("where o.hierarchy like ?");
        final List<Object> args = new ArrayList<>();
        args.add(officePattern);
        if (filter.status() != null) {
            where.append(" and t.status = ?");
            args.add(filter.status());
        }
        if (filter.bookId() != null) {
            where.append(" and t.book_id = ?");
            args.add(filter.bookId());
        }
        if (filter.securityId() != null) {
            where.append(" and t.security_id = ?");
            args.add(filter.securityId());
        }
        if (filter.side() != null) {
            where.append(" and t.side = ?");
            args.add(filter.side());
        }
        return this.jdbcTemplate.query(TRADE_SELECT + where + " order by t.id desc limit " + Math.max(1, Math.min(limit, 1000)),
                (rs, n) -> trade(rs), args.toArray());
    }

    /** The nominal of sales of a position captured or verified and not yet settled, except one trade. */
    public BigDecimal pendingSales(final Long bookId, final Long securityId, final Long exceptTradeId) {
        return this.jdbcTemplate.queryForObject(
                "select coalesce(sum(nominal), 0) from m_security_trade where book_id = ? and security_id = ? "
                        + "and side = ? and status in (?, ?) and id <> ?",
                BigDecimal.class, bookId, securityId, SecurityRules.SELL, SecurityRules.CAPTURED, SecurityRules.VERIFIED,
                exceptTradeId == null ? -1L : exceptTradeId);
    }

    public void verifyTrade(final Long id, final Long by, final LocalDateTime at) {
        this.jdbcTemplate.update("update m_security_trade set status = ?, verified_by = ?, verified_at = ? where id = ?",
                SecurityRules.VERIFIED, by, at, id);
    }

    public void settleTrade(final Long id, final BigDecimal carryingReleased, final BigDecimal gainLoss, final Long by,
            final LocalDateTime at) {
        this.jdbcTemplate
                .update("update m_security_trade set status = ?, carrying_released = ?, gain_loss = ?, settled_by = ?, settled_at = ? "
                        + "where id = ?", SecurityRules.SETTLED, carryingReleased, gainLoss, by, at, id);
    }

    public void cancelTrade(final Long id, final String reason, final Long by, final LocalDateTime at) {
        this.jdbcTemplate.update(
                "update m_security_trade set status = ?, cancel_reason = ?, cancelled_by = ?, cancelled_at = ? where id = ?",
                SecurityRules.CANCELLED, reason, by, at, id);
    }

    // ---- positions

    public record PositionData(Long id, Long bookId, String bookName, Long officeId, Long securityId, String securityCode,
            String securityName, String securityType, String currencyCode, LocalDate maturityDate, BigDecimal nominal,
            BigDecimal carryingAmount, BigDecimal accruedInterest, LocalDate accruedTo, LocalDate lastCouponDate, String status) {
    }

    private static final String POSITION_SELECT = "select p.*, b.name as book_name, b.office_id, s.code as security_code, "
            + "s.name as security_name, s.security_type, s.currency_code, s.maturity_date from m_security_position p "
            + "join m_security_book b on b.id = p.book_id join m_office o on o.id = b.office_id join m_security s on s.id = p.security_id ";

    private static PositionData position(final ResultSet rs) throws SQLException {
        return new PositionData(rs.getLong("id"), rs.getLong("book_id"), rs.getString("book_name"), rs.getLong("office_id"),
                rs.getLong("security_id"), rs.getString("security_code"), rs.getString("security_name"), rs.getString("security_type"),
                rs.getString("currency_code"), JdbcSupport.getLocalDate(rs, "maturity_date"), rs.getBigDecimal("nominal"),
                rs.getBigDecimal("carrying_amount"), rs.getBigDecimal("accrued_interest"), JdbcSupport.getLocalDate(rs, "accrued_to"),
                JdbcSupport.getLocalDate(rs, "last_coupon_date"), rs.getString("status"));
    }

    public Optional<PositionData> position(final Long id, final String officePattern) {
        return this.jdbcTemplate
                .query(POSITION_SELECT + "where p.id = ? and o.hierarchy like ?", (rs, n) -> position(rs), id, officePattern).stream()
                .findFirst();
    }

    public Optional<PositionData> positionOf(final Long bookId, final Long securityId) {
        return this.jdbcTemplate
                .query(POSITION_SELECT + "where p.book_id = ? and p.security_id = ?", (rs, n) -> position(rs), bookId, securityId).stream()
                .findFirst();
    }

    /** The position, its row locked so a trade, an accrual, a coupon and a maturity on it queue. */
    public Optional<PositionData> lockPosition(final Long id) {
        final List<Long> locked = this.jdbcTemplate.queryForList("select id from m_security_position where id = ? for update", Long.class,
                id);
        return locked.isEmpty() ? Optional.empty()
                : this.jdbcTemplate.query(POSITION_SELECT + "where p.id = ?", (rs, n) -> position(rs), id).stream().findFirst();
    }

    /** The book's position in a security, created empty when there is none, and locked. */
    public PositionData lockedPositionOf(final Long bookId, final Long securityId, final LocalDate accruedTo, final LocalDate lastCoupon) {
        this.jdbcTemplate.update("insert into m_security_position (book_id, security_id, nominal, carrying_amount, accrued_interest, "
                + "accrued_to, last_coupon_date, status) values (?, ?, 0, 0, 0, ?, ?, ?) on conflict (book_id, security_id) do nothing",
                bookId, securityId, accruedTo, lastCoupon, SecurityRules.OPEN);
        final Long id = this.jdbcTemplate.queryForObject("select id from m_security_position where book_id = ? and security_id = ?",
                Long.class, bookId, securityId);
        return lockPosition(id).orElseThrow();
    }

    public void updatePosition(final Long id, final BigDecimal nominal, final BigDecimal carrying, final BigDecimal accrued,
            final LocalDate accruedTo, final LocalDate lastCoupon, final String status) {
        this.jdbcTemplate.update("update m_security_position set nominal = ?, carrying_amount = ?, accrued_interest = ?, accrued_to = ?, "
                + "last_coupon_date = ?, status = ? where id = ?", nominal, carrying, accrued, accruedTo, lastCoupon, status, id);
    }

    public List<PositionData> positions(final String status, final Long bookId, final String officePattern) {
        final StringBuilder where = new StringBuilder("where o.hierarchy like ?");
        final List<Object> args = new ArrayList<>();
        args.add(officePattern);
        if (status != null) {
            where.append(" and p.status = ?");
            args.add(status);
        }
        if (bookId != null) {
            where.append(" and p.book_id = ?");
            args.add(bookId);
        }
        return this.jdbcTemplate.query(POSITION_SELECT + where + " order by s.maturity_date, s.code, b.name", (rs, n) -> position(rs),
                args.toArray());
    }

    /** Open positions accrued to before a date. */
    public List<Long> positionsToAccrue(final LocalDate asOf, final String officePattern) {
        return this.jdbcTemplate.queryForList("select p.id from m_security_position p join m_security_book b on b.id = p.book_id "
                + "join m_office o on o.id = b.office_id where p.status = ? and p.accrued_to < ? and o.hierarchy like ? order by p.id",
                Long.class, SecurityRules.OPEN, asOf, officePattern);
    }

    // ---- postings

    public record PostingData(Long id, String kind, String transactionId, LocalDate postingDate, BigDecimal amount, Long tradeId,
            String madeBy, LocalDateTime madeAt) {
    }

    public void insertPosting(final Long positionId, final Long tradeId, final String kind, final String transactionId,
            final LocalDate date, final BigDecimal amount, final Long by, final LocalDateTime at) {
        this.jdbcTemplate
                .update("insert into m_security_posting (position_id, trade_id, kind, transaction_id, posting_date, amount, made_by, "
                        + "made_at) values (?, ?, ?, ?, ?, ?, ?, ?)", positionId, tradeId, kind, transactionId, date, amount, by, at);
    }

    public List<PostingData> postings(final Long positionId) {
        return this.jdbcTemplate.query(
                "select x.*, u.username from m_security_posting x left join m_appuser u on u.id = x.made_by "
                        + "where x.position_id = ? order by x.id",
                (rs, n) -> new PostingData(rs.getLong("id"), rs.getString("kind"), rs.getString("transaction_id"),
                        JdbcSupport.getLocalDate(rs, "posting_date"), rs.getBigDecimal("amount"), JdbcSupport.getLong(rs, "trade_id"),
                        rs.getString("username"), rs.getObject("made_at", LocalDateTime.class)),
                positionId);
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
