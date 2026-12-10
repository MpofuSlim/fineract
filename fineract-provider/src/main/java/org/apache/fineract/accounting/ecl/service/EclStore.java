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
package org.apache.fineract.accounting.ecl.service;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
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

/** What the expected credit loss reads and writes (row 45): models, overrides, runs and each loan's stage memory. */
@Component
@RequiredArgsConstructor
public class EclStore {

    public record ModelData(Long id, String name, int stage2DaysPastDue, int stage3DaysPastDue, int probationDays, BigDecimal pdStage1,
            BigDecimal pdStage2, BigDecimal pdStage3, BigDecimal lgd, Long allowanceAccountId, String allowanceGlCode,
            String allowanceGlName, Long expenseAccountId, String expenseGlCode, String expenseGlName, boolean isDefault,
            List<LinkData> loanProducts) {

        EclRules.Model rules() {
            return new EclRules.Model(this.id, this.stage2DaysPastDue, this.stage3DaysPastDue, this.probationDays, this.pdStage1,
                    this.pdStage2, this.pdStage3, this.lgd);
        }
    }

    public record LinkData(Long loanProductId, String loanProductName) {
    }

    /** An active loan as the run sees it. */
    public record LoanFacts(Long loanId, String accountNo, Long officeId, String currencyCode, int decimals, Long productId, Long modelId,
            BigDecimal principalOutstanding, BigDecimal interestOutstanding, boolean chargedOff, LocalDate oldestUnpaidDueDate,
            Integer previousStage, LocalDate previousBreachDate) {
    }

    public record OverrideData(Long id, Long loanId, String loanAccountNo, Long officeId, int stage, String reason, LocalDate untilDate,
            String createdBy, LocalDateTime createdAt, String removedBy, LocalDateTime removedAt) {
    }

    /** The allowance an office holds in a currency on an account, as of a date (a credit balance). */
    public record AllowanceBalance(Long accountId, Long officeId, String currencyCode, BigDecimal balance) {
    }

    public record RunData(Long id, LocalDate asOfDate, int loanCount, int skippedCount, String createdBy, LocalDateTime createdAt,
            List<StageSummary> stages, List<PostingData> postings) {
    }

    public record StageSummary(String currencyCode, int stage, int loans, BigDecimal exposure, BigDecimal ecl) {
    }

    public record PostingData(Long officeId, String officeName, String currencyCode, Long allowanceAccountId, Long expenseAccountId,
            BigDecimal previousAllowance, BigDecimal targetAllowance, BigDecimal movement, String transactionId) {
    }

    public record RunLoanData(Long runId, LocalDate asOfDate, Long loanId, String accountNo, Long officeId, String officeName,
            String currencyCode, Long loanProductId, Long modelId, int daysPastDue, int criteriaStage, int stage, String reason,
            BigDecimal exposure, BigDecimal pd, BigDecimal lgd, BigDecimal ecl) {
    }

    /** A loan's stage memory: where the last run left it before overrides. */
    public record StageMemory(int baseStage, LocalDate lastBreachDate, Long runId) {
    }

    private static final String LOAN_OFFICE = "left join m_client c on c.id = l.client_id left join m_group g on g.id = l.group_id "
            + "join m_office o on o.id = coalesce(c.office_id, g.office_id) ";

    private final JdbcTemplate jdbcTemplate;

    static LocalDateTime now() {
        return LocalDateTime.now(ZoneOffset.UTC);
    }

    // ---- models

    public List<ModelData> models() {
        return modelQuery("", new Object[0]);
    }

    public Optional<ModelData> model(final Long id) {
        return modelQuery("where m.id = ? ", new Object[] { id }).stream().findFirst();
    }

