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
package org.apache.fineract.portfolio.creditappraisal.service;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import java.math.BigDecimal;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Types;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.domain.JdbcSupport;
import org.apache.fineract.portfolio.creditappraisal.data.CreditScoreData;
import org.apache.fineract.portfolio.creditappraisal.data.FinancialStatementData;
import org.apache.fineract.portfolio.creditappraisal.data.ScorecardData;
import org.apache.fineract.portfolio.creditappraisal.domain.ScoreEngine.Band;
import org.apache.fineract.portfolio.creditappraisal.domain.ScoreEngine.Card;
import org.apache.fineract.portfolio.creditappraisal.domain.ScoreEngine.Factor;
import org.apache.fineract.portfolio.creditappraisal.domain.ScoreEngine.FactorResult;
import org.apache.fineract.portfolio.creditappraisal.domain.ScoreEngine.Grade;
import org.apache.fineract.portfolio.creditappraisal.domain.StatementHead;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Component;

/** Reads and writes financial statements, scorecards and scores. */
@Component
@RequiredArgsConstructor
public class CreditAppraisalStore {

    private static final Gson GSON = new Gson();
    private static final String STATEMENT_COLUMNS = "s.id, s.client_id, s.loan_id, s.period_end, s.period_months, s.statement_basis, "
            + "s.currency_code, s.notes, s.is_active, uc.username as captured_by_name, s.captured_on_date, uv.username as voided_by_name, "
            + "s.voided_on_date, s.void_reason from m_financial_statement s left join m_appuser uc on uc.id = s.captured_by "
            + "left join m_appuser uv on uv.id = s.voided_by ";

    private final JdbcTemplate jdbcTemplate;

    public record ClientFacts(Long id, String displayName, Long officeId, LocalDate activationDate, LocalDate dateOfBirth) {
    }

    public record NewStatement(Long clientId, Long loanId, LocalDate periodEnd, int periodMonths, String basis, String currencyCode,
            String notes, Long capturedBy, LocalDate capturedOn) {
    }

    // ----- clients, offices, loans, currencies

    public Optional<ClientFacts> client(final Long clientId) {
        return this.jdbcTemplate
                .query("select id, display_name, office_id, activation_date, date_of_birth from m_client where id = ?",
                        (rs, n) -> new ClientFacts(rs.getLong("id"), rs.getString("display_name"), JdbcSupport.getLong(rs, "office_id"),
                                JdbcSupport.getLocalDate(rs, "activation_date"), JdbcSupport.getLocalDate(rs, "date_of_birth")),
                        clientId)
                .stream().findFirst();
    }

    public boolean officeWithin(final Long officeId, final String hierarchy) {
        return officeId != null && !this.jdbcTemplate
                .queryForList("select id from m_office where id = ? and hierarchy like ?", Long.class, officeId, hierarchy + "%").isEmpty();
    }

    public boolean lockClient(final Long clientId) {
        return !this.jdbcTemplate.queryForList("select id from m_client where id = ? for update", Long.class, clientId).isEmpty();
    }

    public Optional<Long> loanClient(final Long loanId) {
        return this.jdbcTemplate.queryForList("select client_id from m_loan where id = ?", Long.class, loanId).stream().findFirst();
    }

    public boolean currencyInUse(final String code) {
        return !this.jdbcTemplate.queryForList("select code from m_organisation_currency where code = ?", String.class, code).isEmpty();
    }

    // ----- statements

    public Optional<Long> activeDuplicate(final Long clientId, final LocalDate periodEnd, final String basis, final String currencyCode,
            final Long exceptId) {
        return this.jdbcTemplate.queryForList(
                "select id from m_financial_statement where client_id = ? and period_end = ? "
                        + "and statement_basis = ? and currency_code = ? and is_active = true and id <> ?",
                Long.class, clientId, Date.valueOf(periodEnd), basis, currencyCode, exceptId == null ? -1L : exceptId).stream().findFirst();
    }

