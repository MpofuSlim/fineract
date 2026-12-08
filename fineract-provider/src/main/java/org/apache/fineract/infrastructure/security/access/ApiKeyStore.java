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

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.domain.JdbcSupport;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** API keys in the database: never the key, only its hash and prefix. */
@Component
@RequiredArgsConstructor
public class ApiKeyStore {

    private static final String COLUMNS = "k.id, k.appuser_id, u.username, k.name, k.key_prefix, c.username as created_by, k.created_at, "
            + "k.expires_at, k.revoked_at, r.username as revoked_by, k.revoke_reason, k.last_used_at, k.last_used_ip, k.replaced_by_id "
            + "from m_api_key k join m_appuser u on u.id = k.appuser_id left join m_appuser c on c.id = k.created_by "
            + "left join m_appuser r on r.id = k.revoked_by ";

    private final JdbcTemplate jdbcTemplate;

    /** A key as screens show it. {@code status}: ACTIVE, EXPIRED or REVOKED. */
    public record ApiKeyData(Long id, Long userId, String username, String name, String keyPrefix, String createdBy,
            LocalDateTime createdAt, LocalDateTime expiresAt, LocalDateTime revokedAt, String revokedBy, String revokeReason,
            LocalDateTime lastUsedAt, String lastUsedIp, Long replacedById, String status) {
    }

    /** What authentication reads. */
    public record KeyForAuthentication(Long id, String username, LocalDateTime expiresAt, LocalDateTime revokedAt, LocalDateTime lastUsedAt,
            String lastUsedIp) {
    }

    public Optional<KeyForAuthentication> forAuthentication(final String hash) {
        return this.jdbcTemplate.query(
                "select k.id, u.username, k.expires_at, k.revoked_at, k.last_used_at, k.last_used_ip from m_api_key k "
                        + "join m_appuser u on u.id = k.appuser_id where k.key_hash = ? and u.is_deleted = false",
                (rs, n) -> new KeyForAuthentication(rs.getLong("id"), rs.getString("username"),
                        rs.getObject("expires_at", LocalDateTime.class), rs.getObject("revoked_at", LocalDateTime.class),
                        rs.getObject("last_used_at", LocalDateTime.class), rs.getString("last_used_ip")),
                hash).stream().findFirst();
    }

    public void touch(final Long id, final LocalDateTime at, final String ip) {
        this.jdbcTemplate.update("update m_api_key set last_used_at = ?, last_used_ip = ? where id = ?", at, AccessLogStore.cut(ip, 45),
                id);
    }

    public List<ApiKeyData> forUser(final Long userId) {
        return this.jdbcTemplate.query("select " + COLUMNS + "where k.appuser_id = ? order by k.created_at desc, k.id desc",
                (rs, n) -> data(rs), userId);
    }

    public Optional<ApiKeyData> one(final Long id) {
        return this.jdbcTemplate.query("select " + COLUMNS + "where k.id = ?", (rs, n) -> data(rs), id).stream().findFirst();
    }

    public boolean hashExists(final String hash) {
        return !this.jdbcTemplate.queryForList("select id from m_api_key where key_hash = ?", Long.class, hash).isEmpty();
    }

    public Long insert(final Long userId, final String name, final String prefix, final String hash, final Long createdBy,
            final LocalDateTime createdAt, final LocalDateTime expiresAt) {
        return JdbcInserts.insert(this.jdbcTemplate,
                "insert into m_api_key (appuser_id, name, key_prefix, key_hash, created_by, created_at, "
                        + "expires_at) values (?, ?, ?, ?, ?, ?, ?)",
                userId, name, prefix, hash, createdBy, createdAt, expiresAt);
    }

    /** The old key of a rotation stops at {@code until} at the latest, and names the key that replaced it. */
    public void replace(final Long oldId, final Long newId, final LocalDateTime until) {
        this.jdbcTemplate
                .update("update m_api_key set replaced_by_id = ?, expires_at = case when expires_at > ? then ? else expires_at end "
                        + "where id = ?", newId, until, until, oldId);
    }

    public int revoke(final Long id, final Long revokedBy, final String reason, final LocalDateTime at) {
        return this.jdbcTemplate.update(
                "update m_api_key set revoked_at = ?, revoked_by = ?, revoke_reason = ? where id = ? and revoked_at is null", at, revokedBy,
                reason, id);
    }

    /** The permission codes a user holds through their roles. */
    public Set<String> permissionsOf(final Long userId) {
        return Set.copyOf(this.jdbcTemplate.queryForList("select distinct p.code from m_appuser_role ar join m_role_permission rp on "
                + "rp.role_id = ar.role_id join m_permission p on p.id = rp.permission_id join m_role ro on ro.id = ar.role_id "
                + "where ar.appuser_id = ? and ro.is_disabled = false", String.class, userId));
    }

    public Optional<String> username(final Long userId) {
        return this.jdbcTemplate.queryForList("select username from m_appuser where id = ? and is_deleted = false", String.class, userId)
                .stream().findFirst();
    }

    private static ApiKeyData data(final java.sql.ResultSet rs) throws java.sql.SQLException {
        final LocalDateTime expiresAt = rs.getObject("expires_at", LocalDateTime.class);
        final LocalDateTime revokedAt = rs.getObject("revoked_at", LocalDateTime.class);
        final String status = revokedAt != null ? "REVOKED" : expiresAt.isAfter(IpAccessStore.now()) ? "ACTIVE" : "EXPIRED";
        return new ApiKeyData(rs.getLong("id"), rs.getLong("appuser_id"), rs.getString("username"), rs.getString("name"),
                rs.getString("key_prefix"), rs.getString("created_by"), rs.getObject("created_at", LocalDateTime.class), expiresAt,
                revokedAt, rs.getString("revoked_by"), rs.getString("revoke_reason"), rs.getObject("last_used_at", LocalDateTime.class),
                rs.getString("last_used_ip"), JdbcSupport.getLong(rs, "replaced_by_id"), status);
    }
}
