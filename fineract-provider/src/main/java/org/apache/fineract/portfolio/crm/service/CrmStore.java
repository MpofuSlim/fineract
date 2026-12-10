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
package org.apache.fineract.portfolio.crm.service;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.domain.JdbcSupport;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Component;

/** What the CRM reads and writes (row 54). Every read is limited to an office hierarchy pattern. */
@Component
@RequiredArgsConstructor
public class CrmStore {

    public record LeadData(Long id, Long officeId, String officeName, String firstname, String lastname, String companyName,
            String mobileNo, String emailAddress, String source, String interest, BigDecimal expectedAmount, String currencyCode,
            String stage, Long staffId, String staffName, Long clientId, String clientName, String lostReason, LocalDateTime stageChangedAt,
            String createdBy, LocalDateTime createdAt, LocalDateTime updatedAt) {
    }

    public record StageChange(String fromStage, String toStage, String note, String changedBy, LocalDateTime changedAt) {
    }

    public record InteractionData(Long id, Long officeId, Long clientId, Long leadId, String channel, String direction,
            LocalDateTime occurredAt, String summary, String outcome, Long staffId, String staffName, String recordedBy,
            LocalDateTime recordedAt) {
    }

    public record ActivityData(Long id, Long officeId, Long clientId, String clientName, Long leadId, String leadName, String subject,
            String description, LocalDate dueDate, Long staffId, String staffName, String status, boolean overdue, String closingNote,
            String closedBy, LocalDateTime closedAt, String createdBy, LocalDateTime createdAt) {
    }

    public record PartyRef(Long id, Long officeId, String hierarchy, String name) {
    }

    public record StaffRef(Long id, Long officeId, String hierarchy, boolean active, String name) {
    }

    public record ClientMatch(Long id, String displayName, String mobileNo, String emailAddress, Long officeId) {
    }

    /** What lead and activity lists filter on. Null means any. */
    public record LeadFilter(Long officeId, String stage, Long staffId, String search) {
    }

    public record ActivityFilter(Long officeId, Long staffId, String status, boolean overdueOnly, Long clientId, Long leadId) {
    }

    private final JdbcTemplate jdbcTemplate;

    // ---- references

    public Optional<PartyRef> office(final Long id) {
        return this.jdbcTemplate.query("select id, id as office_id, hierarchy, name from m_office where id = ?", this::party, id).stream()
                .findFirst();
    }

    public Optional<PartyRef> client(final Long id) {
        return this.jdbcTemplate.query("select c.id, c.office_id, o.hierarchy, c.display_name as name from m_client c "
                + "join m_office o on o.id = c.office_id where c.id = ?", this::party, id).stream().findFirst();
    }

    public Optional<StaffRef> staff(final Long id) {
        return this.jdbcTemplate.query(
                "select s.id, s.office_id, o.hierarchy, s.is_active, s.display_name from m_staff s "
                        + "join m_office o on o.id = s.office_id where s.id = ?",
                (rs, n) -> new StaffRef(rs.getLong("id"), rs.getLong("office_id"), rs.getString("hierarchy"), rs.getBoolean("is_active"),
                        rs.getString("display_name")),
                id).stream().findFirst();
    }

    private PartyRef party(final ResultSet rs, final int n) throws SQLException {
        return new PartyRef(rs.getLong("id"), rs.getLong("office_id"), rs.getString("hierarchy"), rs.getString("name"));
    }

    // ---- leads

