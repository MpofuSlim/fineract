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
package org.apache.fineract.portfolio.savings.mandate.service;

import java.math.BigDecimal;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Types;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.domain.JdbcSupport;
import org.apache.fineract.portfolio.savings.mandate.data.AccountRoleData;
import org.apache.fineract.portfolio.savings.mandate.data.ClientSignatureData.Specimen;
import org.apache.fineract.portfolio.savings.mandate.data.SavingsAccountPartyData;
import org.apache.fineract.portfolio.savings.mandate.domain.MandateRule;
import org.apache.fineract.portfolio.savings.mandate.domain.MandateRule.Mandate;
import org.apache.fineract.portfolio.savings.mandate.domain.MandateRule.Party;
import org.apache.fineract.portfolio.savings.mandate.domain.MandateRule.Role;
import org.apache.fineract.portfolio.savings.mandate.domain.MandateRule.Rule;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Component;

/**
 * Reads and writes the parties on savings accounts, their operating mandates and clients' specimen signatures.
 */
@Component
@RequiredArgsConstructor
public class SavingsMandateStore {

    /** A client's legal form when it is a company (m_client.legal_form_enum). */
    static final int LEGAL_FORM_ENTITY = 2;
    /** A savings account's deposit type when it is plain savings, not a fixed or recurring deposit. */
    static final int DEPOSIT_TYPE_SAVINGS = 100;

    private static final String PARTY_COLUMNS = "p.id, p.savings_account_id, p.client_id, pc.display_name as client_name, p.party_role, "
            + "p.for_client_id, fc.display_name as for_client_name, p.max_amount, p.valid_from, p.valid_to, p.document_reference, "
            + "p.is_active, pc.image_id as client_image_id, sig.document_id as signature_document_id, ua.username as added_by_name, "
            + "p.added_on_date, ur.username as revoked_by_name, p.revoked_on_date, p.revoke_reason";
    private static final String PARTY_FROM = " from m_savings_account_party p join m_client pc on pc.id = p.client_id "
            + "left join m_client fc on fc.id = p.for_client_id "
            + "left join m_client_signature sig on sig.client_id = p.client_id and sig.is_active = true "
            + "left join m_appuser ua on ua.id = p.added_by left join m_appuser ur on ur.id = p.revoked_by ";

    private final JdbcTemplate jdbcTemplate;

    /** The account's facts a write needs. {@code primaryIsPerson} is false for a company or a group account. */
    public record AccountFacts(Long id, String accountNo, int depositType, int status, Long clientId, Long groupId, boolean primaryIsPerson,
            Long officeId) {
    }

    public record ClientFacts(Long id, String displayName, int status, boolean person, Long officeId) {
    }

    /** The mandate and when it was set, for reading. */
    public record MandateRow(Mandate mandate, String setBy, LocalDate setOnDate) {
    }

    // ----- accounts and clients

    /** Locks the account row for the rest of the transaction, so two changes to its parties or mandate queue. */
    public boolean lockAccount(final Long accountId) {
        return !this.jdbcTemplate.queryForList("select id from m_savings_account where id = ? for update", Long.class, accountId).isEmpty();
    }

    public Optional<AccountFacts> account(final Long accountId) {
        return this.jdbcTemplate.query(
                "select sa.id, sa.account_no, sa.deposit_type_enum, sa.status_enum, sa.client_id, sa.group_id, "
                        + "c.legal_form_enum, coalesce(c.office_id, g.office_id) as office_id from m_savings_account sa "
                        + "left join m_client c on c.id = sa.client_id left join m_group g on g.id = sa.group_id where sa.id = ?",
                (rs, n) -> new AccountFacts(rs.getLong("id"), rs.getString("account_no"), rs.getInt("deposit_type_enum"),
                        rs.getInt("status_enum"), JdbcSupport.getLong(rs, "client_id"), JdbcSupport.getLong(rs, "group_id"),
                        JdbcSupport.getLong(rs, "client_id") != null && isPerson(JdbcSupport.getInteger(rs, "legal_form_enum")),
                        JdbcSupport.getLong(rs, "office_id")),
                accountId).stream().findFirst();
    }

    public Optional<ClientFacts> client(final Long clientId) {
        return this.jdbcTemplate
                .query("select id, display_name, status_enum, legal_form_enum, office_id from m_client where id = ?",
                        (rs, n) -> new ClientFacts(rs.getLong("id"), rs.getString("display_name"), rs.getInt("status_enum"),
                                isPerson(JdbcSupport.getInteger(rs, "legal_form_enum")), JdbcSupport.getLong(rs, "office_id")),
                        clientId)
                .stream().findFirst();
    }

