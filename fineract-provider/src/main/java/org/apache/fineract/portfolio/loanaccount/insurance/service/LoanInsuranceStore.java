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
package org.apache.fineract.portfolio.loanaccount.insurance.service;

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
 * What loan insurance reads and writes (row 183): insurance products and the loan products that offer them, the
 * policies loans get when they are disbursed, claims on those policies, and remittances of collected premium to the
 * insurer.
 */
@Component
@RequiredArgsConstructor
public class LoanInsuranceStore {

    public record ProductData(Long id, String name, String insurerName, String description, Long chargeId, String chargeName,
            String currencyCode, Long premiumPayableAccountId, String premiumPayableGlCode, String premiumPayableGlName, boolean active,
            List<LinkData> loanProducts) {
    }

    public record LinkData(Long loanProductId, String loanProductName, boolean mandatory) {
    }

    /** An insurance product as a loan product offers it: what a disbursal checks. */
    public record OfferedInsurance(Long insuranceProductId, String name, Long chargeId, String chargeName, Long premiumPayableAccountId,
            boolean mandatory, boolean active) {
    }

    public record ChargeFacts(Long id, String name, int appliesTo, boolean penalty, boolean active, boolean deleted, String currencyCode) {
    }

    public record LoanProductFacts(Long id, String name, String currencyCode, int accountingType) {
    }

    public record PolicyData(Long id, String policyNumber, Long loanId, String loanAccountNo, Long clientId, String clientName,
            Long officeId, String officeName, Long insuranceProductId, String insuranceProductName, String insurerName, String currencyCode,
            BigDecimal sumInsured, LocalDate startDate, LocalDate endDate, String status, String cancelReason, String cancelledBy,
            LocalDateTime cancelledAt, BigDecimal premiumCollected, BigDecimal premiumRemitted, List<ClaimData> claims) {
    }

    public record ClaimData(Long id, String claimType, LocalDate eventDate, BigDecimal claimAmount, String note, String status,
            String lodgedBy, LocalDateTime lodgedAt, String decidedBy, LocalDateTime decidedAt, Long loanTransactionId,
            BigDecimal paidAmount, String rejectionReason) {
    }

    /** A policy as a command acts on it, read under its row lock. */
    public record PolicyFacts(Long id, Long loanId, Long officeId, String status, LocalDate startDate, LocalDate endDate,
            String currencyCode) {
    }

    public record ClaimFacts(Long id, Long policyId, String status, LocalDate eventDate) {
    }

    public record LoanTransactionFacts(Long id, Long loanId, int type, boolean reversed, BigDecimal amount, LocalDate date) {
    }

    /** Premium collected on one loan charge and not yet paid to the insurer. */
    public record PendingPremium(Long policyId, String policyNumber, Long loanId, String loanAccountNo, Long loanChargeId, Long officeId,
            String officeName, String currencyCode, BigDecimal amount) {
    }

    public record RemittanceData(Long id, Long insuranceProductId, String insuranceProductName, LocalDate remittanceDate,
            Long bankAccountId, String bankGlCode, String bankGlName, String reference, String createdBy, LocalDateTime createdAt,
            BigDecimal amount, List<RemittanceLineData> lines) {
    }

    public record RemittanceLineData(Long id, Long officeId, String officeName, String currencyCode, BigDecimal amount,
            String transactionId, List<RemittanceItemData> items) {
    }

    public record RemittanceItemData(Long policyId, String policyNumber, Long loanId, Long loanChargeId, BigDecimal amount) {
    }

    private static final String LOAN_OFFICE = "left join m_client c on c.id = l.client_id left join m_group g on g.id = l.group_id "
            + "join m_office o on o.id = coalesce(c.office_id, g.office_id) ";

    private static final String COLLECTED = "coalesce((select sum(coalesce(lc.amount_paid_derived, 0)) from m_loan_charge lc "
            + "where lc.loan_id = p.loan_id and lc.charge_id = ip.charge_id), 0)";

    private static final String REMITTED = "coalesce((select sum(ri.amount) from m_loan_insurance_remittance_item ri "
            + "where ri.policy_id = p.id), 0)";

    private final JdbcTemplate jdbcTemplate;

