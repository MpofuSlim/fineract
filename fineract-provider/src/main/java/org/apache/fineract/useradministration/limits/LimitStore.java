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
package org.apache.fineract.useradministration.limits;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.domain.JdbcSupport;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Component;

/** Posting limits of users and roles, the clients' exposure limits, and what both are measured against. */
@Component
@RequiredArgsConstructor
public class LimitStore {

    private static final String LIMIT_COLUMNS = "l.id, l.scope_type, l.scope_id, coalesce(u.username, r.name) as scope_name, l.limit_type, "
            + "l.currency_code, l.max_amount, c.username as updated_by, l.updated_at from m_user_limit l left join m_appuser u on "
            + "l.scope_type = 'USER' and u.id = l.scope_id left join m_role r on l.scope_type = 'ROLE' and r.id = l.scope_id "
            + "left join m_appuser c on c.id = l.updated_by ";

    private final JdbcTemplate jdbcTemplate;

    public record UserLimit(Long id, String scope, Long scopeId, String scopeName, String limitType, String currencyCode,
            BigDecimal maxAmount, String updatedBy, LocalDateTime updatedAt) {
    }

    /** A user's limit for one kind of posting in one currency, and where it comes from. */
    public record EffectiveLimit(String limitType, String currencyCode, BigDecimal maxAmount, String source, String sourceName) {
    }

    public record ExposureLimit(Long id, String currencyCode, Integer legalFormId, BigDecimal maxAmount, String updatedBy,
            LocalDateTime updatedAt) {
    }

    /** What a client owes or may draw, per currency. */
    public record Exposure(String currencyCode, BigDecimal loansOutstanding, BigDecimal loansApprovedNotDisbursed,
            BigDecimal overdraftLimits, BigDecimal total) {
    }

    static LocalDateTime now() {
        return LocalDateTime.now(ZoneOffset.UTC);
    }

    // ----- posting limits

    public List<UserLimit> limits(final String scope, final Long scopeId, final String limitType, final String currencyCode) {
        final StringBuilder where = new StringBuilder("where 1 = 1");
        final List<Object> args = new ArrayList<>();
        if (scope != null) {
            where.append(" and l.scope_type = ?");
            args.add(scope);
        }
        if (scopeId != null) {
            where.append(" and l.scope_id = ?");
            args.add(scopeId);
        }
        if (limitType != null) {
            where.append(" and l.limit_type = ?");
            args.add(limitType);
        }
        if (currencyCode != null) {
            where.append(" and l.currency_code = ?");
            args.add(currencyCode);
        }
        return this.jdbcTemplate.query(
                "select " + LIMIT_COLUMNS + where + " order by l.scope_type, scope_name, l.limit_type, l.currency_code",
                (rs, n) -> limit(rs), args.toArray());
    }

    public Optional<UserLimit> limit(final Long id) {
        return this.jdbcTemplate.query("select " + LIMIT_COLUMNS + "where l.id = ?", (rs, n) -> limit(rs), id).stream().findFirst();
    }

    private static UserLimit limit(final java.sql.ResultSet rs) throws java.sql.SQLException {
        return new UserLimit(rs.getLong("id"), rs.getString("scope_type"), rs.getLong("scope_id"), rs.getString("scope_name"),
                rs.getString("limit_type"), rs.getString("currency_code"), rs.getBigDecimal("max_amount"), rs.getString("updated_by"),
                rs.getObject("updated_at", LocalDateTime.class));
    }

    public boolean limitExists(final String scope, final Long scopeId, final String limitType, final String currencyCode) {
        return !this.jdbcTemplate.queryForList(
                "select id from m_user_limit where scope_type = ? and scope_id = ? and limit_type = ? and " + "currency_code = ?",
                Long.class, scope, scopeId, limitType, currencyCode).isEmpty();
    }

    public Long insertLimit(final String scope, final Long scopeId, final String limitType, final String currencyCode,
            final BigDecimal maxAmount, final Long by) {
        return insert("insert into m_user_limit (scope_type, scope_id, limit_type, currency_code, max_amount, updated_by, updated_at) "
                + "values (?, ?, ?, ?, ?, ?, ?)", scope, scopeId, limitType, currencyCode, maxAmount, by, now());
    }

    public void updateLimit(final Long id, final BigDecimal maxAmount, final Long by) {
        this.jdbcTemplate.update("update m_user_limit set max_amount = ?, updated_by = ?, updated_at = ? where id = ?", maxAmount, by,
                now(), id);
    }

    public void deleteLimit(final Long id) {
        this.jdbcTemplate.update("delete from m_user_limit where id = ?", id);
    }

