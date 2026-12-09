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
package org.apache.fineract.portfolio.printout.service;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.domain.JdbcSupport;
import org.apache.fineract.infrastructure.security.service.OfficeScope;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransactionType;
import org.apache.fineract.portfolio.savings.SavingsAccountTransactionType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Component;

/** Print templates, the print register, and the records printed, read into the data a layout fills in. */
@Component
@RequiredArgsConstructor
public class PrintoutStore {

    static final int FIXED_DEPOSIT = 200;
    static final int RECURRING_DEPOSIT = 300;

    public record PrintTemplateData(Long id, String name, String kind, String body, boolean isDefault, String createdBy,
            LocalDateTime createdAt, String updatedBy, LocalDateTime updatedAt) {
    }

    public record PrintoutData(Long id, String kind, String recordRef, Long officeId, String officeName, Long templateId,
            String templateName, int copyNumber, String printedBy, LocalDateTime printedAt) {
    }

    /**
     * A record to print: the office it belongs to, its deposit type (certificates only), and the data a layout fills
     * in.
     */
    public record Printable(Long officeId, Integer depositType, boolean active, Map<String, Object> data) {
    }

    private static final String TEMPLATE_SELECT = "select t.id, t.name, t.kind, t.body, t.is_default, cu.username as created_by_name, "
            + "t.created_at, uu.username as updated_by_name, t.updated_at from m_print_template t "
            + "left join m_appuser cu on cu.id = t.created_by left join m_appuser uu on uu.id = t.updated_by ";

    private static final String HOLDER = "left join m_client c on c.id = %1$s.client_id left join m_group g on g.id = %1$s.group_id "
            + "left join m_office o on o.id = coalesce(c.office_id, g.office_id) ";

    private final JdbcTemplate jdbcTemplate;

    static LocalDateTime now() {
        return LocalDateTime.now(ZoneOffset.UTC);
    }

    private static final RowMapper<PrintTemplateData> TEMPLATE = (rs, rowNum) -> new PrintTemplateData(rs.getLong("id"),
            rs.getString("name"), rs.getString("kind"), rs.getString("body"), rs.getBoolean("is_default"), rs.getString("created_by_name"),
            rs.getObject("created_at", LocalDateTime.class), rs.getString("updated_by_name"),
            rs.getObject("updated_at", LocalDateTime.class));

    public List<PrintTemplateData> templates(final String kind) {
        if (kind == null) {
            return this.jdbcTemplate.query(TEMPLATE_SELECT + "order by t.kind, t.name", TEMPLATE);
        }
        return this.jdbcTemplate.query(TEMPLATE_SELECT + "where t.kind = ? order by t.name", TEMPLATE, kind);
    }

    public Optional<PrintTemplateData> template(final Long id) {
        return this.jdbcTemplate.query(TEMPLATE_SELECT + "where t.id = ?", TEMPLATE, id).stream().findFirst();
    }

    public Optional<PrintTemplateData> defaultTemplate(final String kind) {
        return this.jdbcTemplate.query(TEMPLATE_SELECT + "where t.kind = ? and t.is_default = true order by t.id", TEMPLATE, kind).stream()
                .findFirst();
    }

    public boolean nameTaken(final String name, final Long exceptId) {
        return !this.jdbcTemplate.queryForList("select id from m_print_template where lower(name) = lower(?) and id <> ?", Long.class, name,
                exceptId == null ? -1L : exceptId).isEmpty();
    }

    public Long insertTemplate(final String name, final String kind, final String body, final boolean isDefault, final Long userId) {
        if (isDefault) {
            clearDefault(kind, null);
        }
        final KeyHolder keyHolder = new GeneratedKeyHolder();
        this.jdbcTemplate.update(connection -> {
            final PreparedStatement ps = connection.prepareStatement(
                    "insert into m_print_template (name, kind, body, is_default, created_by, created_at) values (?, ?, ?, ?, ?, ?)",
                    new String[] { "id" });
            ps.setString(1, name);
            ps.setString(2, kind);
            ps.setString(3, body);
            ps.setBoolean(4, isDefault);
            setLong(ps, 5, userId);
            ps.setObject(6, now());
            return ps;
        }, keyHolder);
        return Objects.requireNonNull(keyHolder.getKey()).longValue();
    }

