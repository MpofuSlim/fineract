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
package org.apache.fineract.accounting.fx;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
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

/** Rate overrides on conversions (row 139) and forex deals (row 167). */
@Component
@RequiredArgsConstructor
public class FxDealStore {

    private final JdbcTemplate jdbcTemplate;

    // ----- rate overrides

    /** A conversion asked for at a rate given by hand, and what became of it. */
    public record OverrideData(Long id, Long fromSavingsId, String fromAccountNo, Long toSavingsId, String toAccountNo, Long officeId,
            String fromCurrency, String toCurrency, BigDecimal amount, BigDecimal toAmount, String side, BigDecimal rate,
            BigDecimal tableRate, BigDecimal midRate, BigDecimal deviationPercent, BigDecimal quotedFromAmount, BigDecimal quotedToAmount,
            String reason, String note, String status, Long requestedById, String requestedBy, LocalDateTime requestedAt,
            LocalDate requestedOn, String decidedBy, LocalDateTime decidedAt, String decisionNote, Long conversionId) {
    }

    public record NewOverride(Long fromSavingsId, Long toSavingsId, Long officeId, String fromCurrency, String toCurrency,
            BigDecimal amount, BigDecimal toAmount, String side, BigDecimal rate, BigDecimal tableRate, BigDecimal midRate,
            Long exchangeRateId, BigDecimal deviationPercent, BigDecimal quotedFromAmount, BigDecimal quotedToAmount, String reason,
            String note, String requestJson, Long requestedBy, LocalDateTime requestedAt, LocalDate requestedOn) {
    }

    public Long insertOverride(final NewOverride o) {
        return insert("insert into m_fx_rate_override (from_savings_id, to_savings_id, office_id, from_currency, to_currency, amount, "
                + "to_amount, side, rate, table_rate, mid_rate, exchange_rate_id, deviation_percent, quoted_from_amount, quoted_to_amount, "
                + "reason, note, request_json, status, requested_by, requested_at, requested_on) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, "
                + "?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", o.fromSavingsId(), o.toSavingsId(), o.officeId(), o.fromCurrency(), o.toCurrency(),
                o.amount(), o.toAmount(), o.side(), o.rate(), o.tableRate(), o.midRate(), o.exchangeRateId(), o.deviationPercent(),
                o.quotedFromAmount(), o.quotedToAmount(), o.reason(), o.note(), o.requestJson(), FxDealRules.PENDING, o.requestedBy(),
                o.requestedAt(), o.requestedOn());
    }

    private static final String OVERRIDE_SELECT = "select o.*, fs.account_no as from_account_no, ts.account_no as to_account_no, "
            + "ru.username as requested_by_name, du.username as decided_by_name from m_fx_rate_override o "
            + "join m_savings_account fs on fs.id = o.from_savings_id join m_savings_account ts on ts.id = o.to_savings_id "
            + "left join m_appuser ru on ru.id = o.requested_by left join m_appuser du on du.id = o.decided_by ";

    private static OverrideData override(final ResultSet rs) throws SQLException {
        return new OverrideData(rs.getLong("id"), rs.getLong("from_savings_id"), rs.getString("from_account_no"),
                rs.getLong("to_savings_id"), rs.getString("to_account_no"), JdbcSupport.getLong(rs, "office_id"),
                rs.getString("from_currency"), rs.getString("to_currency"), rs.getBigDecimal("amount"), rs.getBigDecimal("to_amount"),
                rs.getString("side"), rs.getBigDecimal("rate"), rs.getBigDecimal("table_rate"), rs.getBigDecimal("mid_rate"),
                rs.getBigDecimal("deviation_percent"), rs.getBigDecimal("quoted_from_amount"), rs.getBigDecimal("quoted_to_amount"),
                rs.getString("reason"), rs.getString("note"), rs.getString("status"), JdbcSupport.getLong(rs, "requested_by"),
                rs.getString("requested_by_name"), rs.getObject("requested_at", LocalDateTime.class),
                JdbcSupport.getLocalDate(rs, "requested_on"), rs.getString("decided_by_name"),
                rs.getObject("decided_at", LocalDateTime.class), rs.getString("decision_note"), JdbcSupport.getLong(rs, "conversion_id"));
    }

    public Optional<OverrideData> override(final Long id) {
        return this.jdbcTemplate.query(OVERRIDE_SELECT + "where o.id = ?", (rs, n) -> override(rs), id).stream().findFirst();
    }

    /** The override, its row locked so two decisions on it queue. */
    public Optional<OverrideData> lockOverride(final Long id) {
        final List<Long> locked = this.jdbcTemplate.queryForList("select id from m_fx_rate_override where id = ? for update", Long.class,
                id);
        return locked.isEmpty() ? Optional.empty() : override(id);
    }

