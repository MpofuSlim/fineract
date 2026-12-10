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
package org.apache.fineract.organisation.teller.denomination.service;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.organisation.teller.denomination.service.DenominationRules.Qty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Component;

/** Reads and writes for cash denominations (rows 122, 133). */
@Component
@RequiredArgsConstructor
public class DenominationStore {

    public record DenominationData(Long id, String currencyCode, BigDecimal value, String kind, String name, boolean active) {
    }

    public record TillFacts(Long cashierId, Long officeId, String tellerName, String staffName) {
    }

    public record EventData(Long id, String currencyCode, String kind, String reference, String note, BigDecimal total,
            BigDecimal cashBalance, BigDecimal difference, String madeBy, LocalDateTime madeAt, List<Qty> lines) {
    }

    private final JdbcTemplate jdbcTemplate;

    // ---- reference data

    public boolean currencyExists(final String currencyCode) {
        return count("select count(*) from m_organisation_currency where code = ?", currencyCode) > 0;
    }

    public int decimalPlaces(final String currencyCode) {
        return this.jdbcTemplate.query("select decimal_places from m_organisation_currency where code = ?",
                (rs, n) -> rs.getInt("decimal_places"), currencyCode).stream().findFirst().orElse(2);
    }

    public Optional<TillFacts> till(final Long cashierId) {
        return this.jdbcTemplate.query(
                "select c.id, t.office_id, t.name as teller_name, s.display_name from m_cashiers c "
                        + "join m_tellers t on t.id = c.teller_id left join m_staff s on s.id = c.staff_id where c.id = ?",
                (rs, n) -> new TillFacts(rs.getLong("id"), rs.getLong("office_id"), rs.getString("teller_name"),
                        rs.getString("display_name")),
                cashierId).stream().findFirst();
    }

    public boolean officeExists(final Long officeId) {
        return count("select count(*) from m_office where id = ?", officeId) > 0;
    }

    /** Locks the till or the vault's office row, so counts, exchanges and movements of one holder queue. */
    public void lockHolder(final String holderType, final Long holderId) {
        final String table = DenominationRules.TILL.equals(holderType) ? "m_cashiers" : "m_office";
        this.jdbcTemplate.queryForList("select id from " + table + " where id = ? for update", Long.class, holderId);
    }

    // ---- denominations

    private static final String SELECT = "select id, currency_code, denomination_value, kind, name, active from m_denomination ";

    public List<DenominationData> denominations(final String currencyCode) {
        return currencyCode == null
                ? this.jdbcTemplate.query(SELECT + "order by currency_code, denomination_value desc, kind", DenominationStore::map)
                : this.jdbcTemplate.query(SELECT + "where currency_code = ? order by denomination_value desc, kind", DenominationStore::map,
                        currencyCode);
    }

    public Optional<DenominationData> denomination(final Long id) {
        return this.jdbcTemplate.query(SELECT + "where id = ?", DenominationStore::map, id).stream().findFirst();
    }

    private static DenominationData map(final ResultSet rs, final int n) throws SQLException {
        return new DenominationData(rs.getLong("id"), rs.getString("currency_code"), rs.getBigDecimal("denomination_value"),
                rs.getString("kind"), rs.getString("name"), rs.getBoolean("active"));
    }

    public boolean taken(final String currencyCode, final BigDecimal value, final String kind) {
        return count("select count(*) from m_denomination where currency_code = ? and denomination_value = ? and kind = ?", currencyCode,
                value, kind) > 0;
    }

    public Long insert(final String currencyCode, final BigDecimal value, final String kind, final String name) {
        final KeyHolder keyHolder = new GeneratedKeyHolder();
        this.jdbcTemplate.update(connection -> {
            final PreparedStatement ps = connection.prepareStatement(
                    "insert into m_denomination (currency_code, denomination_value, kind, name, active) values (?, ?, ?, ?, true)",
                    new String[] { "id" });
            ps.setString(1, currencyCode);
            ps.setBigDecimal(2, value);
            ps.setString(3, kind);
            ps.setString(4, name);
            return ps;
        }, keyHolder);
        return Objects.requireNonNull(keyHolder.getKey()).longValue();
    }

    public void update(final Long id, final String name, final boolean active) {
        this.jdbcTemplate.update("update m_denomination set name = ?, active = ? where id = ?", name, active, id);
    }

    public void delete(final Long id) {
        this.jdbcTemplate.update("delete from m_denomination where id = ?", id);
    }