    public void updateTemplate(final Long id, final String kind, final String name, final String body, final boolean isDefault,
            final Long userId) {
        if (isDefault) {
            clearDefault(kind, id);
        }
        this.jdbcTemplate.update(
                "update m_print_template set name = ?, body = ?, is_default = ?, updated_by = ?, updated_at = ? where id = ?", name, body,
                isDefault, userId, now(), id);
    }

    public boolean deleteTemplate(final Long id) {
        return this.jdbcTemplate.update("delete from m_print_template where id = ?", id) == 1;
    }

    private void clearDefault(final String kind, final Long exceptId) {
        this.jdbcTemplate.update("update m_print_template set is_default = false where kind = ? and is_default = true and id <> ?", kind,
                exceptId == null ? -1L : exceptId);
    }

    /** Registers a printout and returns its copy number: 1 for the first time this record is printed in this kind. */
    public int registerPrint(final PrintKind kind, final String recordRef, final Long officeId, final Long templateId,
            final String templateName, final Long userId) {
        final Integer copy = this.jdbcTemplate.queryForObject(
                "select coalesce(max(copy_number), 0) + 1 from m_printout where kind = ? and record_ref = ?", Integer.class, kind.name(),
                recordRef);
        final int copyNumber = copy == null ? 1 : copy;
        this.jdbcTemplate.update(
                "insert into m_printout (kind, record_ref, office_id, template_id, template_name, copy_number, printed_by, "
                        + "printed_at) values (?, ?, ?, ?, ?, ?, ?, ?)",
                kind.name(), recordRef, officeId, templateId, templateName, copyNumber, userId, now());
        return copyNumber;
    }

    public List<PrintoutData> prints(final String kind, final String recordRef, final int limit, final int offset,
            final String officePattern) {
        final StringBuilder sql = new StringBuilder("select p.id, p.kind, p.record_ref, p.office_id, o.name as office_name, p.template_id, "
                + "p.template_name, p.copy_number, u.username, p.printed_at from m_printout p left join m_office o on o.id = p.office_id "
                + "left join m_appuser u on u.id = p.printed_by where 1 = 1");
        final List<Object> args = new ArrayList<>();
        if (kind != null) {
            sql.append(" and p.kind = ?");
            args.add(kind);
        }
        if (recordRef != null) {
            sql.append(" and p.record_ref = ?");
            args.add(recordRef);
        }
        sql.append(OfficeScope.within("p.office_id"));
        args.add(officePattern);
        sql.append(" order by p.id desc limit ? offset ?");
        args.add(limit);
        args.add(offset);
        return this.jdbcTemplate.query(sql.toString(),
                (rs, rowNum) -> new PrintoutData(rs.getLong("id"), rs.getString("kind"), rs.getString("record_ref"),
                        JdbcSupport.getLong(rs, "office_id"), rs.getString("office_name"), JdbcSupport.getLong(rs, "template_id"),
                        rs.getString("template_name"), rs.getInt("copy_number"), rs.getString("username"),
                        rs.getObject("printed_at", LocalDateTime.class)),
                args.toArray());
    }

    /** The head office's name, which layouts can print as the bank's. */
    public String headOfficeName() {
        final List<String> names = this.jdbcTemplate.queryForList("select name from m_office where parent_id is null order by id",
                String.class);
        return names.isEmpty() ? "" : names.get(0);
    }

