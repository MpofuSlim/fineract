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
package org.apache.fineract.infrastructure.security.seal;

import java.sql.PreparedStatement;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.domain.JdbcSupport;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.StatementCreatorUtils;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

/** The seals, the chain's head, each source's watermark, and the verification record. */
@Repository
@RequiredArgsConstructor
public class AuditSealStore {

    private final JdbcTemplate jdbcTemplate;

    public record Head(long lastSealId, String chain, long sealedCount, LocalDateTime updatedAt) {
    }

    public record Record(long id, List<String> values, LocalDateTime madeAt) {
    }

    public record Seal(long id, String source, long sourceId, LocalDateTime madeAt, String keyId, String rowHmac, String chain) {
    }

    public record Check(Long id, LocalDateTime checkedAt, long sealsChecked, long chainBreaks, long tampered, long deleted, long purged,
            long unknownKey, long unsealed, boolean headOk, boolean ok, String firstProblem, long acknowledged) {
    }

    /** A finding a person investigated and explained: one seal, one kind, one state of the record (its fingerprint). */
    public record Acknowledgement(Long id, long sealId, String kind, String source, long sourceId, String fingerprint, String reason,
            long byId, String by, LocalDateTime at, String keyId, String ackHmac) {
    }

    /** The chain's head, locked for this transaction: one sealer at a time. */
    public Head lockHead() {
        return this.jdbcTemplate.queryForObject(
                "select last_seal_id, chain_hmac, sealed_count, updated_at from m_audit_seal_head where id = 1 " + "for update",
                (rs, i) -> new Head(rs.getLong("last_seal_id"), rs.getString("chain_hmac"), rs.getLong("sealed_count"),
                        rs.getObject("updated_at", LocalDateTime.class)));
    }

    public Head head() {
        return this.jdbcTemplate.queryForObject(
                "select last_seal_id, chain_hmac, sealed_count, updated_at from m_audit_seal_head where id = 1",
                (rs, i) -> new Head(rs.getLong("last_seal_id"), rs.getString("chain_hmac"), rs.getLong("sealed_count"),
                        rs.getObject("updated_at", LocalDateTime.class)));
    }

    public void updateHead(final long lastSealId, final String chain, final long sealedCount, final LocalDateTime now) {
        this.jdbcTemplate.update(
                "update m_audit_seal_head set last_seal_id = ?, chain_hmac = ?, sealed_count = ?, updated_at = ? where id = 1", lastSealId,
                chain, sealedCount, now);
    }

    public long watermark(final AuditSource source) {
        final Long n = this.jdbcTemplate.queryForObject("select next_id from m_audit_seal_watermark where source = ?", Long.class,
                source.name());
        return n == null ? 0 : n;
    }

    public void setWatermark(final AuditSource source, final long nextId) {
        this.jdbcTemplate.update("update m_audit_seal_watermark set next_id = ? where source = ?", nextId, source.name());
    }

    /** Final, settled records at or above the watermark that have no seal yet, oldest first. */
    public List<Record> unsealedFinal(final AuditSource source, final long from, final LocalDateTime now, final int limit) {
        return this.jdbcTemplate.query(
                "select " + source.selectList() + " from " + source.table() + " t where t.id >= ? and " + source.sealableSql()
                        + " and not exists (select 1 from m_audit_seal s where s.source = ? and s.source_id = t.id) "
                        + "order by t.id limit " + limit,
                (rs, i) -> new Record(rs.getLong("id"), source.values(rs), source.madeAt(rs)),
                args(from, source.sealableParams(now), source.name()));
    }

    /** The lowest record at or above the watermark that cannot be sealed yet but will be, if any. */
    public Optional<Long> lowestPending(final AuditSource source, final long from, final LocalDateTime now) {
        return Optional.ofNullable(this.jdbcTemplate.queryForObject(
                "select min(t.id) from " + source.table() + " t where t.id >= ? and " + source.waitingSql(), Long.class,
                args(from, source.sealableParams(now))));
    }

    /** The lowest record at or above the watermark made in the last two minutes, if any. */
    public Optional<Long> lowestRecent(final AuditSource source, final long from, final LocalDateTime now) {
        return Optional.ofNullable(this.jdbcTemplate.queryForObject(
                "select min(t.id) from " + source.table() + " t where t.id >= ? and " + source.madeAtSql() + " >= ?", Long.class, from,
                source.recentCutoff(now)));
    }

