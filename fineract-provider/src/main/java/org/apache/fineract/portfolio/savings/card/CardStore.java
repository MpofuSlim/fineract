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
package org.apache.fineract.portfolio.savings.card;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.domain.JdbcSupport;
import org.apache.fineract.infrastructure.security.service.OfficeScope;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Component;

/** Card authorizations, their events, and the savings account facts a decision is made on. */
@Component
@RequiredArgsConstructor
public class CardStore {

    private final JdbcTemplate jdbcTemplate;

    static LocalDateTime now() {
        return LocalDateTime.now(ZoneOffset.UTC);
    }

    public record Account(Long id, String accountNo, int status, Integer subStatus, int depositType, String currencyCode, Long clientId,
            Long officeId) {
    }

    public record Authorization(Long id, String externalRef, Long savingsId, String accountNo, String cardRef, String merchantName,
            String merchantCategory, String merchantCountry, String currencyCode, BigDecimal requestedAmount, BigDecimal heldAmount,
            String status, String declineReason, Long holdTransactionId, LocalDateTime authorizedAt, LocalDateTime expiresAt,
            BigDecimal settledAmount, LocalDateTime settledAt, Long settlementTransactionId, BigDecimal refundedAmount,
            BigDecimal technicalOverdraft, LocalDateTime endedAt, String note, String createdBy, LocalDateTime updatedAt) {
    }

    public record Event(String eventType, BigDecimal amount, Long transactionId, String note, String createdBy, LocalDateTime createdAt) {
    }

    public record NewAuthorization(String externalRef, Long savingsId, String cardRef, String merchantName, String merchantCategory,
            String merchantCountry, String currencyCode, BigDecimal requestedAmount, String status, String declineReason,
            LocalDateTime authorizedAt, LocalDateTime expiresAt, String note) {
    }

    public record TechnicalOverdraft(Long savingsId, String accountNo, Long clientId, String clientName, Long officeId, String currencyCode,
            BigDecimal balance, BigDecimal overdraftLimit, BigDecimal overAmount, Long lastAuthorizationId, LocalDateTime lastSettledAt) {
    }

    // ---- accounts ------------------------------------------------------------------------------------------------

    public Optional<Account> account(final Long savingsId) {
        return this.jdbcTemplate.query("select s.id, s.account_no, s.status_enum, s.sub_status_enum, s.deposit_type_enum, s.currency_code, "
                + "s.client_id, coalesce(c.office_id, g.office_id) as office_id from m_savings_account s left join m_client c on c.id = "
                + "s.client_id left join m_group g on g.id = s.group_id where s.id = ?",
                (rs, n) -> new Account(rs.getLong("id"), rs.getString("account_no"), rs.getInt("status_enum"),
                        JdbcSupport.getInteger(rs, "sub_status_enum"), rs.getInt("deposit_type_enum"), rs.getString("currency_code"),
                        JdbcSupport.getLong(rs, "client_id"), JdbcSupport.getLong(rs, "office_id")),
                savingsId).stream().findFirst();
    }

    public Optional<Long> savingsIdByAccountNo(final String accountNo) {
        return this.jdbcTemplate.queryForList("select id from m_savings_account where account_no = ?", Long.class, accountNo).stream()
                .findFirst();
    }

    public void lockSavings(final Long savingsId) {
        this.jdbcTemplate.queryForList("select id from m_savings_account where id = ? for update", Long.class, savingsId);
    }

    // ---- authorizations ------------------------------------------------------------------------------------------

    private static final String COLUMNS = "a.id, a.external_ref, a.savings_id, s.account_no, a.card_ref, a.merchant_name, a.merchant_category, "
            + "a.merchant_country, a.currency_code, a.requested_amount, a.held_amount, a.status, a.decline_reason, a.hold_transaction_id, "
            + "a.authorized_at, a.expires_at, a.settled_amount, a.settled_at, a.settlement_transaction_id, a.refunded_amount, "
            + "a.technical_overdraft, a.ended_at, a.note, u.username as created_by, a.updated_at from m_card_authorization a "
            + "join m_savings_account s on s.id = a.savings_id left join m_appuser u on u.id = a.created_by ";

    private static Authorization authorization(final ResultSet rs) throws SQLException {
        return new Authorization(rs.getLong("id"), rs.getString("external_ref"), rs.getLong("savings_id"), rs.getString("account_no"),
                rs.getString("card_ref"), rs.getString("merchant_name"), rs.getString("merchant_category"),
                rs.getString("merchant_country"), rs.getString("currency_code"), rs.getBigDecimal("requested_amount"),
                rs.getBigDecimal("held_amount"), rs.getString("status"), rs.getString("decline_reason"),
                JdbcSupport.getLong(rs, "hold_transaction_id"), rs.getObject("authorized_at", LocalDateTime.class),
                rs.getObject("expires_at", LocalDateTime.class), rs.getBigDecimal("settled_amount"),
                rs.getObject("settled_at", LocalDateTime.class), JdbcSupport.getLong(rs, "settlement_transaction_id"),
                rs.getBigDecimal("refunded_amount"), rs.getBigDecimal("technical_overdraft"), rs.getObject("ended_at", LocalDateTime.class),
                rs.getString("note"), rs.getString("created_by"), rs.getObject("updated_at", LocalDateTime.class));
    }