    public Optional<Printable> savingsTransaction(final Long transactionId) {
        return this.jdbcTemplate.query("select t.id, t.transaction_type_enum, t.transaction_date, t.amount, t.running_balance_derived, "
                + "t.is_reversed, s.id as savings_id, s.account_no, s.currency_code, s.deposit_type_enum, p.name as product_name, "
                + "coalesce(c.office_id, g.office_id) as office_id, o.name as office_name, c.display_name as client_name, "
                + "c.account_no as client_no, g.display_name as group_name, pt.value as payment_type, pd.receipt_number, "
                + "pd.check_number, u.username, u.firstname, u.lastname from m_savings_account_transaction t "
                + "join m_savings_account s on s.id = t.savings_account_id join m_savings_product p on p.id = s.product_id "
                + String.format(HOLDER, "s") + "left join m_payment_detail pd on pd.id = t.payment_detail_id "
                + "left join m_payment_type pt on pt.id = pd.payment_type_id left join m_appuser u on u.id = t.created_by where t.id = ?",
                (rs, rowNum) -> {
                    final Map<String, Object> data = new LinkedHashMap<>();
                    final Map<String, Object> transaction = new LinkedHashMap<>();
                    final BigDecimal amount = rs.getBigDecimal("amount");
                    transaction.put("id", String.valueOf(rs.getLong("id")));
                    transaction.put("type", savingsType(rs.getInt("transaction_type_enum")));
                    transaction.put("date", PrintFormat.date(JdbcSupport.getLocalDate(rs, "transaction_date")));
                    transaction.put("amount", PrintFormat.money(amount));
                    transaction.put("amountInWords", PrintFormat.words(amount));
                    transaction.put("currency", rs.getString("currency_code"));
                    transaction.put("balanceAfter", PrintFormat.money(rs.getBigDecimal("running_balance_derived")));
                    payment(rs, transaction);
                    transaction.put("reversed", rs.getBoolean("is_reversed"));
                    data.put("transaction", transaction);
                    data.put("account", Map.of("number", text(rs.getString("account_no")), "product", text(rs.getString("product_name")),
                            "kind", accountKind(rs.getInt("deposit_type_enum"))));
                    holder(rs, data);
                    data.put("madeBy", user(rs));
                    data.put("holders", holders(rs.getLong("savings_id"), rs));
                    return new Printable(JdbcSupport.getLong(rs, "office_id"), null, true, data);
                }, transactionId).stream().findFirst();
    }

    public Optional<Printable> loanTransaction(final Long transactionId) {
        return this.jdbcTemplate.query("select t.id, t.transaction_type_enum, t.transaction_date, t.amount, t.principal_portion_derived, "
                + "t.interest_portion_derived, t.fee_charges_portion_derived, t.penalty_charges_portion_derived, "
                + "t.outstanding_loan_balance_derived, t.is_reversed, l.account_no, l.currency_code, lp.name as product_name, "
                + "coalesce(c.office_id, g.office_id) as office_id, o.name as office_name, c.display_name as client_name, "
                + "c.account_no as client_no, g.display_name as group_name, pt.value as payment_type, pd.receipt_number, "
                + "pd.check_number, u.username, u.firstname, u.lastname from m_loan_transaction t join m_loan l on l.id = t.loan_id "
                + "join m_product_loan lp on lp.id = l.product_id " + String.format(HOLDER, "l")
                + "left join m_payment_detail pd on pd.id = t.payment_detail_id left join m_payment_type pt on pt.id = pd.payment_type_id "
                + "left join m_appuser u on u.id = t.created_by where t.id = ?", (rs, rowNum) -> {
                    final Map<String, Object> data = new LinkedHashMap<>();
                    final Map<String, Object> transaction = new LinkedHashMap<>();
                    final BigDecimal amount = rs.getBigDecimal("amount");
                    transaction.put("id", String.valueOf(rs.getLong("id")));
                    transaction.put("type", loanType(rs.getInt("transaction_type_enum")));
                    transaction.put("date", PrintFormat.date(JdbcSupport.getLocalDate(rs, "transaction_date")));
                    transaction.put("amount", PrintFormat.money(amount));
                    transaction.put("amountInWords", PrintFormat.words(amount));
                    transaction.put("currency", rs.getString("currency_code"));
                    transaction.put("principal", PrintFormat.money(rs.getBigDecimal("principal_portion_derived")));
                    transaction.put("interest", PrintFormat.money(rs.getBigDecimal("interest_portion_derived")));
                    transaction.put("fees", PrintFormat.money(rs.getBigDecimal("fee_charges_portion_derived")));
                    transaction.put("penalties", PrintFormat.money(rs.getBigDecimal("penalty_charges_portion_derived")));
                    transaction.put("outstandingAfter", PrintFormat.money(rs.getBigDecimal("outstanding_loan_balance_derived")));
                    payment(rs, transaction);
                    transaction.put("reversed", rs.getBoolean("is_reversed"));
                    data.put("transaction", transaction);
                    data.put("loan", Map.of("number", text(rs.getString("account_no")), "product", text(rs.getString("product_name"))));
                    holder(rs, data);
                    data.put("madeBy", user(rs));
                    return new Printable(JdbcSupport.getLong(rs, "office_id"), null, true, data);
                }, transactionId).stream().findFirst();
    }

