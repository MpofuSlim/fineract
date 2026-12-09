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
package org.apache.fineract.portfolio.client.identity;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.domain.JdbcSupport;
import org.apache.fineract.infrastructure.core.service.database.DatabaseTypeResolver;
import org.apache.fineract.portfolio.client.blacklist.service.BlacklistKeys;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Duplicate rules, identity document formats, and the client facts both compare. */
@Component
@RequiredArgsConstructor
public class ClientIdentityStore {

    /** Applications never opened (rejected, withdrawn) are not duplicates of anyone. */
    private static final String LIVE = "c.status_enum not in (700, 800)";

    private final JdbcTemplate jdbcTemplate;
    private final DatabaseTypeResolver databaseTypeResolver;

    static LocalDateTime now() {
        return LocalDateTime.now(ZoneOffset.UTC);
    }

    // ---- duplicate rules
    // ---------------------------------------------------------------------------------------------

    public record Rule(String field, String outcome, String updatedBy, LocalDateTime updatedAt) {
    }

    public List<Rule> rules() {
        return this.jdbcTemplate.query(
                "select r.field, r.outcome, u.username, r.updated_at from m_client_duplicate_rule r left join "
                        + "m_appuser u on u.id = r.updated_by order by r.field",
                (rs, n) -> new Rule(rs.getString("field"), rs.getString("outcome"), rs.getString("username"),
                        rs.getObject("updated_at", LocalDateTime.class)));
    }

    public Map<String, String> outcomes() {
        final Map<String, String> outcomes = new LinkedHashMap<>();
        this.jdbcTemplate.query("select field, outcome from m_client_duplicate_rule", rs -> {
            outcomes.put(rs.getString("field"), rs.getString("outcome"));
        });
        return outcomes;
    }

    public void setRule(final String field, final String outcome, final Long by) {
        this.jdbcTemplate.update("update m_client_duplicate_rule set outcome = ?, updated_by = ?, updated_at = ? where field = ?", outcome,
                by, now(), field);
    }

    // ---- client facts
    // ------------------------------------------------------------------------------------------------

    /** What duplicates are looked for by: the client's details and its identity documents. */
    public record Facts(Long clientId, String email, String mobileNo, String firstname, String lastname, LocalDate dateOfBirth,
            List<String> documentKeys) {
    }

    public Optional<Facts> facts(final Long clientId) {
        final List<String> documents = this.jdbcTemplate
                .queryForList("select document_key from m_client_identifier where client_id = ?", String.class, clientId).stream()
                .map(BlacklistKeys::documentKey).filter(java.util.Objects::nonNull).distinct().toList();
        return this.jdbcTemplate.query("select id, email_address, mobile_no, firstname, lastname, date_of_birth from m_client where id = ?",
                (rs, n) -> new Facts(rs.getLong("id"), rs.getString("email_address"), rs.getString("mobile_no"), rs.getString("firstname"),
                        rs.getString("lastname"), JdbcSupport.getLocalDate(rs, "date_of_birth"), documents),
                clientId).stream().findFirst();
    }

    // ---- matching
    // ----------------------------------------------------------------------------------------------------

    public record Candidate(Long clientId, String displayName, String accountNo, Long officeId, String officeName, String officeHierarchy,
            Integer status) {
    }

    private static final String CANDIDATE = "select c.id, c.display_name, c.account_no, c.office_id, o.name as office_name, o.hierarchy, "
            + "c.status_enum from m_client c join m_office o on o.id = c.office_id where " + LIVE;

    private Candidate candidate(final java.sql.ResultSet rs) throws java.sql.SQLException {
        return new Candidate(rs.getLong("id"), rs.getString("display_name"), rs.getString("account_no"), rs.getLong("office_id"),
                rs.getString("office_name"), rs.getString("hierarchy"), JdbcSupport.getInteger(rs, "status_enum"));
    }

    private static Long exclude(final Long clientId) {
        return clientId == null ? -1L : clientId;
    }

    public List<Candidate> byEmail(final String email, final Long excluding) {
        if (email == null || email.isBlank()) {
            return List.of();
        }
        return this.jdbcTemplate.query(CANDIDATE + " and lower(trim(c.email_address)) = ? and c.id <> ? order by c.id limit 20",
                (rs, n) -> candidate(rs), email.trim().toLowerCase(java.util.Locale.ROOT), exclude(excluding));
    }

    /** The same number however it is written: by its last nine digits, as the blacklist compares. */
    public List<Candidate> byMobile(final String mobileNo, final Long excluding) {
        final String key = BlacklistKeys.mobileKey(mobileNo);
        if (key == null) {
            return List.of();
        }
        final String digits = "regexp_replace(c.mobile_no, '[^0-9]', ''" + (this.databaseTypeResolver.isMySQL() ? "" : ", 'g'") + ")";
        return this.jdbcTemplate.query(CANDIDATE + " and c.mobile_no is not null and right(" + digits + ", " + key.length() + ") = ? and "
                + "length(" + digits + ") >= 7 and c.id <> ? order by c.id limit 20", (rs, n) -> candidate(rs), key, exclude(excluding));
    }

