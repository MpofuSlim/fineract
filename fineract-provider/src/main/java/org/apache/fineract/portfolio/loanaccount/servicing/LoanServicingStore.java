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
package org.apache.fineract.portfolio.loanaccount.servicing;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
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

/** Loan income locks, security cover rules and declared guarantees, cost caps, and the loan facts they act on. */
@Component
@RequiredArgsConstructor
public class LoanServicingStore {

    private final JdbcTemplate jdbcTemplate;

    static LocalDateTime now() {
        return LocalDateTime.now(ZoneOffset.UTC);
    }

    public record Loan(Long id, String accountNo, Long productId, String productName, int status, boolean npa, String currencyCode,
            Long clientId, Long officeId, BigDecimal proposedPrincipal, BigDecimal approvedPrincipal, BigDecimal principalDisbursed,
            BigDecimal interestCharged, BigDecimal feesCharged, BigDecimal penaltiesCharged) {

        /** The principal security is measured against: what was disbursed, else approved, else proposed. */
        public BigDecimal principal() {
            if (this.principalDisbursed != null && this.principalDisbursed.signum() > 0) {
                return this.principalDisbursed;
            }
            return this.approvedPrincipal != null && this.approvedPrincipal.signum() > 0 ? this.approvedPrincipal : this.proposedPrincipal;
        }
    }

    public Optional<Loan> loan(final Long loanId) {
        return this.jdbcTemplate.query("select l.id, l.account_no, l.product_id, p.name as product_name, l.loan_status_id, l.is_npa, "
                + "l.currency_code, l.client_id, coalesce(c.office_id, g.office_id) as office_id, l.principal_amount_proposed, "
                + "l.approved_principal, l.principal_disbursed_derived, l.interest_charged_derived, l.fee_charges_charged_derived, "
                + "l.penalty_charges_charged_derived from m_loan l join m_product_loan p on p.id = l.product_id left join m_client c on "
                + "c.id = l.client_id left join m_group g on g.id = l.group_id where l.id = ?",
                (rs, n) -> new Loan(rs.getLong("id"), rs.getString("account_no"), rs.getLong("product_id"), rs.getString("product_name"),
                        rs.getInt("loan_status_id"), rs.getBoolean("is_npa"), rs.getString("currency_code"),
                        JdbcSupport.getLong(rs, "client_id"), JdbcSupport.getLong(rs, "office_id"), zero(rs, "principal_amount_proposed"),
                        zero(rs, "approved_principal"), zero(rs, "principal_disbursed_derived"), zero(rs, "interest_charged_derived"),
                        zero(rs, "fee_charges_charged_derived"), zero(rs, "penalty_charges_charged_derived")),
                loanId).stream().findFirst();
    }

    private static BigDecimal zero(final ResultSet rs, final String column) throws SQLException {
        final BigDecimal value = rs.getBigDecimal(column);
        return value == null ? BigDecimal.ZERO : value;
    }

    public Optional<Long> productOfLoan(final Long loanId) {
        return this.jdbcTemplate.queryForList("select product_id from m_loan where id = ?", Long.class, loanId).stream().findFirst();
    }

    /** Whether the product has a security cover rule or a cost cap: one cheap question asked on every approval. */
    public boolean hasLoanRules(final Long productId) {
        final Integer rules = this.jdbcTemplate.queryForObject(
                "select (select count(*) from m_loan_product_security_cover where "
                        + "product_id = ?) + (select count(*) from m_loan_product_cost_cap where product_id = ?)",
                Integer.class, productId, productId);
        return rules != null && rules > 0;
    }

    public Optional<String> productName(final Long productId) {
        return this.jdbcTemplate.queryForList("select name from m_product_loan where id = ?", String.class, productId).stream().findFirst();
    }

    public void lockLoan(final Long loanId) {
        this.jdbcTemplate.queryForList("select id from m_loan where id = ? for update", Long.class, loanId);
    }