    /** The body the override was asked for with: what the conversion is made from when it is approved. */
    public String overrideRequestJson(final Long id) {
        return this.jdbcTemplate.queryForObject("select request_json from m_fx_rate_override where id = ?", String.class, id);
    }

    public void decideOverride(final Long id, final String status, final Long by, final LocalDateTime at, final String note,
            final Long conversionId) {
        this.jdbcTemplate.update("update m_fx_rate_override set status = ?, decided_by = ?, decided_at = ?, decision_note = ?, "
                + "conversion_id = ? where id = ?", status, by, at, note, conversionId, id);
    }

    public List<OverrideData> overrides(final String status, final String officePattern, final int limit) {
        final StringBuilder where = new StringBuilder("where 1 = 1").append(OfficeScope.within("o.office_id"));
        final List<Object> args = new ArrayList<>();
        args.add(officePattern);
        if (status != null) {
            where.append(" and o.status = ?");
            args.add(status);
        }
        return this.jdbcTemplate.query(OVERRIDE_SELECT + where + " order by o.id desc limit " + Math.max(1, Math.min(limit, 1000)),
                (rs, n) -> override(rs), args.toArray());
    }

    // ----- forex deals

    /** A forex deal as its ticket shows it. Amounts are what the bank buys (receives) and sells (pays). */
    public record DealData(Long id, String reference, Long counterpartyId, String counterpartyName, Long officeId, String officeName,
            String dealType, String boughtCurrency, BigDecimal boughtAmount, String soldCurrency, BigDecimal soldAmount,
            String baseCurrency, String quoteCurrency, BigDecimal rate, Long marketRateId, BigDecimal marketMidRate,
            BigDecimal deviationPercent, boolean offMarket, String offMarketReason, LocalDate tradeDate, LocalDate valueDate,
            Long receiveAccountId, String receiveAccountCode, Long payAccountId, String payAccountCode, String status, String note,
            Long capturedById, String capturedBy, LocalDateTime capturedAt, String verifiedBy, LocalDateTime verifiedAt, String settledBy,
            LocalDateTime settledAt, String cancelReason, String cancelledBy, LocalDateTime cancelledAt) {
    }

    public record NewDeal(Long counterpartyId, Long officeId, String dealType, String boughtCurrency, BigDecimal boughtAmount,
            String soldCurrency, BigDecimal soldAmount, String baseCurrency, String quoteCurrency, BigDecimal rate, Long marketRateId,
            BigDecimal marketMidRate, BigDecimal deviationPercent, boolean offMarket, String offMarketReason, LocalDate tradeDate,
            LocalDate valueDate, Long receiveAccountId, Long payAccountId, String note, Long capturedBy, LocalDateTime capturedAt) {
    }

    public record DealFilter(String status, Long counterpartyId, String currencyCode, LocalDate valueDateFrom, LocalDate valueDateTo) {
    }

    public Long insertDeal(final NewDeal d) {
        return insert("insert into m_fx_deal (counterparty_id, office_id, deal_type, bought_currency, bought_amount, sold_currency, "
                + "sold_amount, base_currency, quote_currency, rate, market_rate_id, market_mid_rate, deviation_percent, off_market, "
                + "off_market_reason, trade_date, value_date, receive_account_id, pay_account_id, status, note, captured_by, captured_at) "
                + "values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", d.counterpartyId(), d.officeId(),
                d.dealType(), d.boughtCurrency(), d.boughtAmount(), d.soldCurrency(), d.soldAmount(), d.baseCurrency(), d.quoteCurrency(),
                d.rate(), d.marketRateId(), d.marketMidRate(), d.deviationPercent(), d.offMarket(), d.offMarketReason(), d.tradeDate(),
                d.valueDate(), d.receiveAccountId(), d.payAccountId(), FxDealRules.CAPTURED, d.note(), d.capturedBy(), d.capturedAt());
    }

    private static final String DEAL_SELECT = "select d.*, c.name as counterparty_name, f.name as office_name, ra.gl_code as receive_code, "
            + "pa.gl_code as pay_code, cu.username as captured_by_name, vu.username as verified_by_name, su.username as settled_by_name, "
            + "xu.username as cancelled_by_name from m_fx_deal d join m_mm_counterparty c on c.id = d.counterparty_id "
            + "join m_office f on f.id = d.office_id join acc_gl_account ra on ra.id = d.receive_account_id "
            + "join acc_gl_account pa on pa.id = d.pay_account_id left join m_appuser cu on cu.id = d.captured_by "
            + "left join m_appuser vu on vu.id = d.verified_by left join m_appuser su on su.id = d.settled_by "
            + "left join m_appuser xu on xu.id = d.cancelled_by ";

