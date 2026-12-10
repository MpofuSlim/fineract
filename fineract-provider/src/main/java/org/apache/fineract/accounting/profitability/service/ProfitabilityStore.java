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
package org.apache.fineract.accounting.profitability.service;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.accounting.profitability.service.ProfitabilityRules.Basis;
import org.apache.fineract.accounting.profitability.service.ProfitabilityRules.Dimension;
import org.apache.fineract.accounting.profitability.service.ProfitabilityRules.Facts;
import org.apache.fineract.accounting.profitability.service.ProfitabilityRules.MatchType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Component;

/** Reads and writes for profitability (row 42). */
@Component
@RequiredArgsConstructor
public class ProfitabilityStore {

    public record ProfitCentreData(Long id, String code, String name, String description, int ruleCount, LocalDateTime createdAt,
            LocalDateTime updatedAt) {
    }

    public record RuleRow(int priority, MatchType matchType, long matchValue, long profitCentreId) {
    }

    public record TargetRow(Long id, BigDecimal percent) {
    }

    public record AllocationRow(Long id, String name, Dimension dimension, Long sourceId, Basis basis, List<TargetRow> targets,
            List<Long> glAccountIds) {
    }

    /** One account's debits less credits for one set of facts, over the report's dates. */
    public record LedgerRow(Facts facts, int accountType, String glCode, String glName, BigDecimal debitsLessCredits) {
    }

    public record OfficeRow(Long id, String name, String hierarchy) {
    }

    public record AccountFacts(Long id, String glCode, String name, int type) {
    }

    private final JdbcTemplate jdbcTemplate;

    // ---- reference data

    public int decimalPlaces(final String currencyCode) {
        return this.jdbcTemplate.query("select decimal_places from m_organisation_currency where code = ?",
                (rs, n) -> rs.getInt("decimal_places"), currencyCode).stream().findFirst().orElse(2);
    }

    public boolean currencyExists(final String currencyCode) {
        return count("select count(*) from m_organisation_currency where code = ?", currencyCode) > 0;
    }

    public Map<Long, OfficeRow> offices() {
        final Map<Long, OfficeRow> offices = new LinkedHashMap<>();
        this.jdbcTemplate.query("select id, name, hierarchy from m_office order by hierarchy", (RowCallbackHandler) rs -> offices
                .put(rs.getLong("id"), new OfficeRow(rs.getLong("id"), rs.getString("name"), rs.getString("hierarchy"))));
        return offices;
    }

    public Optional<AccountFacts> account(final Long id) {
        return this.jdbcTemplate.query("select id, gl_code, name, classification_enum from acc_gl_account where id = ?", (rs,
                n) -> new AccountFacts(rs.getLong("id"), rs.getString("gl_code"), rs.getString("name"), rs.getInt("classification_enum")),
                id).stream().findFirst();
    }

    /** The name of what a rule matches, or empty when it does not exist. */
    public Optional<String> matchName(final MatchType type, final long value) {
        final List<String> names = switch (type) {
            case LOAN_PRODUCT -> names("select name from m_product_loan where id = ?", value);
            case SAVINGS_PRODUCT -> names("select name from m_savings_product where id = ?", value);
            case CLIENT_LEGAL_FORM -> value == ProfitabilityRules.LEGAL_FORM_PERSON ? List.of("PERSON")
                    : value == ProfitabilityRules.LEGAL_FORM_ENTITY ? List.of("ENTITY") : List.of();
            case CLIENT_CLASSIFICATION -> names("select v.code_value from m_code_value v join m_code c on c.id = v.code_id "
                    + "where v.id = ? and c.code_name = 'ClientClassification'", value);
            case CLIENT_TYPE -> names(
                    "select v.code_value from m_code_value v join m_code c on c.id = v.code_id where v.id = ? and c.code_name = 'ClientType'",
                    value);
            case GL_ACCOUNT -> names("select concat(gl_code, ' ', name) from acc_gl_account where id = ?", value);
            case OFFICE -> names("select name from m_office where id = ?", value);
        };
        return names.stream().findFirst();
    }

    private List<String> names(final String sql, final long value) {
        return this.jdbcTemplate.queryForList(sql, String.class, value);
    }

    // ---- profit centres

    private static final String CENTRE_SELECT = "select pc.*, (select count(*) from m_profit_centre_rule r where r.profit_centre_id = pc.id) "
            + "as rule_count from m_profit_centre pc ";

    public List<ProfitCentreData> profitCentres() {
        return this.jdbcTemplate.query(CENTRE_SELECT + "order by pc.code", this::mapCentre);
    }

    public Optional<ProfitCentreData> profitCentre(final Long id) {
        return this.jdbcTemplate.query(CENTRE_SELECT + "where pc.id = ?", this::mapCentre, id).stream().findFirst();
    }

