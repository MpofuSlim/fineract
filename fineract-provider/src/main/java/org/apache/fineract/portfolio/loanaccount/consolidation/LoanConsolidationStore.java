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
package org.apache.fineract.portfolio.loanaccount.consolidation;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.domain.JdbcSupport;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Component;

/** Merging two or more of a client's loans into one (row 218). */
@Component
@RequiredArgsConstructor
public class LoanConsolidationStore {

    public static final String PENDING = "PENDING";
    public static final String APPROVED = "APPROVED";
    public static final String REJECTED = "REJECTED";
    public static final String EXECUTED = "EXECUTED";

    private final JdbcTemplate jdbcTemplate;

    /** What the merge needs to know about a loan: its client, office, status, currency and principal. */
    public record LoanFacts(Long id, String accountNo, Long clientId, Long groupId, Long officeId, int status, String currencyCode,
            BigDecimal principal, boolean topup) {
    }

    public Optional<LoanFacts> loan(final Long id) {
        return this.jdbcTemplate.query(
                "select l.id, l.account_no, l.client_id, l.group_id, coalesce(c.office_id, g.office_id) as office_id, "
                        + "l.loan_status_id, l.currency_code, coalesce(l.approved_principal, l.principal_amount_proposed) as principal, "
                        + "coalesce(l.is_topup, false) as is_topup from m_loan l left join m_client c on c.id = l.client_id "
                        + "left join m_group g on g.id = l.group_id where l.id = ?",
                (rs, n) -> new LoanFacts(rs.getLong("id"), rs.getString("account_no"), JdbcSupport.getLong(rs, "client_id"),
                        JdbcSupport.getLong(rs, "group_id"), JdbcSupport.getLong(rs, "office_id"), rs.getInt("loan_status_id"),
                        rs.getString("currency_code"), rs.getBigDecimal("principal"), rs.getBoolean("is_topup")),
                id).stream().findFirst();
    }

    /**
     * Whether paying loans off from this loan would post through the Asset Transfer financial activity that is not
     * mapped to a ledger account: a loan-to-loan transfer under accounting needs it (Fineract's top-up does too).
     */
    public boolean assetTransferAccountMissing(final Long newLoanId) {
        final Integer missing = this.jdbcTemplate
                .queryForObject("select count(*) from m_loan l join m_product_loan p on p.id = l.product_id "
                        + "where l.id = ? and p.accounting_type <> 1 and not exists (select 1 from acc_gl_financial_activity_account f where "
                        + "f.financial_activity_type = 100)", Integer.class, newLoanId);
        return missing != null && missing > 0;
    }

    // ---- consolidations

    public record ItemData(Long loanId, String accountNo, BigDecimal outstandingAtRequest, BigDecimal amountClosed,
            Long accountTransferId) {
    }

    public record ConsolidationData(Long id, Long clientId, String clientName, Long officeId, Long newLoanId, String newLoanAccountNo,
            String currencyCode, BigDecimal totalAtRequest, String status, String note, Long requestedById, String requestedBy,
            LocalDateTime requestedAt, String committeeReference, String decidedBy, LocalDateTime decidedAt, String decisionNote,
            BigDecimal totalClosed, LocalDateTime executedAt, List<ItemData> items) {
    }