    public Optional<Authorization> byId(final Long id) {
        return this.jdbcTemplate.query("select " + COLUMNS + "where a.id = ?", (rs, n) -> authorization(rs), id).stream().findFirst();
    }

    public Optional<Authorization> byExternalRef(final String externalRef) {
        return this.jdbcTemplate.query("select " + COLUMNS + "where a.external_ref = ?", (rs, n) -> authorization(rs), externalRef).stream()
                .findFirst();
    }

    public void lock(final Long id) {
        this.jdbcTemplate.queryForList("select id from m_card_authorization where id = ? for update", Long.class, id);
    }

    /** The office of the account an authorization is on: its client's, else its group's. */
    private static final String AUTHORIZATION_OFFICE = "(select coalesce(sc.office_id, sg.office_id) from m_savings_account ss "
            + "left join m_client sc on sc.id = ss.client_id left join m_group sg on sg.id = ss.group_id where ss.id = a.savings_id)";

    /**
     * Authorizations on accounts of the offices {@code officePattern} matches (see {@link OfficeScope}), newest first.
     */
    public List<Authorization> list(final Long savingsId, final String status, final int limit, final String officePattern) {
        final StringBuilder where = new StringBuilder("where 1 = 1").append(OfficeScope.within(AUTHORIZATION_OFFICE));
        final List<Object> args = new ArrayList<>();
        args.add(officePattern);
        if (savingsId != null) {
            where.append(" and a.savings_id = ?");
            args.add(savingsId);
        }
        if (status != null) {
            where.append(" and a.status = ?");
            args.add(status);
        }
        return this.jdbcTemplate.query(
                "select " + COLUMNS + where + " order by a.authorized_at desc, a.id desc limit " + Math.max(1, Math.min(limit, 500)),
                (rs, n) -> authorization(rs), args.toArray());
    }

    public Long insert(final NewAuthorization a, final Long by) {
        final LocalDateTime now = now();
        return insert("insert into m_card_authorization (external_ref, savings_id, card_ref, merchant_name, merchant_category, "
                + "merchant_country, currency_code, requested_amount, held_amount, status, decline_reason, authorized_at, expires_at, "
                + "refunded_amount, note, created_by, created_at, updated_by, updated_at) values (?, ?, ?, ?, ?, ?, ?, ?, 0, ?, ?, ?, ?, 0, ?, ?, "
                + "?, ?, ?)", a.externalRef(), a.savingsId(), a.cardRef(), a.merchantName(), a.merchantCategory(), a.merchantCountry(),
                a.currencyCode(), a.requestedAmount(), a.status(), a.declineReason(), a.authorizedAt(), a.expiresAt(), a.note(), by, now,
                by, now);
    }

    public void setHold(final Long id, final BigDecimal heldAmount, final Long holdTransactionId, final Long by) {
        this.jdbcTemplate.update("update m_card_authorization set held_amount = ?, hold_transaction_id = ?, updated_by = ?, updated_at = ? "
                + "where id = ?", heldAmount, holdTransactionId, by, now(), id);
    }

    public void settle(final Long id, final BigDecimal settledAmount, final Long transactionId, final BigDecimal technicalOverdraft,
            final Long by) {
        final LocalDateTime now = now();
        this.jdbcTemplate.update("update m_card_authorization set status = 'SETTLED', held_amount = 0, settled_amount = ?, settled_at = ?, "
                + "settlement_transaction_id = ?, technical_overdraft = ?, ended_at = ?, updated_by = ?, updated_at = ? where id = ?",
                settledAmount, now, transactionId, technicalOverdraft, now, by, now, id);
    }

    public void end(final Long id, final String status, final Long by) {
        final LocalDateTime now = now();
        this.jdbcTemplate
                .update("update m_card_authorization set status = ?, held_amount = 0, ended_at = ?, updated_by = ?, updated_at = ? "
                        + "where id = ?", status, now, by, now, id);
    }

    public void setRefunded(final Long id, final BigDecimal refundedAmount, final Long by) {
        this.jdbcTemplate.update("update m_card_authorization set refunded_amount = ?, updated_by = ?, updated_at = ? where id = ?",
                refundedAmount, by, now(), id);
    }

    public void event(final Long authorizationId, final String type, final BigDecimal amount, final Long transactionId, final String note,
            final Long by) {
        this.jdbcTemplate.update(
                "insert into m_card_authorization_event (authorization_id, event_type, amount, transaction_id, note, "
                        + "created_by, created_at) values (?, ?, ?, ?, ?, ?, ?)",
                authorizationId, type, amount, transactionId, note, by, now());
    }