    /**
     * A user's limit for one kind of posting in one currency: their own, if they have one; otherwise the highest that
     * any of their enabled roles sets (a role grants, so the most generous applies); none when neither sets one.
     */
    public Optional<EffectiveLimit> effectiveLimit(final Long userId, final String limitType, final String currencyCode) {
        final List<BigDecimal> own = this.jdbcTemplate.queryForList("select max_amount from m_user_limit where scope_type = 'USER' and "
                + "scope_id = ? and limit_type = ? and currency_code = ?", BigDecimal.class, userId, limitType, currencyCode);
        if (!own.isEmpty()) {
            return Optional.of(new EffectiveLimit(limitType, currencyCode, own.get(0), "USER", null));
        }
        return this.jdbcTemplate.query("select l.max_amount, r.name from m_user_limit l join m_appuser_role ar on ar.role_id = l.scope_id "
                + "join m_role r on r.id = l.scope_id where l.scope_type = 'ROLE' and ar.appuser_id = ? and r.is_disabled = false and "
                + "l.limit_type = ? and l.currency_code = ? order by l.max_amount desc",
                (rs, n) -> new EffectiveLimit(limitType, currencyCode, rs.getBigDecimal("max_amount"), "ROLE", rs.getString("name")),
                userId, limitType, currencyCode).stream().findFirst();
    }

    /** Every limit that binds a user, worked out per kind of posting and currency. */
    public List<EffectiveLimit> effectiveLimits(final Long userId) {
        final List<EffectiveLimit> out = new ArrayList<>();
        this.jdbcTemplate.query("select distinct l.limit_type, l.currency_code from m_user_limit l where (l.scope_type = 'USER' and "
                + "l.scope_id = ?) or (l.scope_type = 'ROLE' and l.scope_id in (select ar.role_id from m_appuser_role ar join m_role r on "
                + "r.id = ar.role_id where ar.appuser_id = ? and r.is_disabled = false)) order by l.limit_type, l.currency_code", rs -> {
                    effectiveLimit(userId, rs.getString("limit_type"), rs.getString("currency_code")).ifPresent(out::add);
                }, userId, userId);
        return out;
    }

    public boolean roleHeldBy(final Long roleId, final Long userId) {
        return !this.jdbcTemplate
                .queryForList("select role_id from m_appuser_role where role_id = ? and appuser_id = ?", Long.class, roleId, userId)
                .isEmpty();
    }

    public boolean roleExists(final Long roleId) {
        return !this.jdbcTemplate.queryForList("select id from m_role where id = ?", Long.class, roleId).isEmpty();
    }

    public boolean userExists(final Long userId) {
        return !this.jdbcTemplate.queryForList("select id from m_appuser where id = ? and is_deleted = false", Long.class, userId)
                .isEmpty();
    }

    public boolean currencyInUse(final String code) {
        return !this.jdbcTemplate.queryForList("select code from m_organisation_currency where code = ?", String.class, code).isEmpty();
    }

    /**
     * Whether a command of this permission can wait for a checker: a checker permission exists to approve it. (The
     * permission's can_maker_checker says whether maker-checker is switched on for it, not whether it can be.)
     */
    public boolean parkable(final String permissionCode) {
        return !this.jdbcTemplate.queryForList("select id from m_permission where code = ?", Long.class, permissionCode + "_CHECKER")
                .isEmpty();
    }

    // ----- what postings are measured in

    public Optional<String> savingsCurrency(final Long savingsId) {
        return this.jdbcTemplate.queryForList("select currency_code from m_savings_account where id = ?", String.class, savingsId).stream()
                .findFirst();
    }

    public record LoanFacts(Long clientId, String currencyCode, BigDecimal proposed, BigDecimal approved, BigDecimal totalOutstanding) {
    }

    public Optional<LoanFacts> loan(final Long loanId) {
        return this.jdbcTemplate.query(
                "select client_id, currency_code, principal_amount_proposed, approved_principal, "
                        + "total_outstanding_derived from m_loan where id = ?",
                (rs, n) -> new LoanFacts(JdbcSupport.getLong(rs, "client_id"), rs.getString("currency_code"),
                        rs.getBigDecimal("principal_amount_proposed"), rs.getBigDecimal("approved_principal"),
                        rs.getBigDecimal("total_outstanding_derived")),
                loanId).stream().findFirst();
    }

    public Optional<BigDecimal> writtenOff(final Long loanId) {
        return this.jdbcTemplate.queryForList("select total_writtenoff_derived from m_loan where id = ?", BigDecimal.class, loanId).stream()
                .filter(java.util.Objects::nonNull).findFirst();
    }

    // ----- exposure

    public List<ExposureLimit> exposureLimits() {
        return this.jdbcTemplate.query(
                "select l.id, l.currency_code, l.legal_form_id, l.max_amount, u.username as updated_by, l.updated_at "
                        + "from m_client_exposure_limit l left join m_appuser u on u.id = l.updated_by order by l.currency_code, l.legal_form_id",
                (rs, n) -> exposureLimit(rs));
    }

    public Optional<ExposureLimit> exposureLimit(final Long id) {
        return this.jdbcTemplate.query(
                "select l.id, l.currency_code, l.legal_form_id, l.max_amount, u.username as updated_by, l.updated_at "
                        + "from m_client_exposure_limit l left join m_appuser u on u.id = l.updated_by where l.id = ?",
                (rs, n) -> exposureLimit(rs), id).stream().findFirst();
    }

