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
package org.apache.fineract.infrastructure.regreturns.service;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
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

/** What report layouts and regulatory returns read and write (rows 271 and 280). */
@Component
@RequiredArgsConstructor
public class RegulatoryStore {

    public record LayoutRow(Long id, String name, String reportName, String definition, String createdBy, LocalDateTime createdAt,
            LocalDateTime updatedAt) {
    }

    public record ReturnRow(Long id, String code, String name, String description, String frequency, String definition, String createdBy,
            LocalDateTime createdAt, LocalDateTime updatedAt) {
    }

    public record OfficeRow(Long id, String name, String hierarchy) {
    }

    public record SubmissionRow(Long id, Long returnId, String returnCode, Long officeId, String officeName, String currencyCode,
            LocalDate asOfDate, LocalDate fromDate, String reference, String note, String result, String createdBy,
            LocalDateTime createdAt) {
    }

    private final JdbcTemplate jdbcTemplate;

    static LocalDateTime now() {
        return LocalDateTime.now(ZoneOffset.UTC);
    }

    // ---- report layouts

    /** Whether a report runs from SQL (a table report), which is what a layout can work on. */
    public boolean tableReportExists(final String reportName) {
        final Integer count = this.jdbcTemplate.queryForObject(
                "select count(*) from stretchy_report where report_name = ? and report_type = 'Table'", Integer.class, reportName);
        return count != null && count > 0;
    }

    public boolean layoutNameTaken(final String name, final Long exceptId) {
        final Integer count = this.jdbcTemplate.queryForObject(
                "select count(*) from m_report_layout where lower(name) = lower(?) and id <> ?", Integer.class, name,
                exceptId == null ? -1L : exceptId);
        return count != null && count > 0;
    }

    public Long insertLayout(final String name, final String reportName, final String definition, final Long userId) {
        final KeyHolder keyHolder = new GeneratedKeyHolder();
        this.jdbcTemplate.update(connection -> {
            final PreparedStatement ps = connection.prepareStatement(
                    "insert into m_report_layout (name, report_name, definition, created_by, " + "created_at) values (?, ?, ?, ?, ?)",
                    new String[] { "id" });
            ps.setString(1, name);
            ps.setString(2, reportName);
            ps.setString(3, definition);
            ps.setObject(4, userId);
            ps.setObject(5, now());
            return ps;
        }, keyHolder);
        return Objects.requireNonNull(keyHolder.getKey()).longValue();
    }

    public void updateLayout(final Long id, final String name, final String reportName, final String definition) {
        this.jdbcTemplate.update("update m_report_layout set name = ?, report_name = ?, definition = ?, updated_at = ? where id = ?", name,
                reportName, definition, now(), id);
    }

    public int deleteLayout(final Long id) {
        return this.jdbcTemplate.update("delete from m_report_layout where id = ?", id);
    }

    public List<LayoutRow> layouts() {
        return layoutQuery("", new Object[0]);
    }

    public Optional<LayoutRow> layout(final Long id) {
        return layoutQuery("where l.id = ? ", new Object[] { id }).stream().findFirst();
    }

    private List<LayoutRow> layoutQuery(final String where, final Object[] args) {
        return this.jdbcTemplate.query(
                "select l.id, l.name, l.report_name, l.definition, u.username, l.created_at, l.updated_at "
                        + "from m_report_layout l left join m_appuser u on u.id = l.created_by " + where + "order by l.name",
                (rs, rowNum) -> new LayoutRow(rs.getLong("id"), rs.getString("name"), rs.getString("report_name"),
                        rs.getString("definition"), rs.getString("username"), rs.getObject("created_at", LocalDateTime.class),
                        rs.getObject("updated_at", LocalDateTime.class)),
                args);
    }

    // ---- regulatory returns

    public boolean returnCodeTaken(final String code, final Long exceptId) {
        final Integer count = this.jdbcTemplate.queryForObject(
                "select count(*) from m_regulatory_return where lower(code) = lower(?) and id <> ?", Integer.class, code,
                exceptId == null ? -1L : exceptId);
        return count != null && count > 0;
    }

    public Long insertReturn(final String code, final String name, final String description, final String frequency,
            final String definition, final Long userId) {
        final KeyHolder keyHolder = new GeneratedKeyHolder();
        this.jdbcTemplate.update(connection -> {
            final PreparedStatement ps = connection.prepareStatement("insert into m_regulatory_return (code, name, description, frequency, "
                    + "definition, created_by, created_at) values (?, ?, ?, ?, ?, ?, ?)", new String[] { "id" });
            ps.setString(1, code);
            ps.setString(2, name);
            ps.setString(3, description);
            ps.setString(4, frequency);
            ps.setString(5, definition);
            ps.setObject(6, userId);
            ps.setObject(7, now());
            return ps;
        }, keyHolder);
        return Objects.requireNonNull(keyHolder.getKey()).longValue();
    }

    public void updateReturn(final Long id, final String code, final String name, final String description, final String frequency,
            final String definition) {
        this.jdbcTemplate.update("update m_regulatory_return set code = ?, name = ?, description = ?, frequency = ?, definition = ?, "
                + "updated_at = ? where id = ?", code, name, description, frequency, definition, now(), id);
    }

    public List<ReturnRow> returns() {
        return returnQuery("", new Object[0]);
    }