    /** Every line of the journal posting with this transaction id, as one voucher. */
    public Optional<Printable> voucher(final String transactionId) {
        final List<Map<String, Object>> lines = new ArrayList<>();
        final Map<String, Object> voucher = new LinkedHashMap<>();
        final Map<String, Object> data = new LinkedHashMap<>();
        final Long[] office = new Long[1];
        final BigDecimal[] totals = { BigDecimal.ZERO, BigDecimal.ZERO };
        this.jdbcTemplate.query("select je.entry_date, je.type_enum, je.amount, je.currency_code, je.description, je.ref_num, je.reversed, "
                + "je.manual_entry, je.office_id, o.name as office_name, a.gl_code, a.name as gl_name, u.username, u.firstname, u.lastname "
                + "from acc_gl_journal_entry je join acc_gl_account a on a.id = je.account_id left join m_office o on o.id = je.office_id "
                + "left join m_appuser u on u.id = je.created_by where je.transaction_id = ? order by je.id", rs -> {
                    final boolean debit = rs.getInt("type_enum") == 2;
                    final BigDecimal amount = rs.getBigDecimal("amount");
                    if (lines.isEmpty()) {
                        office[0] = JdbcSupport.getLong(rs, "office_id");
                        voucher.put("transactionId", transactionId);
                        voucher.put("date", PrintFormat.date(JdbcSupport.getLocalDate(rs, "entry_date")));
                        voucher.put("currency", rs.getString("currency_code"));
                        voucher.put("reference", text(rs.getString("ref_num")));
                        voucher.put("description", text(rs.getString("description")));
                        voucher.put("manual", rs.getBoolean("manual_entry"));
                        voucher.put("reversed", rs.getBoolean("reversed"));
                        data.put("office", Map.of("name", text(rs.getString("office_name"))));
                        data.put("madeBy", user(rs));
                    }
                    totals[debit ? 0 : 1] = totals[debit ? 0 : 1].add(amount);
                    final Map<String, Object> line = new LinkedHashMap<>();
                    line.put("glCode", text(rs.getString("gl_code")));
                    line.put("glName", text(rs.getString("gl_name")));
                    line.put("debit", debit ? PrintFormat.money(amount) : "");
                    line.put("credit", debit ? "" : PrintFormat.money(amount));
                    lines.add(line);
                }, transactionId);
        if (lines.isEmpty()) {
            return Optional.empty();
        }
        voucher.put("totalDebit", PrintFormat.money(totals[0]));
        voucher.put("totalCredit", PrintFormat.money(totals[1]));
        voucher.put("amountInWords", PrintFormat.words(totals[0]));
        data.put("voucher", voucher);
        data.put("lines", lines);
        return Optional.of(new Printable(office[0], null, true, data));
    }

    /** A fixed or recurring deposit's certificate; any other account is returned too, for the caller to refuse. */
    public Optional<Printable> deposit(final Long savingsId) {
        return this.jdbcTemplate.query("select s.id, s.account_no, s.deposit_type_enum, s.currency_code, s.nominal_annual_interest_rate, "
                + "s.activatedon_date, p.name as product_name, d.deposit_amount, d.maturity_amount, d.maturity_date, d.deposit_period, "
                + "d.deposit_period_frequency_enum, coalesce(c.office_id, g.office_id) as office_id, o.name as office_name, "
                + "c.display_name as client_name, c.account_no as client_no, g.display_name as group_name from m_savings_account s "
                + "join m_savings_product p on p.id = s.product_id left join m_deposit_account_term_and_preclosure d "
                + "on d.savings_account_id = s.id " + String.format(HOLDER, "s") + "where s.id = ?", (rs, rowNum) -> {
                    final Map<String, Object> data = new LinkedHashMap<>();
                    final Map<String, Object> deposit = new LinkedHashMap<>();
                    final BigDecimal amount = rs.getBigDecimal("deposit_amount");
                    final int depositType = rs.getInt("deposit_type_enum");
                    deposit.put("number", text(rs.getString("account_no")));
                    deposit.put("product", text(rs.getString("product_name")));
                    deposit.put("kind", accountKind(depositType));
                    deposit.put("currency", rs.getString("currency_code"));
                    deposit.put("amount", PrintFormat.money(amount));
                    deposit.put("amountInWords", PrintFormat.words(amount));
                    final BigDecimal rate = rs.getBigDecimal("nominal_annual_interest_rate");
                    deposit.put("interestRate", rate == null ? "" : rate.setScale(2, java.math.RoundingMode.HALF_UP).toPlainString());
                    deposit.put("term", term(JdbcSupport.getInteger(rs, "deposit_period"),
                            JdbcSupport.getInteger(rs, "deposit_period_frequency_enum")));
                    deposit.put("startDate", PrintFormat.date(JdbcSupport.getLocalDate(rs, "activatedon_date")));
                    deposit.put("maturityDate", PrintFormat.date(JdbcSupport.getLocalDate(rs, "maturity_date")));
                    final BigDecimal maturity = rs.getBigDecimal("maturity_amount");
                    deposit.put("maturityAmount", PrintFormat.money(maturity));
                    deposit.put("maturityAmountInWords", PrintFormat.words(maturity));
                    data.put("deposit", deposit);
                    holder(rs, data);
                    data.put("holders", holders(rs.getLong("id"), rs));
                    return new Printable(JdbcSupport.getLong(rs, "office_id"), depositType,
                            JdbcSupport.getLocalDate(rs, "activatedon_date") != null, data);
                }, savingsId).stream().findFirst();
    }