    private static ExposureLimit exposureLimit(final java.sql.ResultSet rs) throws java.sql.SQLException {
        return new ExposureLimit(rs.getLong("id"), rs.getString("currency_code"), JdbcSupport.getInteger(rs, "legal_form_id"),
                rs.getBigDecimal("max_amount"), rs.getString("updated_by"), rs.getObject("updated_at", LocalDateTime.class));
    }

    public boolean exposureLimitExists(final String currencyCode, final Integer legalFormId) {
        return legalFormId == null
                ? !this.jdbcTemplate
                        .queryForList("select id from m_client_exposure_limit where currency_code = ? and legal_form_id is null",
                                Long.class, currencyCode)
                        .isEmpty()
                : !this.jdbcTemplate.queryForList("select id from m_client_exposure_limit where currency_code = ? and legal_form_id = ?",
                        Long.class, currencyCode, legalFormId).isEmpty();
    }

    public Long insertExposureLimit(final String currencyCode, final Integer legalFormId, final BigDecimal maxAmount, final Long by) {
        return insert("insert into m_client_exposure_limit (currency_code, legal_form_id, max_amount, updated_by, updated_at) values "
                + "(?, ?, ?, ?, ?)", currencyCode, legalFormId, maxAmount, by, now());
    }

    public void updateExposureLimit(final Long id, final BigDecimal maxAmount, final Long by) {
        this.jdbcTemplate.update("update m_client_exposure_limit set max_amount = ?, updated_by = ?, updated_at = ? where id = ?",
                maxAmount, by, now(), id);
    }

    public void deleteExposureLimit(final Long id) {
        this.jdbcTemplate.update("delete from m_client_exposure_limit where id = ?", id);
    }

    /** The limit for a client of a legal form in a currency: one for that form, else one for every form. */
    public Optional<BigDecimal> exposureLimitFor(final String currencyCode, final Integer legalFormId) {
        return this.jdbcTemplate.queryForList(
                "select max_amount from m_client_exposure_limit where currency_code = ? and (legal_form_id = ? "
                        + "or legal_form_id is null) order by case when legal_form_id is null then 1 else 0 end",
                BigDecimal.class, currencyCode, legalFormId).stream().findFirst();
    }

    public boolean clientExists(final Long clientId) {
        return !this.jdbcTemplate.queryForList("select id from m_client where id = ?", Long.class, clientId).isEmpty();
    }

    /** The client's legal form (1 person, 2 entity), or null when it has none recorded. */
    public Integer legalFormOrNull(final Long clientId) {
        final List<Integer> forms = this.jdbcTemplate.query("select legal_form_enum from m_client where id = ?",
                (rs, n) -> JdbcSupport.getInteger(rs, "legal_form_enum"), clientId);
        return forms.isEmpty() ? null : forms.get(0);
    }

    public void lockClient(final Long clientId) {
        this.jdbcTemplate.queryForList("select id from m_client where id = ? for update", Long.class, clientId);
    }

    /**
     * A client's exposure: the principal outstanding on their active loans, the approved principal of loans approved
     * and not yet disbursed, and the overdraft limits of their active savings accounts.
     */
    public List<Exposure> exposure(final Long clientId) {
        return this.jdbcTemplate.query("select currency_code, sum(outstanding) as outstanding, sum(approved) as approved, "
                + "sum(overdraft) as overdraft from (select currency_code, coalesce(principal_outstanding_derived, 0) as outstanding, 0 as "
                + "approved, 0 as overdraft from m_loan where client_id = ? and loan_status_id = 300 union all select currency_code, 0, "
                + "coalesce(approved_principal, 0), 0 from m_loan where client_id = ? and loan_status_id = 200 union all select "
                + "currency_code, 0, 0, coalesce(overdraft_limit, 0) from m_savings_account where client_id = ? and status_enum = 300 and "
                + "allow_overdraft = true) e group by currency_code order by currency_code", (rs, n) -> {
                    final BigDecimal outstanding = zero(rs.getBigDecimal("outstanding"));
                    final BigDecimal approved = zero(rs.getBigDecimal("approved"));
                    final BigDecimal overdraft = zero(rs.getBigDecimal("overdraft"));
                    return new Exposure(rs.getString("currency_code"), outstanding, approved, overdraft,
                            outstanding.add(approved).add(overdraft));
                }, clientId, clientId, clientId);
    }

    private static BigDecimal zero(final BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }

    private Long insert(final String sql, final Object... args) {
        final KeyHolder keys = new GeneratedKeyHolder();
        this.jdbcTemplate.update(connection -> {
            final java.sql.PreparedStatement statement = connection.prepareStatement(sql, new String[] { "id" });
            for (int i = 0; i < args.length; i++) {
                statement.setObject(i + 1, args[i]);
            }
            return statement;
        }, keys);
        final Number key = keys.getKey();
        return key == null ? null : key.longValue();
    }
}