    /** Final, settled records below the watermark with no seal: something sealing should have covered. */
    public long unsealedBelowWatermark(final AuditSource source, final LocalDateTime now) {
        final Long n = this.jdbcTemplate.queryForObject(
                "select count(*) from " + source.table() + " t where t.id < "
                        + "(select next_id from m_audit_seal_watermark where source = ?) and " + source.sealableSql()
                        + " and not exists (select 1 from m_audit_seal s where s.source = ? and s.source_id = t.id)",
                Long.class, args(source.name(), source.sealableParams(now), source.name()));
        return n == null ? 0 : n;
    }

    /** A query's arguments: the leading value, then a source's cutoffs, then any trailing values. */
    static Object[] args(final Object first, final Object[] middle, final Object... last) {
        final Object[] out = new Object[1 + middle.length + last.length];
        out[0] = first;
        System.arraycopy(middle, 0, out, 1, middle.length);
        System.arraycopy(last, 0, out, 1 + middle.length, last.length);
        return out;
    }

    public long insertSeal(final String source, final long sourceId, final LocalDateTime madeAt, final String keyId, final String rowHmac,
            final String chain, final LocalDateTime now) {
        final KeyHolder keys = new GeneratedKeyHolder();
        final Object[] args = { source, sourceId, madeAt, keyId, rowHmac, chain, now };
        this.jdbcTemplate.update(connection -> {
            final PreparedStatement statement = connection.prepareStatement("insert into m_audit_seal (source, source_id, made_at, key_id, "
                    + "row_hmac, chain_hmac, sealed_at) values (?, ?, ?, ?, ?, ?, ?)", new String[] { "id" });
            for (int i = 0; i < args.length; i++) {
                StatementCreatorUtils.setParameterValue(statement, i + 1,
                        StatementCreatorUtils.javaTypeToSqlParameterType(args[i] == null ? Object.class : args[i].getClass()), args[i]);
            }
            return statement;
        }, keys);
        return keys.getKey().longValue();
    }

    public Optional<Seal> seal(final long id) {
        return this.jdbcTemplate.query("select id, source, source_id, made_at, key_id, row_hmac, chain_hmac from m_audit_seal where id = ?",
                (rs, i) -> new Seal(rs.getLong("id"), rs.getString("source"), rs.getLong("source_id"),
                        rs.getObject("made_at", LocalDateTime.class), rs.getString("key_id"), rs.getString("row_hmac"),
                        rs.getString("chain_hmac")),
                id).stream().findFirst();
    }

    /** Every acknowledgement, oldest first. */
    public List<Acknowledgement> acknowledgements() {
        return this.jdbcTemplate.query(
                "select id, seal_id, kind, source, source_id, fingerprint, reason, acknowledged_by_id, acknowledged_by, "
                        + "acknowledged_at, key_id, ack_hmac from m_audit_seal_ack order by id",
                (rs, i) -> new Acknowledgement(rs.getLong("id"), rs.getLong("seal_id"), rs.getString("kind"), rs.getString("source"),
                        rs.getLong("source_id"), rs.getString("fingerprint"), rs.getString("reason"), rs.getLong("acknowledged_by_id"),
                        rs.getString("acknowledged_by"), rs.getObject("acknowledged_at", LocalDateTime.class), rs.getString("key_id"),
                        rs.getString("ack_hmac")));
    }

    public long insertAcknowledgement(final Acknowledgement a) {
        final KeyHolder keys = new GeneratedKeyHolder();
        final Object[] args = { a.sealId(), a.kind(), a.source(), a.sourceId(), a.fingerprint(), a.reason(), a.byId(), a.by(), a.at(),
                a.keyId(), a.ackHmac() };
        this.jdbcTemplate.update(connection -> {
            final PreparedStatement statement = connection
                    .prepareStatement("insert into m_audit_seal_ack (seal_id, kind, source, source_id, "
                            + "fingerprint, reason, acknowledged_by_id, acknowledged_by, acknowledged_at, key_id, ack_hmac) values (?, ?, ?, ?, ?, ?, ?, "
                            + "?, ?, ?, ?)", new String[] { "id" });
            for (int i = 0; i < args.length; i++) {
                StatementCreatorUtils.setParameterValue(statement, i + 1,
                        StatementCreatorUtils.javaTypeToSqlParameterType(args[i] == null ? Object.class : args[i].getClass()), args[i]);
            }
            return statement;
        }, keys);
        return keys.getKey().longValue();
    }