    /** The account's primary holder first, then its joint holders in the order they were added. */
    private List<Map<String, Object>> holders(final Long savingsId, final ResultSet rs) throws SQLException {
        final List<Map<String, Object>> holders = new ArrayList<>();
        final String primary = rs.getString("client_name") != null ? rs.getString("client_name") : rs.getString("group_name");
        if (primary != null) {
            holders.add(Map.of("name", primary));
        }
        for (final String name : this.jdbcTemplate.queryForList("select c.display_name from m_savings_account_party p "
                + "join m_client c on c.id = p.client_id where p.savings_account_id = ? and p.party_role = 'JOINT_HOLDER' "
                + "and p.is_active = true order by p.id", String.class, savingsId)) {
            holders.add(Map.of("name", name));
        }
        return holders;
    }

    private static void holder(final ResultSet rs, final Map<String, Object> data) throws SQLException {
        final String client = rs.getString("client_name");
        data.put("client",
                Map.of("name", text(client != null ? client : rs.getString("group_name")), "number", text(rs.getString("client_no"))));
        data.put("office", Map.of("name", text(rs.getString("office_name"))));
    }

    private static void payment(final ResultSet rs, final Map<String, Object> transaction) throws SQLException {
        transaction.put("paymentType", text(rs.getString("payment_type")));
        transaction.put("receiptNumber", text(rs.getString("receipt_number")));
        transaction.put("chequeNumber", text(rs.getString("check_number")));
    }

    private static Map<String, Object> user(final ResultSet rs) throws SQLException {
        final String name = (text(rs.getString("firstname")) + " " + text(rs.getString("lastname"))).trim();
        return Map.of("username", text(rs.getString("username")), "name", name);
    }

    static String savingsType(final int type) {
        return words(SavingsAccountTransactionType.fromInt(type).name());
    }

    static String loanType(final int type) {
        return words(LoanTransactionType.fromInt(type).name());
    }

    static String accountKind(final int depositType) {
        return depositType == FIXED_DEPOSIT ? "Fixed deposit" : depositType == RECURRING_DEPOSIT ? "Recurring deposit" : "Savings";
    }

    static String term(final Integer period, final Integer frequency) {
        if (period == null) {
            return "";
        }
        final String unit = frequency == null ? "" : switch (frequency) {
            case 0 -> "day";
            case 1 -> "week";
            case 2 -> "month";
            case 3 -> "year";
            default -> "";
        };
        return unit.isEmpty() ? String.valueOf(period) : period + " " + unit + (period == 1 ? "" : "s");
    }

    /** DEPOSIT_TO_SAVINGS as "Deposit to savings". */
    private static String words(final String constant) {
        final String text = constant.toLowerCase(Locale.ROOT).replace('_', ' ');
        return Character.toUpperCase(text.charAt(0)) + text.substring(1);
    }

    private static String text(final String value) {
        return value == null ? "" : value;
    }

    private static void setLong(final PreparedStatement ps, final int index, final Long value) throws SQLException {
        if (value == null) {
            ps.setNull(index, Types.BIGINT);
        } else {
            ps.setLong(index, value);
        }
    }
}
