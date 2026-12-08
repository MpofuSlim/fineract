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
package org.apache.fineract.infrastructure.security.access;

import java.net.InetAddress;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.fineract.infrastructure.core.domain.JdbcSupport;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The tenant's address rules and blocks, and the failed sign-ins counted per address. What every API request needs (the
 * settings, the rules and the addresses blocked now) is read into a snapshot kept per tenant for a few seconds: a
 * change made on this instance replaces it at once, one made on another instance reaches this one within
 * {@link #SNAPSHOT_TTL}.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class IpAccessStore {

    static final Duration SNAPSHOT_TTL = Duration.ofSeconds(15);

    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;
    private final Map<String, Snapshot> snapshots = new ConcurrentHashMap<>();

    /** A rule: a range everyone may reach the API from (no user), or one of the ranges a user is held to. */
    public record Rule(Long id, String cidr, Long userId, String username, String description, String createdBy, LocalDateTime createdAt) {
    }

    /** A blocked address, or one that was; {@code until} null means until someone unblocks it. */
    public record Block(String ip, LocalDateTime blockedAt, LocalDateTime until, String reason, String blockedBy, boolean automatic,
            LocalDateTime unblockedAt, String unblockedBy, String lastUsername) {

        public boolean activeAt(final LocalDateTime now) {
            return this.blockedAt != null && this.unblockedAt == null && (this.until == null || this.until.isAfter(now));
        }
    }

    /** What an API request is checked against. */
    public record Snapshot(AccessSettings settings, List<IpNetwork> tenantNetworks, Map<Long, List<IpNetwork>> userNetworks,
            Map<String, LocalDateTime> blocked, LocalDateTime loadedAt) {

        public boolean tenantAllows(final InetAddress address) {
            for (final IpNetwork network : this.tenantNetworks) {
                if (network.contains(address)) {
                    return true;
                }
            }
            return false;
        }

        /** Null when the user is held to no range; otherwise whether the address is in one of theirs. */
        public Boolean userAllows(final Long userId, final InetAddress address) {
            final List<IpNetwork> networks = this.userNetworks.get(userId);
            if (networks == null || networks.isEmpty()) {
                return null;
            }
            for (final IpNetwork network : networks) {
                if (network.contains(address)) {
                    return true;
                }
            }
            return false;
        }

        public boolean isBlocked(final String ip, final LocalDateTime now) {
            if (!this.blocked.containsKey(ip)) {
                return false;
            }
            final LocalDateTime until = this.blocked.get(ip);
            return until == null || until.isAfter(now);
        }
    }

    public static LocalDateTime now() {
        return LocalDateTime.now(ZoneOffset.UTC);
    }

    // ----- the snapshot

    public Snapshot snapshot() {
        final String tenant = tenant();
        final Snapshot current = this.snapshots.get(tenant);
        if (current != null && current.loadedAt().plus(SNAPSHOT_TTL).isAfter(now())) {
            return current;
        }
        final Snapshot fresh = load();
        this.snapshots.put(tenant, fresh);
        return fresh;
    }

    /** Re-read on the next request: called by every change made on this instance. */
    public void invalidate() {
        this.snapshots.remove(tenant());
    }

    public AccessSettings settings() {
        return snapshot().settings();
    }

    private Snapshot load() {
        final Map<String, AccessSettings.Row> rows = new HashMap<>();
        final String placeholders = String.join(",", Collections.nCopies(AccessSettings.NAMES.size(), "?"));
        this.jdbcTemplate.query("select name, value, enabled from c_configuration where name in (" + placeholders + ")", rs -> {
            rows.put(rs.getString("name"), new AccessSettings.Row(rs.getBoolean("enabled"), JdbcSupport.getLong(rs, "value")));
        }, AccessSettings.NAMES.toArray());
        final List<IpNetwork> tenantNetworks = new ArrayList<>();
        final Map<Long, List<IpNetwork>> userNetworks = new HashMap<>();
        this.jdbcTemplate.query("select cidr, appuser_id from m_ip_access_rule", rs -> {
            final IpNetwork network;
            try {
                network = IpNetwork.parse(rs.getString("cidr"));
            } catch (IllegalArgumentException e) {
                log.warn("IP access: rule {} is not a range and is ignored", rs.getString("cidr"));
                return;
            }
            final Long userId = JdbcSupport.getLong(rs, "appuser_id");
            if (userId == null) {
                tenantNetworks.add(network);
            } else {
                userNetworks.computeIfAbsent(userId, k -> new ArrayList<>()).add(network);
            }
        });
        final LocalDateTime now = now();
        final Map<String, LocalDateTime> blocked = new HashMap<>();
        this.jdbcTemplate.query("select ip, blocked_until from m_ip_block where blocked_at is not null and unblocked_at is null "
                + "and (blocked_until is null or blocked_until > ?)", rs -> {
                    blocked.put(rs.getString("ip"), rs.getObject("blocked_until", LocalDateTime.class));
                }, now);
        return new Snapshot(AccessSettings.from(rows), List.copyOf(tenantNetworks), Map.copyOf(userNetworks), Map.copyOf(blocked), now);
    }

    private static String tenant() {
        return ThreadLocalContextUtil.getTenant() == null ? "" : ThreadLocalContextUtil.getTenant().getTenantIdentifier();
    }

    // ----- rules

    public List<Rule> rules() {
        return this.jdbcTemplate.query("select r.id, r.cidr, r.appuser_id, u.username, r.description, c.username as created_by, "
                + "r.created_at from m_ip_access_rule r left join m_appuser u on u.id = r.appuser_id "
                + "left join m_appuser c on c.id = r.created_by order by case when r.appuser_id is null then 0 else 1 end, r.appuser_id, r.id",
                (rs, n) -> rule(rs));
    }

    public Optional<Rule> rule(final Long id) {
        return this.jdbcTemplate.query("select r.id, r.cidr, r.appuser_id, u.username, r.description, c.username as created_by, "
                + "r.created_at from m_ip_access_rule r left join m_appuser u on u.id = r.appuser_id "
                + "left join m_appuser c on c.id = r.created_by where r.id = ?", (rs, n) -> rule(rs), id).stream().findFirst();
    }

    private static Rule rule(final java.sql.ResultSet rs) throws java.sql.SQLException {
        return new Rule(rs.getLong("id"), rs.getString("cidr"), JdbcSupport.getLong(rs, "appuser_id"), rs.getString("username"),
                rs.getString("description"), rs.getString("created_by"), rs.getObject("created_at", LocalDateTime.class));
    }

    public boolean ruleExists(final String cidr, final Long userId) {
        return userId == null
                ? !this.jdbcTemplate.queryForList("select id from m_ip_access_rule where cidr = ? and appuser_id is null", Long.class, cidr)
                        .isEmpty()
                : !this.jdbcTemplate
                        .queryForList("select id from m_ip_access_rule where cidr = ? and appuser_id = ?", Long.class, cidr, userId)
                        .isEmpty();
    }

    public Long insertRule(final String cidr, final Long userId, final String description, final Long createdBy) {
        return JdbcInserts.insert(this.jdbcTemplate,
                "insert into m_ip_access_rule (cidr, appuser_id, description, created_by, created_at) values (?, ?, ?, ?, ?)", cidr, userId,
                description, createdBy, now());
    }

    public void deleteRule(final Long id) {
        this.jdbcTemplate.update("delete from m_ip_access_rule where id = ?", id);
    }

    public boolean userExists(final Long userId) {
        return !this.jdbcTemplate.queryForList("select id from m_appuser where id = ? and is_deleted = false", Long.class, userId)
                .isEmpty();
    }

    // ----- blocks

    public List<Block> blocks(final boolean activeOnly, final int limit) {
        final String where = activeOnly
                ? "where b.blocked_at is not null and b.unblocked_at is null and (b.blocked_until is null " + "or b.blocked_until > ?) "
                : "where b.blocked_at is not null ";
        final String sql = "select b.ip, b.blocked_at, b.blocked_until, b.block_reason, bb.username as blocked_by, b.blocked_by is null "
                + "as automatic, b.unblocked_at, ub.username as unblocked_by, b.last_username from m_ip_block b left join m_appuser bb on "
                + "bb.id = b.blocked_by left join m_appuser ub on ub.id = b.unblocked_by " + where + "order by b.blocked_at desc limit "
                + Math.max(1, Math.min(limit, 1000));
        return activeOnly ? this.jdbcTemplate.query(sql, (rs, n) -> block(rs), now()) : this.jdbcTemplate.query(sql, (rs, n) -> block(rs));
    }

    public Optional<Block> block(final String ip) {
        return this.jdbcTemplate.query("select b.ip, b.blocked_at, b.blocked_until, b.block_reason, bb.username as blocked_by, "
                + "b.blocked_by is null as automatic, b.unblocked_at, ub.username as unblocked_by, b.last_username from m_ip_block b "
                + "left join m_appuser bb on bb.id = b.blocked_by left join m_appuser ub on ub.id = b.unblocked_by where b.ip = ?",
                (rs, n) -> block(rs), ip).stream().findFirst();
    }

    private static Block block(final java.sql.ResultSet rs) throws java.sql.SQLException {
        return new Block(rs.getString("ip"), rs.getObject("blocked_at", LocalDateTime.class),
                rs.getObject("blocked_until", LocalDateTime.class), rs.getString("block_reason"), rs.getString("blocked_by"),
                rs.getBoolean("automatic"), rs.getObject("unblocked_at", LocalDateTime.class), rs.getString("unblocked_by"),
                rs.getString("last_username"));
    }

    /** Blocks an address by hand: until a time, or (null) until someone unblocks it. */
    public void blockManually(final String ip, final LocalDateTime until, final String reason, final Long blockedBy) {
        final LocalDateTime now = now();
        upsert(ip, () -> this.jdbcTemplate.update("update m_ip_block set blocked_at = ?, blocked_until = ?, block_reason = ?, "
                + "blocked_by = ?, unblocked_at = null, unblocked_by = null, failure_count = 0, window_started_at = null where ip = ?", now,
                until, reason, blockedBy, ip),
                () -> this.jdbcTemplate.update("insert into m_ip_block (ip, failure_count, blocked_at, blocked_until, block_reason, "
                        + "blocked_by) values (?, 0, ?, ?, ?, ?)", ip, now, until, reason, blockedBy));
    }

    /** True when the address was blocked and now is not. */
    public boolean unblock(final String ip, final Long unblockedBy) {
        return this.jdbcTemplate.update(
                "update m_ip_block set unblocked_at = ?, unblocked_by = ?, failure_count = 0, "
                        + "window_started_at = null where ip = ? and blocked_at is not null and unblocked_at is null",
                now(), unblockedBy, ip) > 0;
    }

    /**
     * Counts a failed sign-in from an address and blocks it once {@code threshold} failures fall within the window. One
     * transaction holding the address's row, so concurrent failures each count. Returns true when this failure blocked
     * the address.
     */
    public boolean recordFailure(final String ip, final String username, final AccessSettings settings) {
        try {
            return Boolean.TRUE.equals(this.transactionTemplate.execute(status -> countFailure(ip, username, settings)));
        } catch (DuplicateKeyException e) {
            // another request inserted the address's row first: count against it
            return Boolean.TRUE.equals(this.transactionTemplate.execute(status -> countFailure(ip, username, settings)));
        }
    }

    private boolean countFailure(final String ip, final String username, final AccessSettings settings) {
        final LocalDateTime now = now();
        final String user = username == null ? null : username.substring(0, Math.min(username.length(), 100));
        final List<Map<String, Object>> rows = this.jdbcTemplate.queryForList(
                "select failure_count, window_started_at, blocked_at, unblocked_at, blocked_until from m_ip_block where ip = ? for update",
                ip);
        if (rows.isEmpty()) {
            this.jdbcTemplate.update("insert into m_ip_block (ip, failure_count, window_started_at, last_username) values (?, 1, ?, ?)", ip,
                    now, user);
            return block(ip, 1, now, settings);
        }
        final Map<String, Object> row = rows.get(0);
        final LocalDateTime windowStarted = toLocalDateTime(row.get("window_started_at"));
        final int failures = ((Number) row.get("failure_count")).intValue();
        final boolean newWindow = windowStarted == null || windowStarted.plusMinutes(settings.autoBlockWindowMinutes()).isBefore(now);
        final int count = newWindow ? 1 : failures + 1;
        this.jdbcTemplate.update("update m_ip_block set failure_count = ?, window_started_at = ?, last_username = ? where ip = ?", count,
                newWindow ? now : windowStarted, user, ip);
        final LocalDateTime blockedAt = toLocalDateTime(row.get("blocked_at"));
        final LocalDateTime until = toLocalDateTime(row.get("blocked_until"));
        final boolean active = blockedAt != null && row.get("unblocked_at") == null && (until == null || until.isAfter(now));
        return !active && block(ip, count, now, settings);
    }

    private boolean block(final String ip, final int count, final LocalDateTime now, final AccessSettings settings) {
        if (count < settings.autoBlockFailures()) {
            return false;
        }
        final LocalDateTime until = settings.autoBlockMinutes() == 0 ? null : now.plusMinutes(settings.autoBlockMinutes());
        this.jdbcTemplate.update(
                "update m_ip_block set blocked_at = ?, blocked_until = ?, block_reason = ?, blocked_by = null, "
                        + "unblocked_at = null, unblocked_by = null, failure_count = 0, window_started_at = null where ip = ?",
                now, until, count + " failed sign-ins within " + settings.autoBlockWindowMinutes() + " minutes", ip);
        return true;
    }

    private void upsert(final String ip, final java.util.function.IntSupplier update, final Runnable insert) {
        this.transactionTemplate.executeWithoutResult(status -> {
            if (update.getAsInt() == 0) {
                insert.run();
            }
        });
    }

    private static LocalDateTime toLocalDateTime(final Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof LocalDateTime ldt) {
            return ldt;
        }
        if (value instanceof java.sql.Timestamp ts) {
            return ts.toLocalDateTime();
        }
        if (value instanceof java.time.OffsetDateTime odt) {
            return odt.withOffsetSameInstant(ZoneOffset.UTC).toLocalDateTime();
        }
        throw new IllegalStateException("Not a timestamp: " + value.getClass());
    }
}
