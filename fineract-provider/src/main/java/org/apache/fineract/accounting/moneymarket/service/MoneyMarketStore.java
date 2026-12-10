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
package org.apache.fineract.accounting.moneymarket.service;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.domain.JdbcSupport;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Component;

/** What money market deals read and write (row 166). Deals are seen through their book's office. */
@Component
@RequiredArgsConstructor
public class MoneyMarketStore {

    public record CounterpartyData(Long id, String name, String shortName, String counterpartyType, String limitCurrency,
            BigDecimal limitAmount, boolean active, String createdBy, LocalDateTime createdAt, LocalDateTime updatedAt) {
    }

    public record BookData(Long id, String name, Long officeId, String officeName, String officeHierarchy, String currencyCode,
            Long placementAccountId, Long borrowingAccountId, Long interestIncomeAccountId, Long interestExpenseAccountId,
            Long interestReceivableAccountId, Long interestPayableAccountId, Long settlementAccountId, String createdBy,
            LocalDateTime createdAt, LocalDateTime updatedAt) {
    }

    public record DealData(Long id, String reference, Long bookId, String bookName, Long officeId, String currencyCode, Long counterpartyId,
            String counterpartyName, String dealType, BigDecimal principal, BigDecimal rate, String dayCount, LocalDate tradeDate,
            LocalDate valueDate, LocalDate maturityDate, BigDecimal interestAmount, Long settlementAccountId, String status,
            BigDecimal accruedAmount, LocalDate accruedToDate, String note, Long capturedById, String capturedBy, LocalDateTime capturedAt,
            String verifiedBy, LocalDateTime verifiedAt, String cancelReason, String closedBy, LocalDateTime closedAt) {
    }

    public record PostingData(String kind, String transactionId, LocalDate postingDate, BigDecimal amount, String postedBy,
            LocalDateTime postedAt) {
    }

    /** What deal lists filter on. Null means any. */
    public record DealFilter(String status, Long bookId, Long counterpartyId, String dealType, LocalDate maturingBy) {
    }

    /** One counterparty's placements and borrowings in one currency, captured to settled. */
    public record Exposure(Long counterpartyId, String currencyCode, BigDecimal placements, BigDecimal borrowings) {
    }

    private final JdbcTemplate jdbcTemplate;

    public int decimalPlaces(final String currencyCode) {
        return this.jdbcTemplate.query("select decimal_places from m_organisation_currency where code = ?",
                (rs, n) -> rs.getInt("decimal_places"), currencyCode).stream().findFirst().orElse(2);
    }

    public boolean officeExists(final Long officeId) {
        final Integer count = this.jdbcTemplate.queryForObject("select count(*) from m_office where id = ?", Integer.class, officeId);
        return count != null && count > 0;
    }

    public boolean currencyExists(final String currencyCode) {
        final Integer count = this.jdbcTemplate.queryForObject("select count(*) from m_organisation_currency where code = ?", Integer.class,
                currencyCode);
        return count != null && count > 0;
    }

    // ---- counterparties

    public boolean counterpartyNameTaken(final String name, final Long exceptId) {
        final Integer count = this.jdbcTemplate.queryForObject(
                "select count(*) from m_mm_counterparty where lower(name) = lower(?) and id <> ?", Integer.class, name,
                exceptId == null ? -1L : exceptId);
        return count != null && count > 0;
    }

    public Long insertCounterparty(final String name, final String shortName, final String type, final String limitCurrency,
            final BigDecimal limitAmount, final Long userId, final LocalDateTime now) {
        final KeyHolder keyHolder = new GeneratedKeyHolder();
        this.jdbcTemplate.update(connection -> {
            final PreparedStatement ps = connection.prepareStatement(
                    "insert into m_mm_counterparty (name, short_name, counterparty_type, "
                            + "limit_currency, limit_amount, is_active, created_by, created_at) values (?, ?, ?, ?, ?, ?, ?, ?)",
                    new String[] { "id" });
            ps.setString(1, name);
            ps.setString(2, shortName);
            ps.setString(3, type);
            ps.setString(4, limitCurrency);
            ps.setBigDecimal(5, limitAmount);
            ps.setBoolean(6, true);
            ps.setObject(7, userId);
            ps.setObject(8, now);
            return ps;
        }, keyHolder);
        return Objects.requireNonNull(keyHolder.getKey()).longValue();
    }