    /** Whether the office is the hierarchy's office or one below it. */
    public boolean officeWithin(final Long officeId, final String hierarchy) {
        if (officeId == null) {
            return false;
        }
        return !this.jdbcTemplate
                .queryForList("select id from m_office where id = ? and hierarchy like ?", Long.class, officeId, hierarchy + "%").isEmpty();
    }

    public String displayName(final Long clientId) {
        if (clientId == null) {
            return "someone";
        }
        return this.jdbcTemplate.queryForList("select display_name from m_client where id = ?", String.class, clientId).stream().findFirst()
                .orElse("Client " + clientId);
    }

    // ----- the mandate

    public Optional<MandateRow> mandate(final Long accountId) {
        return this.jdbcTemplate.query("select m.signing_rule, m.required_count, m.above_amount, m.set_on_date, u.username, "
                + "sa.client_id, c.legal_form_enum from m_savings_account_mandate m "
                + "join m_savings_account sa on sa.id = m.savings_account_id left join m_client c on c.id = sa.client_id "
                + "left join m_appuser u on u.id = m.set_by where m.savings_account_id = ?", (rs, n) -> {
                    final Long clientId = JdbcSupport.getLong(rs, "client_id");
                    return new MandateRow(
                            new Mandate(Rule.valueOf(rs.getString("signing_rule")), JdbcSupport.getInteger(rs, "required_count"),
                                    plain(rs.getBigDecimal("above_amount")), clientId,
                                    clientId != null && isPerson(JdbcSupport.getInteger(rs, "legal_form_enum"))),
                            rs.getString("username"), JdbcSupport.getLocalDate(rs, "set_on_date"));
                }, accountId).stream().findFirst();
    }

    public void saveMandate(final Long accountId, final Rule rule, final Integer requiredCount, final BigDecimal aboveAmount,
            final Long userId, final LocalDate date) {
        final int updated = this.jdbcTemplate.update(
                "update m_savings_account_mandate set signing_rule = ?, required_count = ?, above_amount = ?, set_by = ?, set_on_date = ? "
                        + "where savings_account_id = ?",
                rule.name(), requiredCount, aboveAmount, userId, Date.valueOf(date), accountId);
        if (updated == 0) {
            this.jdbcTemplate.update(
                    "insert into m_savings_account_mandate (savings_account_id, signing_rule, required_count, "
                            + "above_amount, set_by, set_on_date) values (?, ?, ?, ?, ?, ?)",
                    accountId, rule.name(), requiredCount, aboveAmount, userId, Date.valueOf(date));
        }
    }

    public void deleteMandate(final Long accountId) {
        this.jdbcTemplate.update("delete from m_savings_account_mandate where savings_account_id = ?", accountId);
    }

    // ----- parties

    /** The active parties, as the signing rule reads them. */
    public List<Party> activeParties(final Long accountId) {
        return this.jdbcTemplate.query(
                "select client_id, party_role, for_client_id, max_amount, valid_from, valid_to "
                        + "from m_savings_account_party where savings_account_id = ? and is_active = true order by id",
                (rs, n) -> new Party(rs.getLong("client_id"), Role.valueOf(rs.getString("party_role")),
                        JdbcSupport.getLong(rs, "for_client_id"), plain(rs.getBigDecimal("max_amount")),
                        JdbcSupport.getLocalDate(rs, "valid_from"), JdbcSupport.getLocalDate(rs, "valid_to")),
                accountId);
    }

    public List<SavingsAccountPartyData> parties(final Long accountId, final boolean includeRevoked, final LocalDate today) {
        return this.jdbcTemplate.query(
                "select " + PARTY_COLUMNS + PARTY_FROM + "where p.savings_account_id = ?"
                        + (includeRevoked ? "" : " and p.is_active = true") + " order by p.is_active desc, p.id",
                partyMapper(today), accountId);
    }

    public Optional<SavingsAccountPartyData> party(final Long accountId, final Long partyId, final LocalDate today) {
        return this.jdbcTemplate.query("select " + PARTY_COLUMNS + PARTY_FROM + "where p.savings_account_id = ? and p.id = ?",
                partyMapper(today), accountId, partyId).stream().findFirst();
    }

    public record NewParty(Long accountId, Long clientId, Role role, Long forClientId, BigDecimal maxAmount, LocalDate validFrom,
            LocalDate validTo, String documentReference, Long addedBy, LocalDate addedOn) {
    }