    private List<ModelData> modelQuery(final String where, final Object[] args) {
        final Map<Long, List<LinkData>> links = new HashMap<>();
        this.jdbcTemplate.query("select mp.model_id, lp.id, lp.name from m_ecl_model_product mp join m_product_loan lp "
                + "on lp.id = mp.loan_product_id order by lp.name", rs -> {
                    links.computeIfAbsent(rs.getLong("model_id"), k -> new ArrayList<>())
                            .add(new LinkData(rs.getLong("id"), rs.getString("name")));
                });
        return this.jdbcTemplate.query(
                "select m.*, ga.gl_code as allowance_code, ga.name as allowance_name, ge.gl_code as expense_code, "
                        + "ge.name as expense_name from m_ecl_model m join acc_gl_account ga on ga.id = m.allowance_account_id "
                        + "join acc_gl_account ge on ge.id = m.expense_account_id " + where + "order by m.name",
                (rs, rowNum) -> new ModelData(rs.getLong("id"), rs.getString("name"), rs.getInt("stage2_days_past_due"),
                        rs.getInt("stage3_days_past_due"), rs.getInt("probation_days"), rs.getBigDecimal("pd_stage1"),
                        rs.getBigDecimal("pd_stage2"), rs.getBigDecimal("pd_stage3"), rs.getBigDecimal("lgd"),
                        rs.getLong("allowance_account_id"), rs.getString("allowance_code"), rs.getString("allowance_name"),
                        rs.getLong("expense_account_id"), rs.getString("expense_code"), rs.getString("expense_name"),
                        rs.getBoolean("is_default"), links.getOrDefault(rs.getLong("id"), List.of())),
                args);
    }

    public boolean nameTaken(final String name, final Long exceptId) {
        final Integer count = this.jdbcTemplate.queryForObject("select count(*) from m_ecl_model where lower(name) = lower(?) and id <> ?",
                Integer.class, name, exceptId == null ? -1L : exceptId);
        return count != null && count > 0;
    }

    /** Another model that keeps its allowance on the account but charges it to another expense account. */
    public Optional<String> allowanceConflict(final Long allowanceAccountId, final Long expenseAccountId, final Long exceptId) {
        return this.jdbcTemplate
                .queryForList("select name from m_ecl_model where allowance_account_id = ? and expense_account_id <> ? " + "and id <> ?",
                        String.class, allowanceAccountId, expenseAccountId, exceptId == null ? -1L : exceptId)
                .stream().findFirst();
    }

    public Long insertModel(final String name, final int stage2, final int stage3, final int probation, final BigDecimal pd1,
            final BigDecimal pd2, final BigDecimal pd3, final BigDecimal lgd, final Long allowanceAccountId, final Long expenseAccountId,
            final boolean isDefault, final Long userId) {
        final KeyHolder keyHolder = new GeneratedKeyHolder();
        this.jdbcTemplate.update(connection -> {
            final PreparedStatement ps = connection.prepareStatement("insert into m_ecl_model (name, stage2_days_past_due, "
                    + "stage3_days_past_due, probation_days, pd_stage1, pd_stage2, pd_stage3, lgd, allowance_account_id, expense_account_id, "
                    + "is_default, created_by, created_at) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", new String[] { "id" });
            ps.setString(1, name);
            ps.setInt(2, stage2);
            ps.setInt(3, stage3);
            ps.setInt(4, probation);
            ps.setBigDecimal(5, pd1);
            ps.setBigDecimal(6, pd2);
            ps.setBigDecimal(7, pd3);
            ps.setBigDecimal(8, lgd);
            ps.setLong(9, allowanceAccountId);
            ps.setLong(10, expenseAccountId);
            ps.setBoolean(11, isDefault);
            ps.setObject(12, userId);
            ps.setObject(13, now());
            return ps;
        }, keyHolder);
        return Objects.requireNonNull(keyHolder.getKey()).longValue();
    }

    public void updateModel(final Long id, final String name, final int stage2, final int stage3, final int probation, final BigDecimal pd1,
            final BigDecimal pd2, final BigDecimal pd3, final BigDecimal lgd, final Long allowanceAccountId, final Long expenseAccountId,
            final boolean isDefault) {
        this.jdbcTemplate.update("update m_ecl_model set name = ?, stage2_days_past_due = ?, stage3_days_past_due = ?, probation_days = ?, "
                + "pd_stage1 = ?, pd_stage2 = ?, pd_stage3 = ?, lgd = ?, allowance_account_id = ?, expense_account_id = ?, is_default = ? "
                + "where id = ?", name, stage2, stage3, probation, pd1, pd2, pd3, lgd, allowanceAccountId, expenseAccountId, isDefault, id);
    }