    public Long insertStatement(final NewStatement s) {
        final KeyHolder keyHolder = new GeneratedKeyHolder();
        this.jdbcTemplate.update(connection -> {
            final PreparedStatement ps = connection.prepareStatement(
                    "insert into m_financial_statement (client_id, loan_id, period_end, period_months, statement_basis, currency_code, "
                            + "notes, is_active, captured_by, captured_on_date) values (?, ?, ?, ?, ?, ?, ?, true, ?, ?)",
                    new String[] { "id" });
            ps.setLong(1, s.clientId());
            setLong(ps, 2, s.loanId());
            ps.setDate(3, Date.valueOf(s.periodEnd()));
            ps.setInt(4, s.periodMonths());
            ps.setString(5, s.basis());
            ps.setString(6, s.currencyCode());
            ps.setString(7, s.notes());
            setLong(ps, 8, s.capturedBy());
            ps.setDate(9, Date.valueOf(s.capturedOn()));
            return ps;
        }, keyHolder);
        return keyHolder.getKey() == null ? null : keyHolder.getKey().longValue();
    }

    public void updateStatement(final Long id, final Long loanId, final LocalDate periodEnd, final int periodMonths, final String basis,
            final String currencyCode, final String notes) {
        this.jdbcTemplate.update(
                "update m_financial_statement set loan_id = ?, period_end = ?, period_months = ?, statement_basis = ?, "
                        + "currency_code = ?, notes = ? where id = ? and is_active = true",
                loanId, Date.valueOf(periodEnd), periodMonths, basis, currencyCode, notes, id);
    }

    public void replaceLines(final Long statementId, final Map<StatementHead, BigDecimal> lines) {
        this.jdbcTemplate.update("delete from m_financial_statement_line where statement_id = ?", statementId);
        for (final Map.Entry<StatementHead, BigDecimal> line : lines.entrySet()) {
            this.jdbcTemplate.update("insert into m_financial_statement_line (statement_id, head_code, amount) values (?, ?, ?)",
                    statementId, line.getKey().name(), line.getValue());
        }
    }

    public boolean voidStatement(final Long id, final Long userId, final LocalDate date, final String reason) {
        return this.jdbcTemplate.update("update m_financial_statement set is_active = false, voided_by = ?, voided_on_date = ?, "
                + "void_reason = ? where id = ? and is_active = true", userId, Date.valueOf(date), reason, id) == 1;
    }

    public List<FinancialStatementData> statements(final Long clientId) {
        return this.jdbcTemplate.query(
                "select " + STATEMENT_COLUMNS + "where s.client_id = ? order by s.is_active desc, s.period_end desc, " + "s.id desc",
                statementMapper(), clientId);
    }

    public Optional<FinancialStatementData> statement(final Long clientId, final Long statementId) {
        return this.jdbcTemplate
                .query("select " + STATEMENT_COLUMNS + "where s.client_id = ? and s.id = ?", statementMapper(), clientId, statementId)
                .stream().findFirst();
    }

    /** The client's newest active statement: the latest period end, then the latest captured. */
    public Optional<FinancialStatementData> latestActiveStatement(final Long clientId) {
        return this.jdbcTemplate.query(
                "select " + STATEMENT_COLUMNS + "where s.client_id = ? and s.is_active = true " + "order by s.period_end desc, s.id desc",
                statementMapper(), clientId).stream().findFirst();
    }

    public Map<StatementHead, BigDecimal> lines(final Long statementId) {
        final Map<StatementHead, BigDecimal> lines = new LinkedHashMap<>();
        this.jdbcTemplate.query("select head_code, amount from m_financial_statement_line where statement_id = ?", rs -> {
            final StatementHead head = StatementHead.fromCode(rs.getString("head_code"));
            if (head != null) {
                lines.put(head, plain(rs.getBigDecimal("amount")));
            }
        }, statementId);
        return lines;
    }

    // ----- scorecards

    public boolean nameTaken(final String name, final Long exceptId) {
        return !this.jdbcTemplate.queryForList("select id from m_credit_scorecard where lower(name) = lower(?) and id <> ?", Long.class,
                name, exceptId == null ? -1L : exceptId).isEmpty();
    }

