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
package org.apache.fineract.portfolio.savings.overdraft;

import java.math.BigDecimal;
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
import org.springframework.stereotype.Component;

/** Overdraft facilities, their changes, and the savings account facts they act on. */
@Component
@RequiredArgsConstructor
public class OverdraftFacilityStore {

    private final JdbcTemplate jdbcTemplate;

    static LocalDateTime now() {
        return LocalDateTime.now(ZoneOffset.UTC);
    }

    public record Facility(Long id, Long savingsId, String facilityType, BigDecimal limit, BigDecimal interestRate, LocalDate startDate,
            LocalDate expiryDate, LocalDate reviewDate, BigDecimal minRepaymentPercent, BigDecimal minRepaymentAmount, Integer billingDay,
            Integer paymentDueDays, String status, LocalDate endedOn, String endReason, String createdBy, LocalDateTime createdAt,
            String updatedBy, LocalDateTime updatedAt) {
    }

    private static final String COLUMNS = "f.id, f.savings_id, f.facility_type, f.limit_amount, f.interest_rate, f.start_date, f.expiry_date, "
            + "f.review_date, f.min_repayment_percent, f.min_repayment_amount, f.billing_day, f.payment_due_days, f.status, f.ended_on, "
            + "f.end_reason, cu.username as created_by, f.created_at, uu.username as updated_by, f.updated_at from "
            + "m_savings_overdraft_facility f left join m_appuser cu on cu.id = f.created_by left join m_appuser uu on uu.id = f.updated_by ";

    private static Facility facility(final ResultSet rs) throws SQLException {
        return new Facility(rs.getLong("id"), rs.getLong("savings_id"), rs.getString("facility_type"), rs.getBigDecimal("limit_amount"),
                rs.getBigDecimal("interest_rate"), JdbcSupport.getLocalDate(rs, "start_date"), JdbcSupport.getLocalDate(rs, "expiry_date"),
                JdbcSupport.getLocalDate(rs, "review_date"), rs.getBigDecimal("min_repayment_percent"),
                rs.getBigDecimal("min_repayment_amount"), JdbcSupport.getInteger(rs, "billing_day"),
                JdbcSupport.getInteger(rs, "payment_due_days"), rs.getString("status"), JdbcSupport.getLocalDate(rs, "ended_on"),
                rs.getString("end_reason"), rs.getString("created_by"), rs.getObject("created_at", LocalDateTime.class),
                rs.getString("updated_by"), rs.getObject("updated_at", LocalDateTime.class));
    }

    public Optional<Facility> facility(final Long savingsId) {
        return this.jdbcTemplate.query("select " + COLUMNS + "where f.savings_id = ?", (rs, n) -> facility(rs), savingsId).stream()
                .findFirst();
    }

    /** The office of the account a facility is on: its client's, else its group's. */
    private static final String FACILITY_OFFICE = "(select coalesce(sc.office_id, sg.office_id) from m_savings_account ss left join "
            + "m_client sc on sc.id = ss.client_id left join m_group sg on sg.id = ss.group_id where ss.id = f.savings_id)";

    /**
     * Facilities on accounts of the offices {@code officePattern} matches (see {@link OfficeScope}); with
     * {@code officeId}, only that office and the offices under it.
     */
    public List<Facility> facilities(final String status, final Long officeId, final int limit, final String officePattern) {
        final StringBuilder where = new StringBuilder("where 1 = 1").append(OfficeScope.within(FACILITY_OFFICE));
        final List<Object> args = new ArrayList<>();
        args.add(officePattern);
        if (status != null) {
            where.append(" and f.status = ?");
            args.add(status);
        }
        if (officeId != null) {
            where.append(OfficeScope.under(FACILITY_OFFICE));
            args.add(officeId);
        }
        return this.jdbcTemplate.query(
                "select " + COLUMNS + where + " order by f.expiry_date, f.id limit " + Math.max(1, Math.min(limit, 500)),
                (rs, n) -> facility(rs), args.toArray());
    }

    /** ACTIVE facilities whose expiry date has passed: the expiry job ends them. */
    public List<Long> dueToExpire(final LocalDate today) {
        return this.jdbcTemplate.queryForList(
                "select savings_id from m_savings_overdraft_facility where status = 'ACTIVE' and expiry_date < ? " + "order by savings_id",
                Long.class, today);
    }

    public void lockSavings(final Long savingsId) {
        this.jdbcTemplate.queryForList("select id from m_savings_account where id = ? for update", Long.class, savingsId);
    }

    public void insert(final Long savingsId, final OverdraftTerms t, final Long by) {
        this.jdbcTemplate.update(
                "insert into m_savings_overdraft_facility (savings_id, facility_type, limit_amount, interest_rate, start_date, "
                        + "expiry_date, review_date, min_repayment_percent, min_repayment_amount, billing_day, payment_due_days, status, created_by, "
                        + "created_at, updated_by, updated_at) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'ACTIVE', ?, ?, ?, ?)",
                savingsId, t.facilityType(), t.limit(), t.interestRate(), t.startDate(), t.expiryDate(), t.reviewDate(),
                t.minRepaymentPercent(), t.minRepaymentAmount(), t.billingDay(), t.paymentDueDays(), by, now(), by, now());
    }

