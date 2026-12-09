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
package org.apache.fineract.portfolio.client.blacklist.service;

import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.domain.JdbcSupport;
import org.apache.fineract.portfolio.client.blacklist.data.BlacklistEntryData;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Component;

/**
 * Every statement that reads or writes m_blacklist_entry, and the client facts a check compares. Plain SQL with bound
 * parameters, so it runs unchanged on PostgreSQL and MySQL; keys are computed in Java ({@link BlacklistKeys}) and
 * bound.
 */
@Component
@RequiredArgsConstructor
public class BlacklistStore {

    private static final String COLUMNS = "e.id as id, e.client_id as clientId, c.display_name as clientName, "
            + "e.document_type_id as documentTypeId, cv.code_value as documentTypeName, e.document_key as documentKey, "
            + "e.mobile_no as mobileNo, e.full_name as fullName, e.date_of_birth as dateOfBirth, e.reason as reason, "
            + "e.source as source, e.is_active as active, au.username as addedBy, e.added_on_date as addedOnDate, "
            + "ru.username as removedBy, e.removed_on_date as removedOnDate, e.removal_reason as removalReason, e.scope as scope";

    private static final String FROM = " from m_blacklist_entry e left join m_client c on c.id = e.client_id "
            + "left join m_code_value cv on cv.id = e.document_type_id left join m_appuser au on au.id = e.added_by "
            + "left join m_appuser ru on ru.id = e.removed_by";

    private static final RowMapper<BlacklistEntryData> MAPPER = BlacklistStore::map;

    private final JdbcTemplate jdbcTemplate;

    /** A client's identity document, as a check compares it. */
    public record ClientDocument(Integer documentTypeId, String documentKey) {
    }

    /** What a check of a client compares: the client's own id, documents and mobile number. */
    public record ClientFacts(Long clientId, String displayName, String mobileNo, List<ClientDocument> documents) {
    }

    /** What a new entry names and says. */
    public record NewEntry(Long clientId, Integer documentTypeId, String documentKey, String mobileNo, String fullName,
            LocalDate dateOfBirth, String reason, String source, Long addedBy, LocalDate addedOnDate, String scope) {
    }

    public List<BlacklistEntryData> find(final Boolean active, final String search, final int limit, final int offset) {
        final StringBuilder sql = new StringBuilder("select ").append(COLUMNS).append(FROM).append(" where 1 = 1");
        final List<Object> params = new ArrayList<>();
        if (active != null) {
            sql.append(" and e.is_active = ?");
            params.add(active);
        }
        if (search != null && !search.isBlank()) {
            // a name contains the text; a document or mobile number is the same once compared the checks' way
            sql.append(" and (upper(e.full_name) like ? or e.document_key_normalized = ? or e.mobile_key = ?)");
            params.add("%" + search.trim().toUpperCase(Locale.ROOT) + "%");
            params.add(BlacklistKeys.documentKey(search));
            params.add(BlacklistKeys.mobileKey(search));
        }
        sql.append(" order by e.id desc limit ? offset ?");
        params.add(limit);
        params.add(offset);
        return this.jdbcTemplate.query(sql.toString(), MAPPER, params.toArray());
    }

    public Optional<BlacklistEntryData> findOne(final Long entryId) {
        return this.jdbcTemplate.query("select " + COLUMNS + FROM + " where e.id = ?", MAPPER, entryId).stream().findFirst();
    }

    /**
     * The active entries that name this person: by client, by a document (of the same type when the entry names one),
     * or by mobile number. Each answer says how it matched; an entry matching several ways appears once, with the
     * first.
     */
    public List<BlacklistEntryData> activeMatches(final Long clientId, final List<ClientDocument> documents, final String mobileKey) {
        final List<String> documentKeys = documents.stream().map(ClientDocument::documentKey).filter(Objects::nonNull).distinct().toList();
        final StringBuilder sql = new StringBuilder("select ").append(COLUMNS)
                .append(", e.document_key_normalized as documentKeyNormalized,").append(" e.mobile_key as mobileKey").append(FROM)
                .append(" where e.is_active = true and (1 = 0");
        final List<Object> params = new ArrayList<>();
        if (clientId != null) {
            sql.append(" or e.client_id = ?");
            params.add(clientId);
        }
        if (!documentKeys.isEmpty()) {
            sql.append(" or e.document_key_normalized in (").append(String.join(", ", documentKeys.stream().map(k -> "?").toList()))
                    .append(")");
            params.addAll(documentKeys);
        }
        if (mobileKey != null) {
            sql.append(" or e.mobile_key = ?");
            params.add(mobileKey);
        }
        sql.append(") order by e.id");
        if (params.isEmpty()) {
            return List.of();
        }
        final List<BlacklistEntryData> found = new ArrayList<>();
        this.jdbcTemplate.query(sql.toString(), rs -> {
            final BlacklistEntryData entry = map(rs, 0);
            final String how = howItMatches(entry, rs.getString("documentKeyNormalized"), rs.getString("mobileKey"), clientId, documents,
                    mobileKey);
            if (how != null) {
                found.add(entry.withMatchedBy(how));
            }
        }, params.toArray());
        return found;
    }

    /** The active entries that name a client: by its id, any of its identity documents, or its mobile number. */
    public List<BlacklistEntryData> activeMatchesForClient(final ClientFacts facts) {
        return activeMatches(facts.clientId(), facts.documents(), BlacklistKeys.mobileKey(facts.mobileNo()));
    }