    public List<Event> events(final Long authorizationId) {
        return this.jdbcTemplate.query(
                "select e.event_type, e.amount, e.transaction_id, e.note, u.username as created_by, e.created_at "
                        + "from m_card_authorization_event e left join m_appuser u on u.id = e.created_by where e.authorization_id = ? "
                        + "order by e.created_at, e.id",
                (rs, n) -> new Event(rs.getString("event_type"), rs.getBigDecimal("amount"), JdbcSupport.getLong(rs, "transaction_id"),
                        rs.getString("note"), rs.getString("created_by"), rs.getObject("created_at", LocalDateTime.class)),
                authorizationId);
    }

    /** Card holds still pending on an account that were placed on a day: what its daily withdrawal limits count too. */
    public record Pending(int count, BigDecimal amount) {
    }

    public Pending pendingPlacedOn(final Long savingsId, final LocalDateTime from, final LocalDateTime to) {
        return this.jdbcTemplate.queryForObject(
                "select count(*) as n, coalesce(sum(held_amount), 0) as total from m_card_authorization "
                        + "where savings_id = ? and status = 'PENDING' and authorized_at >= ? and authorized_at < ?",
                (rs, n) -> new Pending(rs.getInt("n"), rs.getBigDecimal("total")), savingsId, from, to);
    }

    public List<Long> dueToExpire(final LocalDateTime now) {
        return this.jdbcTemplate.queryForList(
                "select id from m_card_authorization where status = 'PENDING' and expires_at < ? order by expires_at, id", Long.class, now);
    }

    public String configuredValue(final String name) {
        return this.jdbcTemplate.queryForList("select value from c_configuration where name = ? and enabled = true", String.class, name)
                .stream().findFirst().orElse(null);
    }

    // ---- technical overdrafts ------------------------------------------------------------------------------------

    /**
     * Accounts past what they may go to, in the offices {@code officePattern} matches; with {@code officeId}, only that
     * office and the offices under it.
     */
    public List<TechnicalOverdraft> technicalOverdrafts(final Long officeId, final int limit, final String officePattern) {
        final List<Object> args = new ArrayList<>();
        String office = OfficeScope.within("coalesce(c.office_id, g.office_id)");
        args.add(officePattern);
        if (officeId != null) {
            office += OfficeScope.under("coalesce(c.office_id, g.office_id)");
            args.add(officeId);
        }
        return this.jdbcTemplate
                .query("select s.id, s.account_no, s.client_id, c.display_name, coalesce(c.office_id, g.office_id) as office_id, "
                        + "s.currency_code, s.account_balance_derived as balance, case when s.allow_overdraft then coalesce(s.overdraft_limit, 0) "
                        + "else 0 end as allowed, (select max(a.id) from m_card_authorization a where a.savings_id = s.id and a.technical_overdraft > 0) "
                        + "as last_id, (select max(a.settled_at) from m_card_authorization a where a.savings_id = s.id and a.technical_overdraft > 0) "
                        + "as last_at from m_savings_account s left join m_client c on c.id = s.client_id left join m_group g on g.id = s.group_id "
                        + "where s.status_enum = 300 and s.deposit_type_enum = 100 and s.account_balance_derived < -(case when s.allow_overdraft "
                        + "then coalesce(s.overdraft_limit, 0) else 0 end)" + office + " order by s.account_balance_derived, s.id limit "
                        + Math.max(1, Math.min(limit, 500)), (rs, n) -> {
                            final BigDecimal balance = rs.getBigDecimal("balance");
                            final BigDecimal allowed = rs.getBigDecimal("allowed");
                            return new TechnicalOverdraft(rs.getLong("id"), rs.getString("account_no"),
                                    JdbcSupport.getLong(rs, "client_id"), rs.getString("display_name"),
                                    JdbcSupport.getLong(rs, "office_id"), rs.getString("currency_code"), balance, allowed,
                                    balance.add(allowed).negate(), JdbcSupport.getLong(rs, "last_id"),
                                    rs.getObject("last_at", LocalDateTime.class));
                        }, args.toArray());
    }

    /** The start and end of a business day, as the UTC moments authorizations are stamped with. */
    static LocalDateTime[] day(final LocalDate day) {
        return new LocalDateTime[] { day.atStartOfDay(), day.plusDays(1).atStartOfDay() };
    }

    private Long insert(final String sql, final Object... args) {
        final KeyHolder keys = new GeneratedKeyHolder();
        this.jdbcTemplate.update(connection -> {
            final PreparedStatement statement = connection.prepareStatement(sql, new String[] { "id" });
            for (int i = 0; i < args.length; i++) {
                statement.setObject(i + 1, args[i]);
            }
            return statement;
        }, keys);
        final Number key = keys.getKey();
        return key == null ? null : key.longValue();
    }
}