    /** New terms on an existing row: a re-grant (status back to ACTIVE) or an adjustment. */
    public void updateTerms(final Long savingsId, final OverdraftTerms t, final Long by) {
        this.jdbcTemplate.update(
                "update m_savings_overdraft_facility set facility_type = ?, limit_amount = ?, interest_rate = ?, start_date = ?, "
                        + "expiry_date = ?, review_date = ?, min_repayment_percent = ?, min_repayment_amount = ?, billing_day = ?, payment_due_days = ?, "
                        + "status = 'ACTIVE', ended_on = null, end_reason = null, updated_by = ?, updated_at = ? where savings_id = ?",
                t.facilityType(), t.limit(), t.interestRate(), t.startDate(), t.expiryDate(), t.reviewDate(), t.minRepaymentPercent(),
                t.minRepaymentAmount(), t.billingDay(), t.paymentDueDays(), by, now(), savingsId);
    }

    public void end(final Long savingsId, final String status, final LocalDate endedOn, final String reason, final Long by) {
        this.jdbcTemplate
                .update("update m_savings_overdraft_facility set status = ?, ended_on = ?, end_reason = ?, updated_by = ?, updated_at = ? "
                        + "where savings_id = ?", status, endedOn, reason, by, now(), savingsId);
    }

    public void recordChange(final Long savingsId, final String field, final Object before, final Object after, final String note,
            final Long by) {
        this.jdbcTemplate.update(
                "insert into m_savings_overdraft_change (savings_id, field, old_value, new_value, note, changed_by, "
                        + "changed_at) values (?, ?, ?, ?, ?, ?, ?)",
                savingsId, field, before == null ? null : before.toString(), after == null ? null : after.toString(), note, by, now());
    }

    public record Change(String field, String oldValue, String newValue, String note, String changedBy, LocalDateTime changedAt) {
    }

    public List<Change> changes(final Long savingsId) {
        return this.jdbcTemplate.query(
                "select x.field, x.old_value, x.new_value, x.note, u.username, x.changed_at from "
                        + "m_savings_overdraft_change x left join m_appuser u on u.id = x.changed_by where x.savings_id = ? order by x.id",
                (rs, n) -> new Change(rs.getString("field"), rs.getString("old_value"), rs.getString("new_value"), rs.getString("note"),
                        rs.getString("username"), rs.getObject("changed_at", LocalDateTime.class)),
                savingsId);
    }

    // ----- the savings account

    /**
     * What a facility needs to know about its account.
     *
     * @param depositType
     *            100 savings, 200 fixed deposit, 300 recurring deposit
     */
    public record Account(Long id, String accountNo, Long clientId, String clientName, Long officeId, String currencyCode, int decimals,
            int status, int depositType, boolean allowOverdraft, BigDecimal overdraftLimit, BigDecimal overdraftRate, BigDecimal balance) {
    }

    public Optional<Account> account(final Long savingsId) {
        return this.jdbcTemplate.query("select s.id, s.account_no, s.client_id, c.display_name, coalesce(c.office_id, g.office_id) as "
                + "office_id, s.currency_code, s.currency_digits, s.status_enum, s.deposit_type_enum, s.allow_overdraft, s.overdraft_limit, "
                + "s.nominal_annual_interest_rate_overdraft, s.account_balance_derived from m_savings_account s left join m_client c on "
                + "c.id = s.client_id left join m_group g on g.id = s.group_id where s.id = ?",
                (rs, n) -> new Account(rs.getLong("id"), rs.getString("account_no"), JdbcSupport.getLong(rs, "client_id"),
                        rs.getString("display_name"), JdbcSupport.getLong(rs, "office_id"), rs.getString("currency_code"),
                        rs.getInt("currency_digits"), rs.getInt("status_enum"), rs.getInt("deposit_type_enum"),
                        rs.getBoolean("allow_overdraft"), rs.getBigDecimal("overdraft_limit"),
                        rs.getBigDecimal("nominal_annual_interest_rate_overdraft"), rs.getBigDecimal("account_balance_derived")),
                savingsId).stream().findFirst();
    }

    /**
     * Sets what the account's own overdraft rules read (whether it may go overdrawn, how far, at what rate), bumping
     * its version so a copy of the account loaded before can't be saved over it.
     */
    public void setAccountOverdraft(final Long savingsId, final boolean allow, final BigDecimal limit, final BigDecimal rate) {
        this.jdbcTemplate.update(
                "update m_savings_account set allow_overdraft = ?, overdraft_limit = ?, nominal_annual_interest_rate_overdraft "
                        + "= coalesce(?, nominal_annual_interest_rate_overdraft), version = version + 1 where id = ?",
                allow, limit, rate, savingsId);
    }

    /**
     * Non-reversed transactions that move the balance, oldest first: what the account's position is worked out from.
     */
    public List<OverdraftPosition.Movement> movements(final Long savingsId) {
        return this.jdbcTemplate.query("select transaction_date, transaction_type_enum, amount, running_balance_derived from "
                + "m_savings_account_transaction where savings_account_id = ? and is_reversed = false and transaction_type_enum not in (20, 21) "
                + "order by transaction_date, id",
                (rs, n) -> new OverdraftPosition.Movement(JdbcSupport.getLocalDate(rs, "transaction_date"),
                        rs.getInt("transaction_type_enum"), rs.getBigDecimal("amount"), rs.getBigDecimal("running_balance_derived")),
                savingsId);
    }
}
