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
package org.apache.fineract.infrastructure.security.alert;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.security.alert.SecurityAlertRules.AccessFact;
import org.apache.fineract.infrastructure.security.alert.SecurityAlertRules.Alert;
import org.apache.fineract.infrastructure.security.alert.SecurityAlertRules.CommandFact;
import org.apache.fineract.infrastructure.security.seal.AuditSource;
import org.apache.fineract.useradministration.dormancy.DormancyRules;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** The alerts, each source's watermark, and the reads the scanner needs. */
@Repository
@RequiredArgsConstructor
public class SecurityAlertStore {

    /** Entities whose command JSON the rules read; for every other command it is never loaded. */
    private static final String JSON_ENTITIES = "('ROLE', 'USER', 'PERMISSION', 'CONFIGURATION', 'SCHEDULER')";
    private static final String ACCESS_EVENTS = "('LOGIN_SUCCESS', 'IP_BLOCKED', 'USER_DORMANT')";
    private static final String ALERT_COLUMNS = "id, kind, severity, source, source_id, occurred_at, raised_at, actor_id, actor, "
            + "office_id, subject, detail, acknowledged_at, acknowledged_by, ack_note, notified_at";

    private final JdbcTemplate jdbcTemplate;

    public record Stored(Long id, String kind, String severity, String source, Long sourceId, LocalDateTime occurredAt,
            LocalDateTime raisedAt, Long actorId, String actor, Long officeId, String subject, String detail, LocalDateTime acknowledgedAt,
            String acknowledgedBy, String note, LocalDateTime notifiedAt) {
    }

    public record SealCheck(long id, String firstProblem, long chainBreaks, long changed, long deleted, long unknownKey, long unsealed,
            boolean headOk, LocalDateTime checkedAt) {
    }

    public record Recipient(long id, String username, String email, String name) {
    }

    public record Page(long totalFilteredRecords, List<Stored> pageItems) {
    }

    // ----- watermarks

    /** The source's watermark, locked for this transaction: one scanner per source at a time. */
    public long lockWatermark(final String source) {
        final Long n = this.jdbcTemplate.queryForObject("select next_id from m_security_alert_watermark where source = ? for update",
                Long.class, source);
        return n == null ? 0 : n;
    }

    public void setWatermark(final String source, final long nextId, final LocalDateTime now) {
        this.jdbcTemplate.update("update m_security_alert_watermark set next_id = ?, last_run_at = ? where source = ?", nextId, now,
                source);
    }

    /** When the least recently run source last ran: the scanner's freshness. */
    public Optional<LocalDateTime> oldestRun() {
        return Optional.ofNullable(this.jdbcTemplate.queryForObject(
                "select case when count(*) = count(last_run_at) then min(last_run_at) end from m_security_alert_watermark",
                LocalDateTime.class));
    }

    // ----- commands

    public List<CommandFact> commands(final long from, final LocalDateTime now, final int limit) {
        final AuditSource source = AuditSource.COMMAND;
        return this.jdbcTemplate.query("select t.id, t.action_name, t.entity_name, t.maker_id, u.username as maker, t.resource_id, "
                + "t.office_id, t.made_on_date_utc, t.status, case when t.entity_name in " + JSON_ENTITIES
                + " then t.command_as_json end as json, cfg.name as config_name, j.display_name as job_name "
                + "from m_portfolio_command_source t left join m_appuser u on u.id = t.maker_id "
                + "left join c_configuration cfg on t.entity_name = 'CONFIGURATION' and cfg.id = t.resource_id "
                + "left join job j on t.entity_name = 'SCHEDULER' and j.id = t.resource_id where t.id >= ? and " + source.finalSql()
                + " order by t.id limit " + limit, (rs, i) -> {
                    final OffsetDateTime made = rs.getObject("made_on_date_utc", OffsetDateTime.class);
                    final long status = rs.getLong("status");
                    // only a processed command changed anything; the rest still move the watermark
                    return new CommandFact(rs.getLong("id"), status == 1 ? rs.getString("entity_name") : null, rs.getString("action_name"),
                            longOrNull(rs.getObject("maker_id")), rs.getString("maker"), longOrNull(rs.getObject("resource_id")),
                            rs.getString("json"), rs.getString("config_name"), rs.getString("job_name"),
                            longOrNull(rs.getObject("office_id")), made == null ? null : made.toInstant());
                }, from, source.finalCutoff(now));
    }