    public void lockProduct(final Long productId) {
        this.jdbcTemplate.queryForList("select id from m_product_loan where id = ? for update", Long.class, productId);
    }

    // ---- income locks --------------------------------------------------------------------------------------------

    public record IncomeLock(Long id, Long loanId, String accountNo, LocalDateTime lockedAt, String lockedBy, String lockReason,
            LocalDateTime unlockedAt, String unlockedBy, String unlockReason) {
    }

    private static final String LOCK_COLUMNS = "k.id, k.loan_id, l.account_no, k.locked_at, lu.username as locked_by, k.lock_reason, "
            + "k.unlocked_at, uu.username as unlocked_by, k.unlock_reason from m_loan_income_lock k join m_loan l on l.id = k.loan_id "
            + "left join m_appuser lu on lu.id = k.locked_by left join m_appuser uu on uu.id = k.unlocked_by ";

    private static IncomeLock incomeLock(final ResultSet rs) throws SQLException {
        return new IncomeLock(rs.getLong("id"), rs.getLong("loan_id"), rs.getString("account_no"),
                rs.getObject("locked_at", LocalDateTime.class), rs.getString("locked_by"), rs.getString("lock_reason"),
                rs.getObject("unlocked_at", LocalDateTime.class), rs.getString("unlocked_by"), rs.getString("unlock_reason"));
    }

    public Optional<IncomeLock> openLock(final Long loanId) {
        return this.jdbcTemplate
                .query("select " + LOCK_COLUMNS + "where k.loan_id = ? and k.unlocked_at is null", (rs, n) -> incomeLock(rs), loanId)
                .stream().findFirst();
    }

    public List<IncomeLock> locks(final Long loanId) {
        return this.jdbcTemplate.query("select " + LOCK_COLUMNS + "where k.loan_id = ? order by k.locked_at desc, k.id desc",
                (rs, n) -> incomeLock(rs), loanId);
    }

    /** The office of the loan {@code loanIdColumn} names: its client's, else its group's. */
    private static String loanOffice(final String loanIdColumn) {
        return "(select coalesce(sc.office_id, sg.office_id) from m_loan sl left join m_client sc on sc.id = sl.client_id left join "
                + "m_group sg on sg.id = sl.group_id where sl.id = " + loanIdColumn + ")";
    }

    /**
     * Open income locks on loans of the offices {@code officePattern} matches (see {@link OfficeScope}); with
     * {@code officeId}, only that office and the offices under it. Oldest first.
     */
    public List<IncomeLock> openLocks(final Long officeId, final int limit, final String officePattern) {
        final List<Object> args = new ArrayList<>();
        String office = OfficeScope.within(loanOffice("k.loan_id"));
        args.add(officePattern);
        if (officeId != null) {
            office += OfficeScope.under(loanOffice("k.loan_id"));
            args.add(officeId);
        }
        return this.jdbcTemplate.query("select " + LOCK_COLUMNS + "where k.unlocked_at is null" + office
                + " order by k.locked_at, k.id limit " + Math.max(1, Math.min(limit, 500)), (rs, n) -> incomeLock(rs), args.toArray());
    }

    public void insertLock(final Long loanId, final String reason, final Long by) {
        this.jdbcTemplate.update("insert into m_loan_income_lock (loan_id, locked_at, locked_by, lock_reason) values (?, ?, ?, ?)", loanId,
                now(), by, reason);
    }

    public void closeLock(final Long lockId, final String reason, final Long by) {
        this.jdbcTemplate.update("update m_loan_income_lock set unlocked_at = ?, unlocked_by = ?, unlock_reason = ? where id = ?", now(),
                by, reason, lockId);
    }

    /** Marks the loan non-performing, or not: accruals skip a non-performing loan. Bumps its version. */
    public void setNpa(final Long loanId, final boolean npa, final Long by) {
        this.jdbcTemplate.update(
                "update m_loan set is_npa = ?, version = version + 1, last_modified_by = ?, last_modified_on_utc = ? " + "where id = ?",
                npa, by, java.time.OffsetDateTime.now(ZoneOffset.UTC), loanId);
    }

