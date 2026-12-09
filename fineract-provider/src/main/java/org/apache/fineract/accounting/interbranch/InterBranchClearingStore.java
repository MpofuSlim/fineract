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
package org.apache.fineract.accounting.interbranch;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.domain.JdbcSupport;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Component;

/**
 * What inter-branch clearing reads and writes (row 34). A posting is to be cleared when it is a cash deposit or
 * withdrawal on a savings account, or a cash disbursement or repayment on a loan (a cash payment type, or none), made
 * by a user whose office is not the account's office. What is to be cleared is the posting's cash as booked now on the
 * product's fund source account (the payment type's, else the product's), less what earlier runs cleared: a posting
 * undone after it was cleared books the opposite lines, so it comes back negative and a later run clears it back.
 */
@Component
@RequiredArgsConstructor
public class InterBranchClearingStore {

    public static final String SAVINGS = "SAVINGS";
    public static final String LOAN = "LOAN";

    /** A posting still to clear. amount: cash taken in (positive) or paid out (negative) at the cash office. */
    public record PendingItem(String sourceType, Long sourceId, int transactionType, LocalDate transactionDate, String accountNo,
            String currencyCode, Long cashOfficeId, String cashOfficeName, Long accountOfficeId, String accountOfficeName, Long glAccountId,
            String glCode, String glName, BigDecimal amount) {
    }

    public record ClearingData(Long id, LocalDate clearingDate, String createdBy, LocalDateTime createdAt, int lineCount,
            List<LineData> lines) {
    }

    public record LineData(Long id, Long cashOfficeId, String cashOfficeName, Long accountOfficeId, String accountOfficeName,
            String currencyCode, Long glAccountId, String glCode, String glName, BigDecimal amount, String cashOfficeTransactionId,
            String accountOfficeTransactionId, List<ItemData> items) {
    }

    public record ItemData(String sourceType, Long sourceId, BigDecimal amount) {
    }

    private static final String SIGNED = "case when je.type_enum = 2 then je.amount else -je.amount end";

    private static String pendingSql(final String type) {
        final boolean savings = SAVINGS.equals(type);
        final String tx = savings ? "m_savings_account_transaction" : "m_loan_transaction";
        final String account = savings ? "m_savings_account" : "m_loan";
        final String accountKey = savings ? "t.savings_account_id" : "t.loan_id";
        final String journalKey = savings ? "je.savings_transaction_id" : "je.loan_transaction_id";
        final int productType = savings ? 2 : 1;
        final String mapping = "select min(m.gl_account_id) from acc_product_mapping m where m.product_type = " + productType
                + " and m.product_id = a.product_id and m.financial_account_type = 1 and m.charge_id is null and ";
        return "select x.* from (select '" + type + "' as source_type, t.id as source_id, t.transaction_type_enum as transaction_type, "
                + "t.transaction_date, a.account_no, a.currency_code, u.office_id as cash_office_id, uo.name as cash_office_name, "
                + "ao.id as account_office_id, ao.name as account_office_name, ga.id as gl_account_id, ga.gl_code, ga.name as gl_name, "
                + "coalesce((select sum(" + SIGNED + ") from acc_gl_journal_entry je where " + journalKey + " = t.id "
                + "and je.account_id = ga.id), 0) - coalesce((select sum(i.amount) from m_interbranch_clearing_item i "
                + "where i.source_type = '" + type + "' and i.source_id = t.id), 0) as amount from " + tx + " t join " + account
                + " a on a.id = " + accountKey + " left join m_client c on c.id = a.client_id left join m_group g on g.id = a.group_id "
                + "join m_office ao on ao.id = coalesce(c.office_id, g.office_id) join m_appuser u on u.id = t.created_by "
                + "join m_office uo on uo.id = u.office_id left join m_payment_detail pd on pd.id = t.payment_detail_id "
                + "left join m_payment_type pt on pt.id = pd.payment_type_id join acc_gl_account ga on ga.id = coalesce((" + mapping
                + "m.payment_type = pd.payment_type_id), (" + mapping + "m.payment_type is null)) "
                + "where t.transaction_type_enum in (1, 2) and t.transaction_date <= ? and u.office_id <> ao.id "
                + "and (pd.payment_type_id is null or pt.is_cash_payment = true)) x where x.amount <> 0";
    }