    public Long insertLead(final Long officeId, final String firstname, final String lastname, final String companyName,
            final String mobileNo, final String emailAddress, final String source, final String interest, final BigDecimal expectedAmount,
            final String currencyCode, final Long staffId, final Long userId, final LocalDateTime now) {
        final KeyHolder keyHolder = new GeneratedKeyHolder();
        this.jdbcTemplate.update(connection -> {
            final PreparedStatement ps = connection
                    .prepareStatement("insert into m_crm_lead (office_id, firstname, lastname, company_name, "
                            + "mobile_no, email_address, source, interest, expected_amount, currency_code, stage, staff_id, stage_changed_at, created_by, "
                            + "created_at) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", new String[] { "id" });
            ps.setLong(1, officeId);
            ps.setString(2, firstname);
            ps.setString(3, lastname);
            ps.setString(4, companyName);
            ps.setString(5, mobileNo);
            ps.setString(6, emailAddress);
            ps.setString(7, source);
            ps.setString(8, interest);
            ps.setBigDecimal(9, expectedAmount);
            ps.setString(10, currencyCode);
            ps.setString(11, CrmRules.NEW);
            ps.setObject(12, staffId);
            ps.setObject(13, now);
            ps.setObject(14, userId);
            ps.setObject(15, now);
            return ps;
        }, keyHolder);
        return Objects.requireNonNull(keyHolder.getKey()).longValue();
    }

    public void updateLead(final LeadData lead, final LocalDateTime now) {
        this.jdbcTemplate.update("update m_crm_lead set office_id = ?, firstname = ?, lastname = ?, company_name = ?, mobile_no = ?, "
                + "email_address = ?, source = ?, interest = ?, expected_amount = ?, currency_code = ?, stage = ?, staff_id = ?, client_id = ?, "
                + "lost_reason = ?, stage_changed_at = ?, updated_at = ? where id = ?", lead.officeId(), lead.firstname(), lead.lastname(),
                lead.companyName(), lead.mobileNo(), lead.emailAddress(), lead.source(), lead.interest(), lead.expectedAmount(),
                lead.currencyCode(), lead.stage(), lead.staffId(), lead.clientId(), lead.lostReason(), lead.stageChangedAt(), now,
                lead.id());
    }

    /** Locks the lead row so two changes to its stage queue. */
    public void lockLead(final Long id) {
        this.jdbcTemplate.queryForList("select id from m_crm_lead where id = ? for update", Long.class, id);
    }

    public void insertStageChange(final Long leadId, final String from, final String to, final String note, final Long userId,
            final LocalDateTime now) {
        this.jdbcTemplate.update(
                "insert into m_crm_lead_stage (lead_id, from_stage, to_stage, note, changed_by, changed_at) " + "values (?, ?, ?, ?, ?, ?)",
                leadId, from, to, note, userId, now);
    }

    private static final String LEAD_SELECT = "select l.*, o.name as office_name, s.display_name as staff_name, "
            + "c.display_name as client_name, u.username as created_by_name from m_crm_lead l join m_office o on o.id = l.office_id "
            + "left join m_staff s on s.id = l.staff_id left join m_client c on c.id = l.client_id "
            + "left join m_appuser u on u.id = l.created_by ";

    public Optional<LeadData> lead(final Long id, final String officePattern) {
        return this.jdbcTemplate.query(LEAD_SELECT + "where l.id = ? and o.hierarchy like ?", this::lead, id, officePattern).stream()
                .findFirst();
    }

    public List<LeadData> leads(final LeadFilter filter, final String officePattern, final int limit, final int offset) {
        final StringBuilder sql = new StringBuilder(LEAD_SELECT).append("where o.hierarchy like ? ");
        final List<Object> args = new ArrayList<>(List.of(officePattern));
        if (filter.officeId() != null) {
            sql.append("and l.office_id = ? ");
            args.add(filter.officeId());
        }
        if (filter.stage() != null) {
            sql.append("and l.stage = ? ");
            args.add(filter.stage());
        }
        if (filter.staffId() != null) {
            sql.append("and l.staff_id = ? ");
            args.add(filter.staffId());
        }
        if (filter.search() != null) {
            sql.append("and (lower(coalesce(l.firstname, '') || ' ' || coalesce(l.lastname, '')) like ? or lower(l.company_name) like ? "
                    + "or l.mobile_no like ? or lower(l.email_address) like ?) ");
            final String like = "%" + filter.search().toLowerCase(java.util.Locale.ROOT) + "%";
            args.addAll(List.of(like, like, like, like));
        }
        sql.append("order by l.stage_changed_at desc, l.id desc limit ? offset ?");
        args.add(limit);
        args.add(offset);
        return this.jdbcTemplate.query(sql.toString(), this::lead, args.toArray());
    }

