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
package org.apache.fineract.portfolio.savings.card.register;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.domain.JdbcSupport;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Component;

/** The card register (row 87): cards on savings accounts and what happened to each. */
@Component
@RequiredArgsConstructor
public class CardRegisterStore {

    private final JdbcTemplate jdbcTemplate;

    static LocalDateTime now() {
        return LocalDateTime.now(ZoneOffset.UTC);
    }

    public record Card(Long id, Long savingsId, String accountNo, Long clientId, String clientName, Long officeId, String cardRef,
            String maskedPan, String cardType, String holderName, YearMonth expiry, String status, String statusReason, Long replacesCardId,
            Long replacedByCardId, String issuedBy, LocalDateTime issuedAt, LocalDateTime statusChangedAt) {
    }

    public record Event(String eventType, String fromStatus, String toStatus, String reason, Long otherCardId, String createdBy,
            LocalDateTime createdAt) {
    }

    public record NewCard(Long savingsId, String cardRef, String maskedPan, String cardType, String holderName, YearMonth expiry,
            Long replacesCardId) {
    }

    public Long insert(final NewCard c, final Long by) {
        final KeyHolder keys = new GeneratedKeyHolder();
        final LocalDateTime at = now();
        this.jdbcTemplate.update(connection -> {
            final PreparedStatement ps = connection.prepareStatement("insert into m_card (savings_id, card_ref, masked_pan, card_type, "
                    + "holder_name, expiry_date, status, replaces_card_id, issued_by, issued_at, status_changed_at) values "
                    + "(?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", new String[] { "id" });
            ps.setLong(1, c.savingsId());
            ps.setString(2, c.cardRef());
            ps.setString(3, c.maskedPan());
            ps.setString(4, c.cardType());
            ps.setString(5, c.holderName());
            ps.setObject(6, c.expiry().atEndOfMonth());
            ps.setString(7, CardRules.ACTIVE);
            ps.setObject(8, c.replacesCardId());
            ps.setObject(9, by);
            ps.setObject(10, at);
            ps.setObject(11, at);
            return ps;
        }, keys);
        return keys.getKey().longValue();
    }

    public void setStatus(final Long id, final String status, final String reason, final Long by) {
        this.jdbcTemplate.update(
                "update m_card set status = ?, status_reason = ?, status_changed_by = ?, status_changed_at = ? where id = ?", status,
                reason, by, now(), id);
    }

    public void setReplacedBy(final Long id, final Long replacedBy) {
        this.jdbcTemplate.update("update m_card set replaced_by_card_id = ? where id = ?", replacedBy, id);
    }

    public void event(final Long cardId, final String type, final String from, final String to, final String reason, final Long otherCardId,
            final Long by) {
        this.jdbcTemplate.update(
                "insert into m_card_event (card_id, event_type, from_status, to_status, reason, other_card_id, "
                        + "created_by, created_at) values (?, ?, ?, ?, ?, ?, ?, ?)",
                cardId, type, from, to, reason, otherCardId, by, now());
    }

    public void lock(final Long id) {
        this.jdbcTemplate.queryForList("select id from m_card where id = ? for update", Long.class, id);
    }

    public boolean refTaken(final String cardRef) {
        final Integer n = this.jdbcTemplate.queryForObject("select count(*) from m_card where card_ref = ?", Integer.class, cardRef);
        return n != null && n > 0;
    }

    /** The savings account a card can go on: id, status, deposit type, office. */
    public record Account(Long id, String accountNo, int status, int depositType, Long officeId, Long clientId) {
    }

    public Optional<Account> account(final Long savingsId) {
        return this.jdbcTemplate.query("select s.id, s.account_no, s.status_enum, s.deposit_type_enum, coalesce(c.office_id, g.office_id) "
                + "as office_id, s.client_id from m_savings_account s left join m_client c on c.id = s.client_id left join m_group g on "
                + "g.id = s.group_id where s.id = ?",
                (rs, n) -> new Account(rs.getLong("id"), rs.getString("account_no"), rs.getInt("status_enum"),
                        rs.getInt("deposit_type_enum"), JdbcSupport.getLong(rs, "office_id"), JdbcSupport.getLong(rs, "client_id")),
                savingsId).stream().findFirst();
    }

    private static final String SELECT = "select k.*, s.account_no, s.client_id, cl.display_name as client_name, "
            + "coalesce(cl.office_id, g.office_id) as office_id, u.username as issued_by_name from m_card k "
            + "join m_savings_account s on s.id = k.savings_id left join m_client cl on cl.id = s.client_id "
            + "left join m_group g on g.id = s.group_id join m_office o on o.id = coalesce(cl.office_id, g.office_id) "
            + "left join m_appuser u on u.id = k.issued_by ";

    private static Card map(final ResultSet rs) throws SQLException {
        final LocalDate expiry = rs.getObject("expiry_date", LocalDate.class);
        return new Card(rs.getLong("id"), rs.getLong("savings_id"), rs.getString("account_no"), JdbcSupport.getLong(rs, "client_id"),
                rs.getString("client_name"), JdbcSupport.getLong(rs, "office_id"), rs.getString("card_ref"), rs.getString("masked_pan"),
                rs.getString("card_type"), rs.getString("holder_name"), expiry == null ? null : YearMonth.from(expiry),
                rs.getString("status"), rs.getString("status_reason"), JdbcSupport.getLong(rs, "replaces_card_id"),
                JdbcSupport.getLong(rs, "replaced_by_card_id"), rs.getString("issued_by_name"),
                rs.getObject("issued_at", LocalDateTime.class), rs.getObject("status_changed_at", LocalDateTime.class));
    }

    public Optional<Card> one(final Long id) {
        return this.jdbcTemplate.query(SELECT + "where k.id = ?", (rs, n) -> map(rs), id).stream().findFirst();
    }

    public Optional<Card> byRef(final String cardRef) {
        return this.jdbcTemplate.query(SELECT + "where k.card_ref = ?", (rs, n) -> map(rs), cardRef).stream().findFirst();
    }

    public List<Card> list(final Long savingsId, final Long clientId, final String status, final String officePattern) {
        final StringBuilder where = new StringBuilder("where o.hierarchy like ?");
        final List<Object> args = new ArrayList<>();
        args.add(officePattern);
        if (savingsId != null) {
            where.append(" and k.savings_id = ?");
            args.add(savingsId);
        }
        if (clientId != null) {
            where.append(" and s.client_id = ?");
            args.add(clientId);
        }
        if (status != null) {
            where.append(" and k.status = ?");
            args.add(status);
        }
        return this.jdbcTemplate.query(SELECT + where + " order by k.id desc limit 500", (rs, n) -> map(rs), args.toArray());
    }

    public List<Event> events(final Long cardId) {
        return this.jdbcTemplate.query(
                "select e.*, u.username as created_by_name from m_card_event e left join m_appuser u on u.id = "
                        + "e.created_by where e.card_id = ? order by e.id",
                (rs, n) -> new Event(rs.getString("event_type"), rs.getString("from_status"), rs.getString("to_status"),
                        rs.getString("reason"), JdbcSupport.getLong(rs, "other_card_id"), rs.getString("created_by_name"),
                        rs.getObject("created_at", LocalDateTime.class)),
                cardId);
    }
}
