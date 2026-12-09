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
package org.apache.fineract.portfolio.creditarrangement;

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
 * Credit arrangements, the accounts linked to them, the changes to their terms, and the facts their usage is worked out
 * from.
 */
@Component
@RequiredArgsConstructor
public class CreditArrangementStore {

    private final JdbcTemplate jdbcTemplate;

    static LocalDateTime now() {
        return LocalDateTime.now(ZoneOffset.UTC);
    }

    public record Arrangement(Long id, Long clientId, String clientName, Long groupId, String groupName, Long officeId, String currencyCode,
            BigDecimal amount, String exposureType, LocalDate startDate, LocalDate expiryDate, String status, String notes,
            String submittedBy, LocalDateTime submittedAt, String decidedBy, LocalDateTime decidedAt, String decisionNote, String closedBy,
            LocalDateTime closedAt) {
    }

    private static final String COLUMNS = "a.id, a.client_id, c.display_name as client_name, a.group_id, g.display_name as group_name, "
            + "coalesce(c.office_id, g.office_id) as office_id, a.currency_code, a.amount, a.exposure_type, a.start_date, a.expiry_date, "
            + "a.status, a.notes, su.username as submitted_by, a.submitted_at, du.username as decided_by, a.decided_at, a.decision_note, "
            + "cu.username as closed_by, a.closed_at from m_credit_arrangement a left join m_client c on c.id = a.client_id left join "
            + "m_group g on g.id = a.group_id left join m_appuser su on su.id = a.submitted_by left join m_appuser du on "
            + "du.id = a.decided_by left join m_appuser cu on cu.id = a.closed_by ";

    private static Arrangement arrangement(final ResultSet rs) throws SQLException {
        return new Arrangement(rs.getLong("id"), JdbcSupport.getLong(rs, "client_id"), rs.getString("client_name"),
                JdbcSupport.getLong(rs, "group_id"), rs.getString("group_name"), JdbcSupport.getLong(rs, "office_id"),
                rs.getString("currency_code"), rs.getBigDecimal("amount"), rs.getString("exposure_type"),
                JdbcSupport.getLocalDate(rs, "start_date"), JdbcSupport.getLocalDate(rs, "expiry_date"), rs.getString("status"),
                rs.getString("notes"), rs.getString("submitted_by"), rs.getObject("submitted_at", LocalDateTime.class),
                rs.getString("decided_by"), rs.getObject("decided_at", LocalDateTime.class), rs.getString("decision_note"),
                rs.getString("closed_by"), rs.getObject("closed_at", LocalDateTime.class));
    }

    public Optional<Arrangement> arrangement(final Long id) {
        return this.jdbcTemplate.query("select " + COLUMNS + "where a.id = ?", (rs, n) -> arrangement(rs), id).stream().findFirst();
    }

    /** Arrangements of clients and groups of the offices {@code officePattern} matches (see {@link OfficeScope}). */
    public List<Arrangement> arrangements(final Long clientId, final Long groupId, final String status, final int limit,
            final String officePattern) {
        final StringBuilder where = new StringBuilder("where 1 = 1").append(OfficeScope.within("coalesce(c.office_id, g.office_id)"));
        final List<Object> args = new ArrayList<>();
        args.add(officePattern);
        if (clientId != null) {
            where.append(" and a.client_id = ?");
            args.add(clientId);
        }
        if (groupId != null) {
            where.append(" and a.group_id = ?");
            args.add(groupId);
        }
        if (status != null) {
            where.append(" and a.status = ?");
            args.add(status);
        }
        return this.jdbcTemplate.query("select " + COLUMNS + where + " order by a.id desc limit " + Math.max(1, Math.min(limit, 1000)),
                (rs, n) -> arrangement(rs), args.toArray());
    }

    public Long insert(final Long clientId, final Long groupId, final String currency, final BigDecimal amount, final String exposureType,
            final LocalDate start, final LocalDate expiry, final String notes, final Long by) {
        return insert(
                "insert into m_credit_arrangement (client_id, group_id, currency_code, amount, exposure_type, start_date, expiry_date, "
                        + "status, notes, submitted_by, submitted_at) values (?, ?, ?, ?, ?, ?, ?, 'PENDING', ?, ?, ?)",
                clientId, groupId, currency, amount, exposureType, start, expiry, notes, by, now());
    }