    /** The leads converted to a client. */
    public List<LeadData> leadsOfClient(final Long clientId, final String officePattern) {
        return this.jdbcTemplate.query(LEAD_SELECT + "where l.client_id = ? and o.hierarchy like ? order by l.id", this::lead, clientId,
                officePattern);
    }

    private LeadData lead(final ResultSet rs, final int n) throws SQLException {
        return new LeadData(rs.getLong("id"), rs.getLong("office_id"), rs.getString("office_name"), rs.getString("firstname"),
                rs.getString("lastname"), rs.getString("company_name"), rs.getString("mobile_no"), rs.getString("email_address"),
                rs.getString("source"), rs.getString("interest"), rs.getBigDecimal("expected_amount"), rs.getString("currency_code"),
                rs.getString("stage"), JdbcSupport.getLong(rs, "staff_id"), rs.getString("staff_name"),
                JdbcSupport.getLong(rs, "client_id"), rs.getString("client_name"), rs.getString("lost_reason"),
                rs.getObject("stage_changed_at", LocalDateTime.class), rs.getString("created_by_name"),
                rs.getObject("created_at", LocalDateTime.class), rs.getObject("updated_at", LocalDateTime.class));
    }

    public List<StageChange> stageHistory(final Long leadId) {
        return this.jdbcTemplate.query(
                "select h.from_stage, h.to_stage, h.note, u.username, h.changed_at from m_crm_lead_stage h "
                        + "left join m_appuser u on u.id = h.changed_by where h.lead_id = ? order by h.id",
                (rs, n) -> new StageChange(rs.getString("from_stage"), rs.getString("to_stage"), rs.getString("note"),
                        rs.getString("username"), rs.getObject("changed_at", LocalDateTime.class)),
                leadId);
    }

    /** Clients in the user's offices with the lead's mobile number or email address: perhaps already a client. */
    public List<ClientMatch> possibleClients(final String mobileNo, final String emailAddress, final String officePattern) {
        final List<String> matches = new ArrayList<>();
        final List<Object> args = new ArrayList<>(List.of(officePattern));
        if (mobileNo != null) {
            matches.add("c.mobile_no = ?");
            args.add(mobileNo);
        }
        if (emailAddress != null) {
            matches.add("lower(c.email_address) = lower(?)");
            args.add(emailAddress);
        }
        if (matches.isEmpty()) {
            return List.of();
        }
        return this.jdbcTemplate.query(
                "select c.id, c.display_name, c.mobile_no, c.email_address, c.office_id from m_client c "
                        + "join m_office o on o.id = c.office_id where o.hierarchy like ? and (" + String.join(" or ", matches)
                        + ") order by c.id limit 10",
                (rs, n) -> new ClientMatch(rs.getLong("id"), rs.getString("display_name"), rs.getString("mobile_no"),
                        rs.getString("email_address"), rs.getLong("office_id")),
                args.toArray());
    }

    public List<CrmRules.StageCount> stageCounts(final String officeHierarchy, final Long staffId) {
        final List<Object> args = new ArrayList<>(List.of(officeHierarchy + "%"));
        String staffClause = "";
        if (staffId != null) {
            staffClause = "and l.staff_id = ? ";
            args.add(staffId);
        }
        return this.jdbcTemplate.query(
                "select l.stage, l.currency_code, count(*) as leads, sum(l.expected_amount) as amount "
                        + "from m_crm_lead l join m_office o on o.id = l.office_id where o.hierarchy like ? " + staffClause
                        + "group by l.stage, l.currency_code",
                (rs, n) -> new CrmRules.StageCount(rs.getString("stage"), rs.getString("currency_code"), rs.getLong("leads"),
                        rs.getBigDecimal("amount")),
                args.toArray());
    }

    // ---- interactions

