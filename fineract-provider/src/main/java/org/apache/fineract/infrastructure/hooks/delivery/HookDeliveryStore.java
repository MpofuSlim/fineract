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
package org.apache.fineract.infrastructure.hooks.delivery;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.domain.JdbcSupport;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Component;

/** The log of web hook deliveries and their attempts, and each hook's signing secret. Times are UTC. */
@Component
@RequiredArgsConstructor
public class HookDeliveryStore {

    static final String PENDING = "PENDING";
    static final String SENDING = "SENDING";
    static final String DELIVERED = "DELIVERED";
    static final String FAILED = "FAILED";
    static final String ABANDONED = "ABANDONED";

    private final JdbcTemplate jdbcTemplate;

    static LocalDateTime now() {
        return LocalDateTime.now(ZoneOffset.UTC);
    }

    public record Delivery(Long id, Long hookId, String hookName, String entityName, String actionName, String contentType, String status,
            int attempts, Integer lastStatusCode, String lastError, LocalDateTime createdAt, LocalDateTime lastAttemptAt,
            LocalDateTime nextAttemptAt, LocalDateTime deliveredAt, String payload) {
    }

    private static final String COLUMNS = "d.id, d.hook_id, h.name as hook_name, d.entity_name, d.action_name, d.content_type, d.status, "
            + "d.attempts, d.last_status_code, d.last_error, d.created_at, d.last_attempt_at, d.next_attempt_at, d.delivered_at";

    private static Delivery delivery(final ResultSet rs, final boolean withPayload) throws SQLException {
        return new Delivery(rs.getLong("id"), rs.getLong("hook_id"), rs.getString("hook_name"), rs.getString("entity_name"),
                rs.getString("action_name"), rs.getString("content_type"), rs.getString("status"), rs.getInt("attempts"),
                JdbcSupport.getInteger(rs, "last_status_code"), rs.getString("last_error"), rs.getObject("created_at", LocalDateTime.class),
                rs.getObject("last_attempt_at", LocalDateTime.class), rs.getObject("next_attempt_at", LocalDateTime.class),
                rs.getObject("delivered_at", LocalDateTime.class), withPayload ? rs.getString("payload") : null);
    }

    public Long insert(final Long hookId, final String entityName, final String actionName, final String contentType,
            final String payload) {
        final GeneratedKeyHolder keys = new GeneratedKeyHolder();
        final LocalDateTime at = now();
        this.jdbcTemplate.update(connection -> {
            final PreparedStatement ps = connection.prepareStatement(
                    "insert into m_hook_delivery (hook_id, entity_name, action_name, "
                            + "content_type, payload, status, attempts, created_at, last_attempt_at) values (?, ?, ?, ?, ?, ?, 0, ?, ?)",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, hookId);
            ps.setString(2, entityName);
            ps.setString(3, actionName);
            ps.setString(4, contentType);
            ps.setString(5, payload);
            ps.setString(6, SENDING);
            ps.setObject(7, at);
            ps.setObject(8, at);
            return ps;
        }, keys);
        final Object id = keys.getKeys() == null ? null : keys.getKeys().get("id");
        return id instanceof Number n ? n.longValue() : keys.getKey().longValue();
    }

    /**
     * Takes a delivery for one attempt: only a row in one of the given states moves, so two senders (two instances, or
     * the retry job and an operator) never send the same attempt twice.
     */
    public boolean claim(final Long id, final String... from) {
        final String states = String.join(",", java.util.Collections.nCopies(from.length, "?"));
        final List<Object> args = new ArrayList<>();
        args.add(SENDING);
        args.add(now());
        args.add(id);
        args.addAll(List.of(from));
        return this.jdbcTemplate.update(
                "update m_hook_delivery set status = ?, last_attempt_at = ? where id = ? and status in (" + states + ")",
                args.toArray()) == 1;
    }

    public void delivered(final Long id, final int statusCode) {
        final LocalDateTime at = now();
        this.jdbcTemplate.update("update m_hook_delivery set status = ?, attempts = attempts + 1, last_status_code = ?, last_error = null, "
                + "last_attempt_at = ?, next_attempt_at = null, delivered_at = ? where id = ?", DELIVERED, statusCode, at, at, id);
    }

    /** Records a failed attempt: FAILED with the next attempt's time, or ABANDONED when there is none. */
    public void failed(final Long id, final Integer statusCode, final String error, final LocalDateTime nextAttemptAt) {
        this.jdbcTemplate.update(
                "update m_hook_delivery set status = ?, attempts = attempts + 1, last_status_code = ?, last_error = ?, "
                        + "last_attempt_at = ?, next_attempt_at = ? where id = ?",
                nextAttemptAt == null ? ABANDONED : FAILED, statusCode,
                error == null ? null : (error.length() > 500 ? error.substring(0, 500) : error), now(), nextAttemptAt, id);
    }

    public int attempts(final Long id) {
        final Integer attempts = this.jdbcTemplate.queryForObject("select attempts from m_hook_delivery where id = ?", Integer.class, id);
        return attempts == null ? 0 : attempts;
    }