    /** "client", "document" or "mobile", or null when the only candidate match is a document of another type. */
    static String howItMatches(final BlacklistEntryData entry, final String entryDocumentKey, final String entryMobileKey,
            final Long clientId, final List<ClientDocument> documents, final String mobileKey) {
        if (clientId != null && clientId.equals(entry.clientId())) {
            return "client";
        }
        if (entryDocumentKey != null) {
            for (final ClientDocument document : documents) {
                if (entryDocumentKey.equals(document.documentKey()) && (entry.documentTypeId() == null || document.documentTypeId() == null
                        || entry.documentTypeId().equals(document.documentTypeId()))) {
                    return "document";
                }
            }
        }
        if (mobileKey != null && mobileKey.equals(entryMobileKey)) {
            return "mobile";
        }
        return null;
    }

    public Optional<ClientFacts> clientFacts(final Long clientId) {
        final List<ClientDocument> documents = this.jdbcTemplate.query(
                "select document_type_id, document_key from m_client_identifier where client_id = ? order by id",
                (rs, i) -> new ClientDocument(JdbcSupport.getInteger(rs, "document_type_id"),
                        BlacklistKeys.documentKey(rs.getString("document_key"))),
                clientId);
        return this.jdbcTemplate.query("select id, display_name, mobile_no from m_client where id = ?",
                (rs, i) -> new ClientFacts(rs.getLong("id"), rs.getString("display_name"), rs.getString("mobile_no"), documents), clientId)
                .stream().findFirst();
    }

    /** Whether the code value is one of the "Customer Identifier" document types. */
    public boolean isIdentityDocumentType(final Integer codeValueId) {
        final Long count = this.jdbcTemplate.queryForObject("select count(*) from m_code_value cv join m_code c on c.id = cv.code_id "
                + "where cv.id = ? and c.code_name = 'Customer Identifier'", Long.class, codeValueId);
        return count != null && count > 0;
    }

    public Long insert(final NewEntry entry) {
        final KeyHolder keyHolder = new GeneratedKeyHolder();
        this.jdbcTemplate.update(connection -> {
            final PreparedStatement ps = connection.prepareStatement(
                    "insert into m_blacklist_entry (client_id, document_type_id, document_key, document_key_normalized, mobile_no, "
                            + "mobile_key, full_name, date_of_birth, reason, source, is_active, added_by, added_on_date, scope) "
                            + "values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, true, ?, ?, ?)",
                    new String[] { "id" });
            setLong(ps, 1, entry.clientId());
            if (entry.documentTypeId() == null) {
                ps.setNull(2, Types.INTEGER);
            } else {
                ps.setInt(2, entry.documentTypeId());
            }
            ps.setString(3, entry.documentKey());
            ps.setString(4, BlacklistKeys.documentKey(entry.documentKey()));
            ps.setString(5, entry.mobileNo());
            ps.setString(6, BlacklistKeys.mobileKey(entry.mobileNo()));
            ps.setString(7, entry.fullName());
            ps.setDate(8, entry.dateOfBirth() == null ? null : Date.valueOf(entry.dateOfBirth()));
            ps.setString(9, entry.reason());
            ps.setString(10, entry.source());
            setLong(ps, 11, entry.addedBy());
            ps.setDate(12, Date.valueOf(entry.addedOnDate()));
            ps.setString(13, entry.scope());
            return ps;
        }, keyHolder);
        return keyHolder.getKey() == null ? null : keyHolder.getKey().longValue();
    }

    public void updateDetails(final Long entryId, final String fullName, final LocalDate dateOfBirth, final String reason,
            final String source, final String scope) {
        this.jdbcTemplate.update(
                "update m_blacklist_entry set full_name = ?, date_of_birth = ?, reason = ?, source = ?, scope = ? where id = ?", fullName,
                dateOfBirth == null ? null : Date.valueOf(dateOfBirth), reason, source, scope, entryId);
    }

    /** Takes an active entry off the list; false when it was not active (someone else removed it first). */
    public boolean remove(final Long entryId, final Long removedBy, final LocalDate removedOn, final String removalReason) {
        return this.jdbcTemplate.update(
                "update m_blacklist_entry set is_active = false, removed_by = ?, removed_on_date = ?, "
                        + "removal_reason = ? where id = ? and is_active = true",
                removedBy, Date.valueOf(removedOn), removalReason, entryId) == 1;
    }

    private static void setLong(final PreparedStatement ps, final int index, final Long value) throws SQLException {
        if (value == null) {
            ps.setNull(index, Types.BIGINT);
        } else {
            ps.setLong(index, value);
        }
    }

    private static BlacklistEntryData map(final ResultSet rs, final int rowNum) throws SQLException {
        return new BlacklistEntryData(rs.getLong("id"), JdbcSupport.getLong(rs, "clientId"), rs.getString("clientName"),
                JdbcSupport.getInteger(rs, "documentTypeId"), rs.getString("documentTypeName"), rs.getString("documentKey"),
                rs.getString("mobileNo"), rs.getString("fullName"), JdbcSupport.getLocalDate(rs, "dateOfBirth"), rs.getString("reason"),
                rs.getString("source"), rs.getBoolean("active"), rs.getString("addedBy"), JdbcSupport.getLocalDate(rs, "addedOnDate"),
                rs.getString("removedBy"), JdbcSupport.getLocalDate(rs, "removedOnDate"), rs.getString("removalReason"), null,
                rs.getString("scope"));
    }
}