    public void updateCounterparty(final CounterpartyData c, final LocalDateTime now) {
        this.jdbcTemplate.update(
                "update m_mm_counterparty set name = ?, short_name = ?, counterparty_type = ?, limit_currency = ?, "
                        + "limit_amount = ?, is_active = ?, updated_at = ? where id = ?",
                c.name(), c.shortName(), c.counterpartyType(), c.limitCurrency(), c.limitAmount(), c.active(), now, c.id());
    }

    private static final String COUNTERPARTY_SELECT = "select c.*, u.username from m_mm_counterparty c "
            + "left join m_appuser u on u.id = c.created_by ";

    public Optional<CounterpartyData> counterparty(final Long id) {
        return this.jdbcTemplate.query(COUNTERPARTY_SELECT + "where c.id = ?", this::mapCounterparty, id).stream().findFirst();
    }

    public List<CounterpartyData> counterparties() {
        return this.jdbcTemplate.query(COUNTERPARTY_SELECT + "order by c.name", this::mapCounterparty);
    }

    private CounterpartyData mapCounterparty(final ResultSet rs, final int n) throws SQLException {
        return new CounterpartyData(rs.getLong("id"), rs.getString("name"), rs.getString("short_name"), rs.getString("counterparty_type"),
                rs.getString("limit_currency"), rs.getBigDecimal("limit_amount"), rs.getBoolean("is_active"), rs.getString("username"),
                rs.getObject("created_at", LocalDateTime.class), rs.getObject("updated_at", LocalDateTime.class));
    }

    /** What is placed with a counterparty in a currency, captured to settled, leaving one deal out. */
    public BigDecimal outstandingPlacements(final Long counterpartyId, final String currencyCode, final Long exceptDealId) {
        final BigDecimal sum = this.jdbcTemplate.queryForObject(
                "select coalesce(sum(d.principal), 0) from m_mm_deal d "
                        + "join m_mm_book b on b.id = d.book_id where d.counterparty_id = ? and b.currency_code = ? and d.deal_type = ? "
                        + "and d.status in (?, ?, ?) and d.id <> ?",
                BigDecimal.class, counterpartyId, currencyCode, MoneyMarketRules.PLACEMENT, MoneyMarketRules.CAPTURED,
                MoneyMarketRules.VERIFIED, MoneyMarketRules.SETTLED, exceptDealId == null ? -1L : exceptDealId);
        return sum == null ? BigDecimal.ZERO : sum;
    }

    public List<Exposure> exposures(final Long counterpartyId) {
        final List<Object> args = new ArrayList<>(List.of(MoneyMarketRules.PLACEMENT, MoneyMarketRules.BORROWING, MoneyMarketRules.CAPTURED,
                MoneyMarketRules.VERIFIED, MoneyMarketRules.SETTLED));
        String where = "";
        if (counterpartyId != null) {
            where = "and d.counterparty_id = ? ";
            args.add(counterpartyId);
        }
        return this.jdbcTemplate.query(
                "select d.counterparty_id, b.currency_code, "
                        + "coalesce(sum(case when d.deal_type = ? then d.principal else 0 end), 0) as placements, "
                        + "coalesce(sum(case when d.deal_type = ? then d.principal else 0 end), 0) as borrowings from m_mm_deal d "
                        + "join m_mm_book b on b.id = d.book_id where d.status in (?, ?, ?) " + where
                        + "group by d.counterparty_id, b.currency_code order by d.counterparty_id, b.currency_code",
                (rs, n) -> new Exposure(rs.getLong("counterparty_id"), rs.getString("currency_code"), rs.getBigDecimal("placements"),
                        rs.getBigDecimal("borrowings")),
                args.toArray());
    }

    // ---- books