    public Long insertScorecard(final String name, final String description, final Long userId, final LocalDate date) {
        final KeyHolder keyHolder = new GeneratedKeyHolder();
        this.jdbcTemplate.update(connection -> {
            final PreparedStatement ps = connection.prepareStatement("insert into m_credit_scorecard (name, description, is_active, "
                    + "created_by, created_on_date) values (?, ?, true, ?, ?)", new String[] { "id" });
            ps.setString(1, name);
            ps.setString(2, description);
            setLong(ps, 3, userId);
            ps.setDate(4, Date.valueOf(date));
            return ps;
        }, keyHolder);
        return keyHolder.getKey() == null ? null : keyHolder.getKey().longValue();
    }

    public void updateScorecard(final Long id, final String name, final String description, final Long userId, final LocalDate date) {
        this.jdbcTemplate.update(
                "update m_credit_scorecard set name = ?, description = ?, updated_by = ?, updated_on_date = ? where id = ?", name,
                description, userId, Date.valueOf(date), id);
    }

    public void setScorecardActive(final Long id, final boolean active, final Long userId, final LocalDate date) {
        this.jdbcTemplate.update("update m_credit_scorecard set is_active = ?, updated_by = ?, updated_on_date = ? where id = ?", active,
                userId, Date.valueOf(date), id);
    }

    /** Replaces the scorecard's factors, bands and grades. */
    public void replaceDefinition(final Long scorecardId, final List<Factor> factors, final List<Grade> grades) {
        this.jdbcTemplate.update("delete from m_credit_scorecard_band where factor_id in "
                + "(select id from m_credit_scorecard_factor where scorecard_id = ?)", scorecardId);
        this.jdbcTemplate.update("delete from m_credit_scorecard_factor where scorecard_id = ?", scorecardId);
        this.jdbcTemplate.update("delete from m_credit_rating_grade where scorecard_id = ?", scorecardId);
        int factorOrder = 0;
        for (final Factor factor : factors) {
            final int order = factorOrder++;
            final KeyHolder keyHolder = new GeneratedKeyHolder();
            this.jdbcTemplate.update(connection -> {
                final PreparedStatement ps = connection
                        .prepareStatement("insert into m_credit_scorecard_factor (scorecard_id, factor_code, "
                                + "label, missing_points, sort_order) values (?, ?, ?, ?, ?)", new String[] { "id" });
                ps.setLong(1, scorecardId);
                ps.setString(2, factor.code());
                ps.setString(3, factor.label());
                ps.setBigDecimal(4, factor.missingPoints());
                ps.setInt(5, order);
                return ps;
            }, keyHolder);
            final long factorId = keyHolder.getKey().longValue();
            int bandOrder = 0;
            for (final Band band : factor.bands()) {
                this.jdbcTemplate.update("insert into m_credit_scorecard_band (factor_id, min_value, max_value, points, label, sort_order) "
                        + "values (?, ?, ?, ?, ?, ?)", factorId, band.min(), band.max(), band.points(), band.label(), bandOrder++);
            }
        }
        int gradeOrder = 0;
        for (final Grade grade : grades) {
            this.jdbcTemplate.update("insert into m_credit_rating_grade (scorecard_id, grade, min_score, description, sort_order) "
                    + "values (?, ?, ?, ?, ?)", scorecardId, grade.grade(), grade.minScore(), grade.description(), gradeOrder++);
        }
    }

    public boolean scorecardInUse(final Long scorecardId) {
        return !this.jdbcTemplate.queryForList("select id from m_credit_score where scorecard_id = ?", Long.class, scorecardId).isEmpty();
    }

    public List<ScorecardData> scorecards(final Boolean active) {
        final List<Long> ids = this.jdbcTemplate.queryForList("select id from m_credit_scorecard"
                + (active == null ? "" : " where is_active = " + (active ? "true" : "false")) + " order by is_active desc, name",
                Long.class);
        final List<ScorecardData> cards = new ArrayList<>();
        for (final Long id : ids) {
            scorecard(id).ifPresent(cards::add);
        }
        return cards;
    }