    public List<Candidate> byNameAndBirthDate(final String firstname, final String lastname, final LocalDate dateOfBirth,
            final Long excluding) {
        if (firstname == null || firstname.isBlank() || lastname == null || lastname.isBlank() || dateOfBirth == null) {
            return List.of();
        }
        return this.jdbcTemplate.query(
                CANDIDATE + " and upper(trim(c.firstname)) = ? and upper(trim(c.lastname)) = ? and "
                        + "c.date_of_birth = ? and c.id <> ? order by c.id limit 20",
                (rs, n) -> candidate(rs), norm(firstname), norm(lastname), dateOfBirth, exclude(excluding));
    }

    /** The same document number under any document type, compared as the blacklist compares it. */
    public List<Candidate> byDocument(final List<String> documentKeys, final Long excluding) {
        final List<String> keys = documentKeys.stream().filter(java.util.Objects::nonNull).distinct().toList();
        if (keys.isEmpty()) {
            return List.of();
        }
        final String normalized = "upper(regexp_replace(i.document_key, '[[:space:]./-]', ''"
                + (this.databaseTypeResolver.isMySQL() ? "" : ", 'g'") + "))";
        final List<Object> args = new ArrayList<>(keys);
        args.add(exclude(excluding));
        return this.jdbcTemplate.query(CANDIDATE + " and exists (select 1 from m_client_identifier i where i.client_id = c.id and "
                + normalized + " in (" + String.join(",", java.util.Collections.nCopies(keys.size(), "?")) + ")) and c.id <> ? order by "
                + "c.id limit 20", (rs, n) -> candidate(rs), args.toArray());
    }

    static String norm(final String name) {
        return name.trim().replaceAll("\\s+", " ").toUpperCase(java.util.Locale.ROOT);
    }

    // ---- identity document formats
    // -----------------------------------------------------------------------------------

    public record Format(Integer documentTypeId, String documentType, String pattern, String example, String description, String updatedBy,
            LocalDateTime updatedAt) {
    }

    /** Every identity document type, with its format when it has one. */
    public List<Format> formats() {
        return this.jdbcTemplate.query("select cv.id, cv.code_value, f.pattern, f.example, f.description, u.username, f.updated_at from "
                + "m_code_value cv join m_code c on c.id = cv.code_id left join m_identifier_format f on f.document_type_id = cv.id left "
                + "join m_appuser u on u.id = f.updated_by where c.code_name = 'Customer Identifier' order by cv.order_position, cv.id",
                (rs, n) -> new Format(rs.getInt("id"), rs.getString("code_value"), rs.getString("pattern"), rs.getString("example"),
                        rs.getString("description"), rs.getString("username"), rs.getObject("updated_at", LocalDateTime.class)));
    }

    public Optional<Format> format(final Integer documentTypeId) {
        return formats().stream().filter(f -> f.documentTypeId().equals(documentTypeId)).findFirst();
    }

    public void setFormat(final Integer documentTypeId, final String pattern, final String example, final String description,
            final Long by) {
        final int updated = this.jdbcTemplate.update(
                "update m_identifier_format set pattern = ?, example = ?, description = ?, "
                        + "updated_by = ?, updated_at = ? where document_type_id = ?",
                pattern, example, description, by, now(), documentTypeId);
        if (updated == 0) {
            this.jdbcTemplate.update("insert into m_identifier_format (document_type_id, pattern, example, description, updated_by, "
                    + "updated_at) values (?, ?, ?, ?, ?, ?)", documentTypeId, pattern, example, description, by, now());
        }
    }

    public int deleteFormat(final Integer documentTypeId) {
        return this.jdbcTemplate.update("delete from m_identifier_format where document_type_id = ?", documentTypeId);
    }

    public record Identifier(Long id, Long clientId, Integer documentTypeId, String documentKey) {
    }

    public Optional<Identifier> identifier(final Long identifierId) {
        return this.jdbcTemplate.query("select id, client_id, document_type_id, document_key from m_client_identifier where id = ?",
                (rs, n) -> new Identifier(rs.getLong("id"), rs.getLong("client_id"), rs.getInt("document_type_id"),
                        rs.getString("document_key")),
                identifierId).stream().findFirst();
    }

    // ---- whose account
    // -----------------------------------------------------------------------------------------------

    public Optional<Long> clientOfSavings(final Long savingsId) {
        return this.jdbcTemplate.queryForList("select client_id from m_savings_account where id = ?", Long.class, savingsId).stream()
                .filter(java.util.Objects::nonNull).findFirst();
    }

    public Optional<Long> clientOfShareAccount(final Long shareAccountId) {
        return this.jdbcTemplate.queryForList("select client_id from m_share_account where id = ?", Long.class, shareAccountId).stream()
                .filter(java.util.Objects::nonNull).findFirst();
    }

    public record Guarantor(Integer type, Long entityId, String mobileNo) {
    }

    public Optional<Guarantor> guarantor(final Long guarantorId) {
        return this.jdbcTemplate.query("select type_enum, entity_id, mobile_number from m_guarantor where id = ?",
                (rs, n) -> new Guarantor(JdbcSupport.getInteger(rs, "type_enum"), JdbcSupport.getLong(rs, "entity_id"),
                        rs.getString("mobile_number")),
                guarantorId).stream().findFirst();
    }
}