    private static DealData deal(final ResultSet rs) throws SQLException {
        final long id = rs.getLong("id");
        return new DealData(id, reference(id), rs.getLong("counterparty_id"), rs.getString("counterparty_name"), rs.getLong("office_id"),
                rs.getString("office_name"), rs.getString("deal_type"), rs.getString("bought_currency"), rs.getBigDecimal("bought_amount"),
                rs.getString("sold_currency"), rs.getBigDecimal("sold_amount"), rs.getString("base_currency"),
                rs.getString("quote_currency"), rs.getBigDecimal("rate"), JdbcSupport.getLong(rs, "market_rate_id"),
                rs.getBigDecimal("market_mid_rate"), rs.getBigDecimal("deviation_percent"), rs.getBoolean("off_market"),
                rs.getString("off_market_reason"), JdbcSupport.getLocalDate(rs, "trade_date"), JdbcSupport.getLocalDate(rs, "value_date"),
                rs.getLong("receive_account_id"), rs.getString("receive_code"), rs.getLong("pay_account_id"), rs.getString("pay_code"),
                rs.getString("status"), rs.getString("note"), JdbcSupport.getLong(rs, "captured_by"), rs.getString("captured_by_name"),
                rs.getObject("captured_at", LocalDateTime.class), rs.getString("verified_by_name"),
                rs.getObject("verified_at", LocalDateTime.class), rs.getString("settled_by_name"),
                rs.getObject("settled_at", LocalDateTime.class), rs.getString("cancel_reason"), rs.getString("cancelled_by_name"),
                rs.getObject("cancelled_at", LocalDateTime.class));
    }

    public static String reference(final long id) {
        return String.format("FX%06d", id);
    }

    public Optional<DealData> deal(final Long id, final String officePattern) {
        return this.jdbcTemplate
                .query(DEAL_SELECT + "where d.id = ?" + OfficeScope.within("d.office_id"), (rs, n) -> deal(rs), id, officePattern).stream()
                .findFirst();
    }

    /** The deal, its row locked so two changes to it queue. */
    public Optional<DealData> lockDeal(final Long id, final String officePattern) {
        final List<Long> locked = this.jdbcTemplate.queryForList("select id from m_fx_deal where id = ? for update", Long.class, id);
        return locked.isEmpty() ? Optional.empty() : deal(id, officePattern);
    }

    public List<DealData> deals(final DealFilter filter, final String officePattern, final int limit) {
        final StringBuilder where = new StringBuilder("where 1 = 1").append(OfficeScope.within("d.office_id"));
        final List<Object> args = new ArrayList<>();
        args.add(officePattern);
        if (filter.status() != null) {
            where.append(" and d.status = ?");
            args.add(filter.status());
        }
        if (filter.counterpartyId() != null) {
            where.append(" and d.counterparty_id = ?");
            args.add(filter.counterpartyId());
        }
        if (filter.currencyCode() != null) {
            where.append(" and (d.bought_currency = ? or d.sold_currency = ?)");
            args.add(filter.currencyCode());
            args.add(filter.currencyCode());
        }
        if (filter.valueDateFrom() != null) {
            where.append(" and d.value_date >= ?");
            args.add(filter.valueDateFrom());
        }
        if (filter.valueDateTo() != null) {
            where.append(" and d.value_date <= ?");
            args.add(filter.valueDateTo());
        }
        return this.jdbcTemplate.query(DEAL_SELECT + where + " order by d.id desc limit " + Math.max(1, Math.min(limit, 1000)),
                (rs, n) -> deal(rs), args.toArray());
    }

    /** Deals traded and not yet settled or cancelled, value date first. */
    public List<DealData> openDeals(final String officePattern) {
        return this.jdbcTemplate.query(DEAL_SELECT + "where d.status in ('" + FxDealRules.CAPTURED + "', '" + FxDealRules.VERIFIED + "')"
                + OfficeScope.within("d.office_id") + " order by d.value_date, d.id", (rs, n) -> deal(rs), officePattern);
    }

    public void verifyDeal(final Long id, final Long by, final LocalDateTime at) {
        this.jdbcTemplate.update("update m_fx_deal set status = ?, verified_by = ?, verified_at = ? where id = ?", FxDealRules.VERIFIED, by,
                at, id);
    }

    public void settleDeal(final Long id, final Long by, final LocalDateTime at) {
        this.jdbcTemplate.update("update m_fx_deal set status = ?, settled_by = ?, settled_at = ? where id = ?", FxDealRules.SETTLED, by,
                at, id);
    }

    public void cancelDeal(final Long id, final String reason, final Long by, final LocalDateTime at) {
        this.jdbcTemplate.update("update m_fx_deal set status = ?, cancel_reason = ?, cancelled_by = ?, cancelled_at = ? where id = ?",
                FxDealRules.CANCELLED, reason, by, at, id);
    }

    public boolean officeExists(final Long officeId) {
        return !this.jdbcTemplate.queryForList("select id from m_office where id = ?", Long.class, officeId).isEmpty();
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