    public Optional<ScorecardData> scorecard(final Long id) {
        return this.jdbcTemplate
                .query("select c.id, c.name, c.description, c.is_active, uc.username as created_by_name, c.created_on_date, "
                        + "uu.username as updated_by_name, c.updated_on_date from m_credit_scorecard c left join m_appuser uc on uc.id = c.created_by "
                        + "left join m_appuser uu on uu.id = c.updated_by where c.id = ?", (rs, n) -> {
                            final Card card = card(rs.getLong("id"), rs.getString("name"), rs.getBoolean("is_active"));
                            return new ScorecardData(card.id(), card.name(), rs.getString("description"), card.active(),
                                    scorecardInUse(card.id()), card.factors(), card.grades(), rs.getString("created_by_name"),
                                    JdbcSupport.getLocalDate(rs, "created_on_date"), rs.getString("updated_by_name"),
                                    JdbcSupport.getLocalDate(rs, "updated_on_date"));
                        }, id)
                .stream().findFirst();
    }

    private Card card(final Long id, final String name, final boolean active) {
        final List<Factor> factors = new ArrayList<>();
        final List<Long> factorIds = new ArrayList<>();
        this.jdbcTemplate.query("select id, factor_code, label, missing_points from m_credit_scorecard_factor where scorecard_id = ? "
                + "order by sort_order", rs -> {
                    factorIds.add(rs.getLong("id"));
                    factors.add(new Factor(rs.getString("factor_code"), rs.getString("label"), plain(rs.getBigDecimal("missing_points")),
                            new ArrayList<>()));
                }, id);
        for (int i = 0; i < factors.size(); i++) {
            final List<Band> bands = factors.get(i).bands();
            this.jdbcTemplate.query(
                    "select min_value, max_value, points, label from m_credit_scorecard_band where factor_id = ? " + "order by sort_order",
                    rs -> {
                        bands.add(new Band(plain(rs.getBigDecimal("min_value")), plain(rs.getBigDecimal("max_value")),
                                plain(rs.getBigDecimal("points")), rs.getString("label")));
                    }, factorIds.get(i));
        }
        final List<Grade> grades = this.jdbcTemplate.query(
                "select grade, min_score, description from m_credit_rating_grade " + "where scorecard_id = ? order by sort_order",
                (rs, n) -> new Grade(rs.getString("grade"), plain(rs.getBigDecimal("min_score")), rs.getString("description")), id);
        return new Card(id, name, active, factors, grades);
    }

    // ----- what a client's factors read

    public long count(final String sql, final Object... args) {
        final Long value = this.jdbcTemplate.queryForObject(sql, Long.class, args);
        return value == null ? 0 : value;
    }

    public Optional<LocalDate> earliestOverdueOnActiveLoans(final Long clientId) {
        return this.jdbcTemplate.query(
                "select min(a.overdue_since_date_derived) as overdue_since from m_loan_arrears_aging a "
                        + "join m_loan l on l.id = a.loan_id where l.client_id = ? and l.loan_status_id = 300",
                (rs, n) -> JdbcSupport.getLocalDate(rs, "overdue_since"), clientId).stream().filter(d -> d != null).findFirst();
    }

    public BigDecimal activeSavingsBalance(final Long clientId, final String currencyCode) {
        final BigDecimal value = this.jdbcTemplate.queryForObject("select coalesce(sum(account_balance_derived), 0) from m_savings_account "
                + "where client_id = ? and status_enum = 300 and currency_code = ?", BigDecimal.class, clientId, currencyCode);
        return plain(value == null ? BigDecimal.ZERO : value);
    }

    // ----- scores

    public record NewScore(Long clientId, Long scorecardId, Long statementId, Long loanId, BigDecimal score, BigDecimal maxScore,
            String grade, String gradeDescription, List<FactorResult> factors, Long computedBy, LocalDate computedOn) {
    }

