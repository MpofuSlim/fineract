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
package org.apache.fineract.useradministration.dormancy;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.domain.JdbcSupport;
import org.apache.fineract.infrastructure.security.service.OfficeScope;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.StatementCreatorUtils;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

/** When each staff account was last used, which are dormant, and the rows the access review is built from. */
@Repository
@RequiredArgsConstructor
public class UserActivityStore {

    private final JdbcTemplate jdbcTemplate;

    public record Activity(Long userId, LocalDateTime lastUsedAt, String lastUsedIp, LocalDateTime lastSignInAt, LocalDateTime countedFrom,
            LocalDateTime dormantSince, Integer dormantAfterDays, boolean exempt, String exemptReason, Long exemptBy,
            LocalDateTime exemptAt, LocalDateTime reactivatedAt, Long reactivatedBy) {
    }

    public record UserRef(Long id, String username, Long officeId, boolean enabled, boolean deleted) {
    }

    public record Candidate(Long userId, String username, LocalDateTime lastUsedAt, LocalDateTime countedFrom) {
    }

    public record Setting(Boolean enabled, Long value) {
    }

    private static LocalDateTime at(final ResultSet rs, final String column) throws SQLException {
        return rs.getObject(column, LocalDateTime.class);
    }

    // ----- use

    /**
     * Record a use. Never moves the last use backwards (two instances may record out of order); the first use of an
     * account the system has not seen also starts its count.
     */
    public void touch(final Long userId, final LocalDateTime at, final String ip, final boolean signIn) {
        final int updated = signIn
                ? this.jdbcTemplate.update("update m_appuser_activity set last_used_at = ?, last_used_ip = ?, last_sign_in_at = ? "
                        + "where appuser_id = ? and (last_used_at is null or last_used_at <= ?)", at, ip, at, userId, at)
                : this.jdbcTemplate.update("update m_appuser_activity set last_used_at = ?, last_used_ip = ? "
                        + "where appuser_id = ? and (last_used_at is null or last_used_at <= ?)", at, ip, userId, at);
        if (updated > 0) {
            return;
        }
        try {
            this.jdbcTemplate
                    .update("insert into m_appuser_activity (appuser_id, last_used_at, last_used_ip, last_sign_in_at, counted_from, "
                            + "exempt) values (?, ?, ?, ?, ?, ?)", userId, at, ip, signIn ? at : null, at, false);
        } catch (DuplicateKeyException e) {
            // the row exists and holds a later use, or another request inserted it first: either way nothing to do
        }
    }

    /** Start counting for every account the system has not seen yet. Returns how many it started. */
    public int startCounting(final LocalDateTime now) {
        return this.jdbcTemplate.update(
                "insert into m_appuser_activity (appuser_id, counted_from, exempt) select u.id, ?, ? from m_appuser u "
                        + "where u.is_deleted = ? and not exists (select 1 from m_appuser_activity a where a.appuser_id = u.id)",
                now, false, false);
    }

    /** Start counting for one account if it has no row yet. */
    public void ensureRow(final Long userId, final LocalDateTime now) {
        if (activity(userId).isPresent()) {
            return;
        }
        try {
            this.jdbcTemplate.update("insert into m_appuser_activity (appuser_id, counted_from, exempt) values (?, ?, ?)", userId, now,
                    false);
        } catch (DuplicateKeyException e) {
            // inserted by a use or the job a moment ago
        }
    }

    public Optional<Activity> activity(final Long userId) {
        final List<Activity> rows = this.jdbcTemplate.query("select appuser_id, last_used_at, last_used_ip, last_sign_in_at, counted_from, "
                + "dormant_since, dormant_after_days, exempt, exempt_reason, exempt_by, exempt_at, reactivated_at, reactivated_by "
                + "from m_appuser_activity where appuser_id = ?", (rs, i) -> activity(rs), userId);
        return rows.stream().findFirst();
    }

    private static Activity activity(final ResultSet rs) throws SQLException {
        return new Activity(rs.getLong("appuser_id"), at(rs, "last_used_at"), rs.getString("last_used_ip"), at(rs, "last_sign_in_at"),
                at(rs, "counted_from"), at(rs, "dormant_since"), JdbcSupport.getInteger(rs, "dormant_after_days"), rs.getBoolean("exempt"),
                rs.getString("exempt_reason"), JdbcSupport.getLong(rs, "exempt_by"), at(rs, "exempt_at"), at(rs, "reactivated_at"),
                JdbcSupport.getLong(rs, "reactivated_by"));
    }