    static LocalDateTime now() {
        return LocalDateTime.now(ZoneOffset.UTC);
    }

    // ---- insurance products

    public Optional<ChargeFacts> charge(final Long chargeId) {
        return this.jdbcTemplate.query(
                "select id, name, charge_applies_to_enum, is_penalty, is_active, is_deleted, currency_code " + "from m_charge where id = ?",
                (rs, rowNum) -> new ChargeFacts(rs.getLong("id"), rs.getString("name"), rs.getInt("charge_applies_to_enum"),
                        rs.getBoolean("is_penalty"), rs.getBoolean("is_active"), rs.getBoolean("is_deleted"),
                        rs.getString("currency_code")),
                chargeId).stream().findFirst();
    }

    public Optional<LoanProductFacts> loanProduct(final Long loanProductId) {
        return this.jdbcTemplate.query("select id, name, currency_code, accounting_type from m_product_loan where id = ?",
                (rs, rowNum) -> new LoanProductFacts(rs.getLong("id"), rs.getString("name"), rs.getString("currency_code"),
                        rs.getInt("accounting_type")),
                loanProductId).stream().findFirst();
    }

    public boolean nameTaken(final String name, final Long exceptId) {
        final Integer count = this.jdbcTemplate.queryForObject(
                "select count(*) from m_loan_insurance_product where lower(name) = lower(?) and id <> ?", Integer.class, name,
                exceptId == null ? -1L : exceptId);
        return count != null && count > 0;
    }

    public Optional<Long> productOfCharge(final Long chargeId) {
        return this.jdbcTemplate.queryForList("select id from m_loan_insurance_product where charge_id = ?", Long.class, chargeId).stream()
                .findFirst();
    }

    public Long insertProduct(final String name, final String insurerName, final String description, final Long chargeId,
            final Long premiumPayableAccountId, final boolean active, final Long userId) {
        final KeyHolder keyHolder = new GeneratedKeyHolder();
        this.jdbcTemplate.update(connection -> {
            final PreparedStatement ps = connection.prepareStatement("insert into m_loan_insurance_product (name, insurer_name, "
                    + "description, charge_id, premium_payable_account_id, is_active, created_by, created_at) values (?, ?, ?, ?, ?, ?, ?, ?)",
                    new String[] { "id" });
            ps.setString(1, name);
            ps.setString(2, insurerName);
            ps.setString(3, description);
            ps.setLong(4, chargeId);
            ps.setLong(5, premiumPayableAccountId);
            ps.setBoolean(6, active);
            ps.setObject(7, userId);
            ps.setObject(8, now());
            return ps;
        }, keyHolder);
        return Objects.requireNonNull(keyHolder.getKey()).longValue();
    }

    public void updateProduct(final Long id, final String name, final String insurerName, final String description, final boolean active) {
        this.jdbcTemplate.update(
                "update m_loan_insurance_product set name = ?, insurer_name = ?, description = ?, is_active = ? where id = ?", name,
                insurerName, description, active, id);
    }

    /** Locks the insurance product's row: one remittance of its premium at a time. */
    public boolean lockProduct(final Long id) {
        return !this.jdbcTemplate.queryForList("select id from m_loan_insurance_product where id = ? for update", Long.class, id).isEmpty();
    }

    public List<ProductData> products() {
        return productQuery("", new Object[0]);
    }

    public Optional<ProductData> product(final Long id) {
        return productQuery("where ip.id = ? ", new Object[] { id }).stream().findFirst();
    }