    public Optional<Long> lowestPendingCommand(final long from, final LocalDateTime now) {
        final AuditSource source = AuditSource.COMMAND;
        return Optional.ofNullable(this.jdbcTemplate.queryForObject(
                "select min(t.id) from m_portfolio_command_source t where t.id >= ? and " + source.pendingSql(), Long.class, from,
                source.finalCutoff(now)));
    }

    /**
     * The lowest row at or above the watermark made in the last two minutes, if any (a lower id may still be
     * committing).
     */
    public Optional<Long> lowestRecent(final AuditSource source, final long from, final LocalDateTime now) {
        return Optional.ofNullable(this.jdbcTemplate.queryForObject(
                "select min(t.id) from " + source.table() + " t where t.id >= ? and " + source.madeAtSql() + " >= ?", Long.class, from,
                source.recentCutoff(now)));
    }

    // ----- access log

    /** Access rows of the kinds alerts look at, written before the cutoff, oldest first. */
    public List<AccessFact> access(final long from, final LocalDateTime cutoff, final int limit) {
        final List<Object[]> rows = this.jdbcTemplate.query(
                "select t.id, t.event_type, t.appuser_id, t.username, t.ip, t.detail, t.occurred_at from m_access_log t "
                        + "where t.id >= ? and t.occurred_at < ? and t.event_type in " + ACCESS_EVENTS + " order by t.id limit " + limit,
                (rs, i) -> new Object[] { rs.getLong("id"), rs.getString("event_type"), longOrNull(rs.getObject("appuser_id")),
                        rs.getString("username"), rs.getString("ip"), rs.getString("detail"),
                        rs.getObject("occurred_at", LocalDateTime.class) },
                from, cutoff);
        final List<AccessFact> out = new ArrayList<>(rows.size());
        for (final Object[] r : rows) {
            final long id = (Long) r[0];
            final String type = (String) r[1];
            final Long userId = (Long) r[2];
            final String ip = (String) r[4];
            final LocalDateTime at = (LocalDateTime) r[6];
            boolean powerful = false;
            boolean seen = false;
            boolean before = false;
            if ("LOGIN_SUCCESS".equals(type) && userId != null) {
                before = count("select count(*) from m_access_log where appuser_id = ? and event_type = 'LOGIN_SUCCESS' and id < ?", userId,
                        id) > 0;
                if (before) {
                    seen = ip != null && count("select count(*) from m_access_log where appuser_id = ? and event_type = 'LOGIN_SUCCESS' "
                            + "and ip = ? and id < ? and occurred_at >= ?", userId, ip, id, at.minusDays(90)) > 0;
                    powerful = powerful(userId);
                }
            }
            out.add(new AccessFact(id, type, userId, (String) r[3], ip, (String) r[5], at == null ? null : at.toInstant(ZoneOffset.UTC),
                    powerful, seen, before));
        }
        return out;
    }

    /** The highest access row written before the cutoff, of any kind, from the watermark on. */
    public Optional<Long> lastFinalAccess(final long from, final LocalDateTime cutoff) {
        return Optional.ofNullable(this.jdbcTemplate
                .queryForObject("select max(t.id) from m_access_log t where t.id >= ? and t.occurred_at < ?", Long.class, from, cutoff));
    }

    public Optional<Long> lowestPendingAccess(final long from, final LocalDateTime cutoff) {
        return Optional.ofNullable(this.jdbcTemplate
                .queryForObject("select min(t.id) from m_access_log t where t.id >= ? and t.occurred_at >= ?", Long.class, from, cutoff));
    }