    private final JdbcTemplate jdbcTemplate;

    static LocalDateTime now() {
        return LocalDateTime.now(ZoneOffset.UTC);
    }

    /** Every posting still to clear, dated on or before the date, oldest first. */
    public List<PendingItem> pending(final LocalDate upTo) {
        final List<PendingItem> items = new ArrayList<>();
        for (final String type : List.of(SAVINGS, LOAN)) {
            items.addAll(this.jdbcTemplate.query(pendingSql(type) + " order by x.transaction_date, x.source_id",
                    (rs, rowNum) -> new PendingItem(rs.getString("source_type"), rs.getLong("source_id"), rs.getInt("transaction_type"),
                            JdbcSupport.getLocalDate(rs, "transaction_date"), rs.getString("account_no"), rs.getString("currency_code"),
                            rs.getLong("cash_office_id"), rs.getString("cash_office_name"), rs.getLong("account_office_id"),
                            rs.getString("account_office_name"), rs.getLong("gl_account_id"), rs.getString("gl_code"),
                            rs.getString("gl_name"), rs.getBigDecimal("amount")),
                    upTo));
        }
        return items;
    }

    /** The account mapped to inter-branch clearing, if any. */
    public Optional<Long> clearingAccount(final int financialActivity) {
        return this.jdbcTemplate
                .queryForList("select gl_account_id from acc_gl_financial_activity_account where financial_activity_type = ?", Long.class,
                        financialActivity)
                .stream().findFirst();
    }

    /** One run at a time: a run locks the clearing account's row until it commits. */
    public void lock(final Long clearingAccountId) {
        this.jdbcTemplate.queryForList("select id from acc_gl_account where id = ? for update", Long.class, clearingAccountId);
    }

    public Long insertClearing(final LocalDate date, final Long userId) {
        final KeyHolder keyHolder = new GeneratedKeyHolder();
        this.jdbcTemplate.update(connection -> {
            final PreparedStatement ps = connection.prepareStatement(
                    "insert into m_interbranch_clearing (clearing_date, created_by, created_at) values (?, ?, ?)", new String[] { "id" });
            ps.setDate(1, java.sql.Date.valueOf(date));
            ps.setObject(2, userId);
            ps.setObject(3, now());
            return ps;
        }, keyHolder);
        return Objects.requireNonNull(keyHolder.getKey()).longValue();
    }

    public Long insertLine(final Long clearingId, final Long cashOfficeId, final Long accountOfficeId, final String currencyCode,
            final Long glAccountId, final BigDecimal amount, final String cashOfficeTransactionId,
            final String accountOfficeTransactionId) {
        final KeyHolder keyHolder = new GeneratedKeyHolder();
        this.jdbcTemplate.update(connection -> {
            final PreparedStatement ps = connection
                    .prepareStatement("insert into m_interbranch_clearing_line (clearing_id, cash_office_id, "
                            + "account_office_id, currency_code, gl_account_id, amount, cash_office_transaction_id, account_office_transaction_id) "
                            + "values (?, ?, ?, ?, ?, ?, ?, ?)", new String[] { "id" });
            ps.setLong(1, clearingId);
            ps.setLong(2, cashOfficeId);
            ps.setLong(3, accountOfficeId);
            ps.setString(4, currencyCode);
            ps.setLong(5, glAccountId);
            ps.setBigDecimal(6, amount);
            ps.setString(7, cashOfficeTransactionId);
            ps.setString(8, accountOfficeTransactionId);
            return ps;
        }, keyHolder);
        return Objects.requireNonNull(keyHolder.getKey()).longValue();
    }