    public Long insertParty(final NewParty party) {
        final KeyHolder keyHolder = new GeneratedKeyHolder();
        this.jdbcTemplate.update(connection -> {
            final PreparedStatement ps = connection.prepareStatement(
                    "insert into m_savings_account_party (savings_account_id, client_id, party_role, for_client_id, max_amount, "
                            + "valid_from, valid_to, document_reference, is_active, added_by, added_on_date) "
                            + "values (?, ?, ?, ?, ?, ?, ?, ?, true, ?, ?)",
                    new String[] { "id" });
            ps.setLong(1, party.accountId());
            ps.setLong(2, party.clientId());
            ps.setString(3, party.role().name());
            setLong(ps, 4, party.forClientId());
            ps.setBigDecimal(5, party.maxAmount());
            ps.setDate(6, date(party.validFrom()));
            ps.setDate(7, date(party.validTo()));
            ps.setString(8, party.documentReference());
            setLong(ps, 9, party.addedBy());
            ps.setDate(10, Date.valueOf(party.addedOn()));
            return ps;
        }, keyHolder);
        return keyHolder.getKey() == null ? null : keyHolder.getKey().longValue();
    }

    public void updateParty(final Long partyId, final BigDecimal maxAmount, final LocalDate validFrom, final LocalDate validTo,
            final String documentReference) {
        this.jdbcTemplate.update("update m_savings_account_party set max_amount = ?, valid_from = ?, valid_to = ?, document_reference = ? "
                + "where id = ? and is_active = true", maxAmount, date(validFrom), date(validTo), documentReference, partyId);
    }

    /** @return whether the party was active, and is now revoked */
    public boolean revokeParty(final Long partyId, final Long userId, final LocalDate date, final String reason) {
        return this.jdbcTemplate.update("update m_savings_account_party set is_active = false, revoked_by = ?, revoked_on_date = ?, "
                + "revoke_reason = ? where id = ? and is_active = true", userId, Date.valueOf(date), reason, partyId) == 1;
    }

    /** The active attorneys who sign for a client on the account. */
    public List<Long> activeAttorneysFor(final Long accountId, final Long forClientId) {
        return this.jdbcTemplate.queryForList("select id from m_savings_account_party where savings_account_id = ? and for_client_id = ? "
                + "and party_role = 'ATTORNEY' and is_active = true", Long.class, accountId, forClientId);
    }

    public List<AccountRoleData> accountRoles(final Long clientId) {
        return this.jdbcTemplate.query(
                "select p.id, p.savings_account_id, sa.account_no, sa.client_id as primary_client_id, "
                        + "pc.display_name as primary_name, p.party_role, p.for_client_id, fc.display_name as for_name, p.max_amount, "
                        + "p.valid_from, p.valid_to, p.is_active from m_savings_account_party p "
                        + "join m_savings_account sa on sa.id = p.savings_account_id left join m_client pc on pc.id = sa.client_id "
                        + "left join m_client fc on fc.id = p.for_client_id where p.client_id = ? order by p.is_active desc, p.id desc",
                (rs, n) -> new AccountRoleData(rs.getLong("id"), rs.getLong("savings_account_id"), rs.getString("account_no"),
                        JdbcSupport.getLong(rs, "primary_client_id"), rs.getString("primary_name"), rs.getString("party_role"),
                        JdbcSupport.getLong(rs, "for_client_id"), rs.getString("for_name"), plain(rs.getBigDecimal("max_amount")),
                        JdbcSupport.getLocalDate(rs, "valid_from"), JdbcSupport.getLocalDate(rs, "valid_to"), rs.getBoolean("is_active")),
                clientId);
    }

    /** Whether the client has a photo, and the document of its specimen signature. */
    public record ClientPicture(boolean hasPhoto, Integer signatureDocumentId) {
    }

    public ClientPicture picture(final Long clientId) {
        if (clientId == null) {
            return new ClientPicture(false, null);
        }
        return this.jdbcTemplate.query(
                "select c.image_id, sig.document_id from m_client c "
                        + "left join m_client_signature sig on sig.client_id = c.id and sig.is_active = true where c.id = ?",
                (rs, n) -> new ClientPicture(JdbcSupport.getLong(rs, "image_id") != null, JdbcSupport.getInteger(rs, "document_id")),
                clientId).stream().findFirst().orElse(new ClientPicture(false, null));
    }

    public String groupName(final Long groupId) {
        return this.jdbcTemplate.queryForList("select display_name from m_group where id = ?", String.class, groupId).stream().findFirst()
                .orElse(null);
    }

    // ----- specimen signatures