    public boolean bookNameTaken(final String name, final Long exceptId) {
        final Integer count = this.jdbcTemplate.queryForObject("select count(*) from m_mm_book where lower(name) = lower(?) and id <> ?",
                Integer.class, name, exceptId == null ? -1L : exceptId);
        return count != null && count > 0;
    }

    public Long insertBook(final BookData b, final Long userId, final LocalDateTime now) {
        final KeyHolder keyHolder = new GeneratedKeyHolder();
        this.jdbcTemplate.update(connection -> {
            final PreparedStatement ps = connection.prepareStatement("insert into m_mm_book (name, office_id, currency_code, "
                    + "placement_account_id, borrowing_account_id, interest_income_account_id, interest_expense_account_id, "
                    + "interest_receivable_account_id, interest_payable_account_id, settlement_account_id, created_by, created_at) "
                    + "values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", new String[] { "id" });
            ps.setString(1, b.name());
            ps.setLong(2, b.officeId());
            ps.setString(3, b.currencyCode());
            ps.setLong(4, b.placementAccountId());
            ps.setLong(5, b.borrowingAccountId());
            ps.setLong(6, b.interestIncomeAccountId());
            ps.setLong(7, b.interestExpenseAccountId());
            ps.setLong(8, b.interestReceivableAccountId());
            ps.setLong(9, b.interestPayableAccountId());
            ps.setLong(10, b.settlementAccountId());
            ps.setObject(11, userId);
            ps.setObject(12, now);
            return ps;
        }, keyHolder);
        return Objects.requireNonNull(keyHolder.getKey()).longValue();
    }

    public void updateBook(final BookData b, final LocalDateTime now) {
        this.jdbcTemplate.update("update m_mm_book set name = ?, office_id = ?, currency_code = ?, placement_account_id = ?, "
                + "borrowing_account_id = ?, interest_income_account_id = ?, interest_expense_account_id = ?, "
                + "interest_receivable_account_id = ?, interest_payable_account_id = ?, settlement_account_id = ?, updated_at = ? where id = ?",
                b.name(), b.officeId(), b.currencyCode(), b.placementAccountId(), b.borrowingAccountId(), b.interestIncomeAccountId(),
                b.interestExpenseAccountId(), b.interestReceivableAccountId(), b.interestPayableAccountId(), b.settlementAccountId(), now,
                b.id());
    }

    /** Deals of the book that are not closed: their postings stand on the book's accounts. */
    public int openDeals(final Long bookId) {
        final Integer count = this.jdbcTemplate.queryForObject("select count(*) from m_mm_deal where book_id = ? and status in (?, ?, ?)",
                Integer.class, bookId, MoneyMarketRules.CAPTURED, MoneyMarketRules.VERIFIED, MoneyMarketRules.SETTLED);
        return count == null ? 0 : count;
    }

    private static final String BOOK_SELECT = "select b.*, o.name as office_name, o.hierarchy, u.username from m_mm_book b "
            + "join m_office o on o.id = b.office_id left join m_appuser u on u.id = b.created_by ";

    public Optional<BookData> book(final Long id, final String officePattern) {
        return this.jdbcTemplate.query(BOOK_SELECT + "where b.id = ? and o.hierarchy like ?", this::mapBook, id, officePattern).stream()
                .findFirst();
    }

    public List<BookData> books(final String officePattern) {
        return this.jdbcTemplate.query(BOOK_SELECT + "where o.hierarchy like ? order by b.name", this::mapBook, officePattern);
    }

    private BookData mapBook(final ResultSet rs, final int n) throws SQLException {
        return new BookData(rs.getLong("id"), rs.getString("name"), rs.getLong("office_id"), rs.getString("office_name"),
                rs.getString("hierarchy"), rs.getString("currency_code"), rs.getLong("placement_account_id"),
                rs.getLong("borrowing_account_id"), rs.getLong("interest_income_account_id"), rs.getLong("interest_expense_account_id"),
                rs.getLong("interest_receivable_account_id"), rs.getLong("interest_payable_account_id"),
                rs.getLong("settlement_account_id"), rs.getString("username"), rs.getObject("created_at", LocalDateTime.class),
                rs.getObject("updated_at", LocalDateTime.class));
    }

    // ---- deals

