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
package org.apache.fineract.portfolio.loanaccount.cardrepayment;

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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Component;

/** Card payments posted as loan repayments (row 224), one per processor reference. */
@Component
@RequiredArgsConstructor
public class CardLoanRepaymentStore {

    public static final String POSTED = "POSTED";
    public static final String REVERSED = "REVERSED";

    private final JdbcTemplate jdbcTemplate;

    static LocalDateTime now() {
        return LocalDateTime.now(ZoneOffset.UTC);
    }

    public record LoanFacts(Long id, String accountNo, Long clientId, Long officeId, int status, String currencyCode) {
    }

    public Optional<LoanFacts> loan(final Long id) {
        return this.jdbcTemplate.query("select l.id, l.account_no, l.client_id, coalesce(c.office_id, g.office_id) as office_id, "
                + "l.loan_status_id, l.currency_code from m_loan l left join m_client c on c.id = l.client_id left join m_group g on "
                + "g.id = l.group_id where l.id = ?",
                (rs, n) -> new LoanFacts(rs.getLong("id"), rs.getString("account_no"), JdbcSupport.getLong(rs, "client_id"),
                        JdbcSupport.getLong(rs, "office_id"), rs.getInt("loan_status_id"), rs.getString("currency_code")),
                id).stream().findFirst();
    }

    /** Serialises card payments on one loan, so the same processor reference cannot be posted twice at once. */
    public void lockLoan(final Long loanId) {
        this.jdbcTemplate.queryForList("select id from m_loan where id = ? for update", Long.class, loanId);
    }

    public record Repayment(Long id, String processorReference, Long loanId, String loanAccountNo, Long clientId, String clientName,
            Long officeId, String currencyCode, BigDecimal amount, LocalDate transactionDate, String cardRef, Long paymentTypeId,
            Long loanTransactionId, String status, String note, String createdBy, LocalDateTime createdAt, String reversedBy,
            LocalDateTime reversedAt, String reverseReason) {
    }

    public Long insert(final String reference, final LoanFacts loan, final BigDecimal amount, final LocalDate date, final String cardRef,
            final Long paymentTypeId, final Long loanTransactionId, final String note, final Long by) {
        final KeyHolder keys = new GeneratedKeyHolder();
        this.jdbcTemplate.update(connection -> {
            final PreparedStatement ps = connection.prepareStatement("insert into m_card_loan_repayment (processor_reference, loan_id, "
                    + "currency_code, amount, transaction_date, card_ref, payment_type_id, loan_transaction_id, status, note, created_by, "
                    + "created_at) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", new String[] { "id" });
            ps.setString(1, reference);
            ps.setLong(2, loan.id());
            ps.setString(3, loan.currencyCode());
            ps.setBigDecimal(4, amount);
            ps.setObject(5, date);
            ps.setString(6, cardRef);
            ps.setLong(7, paymentTypeId);
            ps.setObject(8, loanTransactionId);
            ps.setString(9, POSTED);
            ps.setString(10, note);
            ps.setObject(11, by);
            ps.setObject(12, now());
            return ps;
        }, keys);
        return keys.getKey().longValue();
    }

    public void reversed(final Long id, final String reason, final Long by) {
        this.jdbcTemplate.update(
                "update m_card_loan_repayment set status = ?, reverse_reason = ?, reversed_by = ?, reversed_at = ? where id = ?", REVERSED,
                reason, by, now(), id);
    }

    public void lock(final Long id) {
        this.jdbcTemplate.queryForList("select id from m_card_loan_repayment where id = ? for update", Long.class, id);
    }

    private static final String SELECT = "select r.*, l.account_no, l.client_id, cl.display_name as client_name, "
            + "coalesce(cl.office_id, g.office_id) as office_id, cu.username as created_by_name, ru.username as reversed_by_name "
            + "from m_card_loan_repayment r join m_loan l on l.id = r.loan_id left join m_client cl on cl.id = l.client_id "
            + "left join m_group g on g.id = l.group_id join m_office o on o.id = coalesce(cl.office_id, g.office_id) "
            + "left join m_appuser cu on cu.id = r.created_by left join m_appuser ru on ru.id = r.reversed_by ";

    private static Repayment map(final ResultSet rs) throws SQLException {
        return new Repayment(rs.getLong("id"), rs.getString("processor_reference"), rs.getLong("loan_id"), rs.getString("account_no"),
                JdbcSupport.getLong(rs, "client_id"), rs.getString("client_name"), JdbcSupport.getLong(rs, "office_id"),
                rs.getString("currency_code"), rs.getBigDecimal("amount"), rs.getObject("transaction_date", LocalDate.class),
                rs.getString("card_ref"), JdbcSupport.getLong(rs, "payment_type_id"), JdbcSupport.getLong(rs, "loan_transaction_id"),
                rs.getString("status"), rs.getString("note"), rs.getString("created_by_name"),
                rs.getObject("created_at", LocalDateTime.class), rs.getString("reversed_by_name"),
                rs.getObject("reversed_at", LocalDateTime.class), rs.getString("reverse_reason"));
    }

    public Optional<Repayment> one(final Long id) {
        return this.jdbcTemplate.query(SELECT + "where r.id = ?", (rs, n) -> map(rs), id).stream().findFirst();
    }

    public Optional<Repayment> byReference(final String reference) {
        return this.jdbcTemplate.query(SELECT + "where r.processor_reference = ?", (rs, n) -> map(rs), reference).stream().findFirst();
    }

    public List<Repayment> list(final Long loanId, final String status, final String reference, final String officePattern) {
        final StringBuilder where = new StringBuilder("where o.hierarchy like ?");
        final List<Object> args = new ArrayList<>();
        args.add(officePattern);
        if (loanId != null) {
            where.append(" and r.loan_id = ?");
            args.add(loanId);
        }
        if (status != null) {
            where.append(" and r.status = ?");
            args.add(status);
        }
        if (reference != null) {
            where.append(" and r.processor_reference = ?");
            args.add(reference);
        }
        return this.jdbcTemplate.query(SELECT + where + " order by r.id desc limit 500", (rs, n) -> map(rs), args.toArray());
    }
}