    public Optional<ReturnRow> regulatoryReturn(final Long id) {
        return returnQuery("where r.id = ? ", new Object[] { id }).stream().findFirst();
    }

    private List<ReturnRow> returnQuery(final String where, final Object[] args) {
        return this.jdbcTemplate.query("select r.id, r.code, r.name, r.description, r.frequency, r.definition, u.username, r.created_at, "
                + "r.updated_at from m_regulatory_return r left join m_appuser u on u.id = r.created_by " + where + "order by r.code",
                (rs, rowNum) -> new ReturnRow(rs.getLong("id"), rs.getString("code"), rs.getString("name"), rs.getString("description"),
                        rs.getString("frequency"), rs.getString("definition"), rs.getString("username"),
                        rs.getObject("created_at", LocalDateTime.class), rs.getObject("updated_at", LocalDateTime.class)),
                args);
    }

    public Optional<OfficeRow> office(final Long officeId) {
        return this.jdbcTemplate
                .query("select id, name, hierarchy from m_office where id = ?",
                        (rs, rowNum) -> new OfficeRow(rs.getLong("id"), rs.getString("name"), rs.getString("hierarchy")), officeId)
                .stream().findFirst();
    }

    /** The currency's decimal places as the bank set them up, 2 for a currency it has not. */
    public int decimalPlaces(final String currencyCode) {
        return this.jdbcTemplate.query("select decimal_places from m_organisation_currency where code = ?",
                (rs, rowNum) -> rs.getInt("decimal_places"), currencyCode).stream().findFirst().orElse(2);
    }

    /**
     * Each GL code's debits less credits in the office and the offices under it, in the currency, dated from (when
     * given) up to the date.
     */
    public Map<String, BigDecimal> debitsLessCredits(final String officeHierarchy, final String currencyCode, final LocalDate from,
            final LocalDate upTo) {
        final List<Object> args = new ArrayList<>(List.of(officeHierarchy + "%", currencyCode, upTo));
        String fromClause = "";
        if (from != null) {
            fromClause = "and je.entry_date >= ? ";
            args.add(from);
        }
        final Map<String, BigDecimal> result = new HashMap<>();
        this.jdbcTemplate.query("select ga.gl_code, sum(case when je.type_enum = 2 then je.amount else -je.amount end) as net "
                + "from acc_gl_journal_entry je join acc_gl_account ga on ga.id = je.account_id join m_office o on o.id = je.office_id "
                + "where o.hierarchy like ? and je.currency_code = ? and je.entry_date <= ? " + fromClause + "group by ga.gl_code", rs -> {
                    result.put(rs.getString("gl_code"), rs.getBigDecimal("net"));
                }, args.toArray());
        return result;
    }

    public Long insertSubmission(final Long returnId, final Long officeId, final String currencyCode, final LocalDate asOf,
            final LocalDate from, final String reference, final String note, final String result, final Long userId) {
        final KeyHolder keyHolder = new GeneratedKeyHolder();
        this.jdbcTemplate.update(connection -> {
            final PreparedStatement ps = connection.prepareStatement("insert into m_regulatory_return_submission (return_id, office_id, "
                    + "currency_code, as_of_date, from_date, reference, note, result, created_by, created_at) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    new String[] { "id" });
            ps.setLong(1, returnId);
            ps.setLong(2, officeId);
            ps.setString(3, currencyCode);
            ps.setObject(4, asOf);
            ps.setObject(5, from);
            ps.setString(6, reference);
            ps.setString(7, note);
            ps.setString(8, result);
            ps.setObject(9, userId);
            ps.setObject(10, now());
            return ps;
        }, keyHolder);
        return Objects.requireNonNull(keyHolder.getKey()).longValue();
    }

    public List<SubmissionRow> submissions(final Long returnId, final String officePattern, final int limit, final int offset) {
        return submissionQuery("where s.return_id = ? and o.hierarchy like ? order by s.id desc limit ? offset ?",
                new Object[] { returnId, officePattern, limit, offset }, false);
    }

    public Optional<SubmissionRow> submission(final Long id, final String officePattern) {
        return submissionQuery("where s.id = ? and o.hierarchy like ?", new Object[] { id, officePattern }, true).stream().findFirst();
    }

    private List<SubmissionRow> submissionQuery(final String where, final Object[] args, final boolean withResult) {
        return this.jdbcTemplate.query(
                "select s.id, s.return_id, r.code, s.office_id, o.name as office_name, s.currency_code, s.as_of_date, "
                        + "s.from_date, s.reference, s.note, " + (withResult ? "s.result" : "null as result")
                        + ", u.username, s.created_at "
                        + "from m_regulatory_return_submission s join m_regulatory_return r on r.id = s.return_id join m_office o on o.id = s.office_id "
                        + "left join m_appuser u on u.id = s.created_by " + where,
                (rs, rowNum) -> new SubmissionRow(rs.getLong("id"), rs.getLong("return_id"), rs.getString("code"), rs.getLong("office_id"),
                        rs.getString("office_name"), rs.getString("currency_code"), JdbcSupport.getLocalDate(rs, "as_of_date"),
                        JdbcSupport.getLocalDate(rs, "from_date"), rs.getString("reference"), rs.getString("note"), rs.getString("result"),
                        rs.getString("username"), rs.getObject("created_at", LocalDateTime.class)),
                args);
    }
}