    private boolean powerful(final Long userId) {
        final StringBuilder in = new StringBuilder();
        for (int i = 0; i < DormancyRules.POWERFUL.size(); i++) {
            in.append(i == 0 ? "?" : ", ?");
        }
        final List<Object> args = new ArrayList<>();
        args.add(userId);
        args.addAll(DormancyRules.POWERFUL);
        args.add(false);
        return count("select count(*) from m_appuser_role ur join m_role r on r.id = ur.role_id "
                + "join m_role_permission rp on rp.role_id = r.id join m_permission p on p.id = rp.permission_id "
                + "where ur.appuser_id = ? and p.code in (" + in + ") and r.is_disabled = ?", args.toArray()) > 0;
    }

    // ----- seal checks

    public List<SealCheck> failedSealChecks(final long from, final int limit) {
        return this.jdbcTemplate.query(
                "select id, first_problem, chain_breaks, tampered, deleted, unknown_key, unsealed, head_ok, checked_at "
                        + "from m_audit_seal_check where id >= ? and ok = ? order by id limit " + limit,
                (rs, i) -> new SealCheck(rs.getLong("id"), rs.getString("first_problem"), rs.getLong("chain_breaks"),
                        rs.getLong("tampered"), rs.getLong("deleted"), rs.getLong("unknown_key"), rs.getLong("unsealed"),
                        rs.getBoolean("head_ok"), rs.getObject("checked_at", LocalDateTime.class)),
                from, false);
    }

    public Optional<Long> lastSealCheck(final long from) {
        return Optional
                .ofNullable(this.jdbcTemplate.queryForObject("select max(id) from m_audit_seal_check where id >= ?", Long.class, from));
    }

    // ----- alerts

    /** Keeps the alert unless this source row already raised one of this kind. */
    public boolean insert(final Alert alert, final String source, final long sourceId, final LocalDateTime occurredAt, final Long actorId,
            final String actor, final Long officeId, final LocalDateTime now) {
        if (count("select count(*) from m_security_alert where source = ? and source_id = ? and kind = ?", source, sourceId,
                alert.kind()) > 0) {
            return false;
        }
        try {
            this.jdbcTemplate.update(
                    "insert into m_security_alert (kind, severity, source, source_id, occurred_at, raised_at, actor_id, "
                            + "actor, office_id, subject, detail, notify_attempts) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0)",
                    alert.kind(), alert.severity(), source, sourceId, occurredAt, now, actorId, cut(actor, 100), officeId,
                    cut(alert.subject(), 200), cut(alert.detail(), 1000));
            return true;
        } catch (DataIntegrityViolationException e) {
            return false;
        }
    }

    public Optional<Stored> get(final long id) {
        return this.jdbcTemplate.query("select " + ALERT_COLUMNS + " from m_security_alert where id = ?", (rs, i) -> stored(rs), id)
                .stream().findFirst();
    }

    public Page search(final String status, final String severity, final String kind, final LocalDate fromDate, final LocalDate toDate,
            final int offset, final int limit) {
        final StringBuilder where = new StringBuilder(" where 1 = 1");
        final List<Object> args = new ArrayList<>();
        if ("open".equals(status)) {
            where.append(" and acknowledged_at is null");
        } else if ("acknowledged".equals(status)) {
            where.append(" and acknowledged_at is not null");
        }
        if (severity != null) {
            where.append(" and severity = ?");
            args.add(severity);
        }
        if (kind != null) {
            where.append(" and kind = ?");
            args.add(kind);
        }
        if (fromDate != null) {
            where.append(" and raised_at >= ?");
            args.add(fromDate.atStartOfDay());
        }
        if (toDate != null) {
            where.append(" and raised_at < ?");
            args.add(toDate.plusDays(1).atStartOfDay());
        }
        final long total = count("select count(*) from m_security_alert" + where, args.toArray());
        final List<Stored> items = this.jdbcTemplate.query(
                "select " + ALERT_COLUMNS + " from m_security_alert" + where + " order by id desc limit " + limit + " offset " + offset,
                (rs, i) -> stored(rs), args.toArray());
        return new Page(total, items);
    }

    /** Open alerts by severity. */
    public Map<String, Long> openBySeverity() {
        final Map<String, Long> out = new LinkedHashMap<>();
        SecurityAlertRules.SEVERITIES.forEach(s -> out.put(s, 0L));
        this.jdbcTemplate.query("select severity, count(*) as n from m_security_alert where acknowledged_at is null group by severity",
                rs -> {
                    out.put(rs.getString("severity"), rs.getLong("n"));
                });
        return out;
    }