    // ---- security cover ------------------------------------------------------------------------------------------

    public record CoverRule(Long productId, BigDecimal coverPercent, BigDecimal minGuaranteePercent, BigDecimal minCollateralPercent,
            String note, String updatedBy, LocalDateTime updatedAt) {
    }

    public Optional<CoverRule> coverRule(final Long productId) {
        return this.jdbcTemplate.query("select r.product_id, r.cover_percent, r.min_guarantee_percent, r.min_collateral_percent, r.note, "
                + "u.username as updated_by, r.updated_at from m_loan_product_security_cover r left join m_appuser u on u.id = r.updated_by "
                + "where r.product_id = ?",
                (rs, n) -> new CoverRule(rs.getLong("product_id"), rs.getBigDecimal("cover_percent"),
                        rs.getBigDecimal("min_guarantee_percent"), rs.getBigDecimal("min_collateral_percent"), rs.getString("note"),
                        rs.getString("updated_by"), rs.getObject("updated_at", LocalDateTime.class)),
                productId).stream().findFirst();
    }

    public void upsertCoverRule(final Long productId, final BigDecimal cover, final BigDecimal minGuarantee, final BigDecimal minCollateral,
            final String note, final Long by) {
        final int updated = this.jdbcTemplate.update(
                "update m_loan_product_security_cover set cover_percent = ?, min_guarantee_percent = ?, "
                        + "min_collateral_percent = ?, note = ?, updated_by = ?, updated_at = ? where product_id = ?",
                cover, minGuarantee, minCollateral, note, by, now(), productId);
        if (updated == 0) {
            this.jdbcTemplate.update(
                    "insert into m_loan_product_security_cover (product_id, cover_percent, min_guarantee_percent, "
                            + "min_collateral_percent, note, updated_by, updated_at) values (?, ?, ?, ?, ?, ?, ?)",
                    productId, cover, minGuarantee, minCollateral, note, by, now());
        }
    }

    public int deleteCoverRule(final Long productId) {
        return this.jdbcTemplate.update("delete from m_loan_product_security_cover where product_id = ?", productId);
    }

    public record Guarantee(Long guarantorId, String name, boolean active, BigDecimal funded, BigDecimal declared, BigDecimal counted) {
    }

    /**
     * The loan's guarantors and what each covers: funds held from a guarantor's savings (Fineract's own guarantee
     * funding, what is still held), and an amount declared for a guarantor whose guarantee holds no funds. An inactive
     * guarantor covers nothing.
     */
    public List<Guarantee> guarantees(final Long loanId) {
        return this.jdbcTemplate
                .query("select g.id, coalesce(nullif(trim(concat(coalesce(g.firstname, ''), ' ', coalesce(g.lastname, ''))), ''), "
                        + "c.display_name) as name, g.is_active, (select coalesce(sum(coalesce(f.amount_remaining_derived, f.amount)), 0) from "
                        + "m_guarantor_funding_details f where f.guarantor_id = g.id and f.status_enum = 100) as funded, d.amount as declared "
                        + "from m_guarantor g left join m_client c on g.type_enum = 1 and c.id = g.entity_id left join m_guarantor_cover_amount d "
                        + "on d.guarantor_id = g.id where g.loan_id = ? order by g.id", (rs, n) -> {
                            final boolean active = rs.getBoolean("is_active");
                            final BigDecimal funded = zero(rs, "funded");
                            final BigDecimal declared = rs.getBigDecimal("declared");
                            final BigDecimal counted = active ? funded.add(declared == null ? BigDecimal.ZERO : declared) : BigDecimal.ZERO;
                            return new Guarantee(rs.getLong("id"), rs.getString("name"), active, funded, declared, counted);
                        }, loanId);
    }