    public Long insert(final Long clientId, final Long officeId, final Long newLoanId, final String currency, final BigDecimal total,
            final String note, final Long by, final LocalDateTime at) {
        final KeyHolder keys = new GeneratedKeyHolder();
        this.jdbcTemplate.update(connection -> {
            final PreparedStatement ps = connection.prepareStatement("insert into m_loan_consolidation (client_id, office_id, new_loan_id, "
                    + "currency_code, total_at_request, status, note, requested_by, requested_at) values (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    new String[] { "id" });
            ps.setObject(1, clientId);
            ps.setObject(2, officeId);
            ps.setObject(3, newLoanId);
            ps.setString(4, currency);
            ps.setBigDecimal(5, total);
            ps.setString(6, PENDING);
            ps.setString(7, note);
            ps.setObject(8, by);
            ps.setObject(9, at);
            return ps;
        }, keys);
        return keys.getKey().longValue();
    }

    public void insertItem(final Long consolidationId, final Long loanId, final BigDecimal outstanding) {
        this.jdbcTemplate.update(
                "insert into m_loan_consolidation_item (consolidation_id, loan_id, outstanding_at_request) values (?, ?, ?)",
                consolidationId, loanId, outstanding);
    }

    public void decide(final Long id, final String status, final String committeeReference, final Long by, final LocalDateTime at,
            final String note) {
        this.jdbcTemplate.update("update m_loan_consolidation set status = ?, committee_reference = ?, decided_by = ?, decided_at = ?, "
                + "decision_note = ? where id = ?", status, committeeReference, by, at, note, id);
    }

    public void executed(final Long id, final BigDecimal total, final LocalDateTime at) {
        this.jdbcTemplate.update("update m_loan_consolidation set status = ?, total_closed = ?, executed_at = ? where id = ?", EXECUTED,
                total, at, id);
    }

    public void itemClosed(final Long consolidationId, final Long loanId, final BigDecimal amount, final Long transferId) {
        this.jdbcTemplate
                .update("update m_loan_consolidation_item set amount_closed = ?, account_transfer_id = ? where consolidation_id = ? "
                        + "and loan_id = ?", amount, transferId, consolidationId, loanId);
    }

    /**
     * Back to approved when the new loan's disbursement is undone: the transfers that closed the old loans are reversed
     * with it.
     */
    public void undone(final Long id) {
        this.jdbcTemplate.update("update m_loan_consolidation set status = ?, total_closed = null, executed_at = null where id = ?",
                APPROVED, id);
        this.jdbcTemplate.update(
                "update m_loan_consolidation_item set amount_closed = null, account_transfer_id = null where " + "consolidation_id = ?",
                id);
    }

    /** The open (pending or approved) merge a loan is in, as the new loan or as one being closed. */
    public Optional<Long> openFor(final Long loanId) {
        return this.jdbcTemplate.queryForList("select c.id from m_loan_consolidation c where c.status in (?, ?) and (c.new_loan_id = ? or "
                + "exists (select 1 from m_loan_consolidation_item i where i.consolidation_id = c.id and i.loan_id = ?)) order by c.id",
                Long.class, PENDING, APPROVED, loanId, loanId).stream().findFirst();
    }

    /** The merge, pending, approved or executed, the new loan's disbursement belongs to, its row locked. */
    public Optional<ConsolidationData> lockForNewLoan(final Long newLoanId, final String... statuses) {
        final List<Object> args = new ArrayList<>(List.of(newLoanId));
        args.addAll(List.of((Object[]) statuses));
        final List<Long> ids = this.jdbcTemplate.queryForList(
                "select id from m_loan_consolidation where new_loan_id = ? and status in ("
                        + String.join(", ", java.util.Collections.nCopies(statuses.length, "?")) + ") order by id desc limit 1 for update",
                Long.class, args.toArray());
        return ids.isEmpty() ? Optional.empty() : one(ids.get(0));
    }

    public Optional<ConsolidationData> lock(final Long id) {
        final List<Long> ids = this.jdbcTemplate.queryForList("select id from m_loan_consolidation where id = ? for update", Long.class,
                id);
        return ids.isEmpty() ? Optional.empty() : one(id);
    }

    private static final String SELECT = "select c.*, cl.display_name as client_name, nl.account_no as new_loan_account_no, "
            + "ru.username as requested_by_name, du.username as decided_by_name from m_loan_consolidation c "
            + "join m_client cl on cl.id = c.client_id join m_loan nl on nl.id = c.new_loan_id join m_office o on o.id = c.office_id "
            + "left join m_appuser ru on ru.id = c.requested_by left join m_appuser du on du.id = c.decided_by ";

    private ConsolidationData map(final ResultSet rs) throws SQLException {
        final long id = rs.getLong("id");
        return new ConsolidationData(id, rs.getLong("client_id"), rs.getString("client_name"), rs.getLong("office_id"),
                rs.getLong("new_loan_id"), rs.getString("new_loan_account_no"), rs.getString("currency_code"),
                rs.getBigDecimal("total_at_request"), rs.getString("status"), rs.getString("note"), JdbcSupport.getLong(rs, "requested_by"),
                rs.getString("requested_by_name"), rs.getObject("requested_at", LocalDateTime.class), rs.getString("committee_reference"),
                rs.getString("decided_by_name"), rs.getObject("decided_at", LocalDateTime.class), rs.getString("decision_note"),
                rs.getBigDecimal("total_closed"), rs.getObject("executed_at", LocalDateTime.class), items(id));
    }

    private List<ItemData> items(final long id) {
        return this.jdbcTemplate.query(
                "select i.*, l.account_no from m_loan_consolidation_item i join m_loan l on l.id = i.loan_id "
                        + "where i.consolidation_id = ? order by i.id",
                (rs, n) -> new ItemData(rs.getLong("loan_id"), rs.getString("account_no"), rs.getBigDecimal("outstanding_at_request"),
                        rs.getBigDecimal("amount_closed"), JdbcSupport.getLong(rs, "account_transfer_id")),
                id);
    }

    public Optional<ConsolidationData> one(final Long id) {
        return this.jdbcTemplate.query(SELECT + "where c.id = ?", (rs, n) -> map(rs), id).stream().findFirst();
    }

    public Optional<ConsolidationData> one(final Long id, final String officePattern) {
        return this.jdbcTemplate.query(SELECT + "where c.id = ? and o.hierarchy like ?", (rs, n) -> map(rs), id, officePattern).stream()
                .findFirst();
    }

    public List<ConsolidationData> list(final String status, final Long clientId, final String officePattern) {
        final StringBuilder where = new StringBuilder("where o.hierarchy like ?");
        final List<Object> args = new ArrayList<>();
        args.add(officePattern);
        if (status != null) {
            where.append(" and c.status = ?");
            args.add(status);
        }
        if (clientId != null) {
            where.append(" and c.client_id = ?");
            args.add(clientId);
        }
        return this.jdbcTemplate.query(SELECT + where + " order by c.id desc limit 500", (rs, n) -> map(rs), args.toArray());
    }
}