    public void lock(final Long id) {
        this.jdbcTemplate.queryForList("select id from m_credit_arrangement where id = ? for update", Long.class, id);
    }

    public void updateTerms(final Long id, final BigDecimal amount, final LocalDate expiry, final String notes) {
        this.jdbcTemplate.update("update m_credit_arrangement set amount = ?, expiry_date = ?, notes = ? where id = ?", amount, expiry,
                notes, id);
    }

    public void decide(final Long id, final String status, final String note, final Long by) {
        this.jdbcTemplate.update(
                "update m_credit_arrangement set status = ?, decision_note = ?, decided_by = ?, decided_at = ? where id = ?", status, note,
                by, now(), id);
    }

    public void close(final Long id, final String note, final Long by) {
        this.jdbcTemplate.update("update m_credit_arrangement set status = 'CLOSED', decision_note = coalesce(?, decision_note), "
                + "closed_by = ?, closed_at = ? where id = ?", note, by, now(), id);
    }

    public void recordChange(final Long id, final String field, final Object before, final Object after, final String note, final Long by) {
        this.jdbcTemplate.update(
                "insert into m_credit_arrangement_change (arrangement_id, field, old_value, new_value, note, changed_by, "
                        + "changed_at) values (?, ?, ?, ?, ?, ?, ?)",
                id, field, before == null ? null : before.toString(), after == null ? null : after.toString(), note, by, now());
    }

    public record Change(String field, String oldValue, String newValue, String note, String changedBy, LocalDateTime changedAt) {
    }

    public List<Change> changes(final Long id) {
        return this.jdbcTemplate.query("select x.field, x.old_value, x.new_value, x.note, u.username, x.changed_at from "
                + "m_credit_arrangement_change x left join m_appuser u on u.id = x.changed_by where x.arrangement_id = ? order by x.id",
                (rs, n) -> new Change(rs.getString("field"), rs.getString("old_value"), rs.getString("new_value"), rs.getString("note"),
                        rs.getString("username"), rs.getObject("changed_at", LocalDateTime.class)),
                id);
    }

    // ----- linked accounts

    /**
     * An account linked to an arrangement, with what its usage is worked out from. A loan: its status (100 submitted,
     * 200 approved, 300 active, above that closed in one way or another), its approved, disbursed and outstanding
     * principal, and whether its product disburses in tranches. A savings account: its status, overdraft limit and
     * balance.
     */
    public record LinkedAccount(Long linkId, Long loanId, Long savingsId, String accountNo, String currencyCode, Long clientId,
            Long groupId, int status, BigDecimal approvedPrincipal, BigDecimal disbursedPrincipal, BigDecimal outstandingPrincipal,
            boolean multiTranche, boolean allowOverdraft, BigDecimal overdraftLimit, BigDecimal balance, String linkedBy,
            LocalDateTime linkedAt) {
    }

    private static final String LINKED = "select l.id as link_id, l.loan_id, l.savings_id, coalesce(ln.account_no, s.account_no) as account_no, "
            + "coalesce(ln.currency_code, s.currency_code) as currency_code, coalesce(ln.client_id, s.client_id) as client_id, "
            + "coalesce(ln.group_id, s.group_id) as group_id, coalesce(ln.loan_status_id, s.status_enum) as status, ln.approved_principal, "
            + "ln.principal_disbursed_derived, ln.principal_outstanding_derived, lp.allow_multiple_disbursals, s.allow_overdraft, "
            + "s.overdraft_limit, s.account_balance_derived, u.username as linked_by, l.linked_at from m_credit_arrangement_account l "
            + "left join m_loan ln on ln.id = l.loan_id left join m_product_loan lp on lp.id = ln.product_id left join m_savings_account s "
            + "on s.id = l.savings_id left join m_appuser u on u.id = l.linked_by ";

    private static LinkedAccount linked(final ResultSet rs) throws SQLException {
        return new LinkedAccount(rs.getLong("link_id"), JdbcSupport.getLong(rs, "loan_id"), JdbcSupport.getLong(rs, "savings_id"),
                rs.getString("account_no"), rs.getString("currency_code"), JdbcSupport.getLong(rs, "client_id"),
                JdbcSupport.getLong(rs, "group_id"), rs.getInt("status"), rs.getBigDecimal("approved_principal"),
                rs.getBigDecimal("principal_disbursed_derived"), rs.getBigDecimal("principal_outstanding_derived"),
                rs.getBoolean("allow_multiple_disbursals"), rs.getBoolean("allow_overdraft"), rs.getBigDecimal("overdraft_limit"),
                rs.getBigDecimal("account_balance_derived"), rs.getString("linked_by"), rs.getObject("linked_at", LocalDateTime.class));
    }