    public record Collateral(Long id, String name, String reference, BigDecimal quantity, BigDecimal value, String currencyCode,
            boolean counted) {
    }

    /**
     * The collateral pledged to the loan and not released, valued at quantity times base price times the percent of
     * base value it may be lent against; only collateral in the loan's currency counts.
     */
    public List<Collateral> collateral(final Long loanId, final String loanCurrency) {
        final List<Collateral> items = new ArrayList<>(this.jdbcTemplate.query(
                "select lc.id, cm.name, ccm.reference_number, lc.quantity, lc.quantity * cm.base_price * coalesce(cm.pct_to_base, 100) / 100 "
                        + "as value, oc.code as currency_code from m_loan_collateral_management lc join m_client_collateral_management ccm on "
                        + "ccm.id = lc.client_collateral_id join m_collateral_management cm on cm.id = ccm.collateral_id left join "
                        + "m_currency oc on oc.id = cm.currency where lc.loan_id = ? and coalesce(lc.is_released, false) = false "
                        + "order by lc.id",
                (rs, n) -> new Collateral(rs.getLong("id"), rs.getString("name"), rs.getString("reference_number"),
                        rs.getBigDecimal("quantity"), zero(rs, "value"), rs.getString("currency_code"),
                        loanCurrency.equals(rs.getString("currency_code"))),
                loanId));
        items.addAll(this.jdbcTemplate.query(
                "select c.id, cv.code_value as name, c.description, c.value from m_loan_collateral c left join "
                        + "m_code_value cv on cv.id = c.type_cv_id where c.loan_id = ? order by c.id",
                (rs, n) -> new Collateral(rs.getLong("id"), rs.getString("name"), rs.getString("description"), null, zero(rs, "value"),
                        loanCurrency, true),
                loanId));
        return items;
    }

    public Optional<Long> guarantorLoan(final Long guarantorId) {
        return this.jdbcTemplate.queryForList("select loan_id from m_guarantor where id = ?", Long.class, guarantorId).stream().findFirst();
    }

    public void setDeclaredGuarantee(final Long guarantorId, final BigDecimal amount, final String note, final Long by) {
        if (amount == null) {
            this.jdbcTemplate.update("delete from m_guarantor_cover_amount where guarantor_id = ?", guarantorId);
            return;
        }
        final int updated = this.jdbcTemplate.update(
                "update m_guarantor_cover_amount set amount = ?, note = ?, updated_by = ?, updated_at = ? " + "where guarantor_id = ?",
                amount, note, by, now(), guarantorId);
        if (updated == 0) {
            this.jdbcTemplate.update(
                    "insert into m_guarantor_cover_amount (guarantor_id, amount, note, updated_by, updated_at) values " + "(?, ?, ?, ?, ?)",
                    guarantorId, amount, note, by, now());
        }
    }

    // ---- cost caps -----------------------------------------------------------------------------------------------

    public record CostCap(Long productId, BigDecimal capPercent, String note, String updatedBy, LocalDateTime updatedAt) {
    }

    public Optional<CostCap> costCap(final Long productId) {
        return this.jdbcTemplate.query(
                "select r.product_id, r.cap_percent, r.note, u.username as updated_by, r.updated_at from "
                        + "m_loan_product_cost_cap r left join m_appuser u on u.id = r.updated_by where r.product_id = ?",
                (rs, n) -> new CostCap(rs.getLong("product_id"), rs.getBigDecimal("cap_percent"), rs.getString("note"),
                        rs.getString("updated_by"), rs.getObject("updated_at", LocalDateTime.class)),
                productId).stream().findFirst();
    }

    public void upsertCostCap(final Long productId, final BigDecimal capPercent, final String note, final Long by) {
        final int updated = this.jdbcTemplate.update(
                "update m_loan_product_cost_cap set cap_percent = ?, note = ?, updated_by = ?, " + "updated_at = ? where product_id = ?",
                capPercent, note, by, now(), productId);
        if (updated == 0) {
            this.jdbcTemplate.update("insert into m_loan_product_cost_cap (product_id, cap_percent, note, updated_by, updated_at) values "
                    + "(?, ?, ?, ?, ?)", productId, capPercent, note, by, now());
        }
    }