    /** Inserts a captured deal and gives it its reference, MM and the id. */
    public Long insertDeal(final Long bookId, final Long counterpartyId, final String dealType, final BigDecimal principal,
            final BigDecimal rate, final String dayCount, final LocalDate tradeDate, final LocalDate valueDate,
            final LocalDate maturityDate, final BigDecimal interest, final Long settlementAccountId, final String note, final Long userId,
            final LocalDateTime now) {
        final KeyHolder keyHolder = new GeneratedKeyHolder();
        this.jdbcTemplate.update(connection -> {
            final PreparedStatement ps = connection.prepareStatement(
                    "insert into m_mm_deal (reference, book_id, counterparty_id, deal_type, "
                            + "principal, rate, day_count, trade_date, value_date, maturity_date, interest_amount, settlement_account_id, status, "
                            + "accrued_amount, note, captured_by, captured_at) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    new String[] { "id" });
            ps.setString(1, "TMP" + UUID.randomUUID().toString().replace("-", "").substring(0, 24));
            ps.setLong(2, bookId);
            ps.setLong(3, counterpartyId);
            ps.setString(4, dealType);
            ps.setBigDecimal(5, principal);
            ps.setBigDecimal(6, rate);
            ps.setString(7, dayCount);
            ps.setObject(8, tradeDate);
            ps.setObject(9, valueDate);
            ps.setObject(10, maturityDate);
            ps.setBigDecimal(11, interest);
            ps.setLong(12, settlementAccountId);
            ps.setString(13, MoneyMarketRules.CAPTURED);
            ps.setBigDecimal(14, BigDecimal.ZERO);
            ps.setString(15, note);
            ps.setObject(16, userId);
            ps.setObject(17, now);
            return ps;
        }, keyHolder);
        final long id = Objects.requireNonNull(keyHolder.getKey()).longValue();
        this.jdbcTemplate.update("update m_mm_deal set reference = ? where id = ?", String.format("MM%06d", id), id);
        return id;
    }

    /** Locks the deal row so two steps on one deal queue. */
    public void lockDeal(final Long id) {
        this.jdbcTemplate.queryForList("select id from m_mm_deal where id = ? for update", Long.class, id);
    }

    public void verify(final Long id, final Long userId, final LocalDateTime now) {
        this.jdbcTemplate.update("update m_mm_deal set status = ?, verified_by = ?, verified_at = ? where id = ?",
                MoneyMarketRules.VERIFIED, userId, now, id);
    }

    public void setStatus(final Long id, final String status) {
        this.jdbcTemplate.update("update m_mm_deal set status = ? where id = ?", status, id);
    }

    public void close(final Long id, final String status, final String cancelReason, final Long userId, final LocalDateTime now) {
        this.jdbcTemplate.update("update m_mm_deal set status = ?, cancel_reason = ?, closed_by = ?, closed_at = ? where id = ?", status,
                cancelReason, userId, now, id);
    }

    public void setAccrued(final Long id, final BigDecimal accrued, final LocalDate accruedTo) {
        this.jdbcTemplate.update("update m_mm_deal set accrued_amount = ?, accrued_to_date = ? where id = ?", accrued, accruedTo, id);
    }

    private static final String DEAL_SELECT = "select d.*, b.name as book_name, b.office_id, b.currency_code, c.name as counterparty_name, "
            + "cu.username as captured_name, vu.username as verified_name, xu.username as closed_name from m_mm_deal d "
            + "join m_mm_book b on b.id = d.book_id join m_office o on o.id = b.office_id "
            + "join m_mm_counterparty c on c.id = d.counterparty_id left join m_appuser cu on cu.id = d.captured_by "
            + "left join m_appuser vu on vu.id = d.verified_by left join m_appuser xu on xu.id = d.closed_by ";

    public Optional<DealData> deal(final Long id, final String officePattern) {
        return this.jdbcTemplate.query(DEAL_SELECT + "where d.id = ? and o.hierarchy like ?", this::mapDeal, id, officePattern).stream()
                .findFirst();
    }

    public List<DealData> deals(final DealFilter filter, final String officePattern, final int limit, final int offset) {
        final StringBuilder sql = new StringBuilder(DEAL_SELECT).append("where o.hierarchy like ? ");
        final List<Object> args = new ArrayList<>(List.of(officePattern));
        if (filter.status() != null) {
            sql.append("and d.status = ? ");
            args.add(filter.status());
        }
        if (filter.bookId() != null) {
            sql.append("and d.book_id = ? ");
            args.add(filter.bookId());
        }
        if (filter.counterpartyId() != null) {
            sql.append("and d.counterparty_id = ? ");
            args.add(filter.counterpartyId());
        }
        if (filter.dealType() != null) {
            sql.append("and d.deal_type = ? ");
            args.add(filter.dealType());
        }
        if (filter.maturingBy() != null) {
            sql.append("and d.maturity_date <= ? ");
            args.add(filter.maturingBy());
        }
        sql.append("order by d.maturity_date, d.id limit ? offset ?");
        args.add(limit);
        args.add(offset);
        return this.jdbcTemplate.query(sql.toString(), this::mapDeal, args.toArray());
    }

    /** Settled deals in the user's offices, optionally of one book: what the treasury holds and owes. */
    public List<DealData> settledDeals(final String officePattern, final Long bookId) {
        return deals(new DealFilter(MoneyMarketRules.SETTLED, bookId, null, null, null), officePattern, Integer.MAX_VALUE, 0);
    }

    private DealData mapDeal(final ResultSet rs, final int n) throws SQLException {
        return new DealData(rs.getLong("id"), rs.getString("reference"), rs.getLong("book_id"), rs.getString("book_name"),
                rs.getLong("office_id"), rs.getString("currency_code"), rs.getLong("counterparty_id"), rs.getString("counterparty_name"),
                rs.getString("deal_type"), rs.getBigDecimal("principal"), rs.getBigDecimal("rate"), rs.getString("day_count"),
                JdbcSupport.getLocalDate(rs, "trade_date"), JdbcSupport.getLocalDate(rs, "value_date"),
                JdbcSupport.getLocalDate(rs, "maturity_date"), rs.getBigDecimal("interest_amount"), rs.getLong("settlement_account_id"),
                rs.getString("status"), rs.getBigDecimal("accrued_amount"), JdbcSupport.getLocalDate(rs, "accrued_to_date"),
                rs.getString("note"), JdbcSupport.getLong(rs, "captured_by"), rs.getString("captured_name"),
                rs.getObject("captured_at", LocalDateTime.class), rs.getString("verified_name"),
                rs.getObject("verified_at", LocalDateTime.class), rs.getString("cancel_reason"), rs.getString("closed_name"),
                rs.getObject("closed_at", LocalDateTime.class));
    }

    // ---- postings

    public void insertPosting(final Long dealId, final String kind, final String transactionId, final LocalDate date,
            final BigDecimal amount, final Long userId, final LocalDateTime now) {
        this.jdbcTemplate.update("insert into m_mm_deal_posting (deal_id, kind, transaction_id, posting_date, amount, created_by, "
                + "created_at) values (?, ?, ?, ?, ?, ?, ?)", dealId, kind, transactionId, date, amount, userId, now);
    }

    public int postingCount(final Long dealId, final String kind) {
        final Integer count = this.jdbcTemplate.queryForObject("select count(*) from m_mm_deal_posting where deal_id = ? and kind = ?",
                Integer.class, dealId, kind);
        return count == null ? 0 : count;
    }

    public List<PostingData> postings(final Long dealId) {
        return this.jdbcTemplate.query(
                "select p.kind, p.transaction_id, p.posting_date, p.amount, u.username, p.created_at "
                        + "from m_mm_deal_posting p left join m_appuser u on u.id = p.created_by where p.deal_id = ? order by p.id",
                (rs, n) -> new PostingData(rs.getString("kind"), rs.getString("transaction_id"),
                        JdbcSupport.getLocalDate(rs, "posting_date"), rs.getBigDecimal("amount"), rs.getString("username"),
                        rs.getObject("created_at", LocalDateTime.class)),
                dealId);
    }
}