    public List<Long> due(final int limit) {
        return this.jdbcTemplate.queryForList("select id from m_hook_delivery where status = ? and next_attempt_at <= ? order by "
                + "next_attempt_at, id limit " + Math.max(1, Math.min(limit, 500)), Long.class, FAILED, now());
    }

    /** A delivery left SENDING (its instance stopped mid-attempt) is tried again. */
    public int releaseStale(final int minutes) {
        return this.jdbcTemplate.update(
                "update m_hook_delivery set status = ?, next_attempt_at = ? where status = ? and last_attempt_at < ?", FAILED, now(),
                SENDING, now().minusMinutes(minutes));
    }

    public int purge(final int days) {
        return this.jdbcTemplate.update("delete from m_hook_delivery where status in (?, ?) and created_at < ?", DELIVERED, ABANDONED,
                now().minusDays(days));
    }

    public Optional<Delivery> byId(final Long id) {
        return this.jdbcTemplate
                .query("select " + COLUMNS + ", d.payload from m_hook_delivery d join m_hook h on h.id = d.hook_id " + "where d.id = ?",
                        (rs, n) -> delivery(rs, true), id)
                .stream().findFirst();
    }

    public List<Delivery> list(final Long hookId, final String status, final int limit) {
        final List<Object> args = new ArrayList<>();
        args.add(hookId);
        String filter = "";
        if (status != null) {
            filter = " and d.status = ?";
            args.add(status);
        }
        return this.jdbcTemplate.query("select " + COLUMNS + " from m_hook_delivery d join m_hook h on h.id = d.hook_id where d.hook_id = ?"
                + filter + " order by d.id desc limit " + Math.max(1, Math.min(limit, 500)), (rs, n) -> delivery(rs, false),
                args.toArray());
    }

    // ---- the hook, as it is now -------------------------------------------------------------------------------------

    public record Target(Long hookId, String templateName, boolean active, String url, String contentType) {
    }

    /**
     * The hook's current web settings: a retry goes where the hook points now, and not at all once it is gone or off.
     */
    public Optional<Target> target(final Long hookId) {
        final List<Target> rows = this.jdbcTemplate.query("select h.id, t.name as template_name, h.is_active, (select c.field_value from "
                + "m_hook_configuration c where c.hook_id = h.id and c.field_name = 'Payload URL') as url, (select c.field_value from "
                + "m_hook_configuration c where c.hook_id = h.id and c.field_name = 'Content Type') as content_type from m_hook h join "
                + "m_hook_templates t on t.id = h.template_id where h.id = ?",
                (rs, n) -> new Target(rs.getLong("id"), rs.getString("template_name"), rs.getBoolean("is_active"), rs.getString("url"),
                        rs.getString("content_type")),
                hookId);
        return rows.stream().findFirst();
    }

    public boolean hookExists(final Long hookId) {
        final Integer n = this.jdbcTemplate.queryForObject("select count(*) from m_hook where id = ?", Integer.class, hookId);
        return n != null && n > 0;
    }

    /** A whole-number global configuration, when it is enabled. */
    public Integer configuredDays(final String name) {
        return this.jdbcTemplate.queryForList("select value from c_configuration where name = ? and enabled = true", Integer.class, name)
                .stream().findFirst().orElse(null);
    }

    // ---- signing secrets --------------------------------------------------------------------------------------------

    public Optional<String> secret(final Long hookId) {
        return this.jdbcTemplate.queryForList("select secret from m_hook_signing_secret where hook_id = ?", String.class, hookId).stream()
                .findFirst();
    }

    public record SecretInfo(Long hookId, boolean hasSecret, String updatedBy, LocalDateTime updatedAt) {
    }

    public SecretInfo secretInfo(final Long hookId) {
        return this.jdbcTemplate
                .query("select s.hook_id, u.username, s.updated_at from m_hook_signing_secret s left join m_appuser u on "
                        + "u.id = s.updated_by where s.hook_id = ?",
                        (rs, n) -> new SecretInfo(rs.getLong("hook_id"), true, rs.getString("username"),
                                rs.getObject("updated_at", LocalDateTime.class)),
                        hookId)
                .stream().findFirst().orElse(new SecretInfo(hookId, false, null, null));
    }

    public void setSecret(final Long hookId, final String secret, final Long by) {
        final int updated = this.jdbcTemplate.update(
                "update m_hook_signing_secret set secret = ?, updated_by = ?, updated_at = ? where " + "hook_id = ?", secret, by, now(),
                hookId);
        if (updated == 0) {
            this.jdbcTemplate.update("insert into m_hook_signing_secret (hook_id, secret, updated_by, updated_at) values (?, ?, ?, ?)",
                    hookId, secret, by, now());
        }
    }

    public int deleteSecret(final Long hookId) {
        return this.jdbcTemplate.update("delete from m_hook_signing_secret where hook_id = ?", hookId);
    }
}