    public boolean lockClient(final Long clientId) {
        return !this.jdbcTemplate.queryForList("select id from m_client where id = ? for update", Long.class, clientId).isEmpty();
    }

    public boolean isDocumentOfClient(final Integer documentId, final Long clientId) {
        return !this.jdbcTemplate
                .queryForList("select id from m_document where id = ? and parent_entity_type = 'clients' " + "and parent_entity_id = ?",
                        Long.class, documentId, clientId)
                .isEmpty();
    }

    public Optional<Integer> activeSignatureDocument(final Long clientId) {
        return this.jdbcTemplate.queryForList("select document_id from m_client_signature where client_id = ? and is_active = true",
                Integer.class, clientId).stream().findFirst();
    }

    public void replaceSignature(final Long clientId, final Integer documentId, final Long userId, final LocalDate date) {
        this.jdbcTemplate.update("update m_client_signature set is_active = false, replaced_by = ?, replaced_on_date = ? "
                + "where client_id = ? and is_active = true", userId, Date.valueOf(date), clientId);
        this.jdbcTemplate.update(
                "insert into m_client_signature (client_id, document_id, is_active, set_by, set_on_date) " + "values (?, ?, true, ?, ?)",
                clientId, documentId, userId, Date.valueOf(date));
    }

    public List<Specimen> signatures(final Long clientId) {
        return this.jdbcTemplate.query(
                "select s.id, s.document_id, d.name, d.file_name, s.is_active, s.set_on_date, us.username as set_by, "
                        + "s.replaced_on_date, ur.username as replaced_by from m_client_signature s join m_document d on d.id = s.document_id "
                        + "left join m_appuser us on us.id = s.set_by left join m_appuser ur on ur.id = s.replaced_by where s.client_id = ? "
                        + "order by s.id desc",
                (rs, n) -> new Specimen(rs.getLong("id"), rs.getInt("document_id"), rs.getString("name"), rs.getString("file_name"),
                        rs.getBoolean("is_active"), JdbcSupport.getLocalDate(rs, "set_on_date"), rs.getString("set_by"),
                        JdbcSupport.getLocalDate(rs, "replaced_on_date"), rs.getString("replaced_by")),
                clientId);
    }

    // ----- helpers

    private static RowMapper<SavingsAccountPartyData> partyMapper(final LocalDate today) {
        return (rs, n) -> {
            final boolean active = rs.getBoolean("is_active");
            final LocalDate validFrom = JdbcSupport.getLocalDate(rs, "valid_from");
            final LocalDate validTo = JdbcSupport.getLocalDate(rs, "valid_to");
            final boolean inForce = active && (validFrom == null || !today.isBefore(validFrom))
                    && (validTo == null || !today.isAfter(validTo));
            return new SavingsAccountPartyData(rs.getLong("id"), rs.getLong("savings_account_id"), rs.getLong("client_id"),
                    rs.getString("client_name"), rs.getString("party_role"), JdbcSupport.getLong(rs, "for_client_id"),
                    rs.getString("for_client_name"), plain(rs.getBigDecimal("max_amount")), validFrom, validTo,
                    rs.getString("document_reference"), active, inForce, JdbcSupport.getLong(rs, "client_image_id") != null,
                    JdbcSupport.getInteger(rs, "signature_document_id"), rs.getString("added_by_name"),
                    JdbcSupport.getLocalDate(rs, "added_on_date"), rs.getString("revoked_by_name"),
                    JdbcSupport.getLocalDate(rs, "revoked_on_date"), rs.getString("revoke_reason"));
        };
    }

    static boolean isPerson(final Integer legalForm) {
        return legalForm == null || legalForm != LEGAL_FORM_ENTITY;
    }

    /** 500.000000 as 500, never 5E+2. */
    static BigDecimal plain(final BigDecimal value) {
        return value == null ? null : new BigDecimal(value.stripTrailingZeros().toPlainString());
    }

    private static Date date(final LocalDate value) {
        return value == null ? null : Date.valueOf(value);
    }

    private static void setLong(final PreparedStatement ps, final int index, final Long value) throws SQLException {
        if (value == null) {
            ps.setNull(index, Types.BIGINT);
        } else {
            ps.setLong(index, value);
        }
    }

    /** Whether the mandate can still be met by the holders that would remain. */
    static boolean satisfiable(final Mandate mandate, final List<Party> parties, final LocalDate date) {
        final int holders = MandateRule.holders(mandate, parties, date).size();
        if (holders == 0) {
            return false;
        }
        return mandate.rule() != Rule.ANY_N || mandate.requiredCount() == null || mandate.requiredCount() <= holders;
    }
}