    private ProfitCentreData mapCentre(final ResultSet rs, final int n) throws SQLException {
        final Timestamp updated = rs.getTimestamp("updated_at");
        return new ProfitCentreData(rs.getLong("id"), rs.getString("code"), rs.getString("name"), rs.getString("description"),
                rs.getInt("rule_count"), rs.getTimestamp("created_at").toLocalDateTime(),
                updated == null ? null : updated.toLocalDateTime());
    }

    public boolean codeTaken(final String code, final Long exceptId) {
        return count("select count(*) from m_profit_centre where upper(code) = upper(?) and id <> ?", code,
                exceptId == null ? -1L : exceptId) > 0;
    }

    public boolean nameTaken(final String name, final Long exceptId) {
        return count("select count(*) from m_profit_centre where lower(name) = lower(?) and id <> ?", name,
                exceptId == null ? -1L : exceptId) > 0;
    }

    public Long insertProfitCentre(final String code, final String name, final String description, final Long userId,
            final LocalDateTime now) {
        final KeyHolder keyHolder = new GeneratedKeyHolder();
        this.jdbcTemplate.update(connection -> {
            final PreparedStatement ps = connection.prepareStatement(
                    "insert into m_profit_centre (code, name, description, created_by, created_at) values (?, ?, ?, ?, ?)",
                    new String[] { "id" });
            ps.setString(1, code);
            ps.setString(2, name);
            ps.setString(3, description);
            ps.setObject(4, userId);
            ps.setTimestamp(5, Timestamp.valueOf(now));
            return ps;
        }, keyHolder);
        return generatedId(keyHolder);
    }

    public void updateProfitCentre(final Long id, final String code, final String name, final String description, final LocalDateTime now) {
        this.jdbcTemplate.update("update m_profit_centre set code = ?, name = ?, description = ?, updated_at = ? where id = ?", code, name,
                description, Timestamp.valueOf(now), id);
    }

    public void deleteProfitCentre(final Long id) {
        this.jdbcTemplate.update("delete from m_profit_centre where id = ?", id);
    }

    /** How many profit centre rules and cost allocation rules name the profit centre. */
    public int uses(final Long id) {
        return count("select count(*) from m_profit_centre_rule where profit_centre_id = ?", id)
                + count("select count(*) from m_cost_allocation_rule where dimension = 'PROFIT_CENTRE' and source_id = ?", id)
                + count("select count(*) from m_cost_allocation_target t join m_cost_allocation_rule r on r.id = t.rule_id "
                        + "where r.dimension = 'PROFIT_CENTRE' and t.target_id = ?", id);
    }

    // ---- profit centre rules

    public List<RuleRow> rules() {
        return this.jdbcTemplate.query(
                "select priority, match_type, match_value, profit_centre_id from m_profit_centre_rule order by priority",
                (rs, n) -> new RuleRow(rs.getInt("priority"), MatchType.valueOf(rs.getString("match_type")), rs.getLong("match_value"),
                        rs.getLong("profit_centre_id")));
    }

    public void replaceRules(final List<RuleRow> rules) {
        this.jdbcTemplate.update("delete from m_profit_centre_rule");
        this.jdbcTemplate.batchUpdate(
                "insert into m_profit_centre_rule (priority, match_type, match_value, profit_centre_id) values (?, ?, ?, ?)",
                rules.stream().map(r -> new Object[] { r.priority(), r.matchType().name(), r.matchValue(), r.profitCentreId() }).toList());
    }

    // ---- cost allocation rules

    public List<AllocationRow> allocationRules() {
        final Map<Long, AllocationRow> rules = new LinkedHashMap<>();
        this.jdbcTemplate.query("select id, name, dimension, source_id, basis from m_cost_allocation_rule order by position",
                (RowCallbackHandler) rs -> rules.put(rs.getLong("id"),
                        new AllocationRow(rs.getLong("id"), rs.getString("name"), Dimension.valueOf(rs.getString("dimension")),
                                rs.getLong("source_id"), Basis.valueOf(rs.getString("basis")), new ArrayList<>(), new ArrayList<>())));
        this.jdbcTemplate.query("select rule_id, target_id, percent from m_cost_allocation_target order by rule_id, id", rs -> {
            final AllocationRow rule = rules.get(rs.getLong("rule_id"));
            if (rule != null) {
                rule.targets().add(new TargetRow(rs.getLong("target_id"), rs.getBigDecimal("percent")));
            }
        });
        this.jdbcTemplate.query("select rule_id, gl_account_id from m_cost_allocation_account order by rule_id, id", rs -> {
            final AllocationRow rule = rules.get(rs.getLong("rule_id"));
            if (rule != null) {
                rule.glAccountIds().add(rs.getLong("gl_account_id"));
            }
        });
        return new ArrayList<>(rules.values());
    }

