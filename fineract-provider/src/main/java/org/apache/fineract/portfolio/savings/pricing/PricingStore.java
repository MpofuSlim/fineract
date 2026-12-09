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
package org.apache.fineract.portfolio.savings.pricing;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.domain.JdbcSupport;
import org.apache.fineract.portfolio.savings.data.SavingsAccrualData;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Component;

/**
 * Savings rate plans and their tiers, interest indexes and their values, withdrawal limits, and the facts they act on.
 */
@Component
@RequiredArgsConstructor
public class PricingStore {

    private final JdbcTemplate jdbcTemplate;

    static LocalDateTime now() {
        return LocalDateTime.now(ZoneOffset.UTC);
    }

    public record Product(Long id, String name, int depositType, int interestCalculationType, String currencyCode, BigDecimal nominalRate) {
    }

    public record Account(Long id, String accountNo, Long productId, int depositType, int status, int interestCalculationType,
            String currencyCode, BigDecimal nominalRate) {
    }

    public record StoredPlan(Long id, Long productId, Long savingsId, LocalDate effectiveFrom, String kind, BigDecimal rate,
            String tierMethod, List<RatePlanMath.Tier> tiers, Long indexId, String indexCode, BigDecimal margin, BigDecimal floor,
            BigDecimal cap, String note, String createdBy, LocalDateTime createdAt) {

        RatePlanMath.Plan plan() {
            return new RatePlanMath.Plan(this.id, this.effectiveFrom, this.kind, this.rate, this.tierMethod, this.tiers, this.indexId,
                    this.margin, this.floor, this.cap);
        }
    }

    public record Index(Long id, String code, String name, String description, String createdBy, LocalDateTime createdAt) {
    }

    public record StoredIndexValue(Long id, Long indexId, LocalDate effectiveFrom, BigDecimal value, String note, String createdBy,
            LocalDateTime createdAt) {
    }

    public record Limit(Long id, Long productId, Long savingsId, BigDecimal maxPerTransaction, BigDecimal maxPerDay, Integer maxCountPerDay,
            String note, String updatedBy, LocalDateTime updatedAt) {
    }

    public record LimitChange(String field, String oldValue, String newValue, String note, String changedBy, LocalDateTime changedAt) {
    }

    public record Usage(int count, BigDecimal amount) {
    }

    // ---- owners --------------------------------------------------------------------------------------------------

    public Optional<Product> product(final Long productId) {
        return this.jdbcTemplate.query(
                "select id, name, deposit_type_enum, interest_calculation_type_enum, currency_code, "
                        + "nominal_annual_interest_rate from m_savings_product where id = ?",
                (rs, n) -> new Product(rs.getLong("id"), rs.getString("name"), rs.getInt("deposit_type_enum"),
                        rs.getInt("interest_calculation_type_enum"), rs.getString("currency_code"),
                        rs.getBigDecimal("nominal_annual_interest_rate")),
                productId).stream().findFirst();
    }

    public Optional<Account> account(final Long savingsId) {
        return this.jdbcTemplate.query(
                "select id, account_no, product_id, deposit_type_enum, status_enum, interest_calculation_type_enum, "
                        + "currency_code, nominal_annual_interest_rate from m_savings_account where id = ?",
                (rs, n) -> new Account(rs.getLong("id"), rs.getString("account_no"), rs.getLong("product_id"),
                        rs.getInt("deposit_type_enum"), rs.getInt("status_enum"), rs.getInt("interest_calculation_type_enum"),
                        rs.getString("currency_code"), rs.getBigDecimal("nominal_annual_interest_rate")),
                savingsId).stream().findFirst();
    }

    public void lockProduct(final Long productId) {
        this.jdbcTemplate.queryForList("select id from m_savings_product where id = ? for update", Long.class, productId);
    }

    public void lockSavings(final Long savingsId) {
        this.jdbcTemplate.queryForList("select id from m_savings_account where id = ? for update", Long.class, savingsId);
    }

    /** Open plain savings accounts on a product with no plan of their own: they follow the product's plans. */
    public long accountsFollowing(final Long productId) {
        final Long count = this.jdbcTemplate.queryForObject("select count(*) from m_savings_account s where s.product_id = ? "
                + "and s.deposit_type_enum = 100 and s.status_enum in (100, 200, 300) "
                + "and not exists (select 1 from m_savings_rate_plan p where p.savings_id = s.id)", Long.class, productId);
        return count == null ? 0 : count;
    }