    public void insertItem(final Long clearingId, final Long lineId, final PendingItem item) {
        this.jdbcTemplate.update(
                "insert into m_interbranch_clearing_item (clearing_id, line_id, source_type, source_id, amount) values (?, ?, ?, ?, ?)",
                clearingId, lineId, item.sourceType(), item.sourceId(), item.amount());
    }

    /** Runs, newest first, with how many lines each has in the user's offices (either side). */
    public List<ClearingData> clearings(final String officePattern, final int limit, final int offset) {
        return this.jdbcTemplate.query("select c.id, c.clearing_date, u.username, c.created_at, (select count(*) from "
                + "m_interbranch_clearing_line l join m_office co on co.id = l.cash_office_id join m_office ao on ao.id = l.account_office_id "
                + "where l.clearing_id = c.id and (co.hierarchy like ? or ao.hierarchy like ?)) as line_count from m_interbranch_clearing c "
                + "left join m_appuser u on u.id = c.created_by order by c.id desc limit ? offset ?",
                (rs, rowNum) -> new ClearingData(rs.getLong("id"), JdbcSupport.getLocalDate(rs, "clearing_date"), rs.getString("username"),
                        rs.getObject("created_at", LocalDateTime.class), rs.getInt("line_count"), null),
                officePattern, officePattern, limit, offset);
    }

    /** A run, with its lines in the user's offices (either side) and their items. */
    public Optional<ClearingData> clearing(final Long clearingId, final String officePattern) {
        final List<ClearingData> found = this.jdbcTemplate.query(
                "select c.id, c.clearing_date, u.username, c.created_at "
                        + "from m_interbranch_clearing c left join m_appuser u on u.id = c.created_by where c.id = ?",
                (rs, rowNum) -> new ClearingData(rs.getLong("id"), JdbcSupport.getLocalDate(rs, "clearing_date"), rs.getString("username"),
                        rs.getObject("created_at", LocalDateTime.class), 0, null),
                clearingId);
        if (found.isEmpty()) {
            return Optional.empty();
        }
        final Map<Long, List<ItemData>> items = new LinkedHashMap<>();
        this.jdbcTemplate.query(
                "select line_id, source_type, source_id, amount from m_interbranch_clearing_item where clearing_id = ? " + "order by id",
                rs -> {
                    items.computeIfAbsent(rs.getLong("line_id"), id -> new ArrayList<>())
                            .add(new ItemData(rs.getString("source_type"), rs.getLong("source_id"), rs.getBigDecimal("amount")));
                }, clearingId);
        final List<LineData> lines = this.jdbcTemplate.query("select l.id, l.cash_office_id, co.name as cash_office_name, "
                + "l.account_office_id, ao.name as account_office_name, l.currency_code, l.gl_account_id, ga.gl_code, ga.name as gl_name, "
                + "l.amount, l.cash_office_transaction_id, l.account_office_transaction_id from m_interbranch_clearing_line l "
                + "join m_office co on co.id = l.cash_office_id join m_office ao on ao.id = l.account_office_id "
                + "join acc_gl_account ga on ga.id = l.gl_account_id where l.clearing_id = ? and (co.hierarchy like ? or ao.hierarchy like ?) "
                + "order by l.id",
                (rs, rowNum) -> new LineData(rs.getLong("id"), rs.getLong("cash_office_id"), rs.getString("cash_office_name"),
                        rs.getLong("account_office_id"), rs.getString("account_office_name"), rs.getString("currency_code"),
                        rs.getLong("gl_account_id"), rs.getString("gl_code"), rs.getString("gl_name"), rs.getBigDecimal("amount"),
                        rs.getString("cash_office_transaction_id"), rs.getString("account_office_transaction_id"),
                        items.getOrDefault(rs.getLong("id"), List.of())),
                clearingId, officePattern, officePattern);
        final ClearingData clearing = found.get(0);
        return Optional.of(
                new ClearingData(clearing.id(), clearing.clearingDate(), clearing.createdBy(), clearing.createdAt(), lines.size(), lines));
    }
}