    /** Only one model is the default: making one the default takes it off the others. */
    public void clearDefaultExcept(final Long id) {
        this.jdbcTemplate.update("update m_ecl_model set is_default = false where id <> ? and is_default = true", id);
    }

    public boolean loanProductExists(final Long loanProductId) {
        final Integer count = this.jdbcTemplate.queryForObject("select count(*) from m_product_loan where id = ?", Integer.class,
                loanProductId);
        return count != null && count > 0;
    }

    /** Puts the loan product on the model, moving it off any other. */
    public void link(final Long loanProductId, final Long modelId) {
        if (this.jdbcTemplate.update("update m_ecl_model_product set model_id = ? where loan_product_id = ?", modelId,
                loanProductId) == 0) {
            this.jdbcTemplate.update("insert into m_ecl_model_product (loan_product_id, model_id) values (?, ?)", loanProductId, modelId);
        }
    }

    public int unlink(final Long loanProductId, final Long modelId) {
        return this.jdbcTemplate.update("delete from m_ecl_model_product where loan_product_id = ? and model_id = ?", loanProductId,
                modelId);
    }

    /** Locks every model: one run at a time, and no model changes under a run. */
    public void lockModels() {
        this.jdbcTemplate.queryForList("select id from m_ecl_model order by id for update", Long.class);
    }

    // ---- loans

    /** Active loans with something outstanding, in the user's offices, with their stage memory. */
    public List<LoanFacts> activeLoans(final String officePattern, final LocalDate asOf) {
        return this.jdbcTemplate.query("select l.id, l.account_no, o.id as office_id, l.currency_code, coalesce(cur.decimal_places, 2) "
                + "as decimals, l.product_id, mp.model_id, coalesce(l.principal_outstanding_derived, 0) as principal, "
                + "coalesce(l.interest_outstanding_derived, 0) as interest, coalesce(l.is_charged_off, false) as charged_off, "
                + "(select min(s.duedate) from m_loan_repayment_schedule s where s.loan_id = l.id and s.completed_derived = false "
                + "and s.duedate < ?) as oldest_unpaid, st.base_stage, st.last_breach_date from m_loan l " + LOAN_OFFICE
                + "left join m_currency cur on cur.code = l.currency_code left join m_ecl_model_product mp on mp.loan_product_id = l.product_id "
                + "left join m_ecl_loan_stage st on st.loan_id = l.id where l.loan_status_id = 300 and o.hierarchy like ? "
                + "and coalesce(l.principal_outstanding_derived, 0) + coalesce(l.interest_outstanding_derived, 0) > 0 order by l.id",
                (rs, rowNum) -> new LoanFacts(rs.getLong("id"), rs.getString("account_no"), rs.getLong("office_id"),
                        rs.getString("currency_code"), rs.getInt("decimals"), rs.getLong("product_id"), JdbcSupport.getLong(rs, "model_id"),
                        rs.getBigDecimal("principal"), rs.getBigDecimal("interest"), rs.getBoolean("charged_off"),
                        JdbcSupport.getLocalDate(rs, "oldest_unpaid"), JdbcSupport.getInteger(rs, "base_stage"),
                        JdbcSupport.getLocalDate(rs, "last_breach_date")),
                asOf, officePattern);
    }

    /** The worst stage an override in force on the date puts each loan in. */
    public Map<Long, Integer> overridesInForce(final LocalDate asOf) {
        final Map<Long, Integer> stages = new HashMap<>();
        this.jdbcTemplate.query("select loan_id, max(stage) as stage from m_ecl_override where removed_at is null "
                + "and (until_date is null or until_date >= ?) group by loan_id", rs -> {
                    stages.put(rs.getLong("loan_id"), rs.getInt("stage"));
                }, asOf);
        return stages;
    }