    // ---- rate plans ----------------------------------------------------------------------------------------------

    private static final String PLAN_COLUMNS = "p.id, p.product_id, p.savings_id, p.effective_from, p.kind, p.rate, p.tier_method, "
            + "p.index_id, i.code as index_code, p.margin, p.floor_rate, p.cap_rate, p.note, u.username as created_by, p.created_at "
            + "from m_savings_rate_plan p left join m_interest_index i on i.id = p.index_id left join m_appuser u on u.id = p.created_by ";

    private List<StoredPlan> plans(final String where, final Object... args) {
        final List<Object[]> rows = new ArrayList<>();
        final List<StoredPlan> plans = new ArrayList<>();
        this.jdbcTemplate.query("select " + PLAN_COLUMNS + where + " order by p.effective_from, p.id", (ResultSet rs) -> {
            rows.add(new Object[] { rs.getLong("id"), JdbcSupport.getLong(rs, "product_id"), JdbcSupport.getLong(rs, "savings_id"),
                    JdbcSupport.getLocalDate(rs, "effective_from"), rs.getString("kind"), rs.getBigDecimal("rate"),
                    rs.getString("tier_method"), JdbcSupport.getLong(rs, "index_id"), rs.getString("index_code"),
                    rs.getBigDecimal("margin"), rs.getBigDecimal("floor_rate"), rs.getBigDecimal("cap_rate"), rs.getString("note"),
                    rs.getString("created_by"), rs.getObject("created_at", LocalDateTime.class) });
        }, args);
        final Map<Long, List<RatePlanMath.Tier>> tiers = tiers(rows.stream().map(r -> (Long) r[0]).toList());
        for (final Object[] r : rows) {
            plans.add(new StoredPlan((Long) r[0], (Long) r[1], (Long) r[2], (LocalDate) r[3], (String) r[4], (BigDecimal) r[5],
                    (String) r[6], tiers.getOrDefault((Long) r[0], List.of()), (Long) r[7], (String) r[8], (BigDecimal) r[9],
                    (BigDecimal) r[10], (BigDecimal) r[11], (String) r[12], (String) r[13], (LocalDateTime) r[14]));
        }
        return plans;
    }

    private Map<Long, List<RatePlanMath.Tier>> tiers(final Collection<Long> planIds) {
        final Map<Long, List<RatePlanMath.Tier>> tiers = new HashMap<>();
        if (planIds.isEmpty()) {
            return tiers;
        }
        final String in = String.join(",", planIds.stream().map(id -> "?").toList());
        this.jdbcTemplate.query("select plan_id, from_balance, rate from m_savings_rate_plan_tier where plan_id in (" + in
                + ") order by plan_id, from_balance", (ResultSet rs) -> {
                    tiers.computeIfAbsent(rs.getLong("plan_id"), k -> new ArrayList<>())
                            .add(new RatePlanMath.Tier(rs.getBigDecimal("from_balance"), rs.getBigDecimal("rate")));
                }, planIds.toArray());
        return tiers;
    }

    public List<StoredPlan> productPlans(final Long productId) {
        return plans("where p.product_id = ?", productId);
    }

    public List<StoredPlan> accountPlans(final Long savingsId) {
        return plans("where p.savings_id = ?", savingsId);
    }

    /** An account's own plans and its product's, in one read: what its interest is computed from. */
    public List<StoredPlan> plansFor(final Long savingsId) {
        return plans("where p.savings_id = ? or p.product_id = (select s.product_id from m_savings_account s where s.id = ?)", savingsId,
                savingsId);
    }

    public Optional<StoredPlan> plan(final Long planId) {
        return plans("where p.id = ?", planId).stream().findFirst();
    }

    public boolean planOn(final Long productId, final Long savingsId, final LocalDate effectiveFrom) {
        final Long count = productId != null
                ? this.jdbcTemplate.queryForObject("select count(*) from m_savings_rate_plan where product_id = ? and effective_from = ?",
                        Long.class, productId, effectiveFrom)
                : this.jdbcTemplate.queryForObject("select count(*) from m_savings_rate_plan where savings_id = ? and effective_from = ?",
                        Long.class, savingsId, effectiveFrom);
        return count != null && count > 0;
    }