    private List<ProductData> productQuery(final String where, final Object[] args) {
        final Map<Long, List<LinkData>> links = new LinkedHashMap<>();
        this.jdbcTemplate.query("select lpi.insurance_product_id, lp.id, lp.name, lpi.is_mandatory from m_loan_product_insurance lpi "
                + "join m_product_loan lp on lp.id = lpi.loan_product_id order by lp.name", rs -> {
                    links.computeIfAbsent(rs.getLong("insurance_product_id"), k -> new ArrayList<>())
                            .add(new LinkData(rs.getLong("id"), rs.getString("name"), rs.getBoolean("is_mandatory")));
                });
        return this.jdbcTemplate.query(
                "select ip.id, ip.name, ip.insurer_name, ip.description, ip.charge_id, ch.name as charge_name, "
                        + "ch.currency_code, ip.premium_payable_account_id, ga.gl_code, ga.name as gl_name, ip.is_active "
                        + "from m_loan_insurance_product ip join m_charge ch on ch.id = ip.charge_id "
                        + "join acc_gl_account ga on ga.id = ip.premium_payable_account_id " + where + "order by ip.name",
                (rs, rowNum) -> new ProductData(rs.getLong("id"), rs.getString("name"), rs.getString("insurer_name"),
                        rs.getString("description"), rs.getLong("charge_id"), rs.getString("charge_name"), rs.getString("currency_code"),
                        rs.getLong("premium_payable_account_id"), rs.getString("gl_code"), rs.getString("gl_name"),
                        rs.getBoolean("is_active"), links.getOrDefault(rs.getLong("id"), List.of())),
                args);
    }

    // ---- loan products that offer them

    /** Whether the loan product books this charge to this account (its charge-to-income mapping). */
    public boolean premiumBookedTo(final Long loanProductId, final Long chargeId, final Long glAccountId) {
        final Integer count = this.jdbcTemplate.queryForObject(
                "select count(*) from acc_product_mapping where product_type = 1 and product_id = ? and charge_id = ? and gl_account_id = ?",
                Integer.class, loanProductId, chargeId, glAccountId);
        return count != null && count > 0;
    }

    /** Offers the insurance product on the loan product, or changes whether it is required there. */
    public void link(final Long loanProductId, final Long insuranceProductId, final boolean mandatory) {
        final int updated = this.jdbcTemplate.update(
                "update m_loan_product_insurance set is_mandatory = ? where loan_product_id = ? and insurance_product_id = ?", mandatory,
                loanProductId, insuranceProductId);
        if (updated == 0) {
            this.jdbcTemplate.update(
                    "insert into m_loan_product_insurance (loan_product_id, insurance_product_id, is_mandatory) values (?, ?, ?)",
                    loanProductId, insuranceProductId, mandatory);
        }
    }

    public int unlink(final Long loanProductId, final Long insuranceProductId) {
        return this.jdbcTemplate.update("delete from m_loan_product_insurance where loan_product_id = ? and insurance_product_id = ?",
                loanProductId, insuranceProductId);
    }

    public List<OfferedInsurance> offeredOn(final Long loanProductId) {
        return this.jdbcTemplate.query(
                "select ip.id, ip.name, ip.charge_id, ch.name as charge_name, ip.premium_payable_account_id, "
                        + "lpi.is_mandatory, ip.is_active from m_loan_product_insurance lpi "
                        + "join m_loan_insurance_product ip on ip.id = lpi.insurance_product_id join m_charge ch on ch.id = ip.charge_id "
                        + "where lpi.loan_product_id = ? order by ip.id",
                (rs, rowNum) -> new OfferedInsurance(rs.getLong("id"), rs.getString("name"), rs.getLong("charge_id"),
                        rs.getString("charge_name"), rs.getLong("premium_payable_account_id"), rs.getBoolean("is_mandatory"),
                        rs.getBoolean("is_active")),
                loanProductId);
    }

    // ---- policies

    /** The loan's policy under this insurance product, locked: [id, status], or empty. */
    public Optional<String[]> lockPolicyOf(final Long loanId, final Long insuranceProductId) {
        return this.jdbcTemplate
                .query("select id, status from m_loan_insurance_policy where loan_id = ? and insurance_product_id = ? for update",
                        (rs, rowNum) -> new String[] { String.valueOf(rs.getLong("id")), rs.getString("status") }, loanId,
                        insuranceProductId)
                .stream().findFirst();
    }