    public Optional<UserRef> user(final Long userId) {
        return this.jdbcTemplate.query("select id, username, office_id, enabled, is_deleted from m_appuser where id = ?",
                (rs, i) -> new UserRef(rs.getLong("id"), rs.getString("username"), JdbcSupport.getLong(rs, "office_id"),
                        rs.getBoolean("enabled"), rs.getBoolean("is_deleted")),
                userId).stream().findFirst();
    }

    public Setting setting() {
        return this.jdbcTemplate
                .query("select enabled, value from c_configuration where name = ?",
                        (rs, i) -> new Setting(rs.getBoolean("enabled"), JdbcSupport.getLong(rs, "value")), DormancyRules.CONFIG)
                .stream().findFirst().orElse(new Setting(false, null));
    }

    // ----- dormancy

    public List<Long> dormantIds() {
        return this.jdbcTemplate.queryForList("select appuser_id from m_appuser_activity where dormant_since is not null", Long.class);
    }

    /** Enabled, live accounts, not dormant and not exempt, unused since the cutoff. */
    public List<Candidate> candidates(final LocalDateTime cutoff) {
        return this.jdbcTemplate.query("select a.appuser_id, u.username, a.last_used_at, a.counted_from from m_appuser_activity a "
                + "join m_appuser u on u.id = a.appuser_id where u.is_deleted = ? and u.enabled = ? and a.dormant_since is null "
                + "and a.exempt = ? and a.counted_from < ? and (a.last_used_at is null or a.last_used_at < ?) order by a.appuser_id",
                (rs, i) -> new Candidate(rs.getLong("appuser_id"), rs.getString("username"), at(rs, "last_used_at"),
                        at(rs, "counted_from")),
                false, true, false, cutoff, cutoff);
    }

    /** Whether one of the account's enabled roles grants the permission. */
    public boolean holds(final Long userId, final String code) {
        final Long n = this.jdbcTemplate.queryForObject("select count(*) from m_appuser_role ur join m_role r on r.id = ur.role_id "
                + "join m_role_permission rp on rp.role_id = r.id join m_permission p on p.id = rp.permission_id "
                + "where ur.appuser_id = ? and p.code = ? and r.is_disabled = ?", Long.class, userId, code, false);
        return n != null && n > 0;
    }

    /** Other accounts that can sign in today (enabled, not locked, not dormant) and hold the permission. */
    public long otherWorkingHolders(final Long userId, final String code) {
        final Long n = this.jdbcTemplate.queryForObject(
                "select count(distinct u.id) from m_appuser u "
                        + "join m_appuser_role ur on ur.appuser_id = u.id join m_role r on r.id = ur.role_id "
                        + "join m_role_permission rp on rp.role_id = r.id join m_permission p on p.id = rp.permission_id "
                        + "left join m_appuser_activity a on a.appuser_id = u.id where u.id <> ? and p.code = ? and r.is_disabled = ? "
                        + "and u.is_deleted = ? and u.enabled = ? and u.nonlocked = ? and a.dormant_since is null",
                Long.class, userId, code, false, false, true, true);
        return n == null ? 0 : n;
    }

    /** Switch one account off, re-checking that it is still unused and not exempt. Returns whether it changed. */
    public boolean markDormant(final Long userId, final LocalDateTime now, final int days, final LocalDateTime cutoff) {
        return this.jdbcTemplate.update(
                "update m_appuser_activity set dormant_since = ?, dormant_after_days = ? where appuser_id = ? "
                        + "and dormant_since is null and exempt = ? and counted_from < ? and (last_used_at is null or last_used_at < ?)",
                now, days, userId, false, cutoff, cutoff) > 0;
    }

    /** Switch a dormant account back on; its count starts again now. Returns whether it changed. */
    public boolean reactivate(final Long userId, final LocalDateTime now, final Long by) {
        return this.jdbcTemplate.update(
                "update m_appuser_activity set dormant_since = null, dormant_after_days = null, counted_from = ?, "
                        + "reactivated_at = ?, reactivated_by = ? where appuser_id = ? and dormant_since is not null",
                now, now, by, userId) > 0;
    }