    public Long insertInteraction(final Long officeId, final Long clientId, final Long leadId, final String channel, final String direction,
            final LocalDateTime occurredAt, final String summary, final String outcome, final Long staffId, final Long userId,
            final LocalDateTime now) {
        final KeyHolder keyHolder = new GeneratedKeyHolder();
        this.jdbcTemplate.update(connection -> {
            final PreparedStatement ps = connection.prepareStatement(
                    "insert into m_crm_interaction (office_id, client_id, lead_id, channel, "
                            + "direction, occurred_at, summary, outcome, staff_id, created_by, created_at) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    new String[] { "id" });
            ps.setLong(1, officeId);
            ps.setObject(2, clientId);
            ps.setObject(3, leadId);
            ps.setString(4, channel);
            ps.setString(5, direction);
            ps.setObject(6, occurredAt);
            ps.setString(7, summary);
            ps.setString(8, outcome);
            ps.setObject(9, staffId);
            ps.setObject(10, userId);
            ps.setObject(11, now);
            return ps;
        }, keyHolder);
        return Objects.requireNonNull(keyHolder.getKey()).longValue();
    }

    /**
     * A client's or a lead's contact history, newest first. A client's includes what was recorded on the leads
     * converted to it.
     */
    public List<InteractionData> interactions(final Long clientId, final Long leadId, final String officePattern, final int limit,
            final int offset) {
        final String subject = clientId != null ? "(i.client_id = ? or i.lead_id in (select id from m_crm_lead where client_id = ?)) "
                : "i.lead_id = ? ";
        final List<Object> args = new ArrayList<>();
        if (clientId != null) {
            args.add(clientId);
            args.add(clientId);
        } else {
            args.add(leadId);
        }
        args.add(officePattern);
        args.add(limit);
        args.add(offset);
        return this.jdbcTemplate.query("select i.*, s.display_name as staff_name, u.username from m_crm_interaction i "
                + "join m_office o on o.id = i.office_id left join m_staff s on s.id = i.staff_id left join m_appuser u on u.id = i.created_by "
                + "where " + subject + "and o.hierarchy like ? order by i.occurred_at desc, i.id desc limit ? offset ?",
                (rs, n) -> new InteractionData(rs.getLong("id"), rs.getLong("office_id"), JdbcSupport.getLong(rs, "client_id"),
                        JdbcSupport.getLong(rs, "lead_id"), rs.getString("channel"), rs.getString("direction"),
                        rs.getObject("occurred_at", LocalDateTime.class), rs.getString("summary"), rs.getString("outcome"),
                        JdbcSupport.getLong(rs, "staff_id"), rs.getString("staff_name"), rs.getString("username"),
                        rs.getObject("created_at", LocalDateTime.class)),
                args.toArray());
    }

    // ---- activities

    public Long insertActivity(final Long officeId, final Long clientId, final Long leadId, final String subject, final String description,
            final LocalDate dueDate, final Long staffId, final Long userId, final LocalDateTime now) {
        final KeyHolder keyHolder = new GeneratedKeyHolder();
        this.jdbcTemplate.update(connection -> {
            final PreparedStatement ps = connection.prepareStatement(
                    "insert into m_crm_activity (office_id, client_id, lead_id, subject, "
                            + "description, due_date, staff_id, status, created_by, created_at) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    new String[] { "id" });
            ps.setLong(1, officeId);
            ps.setObject(2, clientId);
            ps.setObject(3, leadId);
            ps.setString(4, subject);
            ps.setString(5, description);
            ps.setObject(6, dueDate);
            ps.setObject(7, staffId);
            ps.setString(8, CrmRules.OPEN);
            ps.setObject(9, userId);
            ps.setObject(10, now);
            return ps;
        }, keyHolder);
        return Objects.requireNonNull(keyHolder.getKey()).longValue();
    }

    /** Changes an open activity. Returns 0 when it was closed in the meantime. */
    public int updateOpenActivity(final Long id, final String subject, final String description, final LocalDate dueDate,
            final Long staffId, final String status, final String closingNote, final Long closedBy, final LocalDateTime closedAt,
            final LocalDateTime now) {
        return this.jdbcTemplate.update(
                "update m_crm_activity set subject = ?, description = ?, due_date = ?, staff_id = ?, status = ?, "
                        + "closing_note = ?, closed_by = ?, closed_at = ?, updated_at = ? where id = ? and status = ?",
                subject, description, dueDate, staffId, status, closingNote, closedBy, closedAt, now, id, CrmRules.OPEN);
    }

    private static final String ACTIVITY_SELECT = "select a.*, s.display_name as staff_name, c.display_name as client_name, "
            + "coalesce(l.company_name, trim(coalesce(l.firstname, '') || ' ' || coalesce(l.lastname, ''))) as lead_name, "
            + "cu.username as closed_by_name, u.username as created_by_name from m_crm_activity a join m_office o on o.id = a.office_id "
            + "left join m_staff s on s.id = a.staff_id left join m_client c on c.id = a.client_id left join m_crm_lead l on l.id = a.lead_id "
            + "left join m_appuser cu on cu.id = a.closed_by left join m_appuser u on u.id = a.created_by ";

    public Optional<ActivityData> activity(final Long id, final String officePattern, final LocalDate today) {
        return this.jdbcTemplate
                .query(ACTIVITY_SELECT + "where a.id = ? and o.hierarchy like ?", (rs, n) -> activity(rs, today), id, officePattern)
                .stream().findFirst();
    }

    public List<ActivityData> activities(final ActivityFilter filter, final String officePattern, final LocalDate today, final int limit,
            final int offset) {
        final StringBuilder sql = new StringBuilder(ACTIVITY_SELECT).append("where o.hierarchy like ? ");
        final List<Object> args = new ArrayList<>(List.of(officePattern));
        if (filter.officeId() != null) {
            sql.append("and a.office_id = ? ");
            args.add(filter.officeId());
        }
        if (filter.staffId() != null) {
            sql.append("and a.staff_id = ? ");
            args.add(filter.staffId());
        }
        if (filter.overdueOnly()) {
            sql.append("and a.status = ? and a.due_date < ? ");
            args.add(CrmRules.OPEN);
            args.add(today);
        } else if (filter.status() != null) {
            sql.append("and a.status = ? ");
            args.add(filter.status());
        }
        if (filter.clientId() != null) {
            sql.append("and (a.client_id = ? or a.lead_id in (select id from m_crm_lead where client_id = ?)) ");
            args.add(filter.clientId());
            args.add(filter.clientId());
        }
        if (filter.leadId() != null) {
            sql.append("and a.lead_id = ? ");
            args.add(filter.leadId());
        }
        sql.append("order by a.due_date, a.id limit ? offset ?");
        args.add(limit);
        args.add(offset);
        return this.jdbcTemplate.query(sql.toString(), (rs, n) -> activity(rs, today), args.toArray());
    }

    public long overdueActivities(final String officeHierarchy, final Long staffId, final LocalDate today) {
        final List<Object> args = new ArrayList<>(List.of(officeHierarchy + "%", CrmRules.OPEN, today));
        String staffClause = "";
        if (staffId != null) {
            staffClause = " and a.staff_id = ?";
            args.add(staffId);
        }
        final Long count = this.jdbcTemplate.queryForObject("select count(*) from m_crm_activity a join m_office o on o.id = a.office_id "
                + "where o.hierarchy like ? and a.status = ? and a.due_date < ?" + staffClause, Long.class, args.toArray());
        return count == null ? 0 : count;
    }

    private static ActivityData activity(final ResultSet rs, final LocalDate today) throws SQLException {
        final LocalDate due = JdbcSupport.getLocalDate(rs, "due_date");
        final String status = rs.getString("status");
        return new ActivityData(rs.getLong("id"), rs.getLong("office_id"), JdbcSupport.getLong(rs, "client_id"),
                rs.getString("client_name"), JdbcSupport.getLong(rs, "lead_id"), blankToNull(rs.getString("lead_name")),
                rs.getString("subject"), rs.getString("description"), due, JdbcSupport.getLong(rs, "staff_id"), rs.getString("staff_name"),
                status, CrmRules.OPEN.equals(status) && due != null && due.isBefore(today), rs.getString("closing_note"),
                rs.getString("closed_by_name"), rs.getObject("closed_at", LocalDateTime.class), rs.getString("created_by_name"),
                rs.getObject("created_at", LocalDateTime.class));
    }

    private static String blankToNull(final String value) {
        return value == null || value.isBlank() ? null : value;
    }
}