    public Long insertPolicy(final Long loanId, final Long insuranceProductId, final String policyNumber, final String currencyCode,
            final BigDecimal sumInsured, final LocalDate startDate, final LocalDate endDate) {
        final KeyHolder keyHolder = new GeneratedKeyHolder();
        this.jdbcTemplate.update(connection -> {
            final PreparedStatement ps = connection.prepareStatement("insert into m_loan_insurance_policy (loan_id, insurance_product_id, "
                    + "policy_number, currency_code, sum_insured, start_date, end_date, status, created_at) values (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    new String[] { "id" });
            ps.setLong(1, loanId);
            ps.setLong(2, insuranceProductId);
            ps.setString(3, policyNumber);
            ps.setString(4, currencyCode);
            ps.setBigDecimal(5, sumInsured);
            ps.setObject(6, startDate);
            ps.setObject(7, endDate);
            ps.setString(8, LoanInsuranceRules.ACTIVE);
            ps.setObject(9, now());
            return ps;
        }, keyHolder);
        return Objects.requireNonNull(keyHolder.getKey()).longValue();
    }

    public void updateCover(final Long policyId, final BigDecimal sumInsured, final LocalDate endDate) {
        this.jdbcTemplate.update("update m_loan_insurance_policy set sum_insured = ?, end_date = coalesce(?, end_date) where id = ?",
                sumInsured, endDate, policyId);
    }

    public void updateCoverOfActive(final Long loanId, final BigDecimal sumInsured) {
        this.jdbcTemplate.update("update m_loan_insurance_policy set sum_insured = ? where loan_id = ? and status = ?", sumInsured, loanId,
                LoanInsuranceRules.ACTIVE);
    }

    public boolean policyNumberTaken(final String policyNumber, final Long exceptId) {
        final Integer count = this.jdbcTemplate.queryForObject(
                "select count(*) from m_loan_insurance_policy where policy_number = ? and id <> ?", Integer.class, policyNumber, exceptId);
        return count != null && count > 0;
    }

    public void updatePolicyNumber(final Long policyId, final String policyNumber) {
        this.jdbcTemplate.update("update m_loan_insurance_policy set policy_number = ? where id = ?", policyNumber, policyId);
    }

    /** Cancels the policy if it is active. */
    public void cancel(final Long policyId, final String reason, final Long userId) {
        this.jdbcTemplate.update(
                "update m_loan_insurance_policy set status = ?, cancel_reason = ?, cancelled_by = ?, cancelled_at = ? "
                        + "where id = ? and status = ?",
                LoanInsuranceRules.CANCELLED, reason, userId, now(), policyId, LoanInsuranceRules.ACTIVE);
    }

    public void markClaimed(final Long policyId) {
        this.jdbcTemplate.update("update m_loan_insurance_policy set status = ? where id = ?", LoanInsuranceRules.CLAIMED, policyId);
    }

    /** The loan's policies, locked: id and whether it has any claim, open or decided. */
    public Map<Long, Integer> lockPoliciesOfLoan(final Long loanId) {
        final Map<Long, Integer> claims = new LinkedHashMap<>();
        this.jdbcTemplate.query("select p.id, (select count(*) from m_loan_insurance_claim cl where cl.policy_id = p.id) as claims "
                + "from m_loan_insurance_policy p where p.loan_id = ? order by p.id for update", rs -> {
                    claims.put(rs.getLong("id"), rs.getInt("claims"));
                }, loanId);
        return claims;
    }

    public boolean hasOpenClaimOnLoan(final Long loanId) {
        final Integer count = this.jdbcTemplate.queryForObject(
                "select count(*) from m_loan_insurance_claim cl "
                        + "join m_loan_insurance_policy p on p.id = cl.policy_id where p.loan_id = ? and cl.status = ?",
                Integer.class, loanId, LoanInsuranceRules.LODGED);
        return count != null && count > 0;
    }

    /** Whether premium of the policy was ever paid to the insurer: such a policy stays on record. */
    public boolean remitted(final Long policyId) {
        final Integer count = this.jdbcTemplate.queryForObject("select count(*) from m_loan_insurance_remittance_item where policy_id = ?",
                Integer.class, policyId);
        return count != null && count > 0;
    }

    public void deletePolicy(final Long policyId) {
        this.jdbcTemplate.update("delete from m_loan_insurance_policy where id = ?", policyId);
    }

    public Optional<PolicyFacts> lockPolicy(final Long policyId) {
        if (this.jdbcTemplate.queryForList("select id from m_loan_insurance_policy where id = ? for update", Long.class, policyId)
                .isEmpty()) {
            return Optional.empty();
        }
        return this.jdbcTemplate.query(
                "select p.id, p.loan_id, coalesce(c.office_id, g.office_id) as office_id, p.status, p.start_date, "
                        + "p.end_date, p.currency_code from m_loan_insurance_policy p join m_loan l on l.id = p.loan_id "
                        + "left join m_client c on c.id = l.client_id left join m_group g on g.id = l.group_id where p.id = ?",
                (rs, rowNum) -> new PolicyFacts(rs.getLong("id"), rs.getLong("loan_id"), rs.getLong("office_id"), rs.getString("status"),
                        JdbcSupport.getLocalDate(rs, "start_date"), JdbcSupport.getLocalDate(rs, "end_date"),
                        rs.getString("currency_code")),
                policyId).stream().findFirst();
    }

    public List<PolicyData> policies(final String officePattern, final Long loanId, final Long insuranceProductId, final String status,
            final int limit, final int offset) {
        final StringBuilder where = new StringBuilder("where o.hierarchy like ? ");
        final List<Object> args = new ArrayList<>(List.of(officePattern));
        if (loanId != null) {
            where.append("and p.loan_id = ? ");
            args.add(loanId);
        }
        if (insuranceProductId != null) {
            where.append("and p.insurance_product_id = ? ");
            args.add(insuranceProductId);
        }
        if (status != null) {
            where.append("and p.status = ? ");
            args.add(status);
        }
        args.add(limit);
        args.add(offset);
        return policyQuery(where + "order by p.id desc limit ? offset ?", args.toArray(), false);
    }

    public Optional<PolicyData> policy(final Long policyId, final String officePattern) {
        return policyQuery("where p.id = ? and o.hierarchy like ? ", new Object[] { policyId, officePattern }, true).stream().findFirst();
    }

    private List<PolicyData> policyQuery(final String where, final Object[] args, final boolean withClaims) {
        final List<PolicyData> policies = this.jdbcTemplate.query(
                "select p.id, p.policy_number, p.loan_id, l.account_no, c.id as client_id, "
                        + "c.display_name, o.id as office_id, o.name as office_name, ip.id as insurance_product_id, ip.name as insurance_name, "
                        + "ip.insurer_name, p.currency_code, p.sum_insured, p.start_date, p.end_date, p.status, p.cancel_reason, "
                        + "cu.username as cancelled_by, p.cancelled_at, " + COLLECTED + " as collected, " + REMITTED + " as remitted "
                        + "from m_loan_insurance_policy p join m_loan l on l.id = p.loan_id "
                        + "join m_loan_insurance_product ip on ip.id = p.insurance_product_id " + LOAN_OFFICE
                        + "left join m_appuser cu on cu.id = p.cancelled_by " + where,
                (rs, rowNum) -> new PolicyData(rs.getLong("id"), rs.getString("policy_number"), rs.getLong("loan_id"),
                        rs.getString("account_no"), JdbcSupport.getLong(rs, "client_id"), rs.getString("display_name"),
                        rs.getLong("office_id"), rs.getString("office_name"), rs.getLong("insurance_product_id"),
                        rs.getString("insurance_name"), rs.getString("insurer_name"), rs.getString("currency_code"),
                        rs.getBigDecimal("sum_insured"), JdbcSupport.getLocalDate(rs, "start_date"),
                        JdbcSupport.getLocalDate(rs, "end_date"), rs.getString("status"), rs.getString("cancel_reason"),
                        rs.getString("cancelled_by"), rs.getObject("cancelled_at", LocalDateTime.class), rs.getBigDecimal("collected"),
                        rs.getBigDecimal("remitted"), null),
                args);
        if (!withClaims) {
            return policies;
        }
        final List<PolicyData> result = new ArrayList<>();
        for (final PolicyData policy : policies) {
            result.add(new PolicyData(policy.id(), policy.policyNumber(), policy.loanId(), policy.loanAccountNo(), policy.clientId(),
                    policy.clientName(), policy.officeId(), policy.officeName(), policy.insuranceProductId(), policy.insuranceProductName(),
                    policy.insurerName(), policy.currencyCode(), policy.sumInsured(), policy.startDate(), policy.endDate(), policy.status(),
                    policy.cancelReason(), policy.cancelledBy(), policy.cancelledAt(), policy.premiumCollected(), policy.premiumRemitted(),
                    claims(policy.id())));
        }
        return result;
    }

    // ---- claims

    public List<ClaimData> claims(final Long policyId) {
        return this.jdbcTemplate.query("select cl.id, cl.claim_type, cl.event_date, cl.claim_amount, cl.note, cl.status, "
                + "lu.username as lodged_by, cl.lodged_at, du.username as decided_by, cl.decided_at, cl.loan_transaction_id, "
                + "cl.paid_amount, cl.rejection_reason from m_loan_insurance_claim cl left join m_appuser lu on lu.id = cl.lodged_by "
                + "left join m_appuser du on du.id = cl.decided_by where cl.policy_id = ? order by cl.id",
                (rs, rowNum) -> new ClaimData(rs.getLong("id"), rs.getString("claim_type"), JdbcSupport.getLocalDate(rs, "event_date"),
                        rs.getBigDecimal("claim_amount"), rs.getString("note"), rs.getString("status"), rs.getString("lodged_by"),
                        rs.getObject("lodged_at", LocalDateTime.class), rs.getString("decided_by"),
                        rs.getObject("decided_at", LocalDateTime.class), JdbcSupport.getLong(rs, "loan_transaction_id"),
                        rs.getBigDecimal("paid_amount"), rs.getString("rejection_reason")),
                policyId);
    }

    public boolean hasOpenClaim(final Long policyId) {
        final Integer count = this.jdbcTemplate.queryForObject(
                "select count(*) from m_loan_insurance_claim where policy_id = ? and status = ?", Integer.class, policyId,
                LoanInsuranceRules.LODGED);
        return count != null && count > 0;
    }

    public BigDecimal loanOutstanding(final Long loanId) {
        final BigDecimal outstanding = this.jdbcTemplate
                .queryForObject("select coalesce(total_outstanding_derived, 0) from m_loan where id = ?", BigDecimal.class, loanId);
        return outstanding == null ? BigDecimal.ZERO : outstanding;
    }

    public Long insertClaim(final Long policyId, final String claimType, final LocalDate eventDate, final BigDecimal amount,
            final String note, final Long userId) {
        final KeyHolder keyHolder = new GeneratedKeyHolder();
        this.jdbcTemplate.update(connection -> {
            final PreparedStatement ps = connection
                    .prepareStatement(
                            "insert into m_loan_insurance_claim (policy_id, claim_type, event_date, "
                                    + "claim_amount, note, status, lodged_by, lodged_at) values (?, ?, ?, ?, ?, ?, ?, ?)",
                            new String[] { "id" });
            ps.setLong(1, policyId);
            ps.setString(2, claimType);
            ps.setObject(3, eventDate);
            ps.setBigDecimal(4, amount);
            ps.setString(5, note);
            ps.setString(6, LoanInsuranceRules.LODGED);
            ps.setObject(7, userId);
            ps.setObject(8, now());
            return ps;
        }, keyHolder);
        return Objects.requireNonNull(keyHolder.getKey()).longValue();
    }

    public Optional<ClaimFacts> claim(final Long claimId) {
        return this.jdbcTemplate.query("select id, policy_id, status, event_date from m_loan_insurance_claim where id = ?",
                (rs, rowNum) -> new ClaimFacts(rs.getLong("id"), rs.getLong("policy_id"), rs.getString("status"),
                        JdbcSupport.getLocalDate(rs, "event_date")),
                claimId).stream().findFirst();
    }

    public Optional<LoanTransactionFacts> loanTransaction(final Long transactionId) {
        return this.jdbcTemplate.query(
                "select id, loan_id, transaction_type_enum, is_reversed, amount, transaction_date "
                        + "from m_loan_transaction where id = ?",
                (rs, rowNum) -> new LoanTransactionFacts(rs.getLong("id"), rs.getLong("loan_id"), rs.getInt("transaction_type_enum"),
                        rs.getBoolean("is_reversed"), rs.getBigDecimal("amount"), JdbcSupport.getLocalDate(rs, "transaction_date")),
                transactionId).stream().findFirst();
    }

    public boolean transactionSettlesAClaim(final Long transactionId) {
        final Integer count = this.jdbcTemplate.queryForObject("select count(*) from m_loan_insurance_claim where loan_transaction_id = ?",
                Integer.class, transactionId);
        return count != null && count > 0;
    }

    public void settleClaim(final Long claimId, final Long transactionId, final BigDecimal paidAmount, final String note,
            final Long userId) {
        this.jdbcTemplate.update(
                "update m_loan_insurance_claim set status = ?, loan_transaction_id = ?, paid_amount = ?, "
                        + "note = coalesce(?, note), decided_by = ?, decided_at = ? where id = ?",
                LoanInsuranceRules.PAID, transactionId, paidAmount, note, userId, now(), claimId);
    }

    public void rejectClaim(final Long claimId, final String reason, final Long userId) {
        this.jdbcTemplate.update(
                "update m_loan_insurance_claim set status = ?, rejection_reason = ?, decided_by = ?, decided_at = ? " + "where id = ?",
                LoanInsuranceRules.REJECTED, reason, userId, now(), claimId);
    }

    // ---- remittances

    /** Premium collected on the insurance product's policies and not yet paid to the insurer, per loan charge. */
    public List<PendingPremium> pending(final Long insuranceProductId) {
        return this.jdbcTemplate.query("select x.* from (select p.id as policy_id, p.policy_number, l.id as loan_id, l.account_no, "
                + "lc.id as loan_charge_id, o.id as office_id, o.name as office_name, l.currency_code, coalesce(lc.amount_paid_derived, 0) "
                + "- coalesce((select sum(ri.amount) from m_loan_insurance_remittance_item ri where ri.loan_charge_id = lc.id), 0) as amount "
                + "from m_loan_insurance_policy p join m_loan_insurance_product ip on ip.id = p.insurance_product_id "
                + "join m_loan l on l.id = p.loan_id join m_loan_charge lc on lc.loan_id = l.id and lc.charge_id = ip.charge_id "
                + LOAN_OFFICE + "where ip.id = ?) x where x.amount <> 0 order by x.office_id, x.currency_code, x.loan_charge_id",
                (rs, rowNum) -> new PendingPremium(rs.getLong("policy_id"), rs.getString("policy_number"), rs.getLong("loan_id"),
                        rs.getString("account_no"), rs.getLong("loan_charge_id"), rs.getLong("office_id"), rs.getString("office_name"),
                        rs.getString("currency_code"), rs.getBigDecimal("amount")),
                insuranceProductId);
    }

    public Long insertRemittance(final Long insuranceProductId, final LocalDate date, final Long bankAccountId, final String reference,
            final Long userId) {
        final KeyHolder keyHolder = new GeneratedKeyHolder();
        this.jdbcTemplate.update(connection -> {
            final PreparedStatement ps = connection.prepareStatement(
                    "insert into m_loan_insurance_remittance (insurance_product_id, "
                            + "remittance_date, bank_account_id, reference, created_by, created_at) values (?, ?, ?, ?, ?, ?)",
                    new String[] { "id" });
            ps.setLong(1, insuranceProductId);
            ps.setObject(2, date);
            ps.setLong(3, bankAccountId);
            ps.setString(4, reference);
            ps.setObject(5, userId);
            ps.setObject(6, now());
            return ps;
        }, keyHolder);
        return Objects.requireNonNull(keyHolder.getKey()).longValue();
    }

    public Long insertRemittanceLine(final Long remittanceId, final Long officeId, final String currencyCode, final BigDecimal amount,
            final String transactionId) {
        final KeyHolder keyHolder = new GeneratedKeyHolder();
        this.jdbcTemplate.update(connection -> {
            final PreparedStatement ps = connection.prepareStatement("insert into m_loan_insurance_remittance_line (remittance_id, "
                    + "office_id, currency_code, amount, transaction_id) values (?, ?, ?, ?, ?)", new String[] { "id" });
            ps.setLong(1, remittanceId);
            ps.setLong(2, officeId);
            ps.setString(3, currencyCode);
            ps.setBigDecimal(4, amount);
            ps.setString(5, transactionId);
            return ps;
        }, keyHolder);
        return Objects.requireNonNull(keyHolder.getKey()).longValue();
    }

    public void insertRemittanceItem(final Long remittanceId, final Long lineId, final PendingPremium item) {
        this.jdbcTemplate.update("insert into m_loan_insurance_remittance_item (remittance_id, line_id, policy_id, loan_charge_id, amount) "
                + "values (?, ?, ?, ?, ?)", remittanceId, lineId, item.policyId(), item.loanChargeId(), item.amount());
    }

    /** Remittances, newest first, each with the total of its lines in the user's offices. */
    public List<RemittanceData> remittances(final String officePattern, final Long insuranceProductId, final int limit, final int offset) {
        final List<Object> args = new ArrayList<>(List.of(officePattern));
        String where = "";
        if (insuranceProductId != null) {
            where = "where r.insurance_product_id = ? ";
            args.add(insuranceProductId);
        }
        args.add(limit);
        args.add(offset);
        return this.jdbcTemplate.query(remittanceSelect("(select coalesce(sum(rl.amount), 0) from m_loan_insurance_remittance_line rl "
                + "join m_office lo on lo.id = rl.office_id where rl.remittance_id = r.id and lo.hierarchy like ?)") + where
                + "order by r.id desc limit ? offset ?", (rs, rowNum) -> remittance(rs, null), args.toArray());
    }

    public Optional<RemittanceData> remittance(final Long remittanceId, final String officePattern) {
        final Map<Long, List<RemittanceItemData>> items = new LinkedHashMap<>();
        this.jdbcTemplate.query("select ri.line_id, ri.policy_id, p.policy_number, p.loan_id, ri.loan_charge_id, ri.amount "
                + "from m_loan_insurance_remittance_item ri join m_loan_insurance_policy p on p.id = ri.policy_id "
                + "where ri.remittance_id = ? order by ri.id", rs -> {
                    items.computeIfAbsent(rs.getLong("line_id"), k -> new ArrayList<>())
                            .add(new RemittanceItemData(rs.getLong("policy_id"), rs.getString("policy_number"), rs.getLong("loan_id"),
                                    rs.getLong("loan_charge_id"), rs.getBigDecimal("amount")));
                }, remittanceId);
        final List<RemittanceLineData> lines = this.jdbcTemplate.query(
                "select rl.id, rl.office_id, lo.name, rl.currency_code, "
                        + "rl.amount, rl.transaction_id from m_loan_insurance_remittance_line rl join m_office lo on lo.id = rl.office_id "
                        + "where rl.remittance_id = ? and lo.hierarchy like ? order by rl.id",
                (rs, rowNum) -> new RemittanceLineData(rs.getLong("id"), rs.getLong("office_id"), rs.getString("name"),
                        rs.getString("currency_code"), rs.getBigDecimal("amount"), rs.getString("transaction_id"),
                        items.getOrDefault(rs.getLong("id"), List.of())),
                remittanceId, officePattern);
        return this.jdbcTemplate.query(remittanceSelect("0") + "where r.id = ?", (rs, rowNum) -> remittance(rs, lines), remittanceId)
                .stream().findFirst();
    }

    private static String remittanceSelect(final String amount) {
        return "select r.id, r.insurance_product_id, ip.name as insurance_name, r.remittance_date, r.bank_account_id, ga.gl_code, "
                + "ga.name as gl_name, r.reference, u.username, r.created_at, " + amount + " as amount from m_loan_insurance_remittance r "
                + "join m_loan_insurance_product ip on ip.id = r.insurance_product_id join acc_gl_account ga on ga.id = r.bank_account_id "
                + "left join m_appuser u on u.id = r.created_by ";
    }

    private static RemittanceData remittance(final java.sql.ResultSet rs, final List<RemittanceLineData> lines)
            throws java.sql.SQLException {
        final BigDecimal amount = lines == null ? rs.getBigDecimal("amount")
                : lines.stream().map(RemittanceLineData::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
        return new RemittanceData(rs.getLong("id"), rs.getLong("insurance_product_id"), rs.getString("insurance_name"),
                JdbcSupport.getLocalDate(rs, "remittance_date"), rs.getLong("bank_account_id"), rs.getString("gl_code"),
                rs.getString("gl_name"), rs.getString("reference"), rs.getString("username"),
                rs.getObject("created_at", LocalDateTime.class), amount, lines);
    }
}