    public boolean acknowledge(final long id, final LocalDateTime now, final Long byId, final String by, final String note) {
        return this.jdbcTemplate.update("update m_security_alert set acknowledged_at = ?, acknowledged_by_id = ?, acknowledged_by = ?, "
                + "ack_note = ? where id = ? and acknowledged_at is null", now, byId, cut(by, 100), cut(note, 500), id) > 0;
    }

    // ----- notification

    /** Users whose enabled roles grant RECEIVE_SECURITYALERT by name (ALL_FUNCTIONS does not count), with an email. */
    public List<Recipient> recipients() {
        return this.jdbcTemplate.query(
                "select distinct u.id, u.username, u.email, u.firstname from m_appuser u "
                        + "join m_appuser_role ur on ur.appuser_id = u.id join m_role r on r.id = ur.role_id "
                        + "join m_role_permission rp on rp.role_id = r.id join m_permission p on p.id = rp.permission_id "
                        + "where p.code = 'RECEIVE_SECURITYALERT' and r.is_disabled = ? and u.enabled = ? and u.is_deleted = ? "
                        + "and u.email is not null and u.email <> '' order by u.id",
                (rs, i) -> new Recipient(rs.getLong("id"), rs.getString("username"), rs.getString("email"), rs.getString("firstname")),
                false, true, false);
    }

    /** HIGH and MEDIUM alerts not emailed yet, raised since the given time, with attempts left. */
    public List<Stored> toNotify(final LocalDateTime since, final int maxAttempts, final int limit) {
        return this.jdbcTemplate.query(
                "select " + ALERT_COLUMNS + " from m_security_alert where notified_at is null and severity in "
                        + "('HIGH', 'MEDIUM') and notify_attempts < ? and raised_at >= ? order by id limit " + limit,
                (rs, i) -> stored(rs), maxAttempts, since);
    }

    public long countToNotify(final LocalDateTime since, final int maxAttempts) {
        return count("select count(*) from m_security_alert where notified_at is null and severity in ('HIGH', 'MEDIUM') "
                + "and notify_attempts < ? and raised_at >= ?", maxAttempts, since);
    }

    public void markNotified(final Collection<Long> ids, final LocalDateTime now) {
        for (final Long id : ids) {
            this.jdbcTemplate.update("update m_security_alert set notified_at = ? where id = ? and notified_at is null", now, id);
        }
    }

    public void countAttempt(final Collection<Long> ids) {
        for (final Long id : ids) {
            this.jdbcTemplate.update("update m_security_alert set notify_attempts = notify_attempts + 1 where id = ?", id);
        }
    }

    // -----

    private long count(final String sql, final Object... args) {
        final Long n = this.jdbcTemplate.queryForObject(sql, Long.class, args);
        return n == null ? 0 : n;
    }

    private static Stored stored(final java.sql.ResultSet rs) throws java.sql.SQLException {
        return new Stored(rs.getLong("id"), rs.getString("kind"), rs.getString("severity"), rs.getString("source"), rs.getLong("source_id"),
                rs.getObject("occurred_at", LocalDateTime.class), rs.getObject("raised_at", LocalDateTime.class),
                longOrNull(rs.getObject("actor_id")), rs.getString("actor"), longOrNull(rs.getObject("office_id")), rs.getString("subject"),
                rs.getString("detail"), rs.getObject("acknowledged_at", LocalDateTime.class), rs.getString("acknowledged_by"),
                rs.getString("ack_note"), rs.getObject("notified_at", LocalDateTime.class));
    }

    private static Long longOrNull(final Object o) {
        return o instanceof Number n ? n.longValue() : null;
    }

    static String cut(final String s, final int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max);
    }

    /** For tests and the service: an occurred-at in UTC from an instant. */
    static LocalDateTime utc(final Instant at) {
        return at == null ? null : LocalDateTime.ofInstant(at, ZoneOffset.UTC);
    }
}