    public boolean exempt(final Long userId, final String reason, final Long by, final LocalDateTime now) {
        return this.jdbcTemplate.update(
                "update m_appuser_activity set exempt = ?, exempt_reason = ?, exempt_by = ?, exempt_at = ? " + "where appuser_id = ?", true,
                reason, by, now, userId) > 0;
    }

    /** End an exemption; the count starts again now, so the account is not switched off for the time it was exempt. */
    public boolean endExemption(final Long userId, final LocalDateTime now) {
        return this.jdbcTemplate
                .update("update m_appuser_activity set exempt = ?, exempt_reason = null, exempt_by = null, exempt_at = null, "
                        + "counted_from = ? where appuser_id = ? and exempt = ?", false, now, userId, true) > 0;
    }

    // ----- the access review

    public record ReviewRow(Long id, String username, String firstname, String lastname, Long officeId, String officeName, boolean enabled,
            boolean locked, boolean passwordNeverExpires, LocalDate passwordLastChanged, LocalDateTime lastUsedAt,
            LocalDateTime lastSignInAt, LocalDateTime countedFrom, LocalDateTime dormantSince, boolean exempt, String exemptReason,
            long addressRules, long liveApiKeys) {
    }

    public record RoleRef(String name, boolean disabled) {
    }

    /** Live accounts in the office pattern, optionally under one office and holding one role, by id. */
    public List<ReviewRow> reviewRows(final String officePattern, final Long officeId, final Long roleId, final LocalDateTime now) {
        final StringBuilder sql = new StringBuilder("select u.id, u.username, u.firstname, u.lastname, u.office_id, o.name as office_name, "
                + "u.enabled, u.nonlocked, u.password_never_expires, u.last_time_password_updated, a.last_used_at, a.last_sign_in_at, "
                + "a.counted_from, a.dormant_since, a.exempt, a.exempt_reason, "
                + "(select count(*) from m_ip_access_rule ir where ir.appuser_id = u.id) as address_rules, "
                + "(select count(*) from m_api_key k where k.appuser_id = u.id and k.revoked_at is null and k.expires_at > ?) as live_api_keys "
                + "from m_appuser u join m_office o on o.id = u.office_id left join m_appuser_activity a on a.appuser_id = u.id "
                + "where u.is_deleted = ? and o.hierarchy like ?");
        final List<Object> args = new ArrayList<>(List.of(now, false, officePattern));
        if (officeId != null) {
            sql.append(OfficeScope.under("u.office_id"));
            args.add(officeId);
        }
        if (roleId != null) {
            sql.append(" and exists (select 1 from m_appuser_role fr where fr.appuser_id = u.id and fr.role_id = ?)");
            args.add(roleId);
        }
        sql.append(" order by u.id");
        return this.jdbcTemplate.query(sql.toString(),
                (rs, i) -> new ReviewRow(rs.getLong("id"), rs.getString("username"), rs.getString("firstname"), rs.getString("lastname"),
                        JdbcSupport.getLong(rs, "office_id"), rs.getString("office_name"), rs.getBoolean("enabled"),
                        !rs.getBoolean("nonlocked"), rs.getBoolean("password_never_expires"),
                        JdbcSupport.getLocalDate(rs, "last_time_password_updated"), at(rs, "last_used_at"), at(rs, "last_sign_in_at"),
                        at(rs, "counted_from"), at(rs, "dormant_since"), rs.getBoolean("exempt"), rs.getString("exempt_reason"),
                        rs.getLong("address_rules"), rs.getLong("live_api_keys")),
                args.toArray());
    }

    /** Each live account's roles in the office pattern, by account then role name. */
    public Map<Long, List<RoleRef>> roles(final String officePattern) {
        final Map<Long, List<RoleRef>> out = new LinkedHashMap<>();
        this.jdbcTemplate.query("select ur.appuser_id, r.name, r.is_disabled from m_appuser_role ur join m_role r on r.id = ur.role_id "
                + "join m_appuser u on u.id = ur.appuser_id join m_office o on o.id = u.office_id where u.is_deleted = ? and o.hierarchy like ? "
                + "order by ur.appuser_id, r.name", rs -> {
                    out.computeIfAbsent(rs.getLong("appuser_id"), k -> new ArrayList<>())
                            .add(new RoleRef(rs.getString("name"), rs.getBoolean("is_disabled")));
                }, false, officePattern);
        return out;
    }

