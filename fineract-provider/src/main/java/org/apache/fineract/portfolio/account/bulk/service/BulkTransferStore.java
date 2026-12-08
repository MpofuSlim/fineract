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
package org.apache.fineract.portfolio.account.bulk.service;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.data.EnumOptionData;
import org.apache.fineract.infrastructure.core.domain.JdbcSupport;
import org.apache.fineract.portfolio.account.PortfolioAccountType;
import org.apache.fineract.portfolio.account.bulk.data.BulkTransferData;
import org.apache.fineract.portfolio.account.bulk.data.BulkTransferItemData;
import org.springframework.jdbc.core.ArgumentPreparedStatementSetter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Component;

/**
 * Every statement that reads or writes m_bulk_transfer and m_bulk_transfer_item, and what a bulk transfer needs to know
 * of the accounts it moves money between. Plain SQL with bound parameters, so it runs unchanged on PostgreSQL and
 * MySQL. The money itself moves through the account transfer service, never here.
 */
@Component
@RequiredArgsConstructor
public class BulkTransferStore {

    private static final String BATCH_COLUMNS = "b.id as id, b.reference as reference, b.description as description, "
            + "b.from_savings_account_id as fromAccountId, sa.account_no as fromAccountNo, b.office_id as officeId, o.name as officeName, "
            + "b.currency_code as currencyCode, b.total_amount as totalAmount, b.transfer_count as transferCount, "
            + "b.transfer_date as transferDate, b.created_by as createdBy, u.username as createdByUsername, "
            + "b.created_on_utc as createdOnUtc";

    private static final String BATCH_FROM = " from m_bulk_transfer b join m_office o on o.id = b.office_id "
            + "join m_savings_account sa on sa.id = b.from_savings_account_id left join m_appuser u on u.id = b.created_by ";

    private final JdbcTemplate jdbcTemplate;

    /** The paying account: its currency, its office, and whether a client holds it. */
    public record SourceFacts(Long accountId, String accountNo, String currencyCode, Long clientId, Long officeId, String officeHierarchy) {

        /** Whether a user of the office with that hierarchy acts for the account's office: theirs, or one under it. */
        public boolean within(final String userHierarchy) {
            return this.officeHierarchy != null && userHierarchy != null && this.officeHierarchy.startsWith(userHierarchy);
        }
    }

    /** An account a payment goes to. */
    public record TargetFacts(Long accountId, String accountNo, String currencyCode, Long clientId) {
    }

    // ---- accounts --------------------------------------------------------------------------------------------------

    /**
     * Takes the paying account's row lock, so two bulk transfers from one account, each with its check of the
     * reference, run one after the other.
     *
     * @return false when there is no savings account by that id
     */
    public boolean lockSavingsAccount(final Long accountId) {
        return !this.jdbcTemplate.queryForList("select sa.id from m_savings_account sa where sa.id = ? for update", Long.class, accountId)
                .isEmpty();
    }

    public Optional<SourceFacts> findSource(final Long accountId) {
        return this.jdbcTemplate
                .query("select sa.id, sa.account_no, sa.currency_code, sa.client_id, o.id as office_id, o.hierarchy "
                        + "from m_savings_account sa left join m_client c on c.id = sa.client_id left join m_group g on g.id = sa.group_id "
                        + "join m_office o on o.id = coalesce(c.office_id, g.office_id) where sa.id = ?",
                        (rs, rowNum) -> new SourceFacts(rs.getLong("id"), rs.getString("account_no"), rs.getString("currency_code"),
                                JdbcSupport.getLong(rs, "client_id"), rs.getLong("office_id"), rs.getString("hierarchy")),
                        accountId)
                .stream().findFirst();
    }

    /**
     * @return the account a payment goes to, or empty when there is none of that type by that id
     */
    public Optional<TargetFacts> findTarget(final PortfolioAccountType type, final Long accountId) {
        final String table = type == PortfolioAccountType.LOAN ? "m_loan" : "m_savings_account";
        return this.jdbcTemplate.query("select a.id, a.account_no, a.currency_code, a.client_id from " + table + " a where a.id = ?",
                (rs, rowNum) -> new TargetFacts(rs.getLong("id"), rs.getString("account_no"), rs.getString("currency_code"),
                        JdbcSupport.getLong(rs, "client_id")),
                accountId).stream().findFirst();
    }

    // ---- batches ---------------------------------------------------------------------------------------------------

    /**
     * @return the bulk transfer an account already made with this reference, or empty when it made none
     */
    public Optional<Long> findByReference(final Long accountId, final String reference) {
        return this.jdbcTemplate.queryForList("select b.id from m_bulk_transfer b where b.from_savings_account_id = ? and b.reference = ?",
                Long.class, accountId, reference).stream().findFirst();
    }