    /** The allowance held on the accounts, per office and currency, up to the date: only what is not zero. */
    public List<AllowanceBalance> allowanceBalances(final List<Long> accountIds, final String officePattern, final LocalDate asOf) {
        if (accountIds.isEmpty()) {
            return List.of();
        }
        final String in = String.join(",", accountIds.stream().map(id -> "?").toList());
        final List<Object> args = new ArrayList<>(accountIds);
        args.add(asOf);
        args.add(officePattern);
        return this.jdbcTemplate.query(
                "select je.account_id, je.office_id, je.currency_code, sum(case when je.type_enum = 1 then je.amount "
                        + "else -je.amount end) as balance from acc_gl_journal_entry je join m_office o on o.id = je.office_id where je.account_id in ("
                        + in + ") and je.entry_date <= ? and o.hierarchy like ? group by je.account_id, je.office_id, je.currency_code",
                (rs, rowNum) -> new AllowanceBalance(rs.getLong("account_id"), rs.getLong("office_id"), rs.getString("currency_code"),
                        rs.getBigDecimal("balance")),
                args.toArray()).stream().filter(balance -> balance.balance().signum() != 0).toList();
    }

    public Optional<LocalDate> latestRunDate() {
        return Optional.ofNullable(this.jdbcTemplate.queryForObject("select max(as_of_date) from m_ecl_run", LocalDate.class));
    }

    // ---- overrides

    public Optional<Long> loanOffice(final Long loanId) {
        return this.jdbcTemplate.queryForList("select o.id from m_loan l " + LOAN_OFFICE + "where l.id = ?", Long.class, loanId).stream()
                .findFirst();
    }

    public Long insertOverride(final Long loanId, final int stage, final String reason, final LocalDate until, final Long userId) {
        final KeyHolder keyHolder = new GeneratedKeyHolder();
        this.jdbcTemplate.update(connection -> {
            final PreparedStatement ps = connection.prepareStatement("insert into m_ecl_override (loan_id, stage, reason, until_date, "
                    + "created_by, created_at) values (?, ?, ?, ?, ?, ?)", new String[] { "id" });
            ps.setLong(1, loanId);
            ps.setInt(2, stage);
            ps.setString(3, reason);
            ps.setObject(4, until);
            ps.setObject(5, userId);
            ps.setObject(6, now());
            return ps;
        }, keyHolder);
        return Objects.requireNonNull(keyHolder.getKey()).longValue();
    }

    /** Removes an override still in place. Returns false when it does not exist or was already removed. */
    public boolean removeOverride(final Long id, final Long userId) {
        return this.jdbcTemplate.update("update m_ecl_override set removed_by = ?, removed_at = ? where id = ? and removed_at is null",
                userId, now(), id) > 0;
    }

    public Optional<OverrideData> override(final Long id, final String officePattern) {
        return overrideQuery("where e.id = ? and o.hierarchy like ? ", new Object[] { id, officePattern }).stream().findFirst();
    }

    public List<OverrideData> overrides(final String officePattern, final Long loanId, final boolean activeOnly, final LocalDate today) {
        final StringBuilder where = new StringBuilder("where o.hierarchy like ? ");
        final List<Object> args = new ArrayList<>(List.of(officePattern));
        if (loanId != null) {
            where.append("and e.loan_id = ? ");
            args.add(loanId);
        }
        if (activeOnly) {
            where.append("and e.removed_at is null and (e.until_date is null or e.until_date >= ?) ");
            args.add(today);
        }
        return overrideQuery(where + "order by e.id desc limit 500", args.toArray());
    }

    private List<OverrideData> overrideQuery(final String where, final Object[] args) {
        return this.jdbcTemplate.query(
                "select e.id, e.loan_id, l.account_no, o.id as office_id, e.stage, e.reason, e.until_date, "
                        + "cu.username as created_by, e.created_at, ru.username as removed_by, e.removed_at from m_ecl_override e "
                        + "join m_loan l on l.id = e.loan_id " + LOAN_OFFICE + "left join m_appuser cu on cu.id = e.created_by "
                        + "left join m_appuser ru on ru.id = e.removed_by " + where,
                (rs, rowNum) -> new OverrideData(rs.getLong("id"), rs.getLong("loan_id"), rs.getString("account_no"),
                        rs.getLong("office_id"), rs.getInt("stage"), rs.getString("reason"), JdbcSupport.getLocalDate(rs, "until_date"),
                        rs.getString("created_by"), rs.getObject("created_at", LocalDateTime.class), rs.getString("removed_by"),
                        rs.getObject("removed_at", LocalDateTime.class)),
                args);
    }

    // ---- runs