    /** Whether any till or vault holds the denomination, or any count, exchange or movement names it. */
    public boolean used(final Long id) {
        return count("select count(*) from m_cash_denomination_holding where denomination_id = ? and quantity > 0", id) > 0
                || count("select count(*) from m_cash_denomination_event_line where denomination_id = ?", id) > 0;
    }

    // ---- holdings

    public Map<Long, Integer> holdings(final String holderType, final Long holderId) {
        final Map<Long, Integer> holdings = new HashMap<>();
        this.jdbcTemplate.query("select denomination_id, quantity from m_cash_denomination_holding where holder_type = ? and holder_id = ?",
                rs -> {
                    holdings.put(rs.getLong("denomination_id"), rs.getInt("quantity"));
                }, holderType, holderId);
        return holdings;
    }

    public void setHolding(final String holderType, final Long holderId, final Long denominationId, final int quantity) {
        final int updated = this.jdbcTemplate.update(
                "update m_cash_denomination_holding set quantity = ? where holder_type = ? and holder_id = ? and denomination_id = ?",
                quantity, holderType, holderId, denominationId);
        if (updated == 0) {
            this.jdbcTemplate.update(
                    "insert into m_cash_denomination_holding (holder_type, holder_id, denomination_id, quantity) values (?, ?, ?, ?)",
                    holderType, holderId, denominationId, quantity);
        }
    }

    // ---- events

    public Long insertEvent(final String holderType, final Long holderId, final String currencyCode, final String kind,
            final String reference, final String note, final BigDecimal total, final BigDecimal cashBalance, final BigDecimal difference,
            final List<Qty> lines, final Long userId, final LocalDateTime now) {
        final KeyHolder keyHolder = new GeneratedKeyHolder();
        this.jdbcTemplate.update(connection -> {
            final PreparedStatement ps = connection.prepareStatement("insert into m_cash_denomination_event (holder_type, holder_id, "
                    + "currency_code, kind, reference, note, total, cash_balance, difference, made_by, made_at) "
                    + "values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", new String[] { "id" });
            ps.setString(1, holderType);
            ps.setLong(2, holderId);
            ps.setString(3, currencyCode);
            ps.setString(4, kind);
            ps.setString(5, reference);
            ps.setString(6, note);
            ps.setBigDecimal(7, total);
            ps.setBigDecimal(8, cashBalance);
            ps.setBigDecimal(9, difference);
            ps.setObject(10, userId);
            ps.setTimestamp(11, Timestamp.valueOf(now));
            return ps;
        }, keyHolder);
        final Long id = Objects.requireNonNull(keyHolder.getKey()).longValue();
        this.jdbcTemplate.batchUpdate("insert into m_cash_denomination_event_line (event_id, denomination_id, quantity) values (?, ?, ?)",
                lines.stream().map(l -> new Object[] { id, l.denominationId(), l.quantity() }).toList());
        return id;
    }

    /** The holder's latest events in a currency (or every currency), newest first, at most a limit. */
    public List<EventData> events(final String holderType, final Long holderId, final String currencyCode, final String kind,
            final int limit) {
        final List<Object> args = new ArrayList<>(List.of(holderType, holderId));
        final StringBuilder sql = new StringBuilder("select e.*, u.username from m_cash_denomination_event e left join m_appuser u "
                + "on u.id = e.made_by where e.holder_type = ? and e.holder_id = ?");
        if (currencyCode != null) {
            sql.append(" and e.currency_code = ?");
            args.add(currencyCode);
        }
        if (kind != null) {
            sql.append(" and e.kind = ?");
            args.add(kind);
        }
        sql.append(" order by e.id desc limit ").append(limit);
        final List<EventData> events = this.jdbcTemplate.query(sql.toString(),
                (rs, n) -> new EventData(rs.getLong("id"), rs.getString("currency_code"), rs.getString("kind"), rs.getString("reference"),
                        rs.getString("note"), rs.getBigDecimal("total"), rs.getBigDecimal("cash_balance"), rs.getBigDecimal("difference"),
                        rs.getString("username"), rs.getTimestamp("made_at").toLocalDateTime(), new ArrayList<>()),
                args.toArray());
        for (final EventData e : events) {
            this.jdbcTemplate.query("select denomination_id, quantity from m_cash_denomination_event_line where event_id = ? order by id",
                    rs -> {
                        e.lines().add(new Qty(rs.getLong("denomination_id"), rs.getInt("quantity")));
                    }, e.id());
        }
        return events;
    }

    private int count(final String sql, final Object... args) {
        final Integer n = this.jdbcTemplate.queryForObject(sql, Integer.class, args);
        return n == null ? 0 : n;
    }
}