    /**
     * Records a bulk transfer. The unique key on the paying account and the reference is the backstop for the check the
     * service makes under the account's lock.
     *
     * @return its id
     */
    public Long insertBatch(final String reference, final String description, final Long fromAccountId, final Long officeId,
            final String currencyCode, final BigDecimal totalAmount, final int transferCount, final LocalDate transferDate,
            final Long userId, final OffsetDateTime at) {
        final Object[] arguments = { reference, description, fromAccountId, officeId, currencyCode, totalAmount, transferCount,
                transferDate, userId, at };
        final KeyHolder keyHolder = new GeneratedKeyHolder();
        this.jdbcTemplate.update(connection -> {
            final PreparedStatement statement = connection.prepareStatement(
                    "insert into m_bulk_transfer (reference, description, from_savings_account_id, office_id, currency_code, "
                            + "total_amount, transfer_count, transfer_date, created_by, created_on_utc) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    new String[] { "id" });
            new ArgumentPreparedStatementSetter(arguments).setValues(statement);
            return statement;
        }, keyHolder);
        final Number id = keyHolder.getKey();
        if (id == null) {
            throw new IllegalStateException("The database returned no id for the bulk transfer just written");
        }
        return id.longValue();
    }

    /** Records which account transfer carried one payment of a bulk transfer. */
    public void insertItem(final Long bulkTransferId, final int legNo, final PortfolioAccountType toAccountType, final Long toAccountId,
            final BigDecimal amount, final String description, final Long accountTransferId) {
        this.jdbcTemplate.update(
                "insert into m_bulk_transfer_item (bulk_transfer_id, leg_no, to_account_type, to_account_id, amount, "
                        + "description, account_transfer_details_id) values (?, ?, ?, ?, ?, ?, ?)",
                bulkTransferId, legNo, toAccountType.getValue(), toAccountId, amount, description, accountTransferId);
    }

    // ---- reading ---------------------------------------------------------------------------------------------------

    /**
     * @return the bulk transfer without its payments, or empty when it does not exist or was paid from an office the
     *         hierarchy does not cover
     */
    public Optional<BulkTransferData> findBatch(final Long bulkTransferId, final String userHierarchy) {
        return this.jdbcTemplate.query("select " + BATCH_COLUMNS + BATCH_FROM + "where b.id = ? and o.hierarchy like ?", new BatchMapper(),
                bulkTransferId, userHierarchy + "%").stream().findFirst();
    }

    /** Each payment of a bulk transfer in its order, with the account it paid and whether its transfer was undone. */
    public List<BulkTransferItemData> items(final Long bulkTransferId) {
        return this.jdbcTemplate.query("select i.leg_no, i.to_account_type, i.to_account_id, i.amount, i.description, "
                + "i.account_transfer_details_id, sa.account_no as savings_account_no, l.account_no as loan_account_no, t.is_reversed "
                + "from m_bulk_transfer_item i " + "left join m_savings_account sa on i.to_account_type = 2 and sa.id = i.to_account_id "
                + "left join m_loan l on i.to_account_type = 1 and l.id = i.to_account_id "
                + "left join m_account_transfer_transaction t on t.account_transfer_details_id = i.account_transfer_details_id "
                + "where i.bulk_transfer_id = ? order by i.leg_no", (rs, rowNum) -> {
                    final PortfolioAccountType type = PortfolioAccountType.fromInt(rs.getInt("to_account_type"));
                    return BulkTransferItemData.builder() //
                            .legNo(rs.getInt("leg_no")) //
                            .toAccountType(accountType(type)) //
                            .toAccountId(rs.getLong("to_account_id")) //
                            .toAccountNo(rs.getString(type == PortfolioAccountType.LOAN ? "loan_account_no" : "savings_account_no")) //
                            .amount(rs.getBigDecimal("amount")) //
                            .description(rs.getString("description")) //
                            .accountTransferId(rs.getLong("account_transfer_details_id")) //
                            .reversed(rs.getBoolean("is_reversed")) //
                            .build();
                }, bulkTransferId);
    }

    /** The list's select, up to and including its office filter; the caller adds further filters, order and paging. */
    String batchListSql(final String calcFoundRows) {
        return "select " + calcFoundRows + " " + BATCH_COLUMNS + BATCH_FROM + "where o.hierarchy like ?";
    }

    RowMapper<BulkTransferData> batchMapper() {
        return new BatchMapper();
    }

    static EnumOptionData accountType(final PortfolioAccountType type) {
        return new EnumOptionData(type.getValue().longValue(), type.getCode(), type == PortfolioAccountType.LOAN ? "Loan" : "Savings");
    }

    private static final class BatchMapper implements RowMapper<BulkTransferData> {

        @Override
        public BulkTransferData mapRow(final ResultSet rs, final int rowNum) throws SQLException {
            return BulkTransferData.builder() //
                    .id(rs.getLong("id")) //
                    .reference(rs.getString("reference")) //
                    .description(rs.getString("description")) //
                    .fromAccountId(rs.getLong("fromAccountId")) //
                    .fromAccountNo(rs.getString("fromAccountNo")) //
                    .officeId(rs.getLong("officeId")) //
                    .officeName(rs.getString("officeName")) //
                    .currencyCode(rs.getString("currencyCode")) //
                    .totalAmount(rs.getBigDecimal("totalAmount")) //
                    .transferCount(rs.getInt("transferCount")) //
                    .transferDate(JdbcSupport.getLocalDate(rs, "transferDate")) //
                    .createdByUserId(JdbcSupport.getLong(rs, "createdBy")) //
                    .createdByUsername(rs.getString("createdByUsername")) //
                    .createdAt(JdbcSupport.getOffsetDateTime(rs, "createdOnUtc")) //
                    .build();
        }
    }
}