    public Long insertRun(final LocalDate asOf, final int loanCount, final int skippedCount, final Long userId) {
        final KeyHolder keyHolder = new GeneratedKeyHolder();
        this.jdbcTemplate.update(connection -> {
            final PreparedStatement ps = connection.prepareStatement(
                    "insert into m_ecl_run (as_of_date, loan_count, skipped_count, " + "created_by, created_at) values (?, ?, ?, ?, ?)",
                    new String[] { "id" });
            ps.setObject(1, asOf);
            ps.setInt(2, loanCount);
            ps.setInt(3, skippedCount);
            ps.setObject(4, userId);
            ps.setObject(5, now());
            return ps;
        }, keyHolder);
        return Objects.requireNonNull(keyHolder.getKey()).longValue();
    }

    public void insertRunLoans(final Long runId, final List<Object[]> rows) {
        final List<Object[]> withRun = rows.stream().map(row -> {
            final Object[] full = new Object[row.length + 1];
            full[0] = runId;
            System.arraycopy(row, 0, full, 1, row.length);
            return full;
        }).toList();
        this.jdbcTemplate.batchUpdate("insert into m_ecl_run_loan (run_id, loan_id, office_id, currency_code, loan_product_id, model_id, "
                + "days_past_due, criteria_stage, stage, reason, exposure, pd, lgd, ecl) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                withRun);
    }

    public void insertPosting(final Long runId, final PostingData posting) {
        this.jdbcTemplate.update(
                "insert into m_ecl_run_posting (run_id, office_id, currency_code, allowance_account_id, expense_account_id, "
                        + "previous_allowance, target_allowance, movement, transaction_id) values (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                runId, posting.officeId(), posting.currencyCode(), posting.allowanceAccountId(), posting.expenseAccountId(),
                posting.previousAllowance(), posting.targetAllowance(), posting.movement(), posting.transactionId());
    }

    /** Remembers where the run left the loan: its stage before overrides and when it last met that stage's criteria. */
    public void rememberStage(final Long loanId, final int baseStage, final LocalDate lastBreachDate, final Long runId) {
        if (this.jdbcTemplate.update("update m_ecl_loan_stage set base_stage = ?, last_breach_date = ?, run_id = ? where loan_id = ?",
                baseStage, lastBreachDate, runId, loanId) == 0) {
            this.jdbcTemplate.update("insert into m_ecl_loan_stage (loan_id, base_stage, last_breach_date, run_id) values (?, ?, ?, ?)",
                    loanId, baseStage, lastBreachDate, runId);
        }
    }

    public Optional<StageMemory> stageMemory(final Long loanId) {
        return this.jdbcTemplate.query("select base_stage, last_breach_date, run_id from m_ecl_loan_stage where loan_id = ?", (rs,
                rowNum) -> new StageMemory(rs.getInt("base_stage"), JdbcSupport.getLocalDate(rs, "last_breach_date"), rs.getLong("run_id")),
                loanId).stream().findFirst();
    }

    public List<RunData> runs(final int limit, final int offset) {
        return this.jdbcTemplate.query(
                "select r.id, r.as_of_date, r.loan_count, r.skipped_count, u.username, r.created_at from m_ecl_run r "
                        + "left join m_appuser u on u.id = r.created_by order by r.id desc limit ? offset ?",
                (rs, rowNum) -> new RunData(rs.getLong("id"), JdbcSupport.getLocalDate(rs, "as_of_date"), rs.getInt("loan_count"),
                        rs.getInt("skipped_count"), rs.getString("username"), rs.getObject("created_at", LocalDateTime.class), null, null),
                limit, offset);
    }

    /** A run with its stage summary and postings, in the user's offices. */
    public Optional<RunData> run(final Long runId, final String officePattern) {
        final List<RunData> found = this.jdbcTemplate.query(
                "select r.id, r.as_of_date, r.loan_count, r.skipped_count, u.username, "
                        + "r.created_at from m_ecl_run r left join m_appuser u on u.id = r.created_by where r.id = ?",
                (rs, rowNum) -> new RunData(rs.getLong("id"), JdbcSupport.getLocalDate(rs, "as_of_date"), rs.getInt("loan_count"),
                        rs.getInt("skipped_count"), rs.getString("username"), rs.getObject("created_at", LocalDateTime.class), null, null),
                runId);
        if (found.isEmpty()) {
            return Optional.empty();
        }
        final List<StageSummary> stages = this.jdbcTemplate.query("select rl.currency_code, rl.stage, count(*) as loans, "
                + "sum(rl.exposure) as exposure, sum(rl.ecl) as ecl from m_ecl_run_loan rl join m_office o on o.id = rl.office_id "
                + "where rl.run_id = ? and o.hierarchy like ? group by rl.currency_code, rl.stage order by rl.currency_code, rl.stage",
                (rs, rowNum) -> new StageSummary(rs.getString("currency_code"), rs.getInt("stage"), rs.getInt("loans"),
                        rs.getBigDecimal("exposure"), rs.getBigDecimal("ecl")),
                runId, officePattern);
        final List<PostingData> postings = this.jdbcTemplate.query("select p.office_id, o.name, p.currency_code, p.allowance_account_id, "
                + "p.expense_account_id, p.previous_allowance, p.target_allowance, p.movement, p.transaction_id from m_ecl_run_posting p "
                + "join m_office o on o.id = p.office_id where p.run_id = ? and o.hierarchy like ? order by p.id", EclStore::posting, runId,
                officePattern);
        final RunData run = found.get(0);
        return Optional.of(new RunData(run.id(), run.asOfDate(), run.loanCount(), run.skippedCount(), run.createdBy(), run.createdAt(),
                stages, postings));
    }

    public List<RunLoanData> runLoans(final Long runId, final String officePattern, final Integer stage, final Long officeId,
            final int limit, final int offset) {
        final StringBuilder where = new StringBuilder("where rl.run_id = ? and o.hierarchy like ? ");
        final List<Object> args = new ArrayList<>(List.of(runId, officePattern));
        if (stage != null) {
            where.append("and rl.stage = ? ");
            args.add(stage);
        }
        if (officeId != null) {
            where.append("and rl.office_id = ? ");
            args.add(officeId);
        }
        args.add(limit);
        args.add(offset);
        return runLoanQuery(where + "order by rl.ecl desc, rl.loan_id limit ? offset ?", args.toArray());
    }

    /** A loan's line in each run, newest first. */
    public List<RunLoanData> loanHistory(final Long loanId, final String officePattern) {
        return runLoanQuery("where rl.loan_id = ? and o.hierarchy like ? order by rl.run_id desc limit 60",
                new Object[] { loanId, officePattern });
    }

    private List<RunLoanData> runLoanQuery(final String where, final Object[] args) {
        return this.jdbcTemplate.query("select rl.*, r.as_of_date, l.account_no, o.name as office_name from m_ecl_run_loan rl "
                + "join m_ecl_run r on r.id = rl.run_id join m_office o on o.id = rl.office_id left join m_loan l on l.id = rl.loan_id "
                + where,
                (rs, rowNum) -> new RunLoanData(rs.getLong("run_id"), JdbcSupport.getLocalDate(rs, "as_of_date"), rs.getLong("loan_id"),
                        rs.getString("account_no"), rs.getLong("office_id"), rs.getString("office_name"), rs.getString("currency_code"),
                        rs.getLong("loan_product_id"), rs.getLong("model_id"), rs.getInt("days_past_due"), rs.getInt("criteria_stage"),
                        rs.getInt("stage"), rs.getString("reason"), rs.getBigDecimal("exposure"), rs.getBigDecimal("pd"),
                        rs.getBigDecimal("lgd"), rs.getBigDecimal("ecl")),
                args);
    }

    private static PostingData posting(final ResultSet rs, final int rowNum) throws SQLException {
        return new PostingData(rs.getLong("office_id"), rs.getString("name"), rs.getString("currency_code"),
                rs.getLong("allowance_account_id"), rs.getLong("expense_account_id"), rs.getBigDecimal("previous_allowance"),
                rs.getBigDecimal("target_allowance"), rs.getBigDecimal("movement"), rs.getString("transaction_id"));
    }

    /** Office names, for previews. */
    public Map<Long, String> officeNames(final String officePattern) {
        final Map<Long, String> names = new LinkedHashMap<>();
        this.jdbcTemplate.query("select id, name from m_office where hierarchy like ?", rs -> {
            names.put(rs.getLong("id"), rs.getString("name"));
        }, officePattern);
        return names;
    }
}