    public int deleteCostCap(final Long productId) {
        return this.jdbcTemplate.update("delete from m_loan_product_cost_cap where product_id = ?", productId);
    }

    /** Interest on the schedule, and active fees and penalties, each net of what was waived or written off. */
    private static final String INTEREST = "(select coalesce(sum(s.interest_amount - coalesce(s.interest_waived_derived, 0) - "
            + "coalesce(s.interest_writtenoff_derived, 0)), 0) from m_loan_repayment_schedule s where s.loan_id = l.id)";
    private static final String CHARGES = "(select coalesce(sum(c.amount - coalesce(c.amount_waived_derived, 0) - "
            + "coalesce(c.amount_writtenoff_derived, 0)), 0) from m_loan_charge c where c.loan_id = l.id and c.is_active = true and "
            + "c.is_penalty = %s)";
    private static final String FEES = String.format(CHARGES, "false");
    private static final String PENALTIES = String.format(CHARGES, "true");

    public record Charged(BigDecimal interest, BigDecimal fees, BigDecimal penalties) {
    }

    /**
     * What the loan charges its borrower: interest on its schedule, fees and penalties, net of waivers and write-offs.
     */
    public Charged charged(final Long loanId) {
        return this.jdbcTemplate.queryForObject(
                "select " + INTEREST + " as interest, " + FEES + " as fees, " + PENALTIES + " as penalties from m_loan l where l.id = ?",
                (rs, n) -> new Charged(zero(rs, "interest"), zero(rs, "fees"), zero(rs, "penalties")), loanId);
    }

    public record OverCap(Long loanId, String accountNo, String productName, String currencyCode, BigDecimal principalDisbursed,
            BigDecimal capPercent, BigDecimal cap, BigDecimal interest, BigDecimal fees, BigDecimal penalties, BigDecimal charged,
            BigDecimal over) {
    }

    /**
     * Active loans, of the offices {@code officePattern} matches, whose interest, fees and penalties (net of waivers)
     * have passed their product's cost cap.
     */
    public List<OverCap> overCap(final Long productId, final int limit, final String officePattern) {
        final List<Object> args = new ArrayList<>();
        String product = OfficeScope.within(loanOffice("l.id"));
        args.add(officePattern);
        if (productId != null) {
            product += " and l.product_id = ?";
            args.add(productId);
        }
        return this.jdbcTemplate
                .query("select * from (select l.id, l.account_no, p.name, l.currency_code, coalesce(l.principal_disbursed_derived, "
                        + "0) as principal, r.cap_percent, coalesce(l.principal_disbursed_derived, 0) * r.cap_percent / 100 as cap, "
                        + INTEREST + " as interest, " + FEES + " as fees, " + PENALTIES
                        + " as penalties from m_loan l join m_product_loan p on p.id = "
                        + "l.product_id join m_loan_product_cost_cap r on r.product_id = l.product_id where l.loan_status_id = 300"
                        + product + ") x where x.interest + x.fees + x.penalties > x.cap order by x.id limit "
                        + Math.max(1, Math.min(limit, 500)), (rs, n) -> {
                            final BigDecimal cap = zero(rs, "cap");
                            final BigDecimal interest = zero(rs, "interest");
                            final BigDecimal fees = zero(rs, "fees");
                            final BigDecimal penalties = zero(rs, "penalties");
                            final BigDecimal charged = interest.add(fees).add(penalties);
                            return new OverCap(rs.getLong("id"), rs.getString("account_no"), rs.getString("name"),
                                    rs.getString("currency_code"), zero(rs, "principal"), rs.getBigDecimal("cap_percent"), cap, interest,
                                    fees, penalties, charged, charged.subtract(cap));
                        }, args.toArray());
    }
}