    public Long insertScore(final NewScore s) {
        final KeyHolder keyHolder = new GeneratedKeyHolder();
        this.jdbcTemplate.update(connection -> {
            final PreparedStatement ps = connection.prepareStatement("insert into m_credit_score (client_id, scorecard_id, statement_id, "
                    + "loan_id, score, max_score, grade, grade_description, breakdown, computed_by, computed_on_date) "
                    + "values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", new String[] { "id" });
            ps.setLong(1, s.clientId());
            ps.setLong(2, s.scorecardId());
            setLong(ps, 3, s.statementId());
            setLong(ps, 4, s.loanId());
            ps.setBigDecimal(5, s.score());
            ps.setBigDecimal(6, s.maxScore());
            ps.setString(7, s.grade());
            ps.setString(8, s.gradeDescription());
            ps.setString(9, GSON.toJson(s.factors()));
            setLong(ps, 10, s.computedBy());
            ps.setDate(11, Date.valueOf(s.computedOn()));
            return ps;
        }, keyHolder);
        return keyHolder.getKey() == null ? null : keyHolder.getKey().longValue();
    }

    public List<CreditScoreData> scores(final Long clientId) {
        return this.jdbcTemplate.query("select " + SCORE_COLUMNS + "where cs.client_id = ? order by cs.id desc", scoreMapper(), clientId);
    }

    public Optional<CreditScoreData> score(final Long clientId, final Long scoreId) {
        return this.jdbcTemplate.query("select " + SCORE_COLUMNS + "where cs.client_id = ? and cs.id = ?", scoreMapper(), clientId, scoreId)
                .stream().findFirst();
    }

    private static final String SCORE_COLUMNS = "cs.id, cs.client_id, cs.scorecard_id, c.name as scorecard_name, cs.statement_id, cs.loan_id, "
            + "cs.score, cs.max_score, cs.grade, cs.grade_description, cs.breakdown, u.username as computed_by_name, cs.computed_on_date "
            + "from m_credit_score cs join m_credit_scorecard c on c.id = cs.scorecard_id left join m_appuser u on u.id = cs.computed_by ";

    private static RowMapper<CreditScoreData> scoreMapper() {
        return (rs, n) -> new CreditScoreData(rs.getLong("id"), rs.getLong("client_id"), rs.getLong("scorecard_id"),
                rs.getString("scorecard_name"), JdbcSupport.getLong(rs, "statement_id"), JdbcSupport.getLong(rs, "loan_id"),
                plain(rs.getBigDecimal("score")), plain(rs.getBigDecimal("max_score")), rs.getString("grade"),
                rs.getString("grade_description"),
                GSON.fromJson(rs.getString("breakdown"), new TypeToken<List<FactorResult>>() {}.getType()),
                rs.getString("computed_by_name"), JdbcSupport.getLocalDate(rs, "computed_on_date"));
    }

    private static RowMapper<FinancialStatementData> statementMapper() {
        return (rs, n) -> new FinancialStatementData(rs.getLong("id"), rs.getLong("client_id"), JdbcSupport.getLong(rs, "loan_id"),
                JdbcSupport.getLocalDate(rs, "period_end"), rs.getInt("period_months"), rs.getString("statement_basis"),
                rs.getString("currency_code"), rs.getString("notes"), rs.getBoolean("is_active"), rs.getString("captured_by_name"),
                JdbcSupport.getLocalDate(rs, "captured_on_date"), rs.getString("voided_by_name"),
                JdbcSupport.getLocalDate(rs, "voided_on_date"), rs.getString("void_reason"), null, null, null, null);
    }

    /** 500.000000 as 500, never 5E+2. */
    public static BigDecimal plain(final BigDecimal value) {
        return value == null ? null : new BigDecimal(value.stripTrailingZeros().toPlainString());
    }

    private static void setLong(final PreparedStatement ps, final int index, final Long value) throws SQLException {
        if (value == null) {
            ps.setNull(index, Types.BIGINT);
        } else {
            ps.setLong(index, value);
        }
    }
}