    /** How many permissions each live account's enabled roles grant. */
    public Map<Long, Long> permissionCounts(final String officePattern) {
        final Map<Long, Long> out = new LinkedHashMap<>();
        this.jdbcTemplate.query("select ur.appuser_id, count(distinct rp.permission_id) as n from m_appuser_role ur "
                + "join m_role r on r.id = ur.role_id and r.is_disabled = ? join m_role_permission rp on rp.role_id = r.id "
                + "join m_appuser u on u.id = ur.appuser_id join m_office o on o.id = u.office_id where u.is_deleted = ? and o.hierarchy like ? "
                + "group by ur.appuser_id", rs -> {
                    out.put(rs.getLong("appuser_id"), rs.getLong("n"));
                }, false, false, officePattern);
        return out;
    }

    /** Which of the named powerful permissions each live account's enabled roles grant. */
    public Map<Long, List<String>> powerful(final String officePattern, final List<String> codes) {
        final Map<Long, List<String>> out = new LinkedHashMap<>();
        final String placeholders = String.join(",", Collections.nCopies(codes.size(), "?"));
        final List<Object> args = new ArrayList<>(List.of(false, false, officePattern));
        args.addAll(codes);
        this.jdbcTemplate.query("select distinct ur.appuser_id, p.code from m_appuser_role ur join m_role r on r.id = ur.role_id "
                + "and r.is_disabled = ? join m_role_permission rp on rp.role_id = r.id join m_permission p on p.id = rp.permission_id "
                + "join m_appuser u on u.id = ur.appuser_id join m_office o on o.id = u.office_id where u.is_deleted = ? and o.hierarchy like ? "
                + "and p.code in (" + placeholders + ")", rs -> {
                    out.computeIfAbsent(rs.getLong("appuser_id"), k -> new ArrayList<>()).add(rs.getString("code"));
                }, args.toArray());
        return out;
    }

    // ----- sign-offs

    public record Signoff(Long id, LocalDateTime signedAt, Long signedBy, String signedByUsername, Long officeId, String officeName,
            int userCount, int attentionCount, int superuserCount, int dormantCount, String fingerprint, String note) {
    }

    public Long insertSignoff(final Signoff s) {
        final KeyHolder keys = new GeneratedKeyHolder();
        final Object[] args = { s.signedAt(), s.signedBy(), s.signedByUsername(), s.officeId(), s.officeName(), s.userCount(),
                s.attentionCount(), s.superuserCount(), s.dormantCount(), s.fingerprint(), s.note() };
        this.jdbcTemplate.update(connection -> {
            final PreparedStatement statement = connection.prepareStatement("insert into m_access_review_signoff (signed_at, signed_by, "
                    + "signed_by_username, office_id, office_name, user_count, attention_count, superuser_count, dormant_count, fingerprint, "
                    + "note) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", new String[] { "id" });
            for (int i = 0; i < args.length; i++) {
                StatementCreatorUtils.setParameterValue(statement, i + 1,
                        StatementCreatorUtils.javaTypeToSqlParameterType(args[i] == null ? Object.class : args[i].getClass()), args[i]);
            }
            return statement;
        }, keys);
        final Number key = keys.getKey();
        return key == null ? null : key.longValue();
    }

    /** Sign-offs of offices in the pattern, newest first. */
    public List<Signoff> signoffs(final String officePattern, final int limit) {
        return this.jdbcTemplate.query(
                "select s.id, s.signed_at, s.signed_by, s.signed_by_username, s.office_id, s.office_name, s.user_count, "
                        + "s.attention_count, s.superuser_count, s.dormant_count, s.fingerprint, s.note from m_access_review_signoff s "
                        + "join m_office o on o.id = s.office_id where o.hierarchy like ? order by s.signed_at desc, s.id desc limit "
                        + limit,
                (rs, i) -> new Signoff(rs.getLong("id"), at(rs, "signed_at"), rs.getLong("signed_by"), rs.getString("signed_by_username"),
                        rs.getLong("office_id"), rs.getString("office_name"), rs.getInt("user_count"), rs.getInt("attention_count"),
                        rs.getInt("superuser_count"), rs.getInt("dormant_count"), rs.getString("fingerprint"), rs.getString("note")),
                officePattern);
    }

    public Optional<String> officeName(final Long officeId) {
        return this.jdbcTemplate.queryForList("select name from m_office where id = ?", String.class, officeId).stream().findFirst();
    }
}