    public Long insertPlan(final Long productId, final Long savingsId, final LocalDate effectiveFrom, final String kind,
            final BigDecimal rate, final String tierMethod, final Long indexId, final BigDecimal margin, final BigDecimal floor,
            final BigDecimal cap, final String note, final Long by) {
        final Long id = insert(
                "insert into m_savings_rate_plan (product_id, savings_id, effective_from, kind, rate, tier_method, index_id, "
                        + "margin, floor_rate, cap_rate, note, created_by, created_at) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                productId, savingsId, effectiveFrom, kind, rate, tierMethod, indexId, margin, floor, cap, note, by, now());
        return id;
    }

    public void insertTier(final Long planId, final BigDecimal fromBalance, final BigDecimal rate) {
        this.jdbcTemplate.update("insert into m_savings_rate_plan_tier (plan_id, from_balance, rate) values (?, ?, ?)", planId, fromBalance,
                rate);
    }

    public void deletePlan(final Long planId) {
        this.jdbcTemplate.update("delete from m_savings_rate_plan_tier where plan_id = ?", planId);
        this.jdbcTemplate.update("delete from m_savings_rate_plan where id = ?", planId);
    }

    // ---- indexes -------------------------------------------------------------------------------------------------

    private static final String INDEX_COLUMNS = "i.id, i.code, i.name, i.description, u.username as created_by, i.created_at "
            + "from m_interest_index i left join m_appuser u on u.id = i.created_by ";

    private static Index index(final ResultSet rs) throws SQLException {
        return new Index(rs.getLong("id"), rs.getString("code"), rs.getString("name"), rs.getString("description"),
                rs.getString("created_by"), rs.getObject("created_at", LocalDateTime.class));
    }

    public List<Index> indexes() {
        return this.jdbcTemplate.query("select " + INDEX_COLUMNS + "order by i.code", (rs, n) -> index(rs));
    }

    public Optional<Index> index(final Long indexId) {
        return this.jdbcTemplate.query("select " + INDEX_COLUMNS + "where i.id = ?", (rs, n) -> index(rs), indexId).stream().findFirst();
    }

    public Optional<Index> indexByCode(final String code) {
        return this.jdbcTemplate.query("select " + INDEX_COLUMNS + "where upper(i.code) = upper(?)", (rs, n) -> index(rs), code).stream()
                .findFirst();
    }

    public void lockIndex(final Long indexId) {
        this.jdbcTemplate.queryForList("select id from m_interest_index where id = ? for update", Long.class, indexId);
    }

    public Long insertIndex(final String code, final String name, final String description, final Long by) {
        return insert("insert into m_interest_index (code, name, description, created_by, created_at) values (?, ?, ?, ?, ?)", code, name,
                description, by, now());
    }

    private static final String VALUE_COLUMNS = "v.id, v.index_id, v.effective_from, v.value, v.note, u.username as created_by, "
            + "v.created_at from m_interest_index_value v left join m_appuser u on u.id = v.created_by ";

    private static StoredIndexValue value(final ResultSet rs) throws SQLException {
        return new StoredIndexValue(rs.getLong("id"), rs.getLong("index_id"), JdbcSupport.getLocalDate(rs, "effective_from"),
                rs.getBigDecimal("value"), rs.getString("note"), rs.getString("created_by"),
                rs.getObject("created_at", LocalDateTime.class));
    }

    public List<StoredIndexValue> values(final Long indexId) {
        return this.jdbcTemplate.query("select " + VALUE_COLUMNS + "where v.index_id = ? order by v.effective_from", (rs, n) -> value(rs),
                indexId);
    }

    public Optional<StoredIndexValue> value(final Long indexId, final Long valueId) {
        return this.jdbcTemplate
                .query("select " + VALUE_COLUMNS + "where v.index_id = ? and v.id = ?", (rs, n) -> value(rs), indexId, valueId).stream()
                .findFirst();
    }

    /** Every value of the given indexes, by index, for the interest calculation. */
    public Map<Long, List<RatePlanMath.IndexValue>> valuesOf(final Collection<Long> indexIds) {
        final Map<Long, List<RatePlanMath.IndexValue>> values = new HashMap<>();
        if (indexIds.isEmpty()) {
            return values;
        }
        final String in = String.join(",", indexIds.stream().map(id -> "?").toList());
        this.jdbcTemplate.query(
                "select index_id, effective_from, value from m_interest_index_value where index_id in (" + in + ") order by effective_from",
                (ResultSet rs) -> {
                    values.computeIfAbsent(rs.getLong("index_id"), k -> new ArrayList<>())
                            .add(new RatePlanMath.IndexValue(JdbcSupport.getLocalDate(rs, "effective_from"), rs.getBigDecimal("value")));
                }, indexIds.toArray());
        return values;
    }

    public boolean valueOn(final Long indexId, final LocalDate effectiveFrom) {
        final Long count = this.jdbcTemplate.queryForObject(
                "select count(*) from m_interest_index_value where index_id = ? and effective_from = ?", Long.class, indexId,
                effectiveFrom);
        return count != null && count > 0;
    }

    public Long insertValue(final Long indexId, final LocalDate effectiveFrom, final BigDecimal value, final String note, final Long by) {
        return insert("insert into m_interest_index_value (index_id, effective_from, value, note, created_by, created_at) values "
                + "(?, ?, ?, ?, ?, ?)", indexId, effectiveFrom, value, note, by, now());
    }

    public void deleteValue(final Long valueId) {
        this.jdbcTemplate.update("delete from m_interest_index_value where id = ?", valueId);
    }

    /** Plans on the index, by scope, for the index view. */
    public long plansOnIndex(final Long indexId) {
        final Long count = this.jdbcTemplate.queryForObject("select count(*) from m_savings_rate_plan where index_id = ?", Long.class,
                indexId);
        return count == null ? 0 : count;
    }

    // ---- withdrawal limits ---------------------------------------------------------------------------------------

    private static final String LIMIT_COLUMNS = "l.id, l.product_id, l.savings_id, l.max_per_transaction, l.max_per_day, "
            + "l.max_count_per_day, l.note, u.username as updated_by, l.updated_at from m_savings_withdrawal_limit l "
            + "left join m_appuser u on u.id = l.updated_by ";

    private static Limit limit(final ResultSet rs) throws SQLException {
        return new Limit(rs.getLong("id"), JdbcSupport.getLong(rs, "product_id"), JdbcSupport.getLong(rs, "savings_id"),
                rs.getBigDecimal("max_per_transaction"), rs.getBigDecimal("max_per_day"), JdbcSupport.getInteger(rs, "max_count_per_day"),
                rs.getString("note"), rs.getString("updated_by"), rs.getObject("updated_at", LocalDateTime.class));
    }

    public Optional<Limit> productLimit(final Long productId) {
        return this.jdbcTemplate.query("select " + LIMIT_COLUMNS + "where l.product_id = ?", (rs, n) -> limit(rs), productId).stream()
                .findFirst();
    }

    public Optional<Limit> accountLimit(final Long savingsId) {
        return this.jdbcTemplate.query("select " + LIMIT_COLUMNS + "where l.savings_id = ?", (rs, n) -> limit(rs), savingsId).stream()
                .findFirst();
    }

    /** The limit a debit from the account is held to: its own, else its product's. */
    public Optional<Limit> limitFor(final Long savingsId) {
        return this.jdbcTemplate.query("select " + LIMIT_COLUMNS + "where l.savings_id = ? or l.product_id = (select s.product_id from "
                + "m_savings_account s where s.id = ? and s.deposit_type_enum = 100) order by case when l.savings_id is null then 1 else 0 end limit 1",
                (rs, n) -> limit(rs), savingsId, savingsId).stream().findFirst();
    }

    public void upsertLimit(final Long productId, final Long savingsId, final BigDecimal maxPerTransaction, final BigDecimal maxPerDay,
            final Integer maxCountPerDay, final String note, final Long by) {
        final int updated = productId != null
                ? this.jdbcTemplate.update(
                        "update m_savings_withdrawal_limit set max_per_transaction = ?, max_per_day = ?, "
                                + "max_count_per_day = ?, note = ?, updated_by = ?, updated_at = ? where product_id = ?",
                        maxPerTransaction, maxPerDay, maxCountPerDay, note, by, now(), productId)
                : this.jdbcTemplate.update(
                        "update m_savings_withdrawal_limit set max_per_transaction = ?, max_per_day = ?, "
                                + "max_count_per_day = ?, note = ?, updated_by = ?, updated_at = ? where savings_id = ?",
                        maxPerTransaction, maxPerDay, maxCountPerDay, note, by, now(), savingsId);
        if (updated == 0) {
            this.jdbcTemplate.update(
                    "insert into m_savings_withdrawal_limit (product_id, savings_id, max_per_transaction, max_per_day, "
                            + "max_count_per_day, note, updated_by, updated_at) values (?, ?, ?, ?, ?, ?, ?, ?)",
                    productId, savingsId, maxPerTransaction, maxPerDay, maxCountPerDay, note, by, now());
        }
    }

    public void deleteLimit(final Long productId, final Long savingsId) {
        if (productId != null) {
            this.jdbcTemplate.update("delete from m_savings_withdrawal_limit where product_id = ?", productId);
        } else {
            this.jdbcTemplate.update("delete from m_savings_withdrawal_limit where savings_id = ?", savingsId);
        }
    }

    public void recordLimitChange(final Long productId, final Long savingsId, final String field, final String oldValue,
            final String newValue, final String note, final Long by) {
        this.jdbcTemplate.update(
                "insert into m_savings_withdrawal_limit_change (product_id, savings_id, field_name, old_value, new_value, "
                        + "note, changed_by, changed_at) values (?, ?, ?, ?, ?, ?, ?, ?)",
                productId, savingsId, field, oldValue, newValue, note, by, now());
    }

    public List<LimitChange> limitChanges(final Long productId, final Long savingsId) {
        final String where = productId != null ? "c.product_id = ?" : "c.savings_id = ?";
        return this.jdbcTemplate.query(
                "select c.field_name, c.old_value, c.new_value, c.note, u.username as changed_by, c.changed_at from "
                        + "m_savings_withdrawal_limit_change c left join m_appuser u on u.id = c.changed_by where " + where
                        + " order by c.changed_at desc, c.id desc limit 200",
                (rs, n) -> new LimitChange(rs.getString("field_name"), rs.getString("old_value"), rs.getString("new_value"),
                        rs.getString("note"), rs.getString("changed_by"), rs.getObject("changed_at", LocalDateTime.class)),
                productId != null ? productId : savingsId);
    }

    /** Withdrawals from the account entered on a day, not reversed: what its daily limits are spent by. */
    public Usage withdrawalsEnteredOn(final Long savingsId, final LocalDate day) {
        return this.jdbcTemplate.queryForObject(
                "select count(*) as n, coalesce(sum(amount), 0) as total from m_savings_account_transaction "
                        + "where savings_account_id = ? and transaction_type_enum = 2 and is_reversed = false and submitted_on_date = ?",
                (rs, n) -> new Usage(rs.getInt("n"), rs.getBigDecimal("total")), savingsId, day);
    }

    /**
     * Active savings accounts on periodic accrual accounting that earn under a rate plan at a nominal rate of zero:
     * Fineract's own accrual selection leaves out every account at 0%, so the accrual job adds these.
     */
    public List<SavingsAccrualData> zeroRateAccrualAccounts(final LocalDate tillDate) {
        return this.jdbcTemplate.query("select s.id, s.account_no, s.accrued_till_date, msp.allow_overdraft, s.deposit_type_enum, "
                + "exists (select 1 from acc_product_mapping apm where apm.product_id = msp.id and apm.product_type = 2 "
                + "and apm.financial_account_type = 18) as receivable from m_savings_account s join m_savings_product msp on msp.id = s.product_id "
                + "where s.status_enum = 300 and coalesce(s.nominal_annual_interest_rate, 0) <= 0 and msp.accounting_type = 3 "
                + "and s.deposit_type_enum = 100 and s.interest_calculation_type_enum = 1 "
                + "and (s.accrued_till_date <= ? or s.accrued_till_date is null) "
                + "and exists (select 1 from m_savings_rate_plan p where p.savings_id = s.id or p.product_id = s.product_id) order by s.id",
                (rs, n) -> new SavingsAccrualData(rs.getLong("id"), rs.getString("account_no"),
                        JdbcSupport.getLocalDate(rs, "accrued_till_date"), rs.getBoolean("receivable"), rs.getBoolean("allow_overdraft"),
                        rs.getInt("deposit_type_enum")),
                tillDate);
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