    public List<Seal> seals(final long afterId, final int limit) {
        return this.jdbcTemplate.query(
                "select id, source, source_id, made_at, key_id, row_hmac, chain_hmac from m_audit_seal where id > ? " + "order by id limit "
                        + limit,
                (rs, i) -> new Seal(rs.getLong("id"), rs.getString("source"), rs.getLong("source_id"),
                        rs.getObject("made_at", LocalDateTime.class), rs.getString("key_id"), rs.getString("row_hmac"),
                        rs.getString("chain_hmac")),
                afterId);
    }

    /** The current rows of one source by id, as sealed values. */
    public Map<Long, List<String>> current(final AuditSource source, final Collection<Long> ids) {
        final Map<Long, List<String>> out = new HashMap<>();
        if (ids.isEmpty()) {
            return out;
        }
        final List<Long> list = new ArrayList<>(ids);
        for (int from = 0; from < list.size(); from += 500) {
            final List<Long> part = list.subList(from, Math.min(list.size(), from + 500));
            final String placeholders = String.join(",", Collections.nCopies(part.size(), "?"));
            this.jdbcTemplate.query("select " + source.selectList() + " from " + source.table() + " t where t.id in (" + placeholders + ")",
                    rs -> {
                        out.put(rs.getLong("id"), source.values(rs));
                    }, part.toArray());
        }
        return out;
    }

    /** Whether Fineract's purge of processed commands is on, and how old a command must be for it to go. */
    public Optional<Integer> purgeDays() {
        return this.jdbcTemplate
                .query("select enabled, value from c_configuration where name = 'purge-processed-commands-older-than-days'",
                        (rs, i) -> rs.getBoolean("enabled") ? JdbcSupport.getInteger(rs, "value") : null)
                .stream().filter(v -> v != null).findFirst();
    }

    public long insertCheck(final Check c) {
        final KeyHolder keys = new GeneratedKeyHolder();
        final Object[] args = { c.checkedAt(), c.sealsChecked(), c.chainBreaks(), c.tampered(), c.deleted(), c.purged(), c.unknownKey(),
                c.unsealed(), c.headOk(), c.ok(), c.firstProblem(), c.acknowledged() };
        this.jdbcTemplate.update(connection -> {
            final PreparedStatement statement = connection.prepareStatement("insert into m_audit_seal_check (checked_at, seals_checked, "
                    + "chain_breaks, tampered, deleted, purged, unknown_key, unsealed, head_ok, ok, first_problem, acknowledged) values (?, ?, ?, "
                    + "?, ?, ?, ?, ?, ?, ?, ?, ?)", new String[] { "id" });
            for (int i = 0; i < args.length; i++) {
                StatementCreatorUtils.setParameterValue(statement, i + 1,
                        StatementCreatorUtils.javaTypeToSqlParameterType(args[i] == null ? Object.class : args[i].getClass()), args[i]);
            }
            return statement;
        }, keys);
        return keys.getKey().longValue();
    }

    public Optional<Check> lastCheck() {
        return this.jdbcTemplate.query(
                "select id, checked_at, seals_checked, chain_breaks, tampered, deleted, purged, unknown_key, unsealed, "
                        + "head_ok, ok, first_problem, acknowledged from m_audit_seal_check order by id desc limit 1",
                (rs, i) -> new Check(rs.getLong("id"), rs.getObject("checked_at", LocalDateTime.class), rs.getLong("seals_checked"),
                        rs.getLong("chain_breaks"), rs.getLong("tampered"), rs.getLong("deleted"), rs.getLong("purged"),
                        rs.getLong("unknown_key"), rs.getLong("unsealed"), rs.getBoolean("head_ok"), rs.getBoolean("ok"),
                        rs.getString("first_problem"), rs.getLong("acknowledged")))
                .stream().findFirst();
    }

    public long countSeals(final String source) {
        final Long n = this.jdbcTemplate.queryForObject("select count(*) from m_audit_seal where source = ?", Long.class, source);
        return n == null ? 0 : n;
    }
}