    public List<LinkedAccount> linkedAccounts(final Long arrangementId) {
        return this.jdbcTemplate.query(LINKED + "where l.arrangement_id = ? order by l.id", (rs, n) -> linked(rs), arrangementId);
    }

    public Optional<LinkedAccount> link(final Long linkId) {
        return this.jdbcTemplate.query(LINKED + "where l.id = ?", (rs, n) -> linked(rs), linkId).stream().findFirst();
    }

    public Optional<Long> arrangementOfLoan(final Long loanId) {
        return this.jdbcTemplate
                .queryForList("select arrangement_id from m_credit_arrangement_account where loan_id = ?", Long.class, loanId).stream()
                .findFirst();
    }

    public Optional<Long> arrangementOfSavings(final Long savingsId) {
        return this.jdbcTemplate
                .queryForList("select arrangement_id from m_credit_arrangement_account where savings_id = ?", Long.class, savingsId)
                .stream().findFirst();
    }

    public Long insertLink(final Long arrangementId, final Long loanId, final Long savingsId, final Long by) {
        return insert(
                "insert into m_credit_arrangement_account (arrangement_id, loan_id, savings_id, linked_by, linked_at) values (?, ?, ?, "
                        + "?, ?)",
                arrangementId, loanId, savingsId, by, now());
    }

    public void deleteLink(final Long linkId) {
        this.jdbcTemplate.update("delete from m_credit_arrangement_account where id = ?", linkId);
    }

    /** An account that could be linked: who holds it, its currency and status. */
    public record AccountFacts(Long id, String accountNo, Long clientId, Long groupId, String currencyCode, int status) {
    }

    public Optional<AccountFacts> loan(final Long loanId) {
        return this.jdbcTemplate
                .query("select id, account_no, client_id, group_id, currency_code, loan_status_id from m_loan where id = ?",
                        (rs, n) -> new AccountFacts(rs.getLong("id"), rs.getString("account_no"), JdbcSupport.getLong(rs, "client_id"),
                                JdbcSupport.getLong(rs, "group_id"), rs.getString("currency_code"), rs.getInt("loan_status_id")),
                        loanId)
                .stream().findFirst();
    }

    public Optional<AccountFacts> savings(final Long savingsId) {
        return this.jdbcTemplate
                .query("select id, account_no, client_id, group_id, currency_code, status_enum from m_savings_account where " + "id = ?",
                        (rs, n) -> new AccountFacts(rs.getLong("id"), rs.getString("account_no"), JdbcSupport.getLong(rs, "client_id"),
                                JdbcSupport.getLong(rs, "group_id"), rs.getString("currency_code"), rs.getInt("status_enum")),
                        savingsId)
                .stream().findFirst();
    }

    /** Whether a client belongs to a group: an account of a member can draw on the group's arrangement. */
    public boolean memberOf(final Long clientId, final Long groupId) {
        return !this.jdbcTemplate
                .queryForList("select client_id from m_group_client where client_id = ? and group_id = ?", Long.class, clientId, groupId)
                .isEmpty();
    }

    public record HolderFacts(Long officeId, int status, String name) {
    }

    public Optional<HolderFacts> client(final Long clientId) {
        return this.jdbcTemplate.query("select office_id, status_enum, display_name from m_client where id = ?",
                (rs, n) -> new HolderFacts(rs.getLong("office_id"), rs.getInt("status_enum"), rs.getString("display_name")), clientId)
                .stream().findFirst();
    }

    public Optional<HolderFacts> group(final Long groupId) {
        return this.jdbcTemplate.query("select office_id, status_enum, display_name from m_group where id = ?",
                (rs, n) -> new HolderFacts(rs.getLong("office_id"), rs.getInt("status_enum"), rs.getString("display_name")), groupId)
                .stream().findFirst();
    }

    public boolean currencyInUse(final String code) {
        return !this.jdbcTemplate.queryForList("select code from m_organisation_currency where code = ?", String.class, code).isEmpty();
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