    public void replaceAllocationRules(final List<AllocationRow> rules) {
        this.jdbcTemplate.update("delete from m_cost_allocation_rule");
        int position = 1;
        for (final AllocationRow rule : rules) {
            final int at = position++;
            final KeyHolder keyHolder = new GeneratedKeyHolder();
            this.jdbcTemplate.update(connection -> {
                final PreparedStatement ps = connection.prepareStatement(
                        "insert into m_cost_allocation_rule (position, name, dimension, source_id, basis) values (?, ?, ?, ?, ?)",
                        new String[] { "id" });
                ps.setInt(1, at);
                ps.setString(2, rule.name());
                ps.setString(3, rule.dimension().name());
                ps.setLong(4, rule.sourceId());
                ps.setString(5, rule.basis().name());
                return ps;
            }, keyHolder);
            final Long id = generatedId(keyHolder);
            this.jdbcTemplate.batchUpdate("insert into m_cost_allocation_target (rule_id, target_id, percent) values (?, ?, ?)",
                    rule.targets().stream().map(t -> new Object[] { id, t.id(), t.percent() }).toList());
            this.jdbcTemplate.batchUpdate("insert into m_cost_allocation_account (rule_id, gl_account_id) values (?, ?)",
                    rule.glAccountIds().stream().map(a -> new Object[] { id, a }).toList());
        }
    }

    // ---- the ledger

    /**
     * Income and expense, debits less credits, per office, account and what each entry was made by, in one currency
     * between two dates, for offices matching the hierarchy pattern. The fiscal year-end closing entries (row 30) are
     * left out: they would bring every income and expense to nothing.
     */
    public List<LedgerRow> ledger(final String currency, final LocalDate from, final LocalDate to, final String hierarchyPattern) {
        return this.jdbcTemplate.query("select je.office_id, je.account_id, a.classification_enum, a.gl_code, a.name as gl_name, "
                + "l.product_id as loan_product_id, s.product_id as savings_product_id, "
                + "coalesce(lc.legal_form_enum, sc.legal_form_enum, cc.legal_form_enum) as legal_form, "
                + "coalesce(lc.client_classification_cv_id, sc.client_classification_cv_id, cc.client_classification_cv_id) as classification_id, "
                + "coalesce(lc.client_type_cv_id, sc.client_type_cv_id, cc.client_type_cv_id) as client_type_id, "
                + "sum(case when je.type_enum = 2 then je.amount else -je.amount end) as dlc " //
                + "from acc_gl_journal_entry je join acc_gl_account a on a.id = je.account_id join m_office o on o.id = je.office_id "
                + "left join m_loan l on je.entity_type_enum = 1 and l.id = je.entity_id left join m_client lc on lc.id = l.client_id "
                + "left join m_savings_account s on je.entity_type_enum = 2 and s.id = je.entity_id "
                + "left join m_client sc on sc.id = s.client_id left join m_client cc on je.entity_type_enum = 5 and cc.id = je.entity_id "
                + "where je.currency_code = ? and je.entry_date >= ? and je.entry_date <= ? and a.classification_enum in (4, 5) "
                + "and o.hierarchy like ? and not exists (select 1 from m_fiscal_year_entry fe where fe.transaction_id = je.transaction_id) "
                + "group by je.office_id, je.account_id, a.classification_enum, a.gl_code, a.name, l.product_id, s.product_id, "
                + "coalesce(lc.legal_form_enum, sc.legal_form_enum, cc.legal_form_enum), "
                + "coalesce(lc.client_classification_cv_id, sc.client_classification_cv_id, cc.client_classification_cv_id), "
                + "coalesce(lc.client_type_cv_id, sc.client_type_cv_id, cc.client_type_cv_id)", (rs, n) -> {
                    final Facts facts = new Facts(rs.getLong("office_id"), rs.getLong("account_id"), nullableLong(rs, "loan_product_id"),
                            nullableLong(rs, "savings_product_id"), nullableInt(rs, "legal_form"), nullableLong(rs, "classification_id"),
                            nullableLong(rs, "client_type_id"));
                    return new LedgerRow(facts, rs.getInt("classification_enum"), rs.getString("gl_code"), rs.getString("gl_name"),
                            rs.getBigDecimal("dlc"));
                }, currency, from, to, hierarchyPattern);
    }

    private static Long nullableLong(final ResultSet rs, final String column) throws SQLException {
        final long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }

    private static Integer nullableInt(final ResultSet rs, final String column) throws SQLException {
        final int value = rs.getInt(column);
        return rs.wasNull() ? null : value;
    }

    private int count(final String sql, final Object... args) {
        final Integer n = this.jdbcTemplate.queryForObject(sql, Integer.class, args);
        return n == null ? 0 : n;
    }

    private static Long generatedId(final KeyHolder keyHolder) {
        return Objects.requireNonNull(keyHolder.getKey()).longValue();
    }
}
