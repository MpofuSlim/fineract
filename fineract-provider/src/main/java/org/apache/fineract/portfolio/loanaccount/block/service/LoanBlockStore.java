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
package org.apache.fineract.portfolio.loanaccount.block.service;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.domain.JdbcSupport;
import org.apache.fineract.portfolio.loanaccount.block.LoanBlockSide;
import org.apache.fineract.portfolio.loanaccount.block.data.LoanBlockData;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Component;

/**
 * Every statement that reads or writes m_loan_block. Plain SQL with bound parameters and no dialect-specific syntax, so
 * it runs unchanged on PostgreSQL and MySQL; dates the rule needs are computed in Java and bound.
 *
 * A standing block is a row whose active_key is 1; releasing it sets active_key to NULL. The unique key on (loan_id,
 * block_side, active_key) is what guarantees one standing block per side, whatever two requests do at once.
 */
@Component
@RequiredArgsConstructor
public class LoanBlockStore {

    /** Active loans only: the arrears rule never blocks a loan that is not disbursed and running. */
    static final int LOAN_STATUS_ACTIVE = 300;

    private static final String BLOCK_COLUMNS = "b.id as id, b.loan_id as loanId, b.block_side as blockSide, b.active_key as activeKey, "
            + "b.is_automatic as isAutomatic, b.reason_for_block as reasonForBlock, b.blocked_on_date as blockedOnDate, "
            + "b.blocked_on_utc as blockedOnUtc, b.blocked_by as blockedBy, bu.username as blockedByUsername, "
            + "b.reason_for_unblock as reasonForUnblock, b.released_on_date as releasedOnDate, b.released_on_utc as releasedOnUtc, "
            + "b.released_by as releasedBy, ru.username as releasedByUsername";

    private static final String BLOCK_USER_JOINS = " left join m_appuser bu on bu.id = b.blocked_by "
            + "left join m_appuser ru on ru.id = b.released_by ";

    /**
     * A loan with the office it belongs to through its client or its group. The hierarchy filter is what keeps a branch
     * user to their own branch's loans.
     */
    private static final String LOAN_IN_OFFICE = " from m_loan l left join m_client c on c.id = l.client_id "
            + "left join m_group g on g.id = l.group_id join m_office o on o.id = coalesce(c.office_id, g.office_id) ";

    private final JdbcTemplate jdbcTemplate;

    /** What a block command needs to know about its loan. */
    public record LoanFacts(Long loanId, String accountNo, int statusId, Long clientId, Long groupId, Long officeId) {

        /**
         * Closed (600, 601, 602), rejected (500) and withdrawn (400) loans move no money, so there is nothing to block.
         */
        public boolean isClosedRejectedOrWithdrawn() {
            return this.statusId == 400 || this.statusId == 500 || (this.statusId >= 600 && this.statusId < 700);
        }
    }

    /** A standing block, as much of it as a command needs. */
    public record StandingBlock(Long id, LoanBlockSide side, boolean automatic) {
    }

    /**
     * @return the loan, or empty when it does not exist or sits outside the office hierarchy given
     */
    public Optional<LoanFacts> findLoan(final Long loanId, final String officeHierarchy) {
        final String sql = "select l.id as loanId, l.account_no as accountNo, l.loan_status_id as statusId, l.client_id as clientId, "
                + "l.group_id as groupId, o.id as officeId" + LOAN_IN_OFFICE + "where l.id = ? and o.hierarchy like ?";
        final List<LoanFacts> found = this.jdbcTemplate.query(sql,
                (rs, rowNum) -> new LoanFacts(rs.getLong("loanId"), rs.getString("accountNo"), rs.getInt("statusId"),
                        JdbcSupport.getLong(rs, "clientId"), JdbcSupport.getLong(rs, "groupId"), JdbcSupport.getLong(rs, "officeId")),
                loanId, officeHierarchy + "%");
        return found.stream().findFirst();
    }

    /** The one question the money paths ask. Served by the unique key. */
    public boolean isBlocked(final Long loanId, final LoanBlockSide side) {
        final Integer count = this.jdbcTemplate.queryForObject(
                "select count(*) from m_loan_block where loan_id = ? and block_side = ? and active_key = 1", Integer.class, loanId,
                side.getValue());
        return count != null && count > 0;
    }

    public List<StandingBlock> standingBlocks(final Long loanId) {
        return this.jdbcTemplate.query(
                "select id, block_side, is_automatic from m_loan_block where loan_id = ? and active_key = 1 order by block_side",
                (rs, rowNum) -> new StandingBlock(rs.getLong("id"), LoanBlockSide.fromInt(rs.getInt("block_side")),
                        rs.getBoolean("is_automatic")),
                loanId);
    }

    public void insert(final Long loanId, final LoanBlockSide side, final boolean automatic, final String reason, final LocalDate onDate,
            final OffsetDateTime at, final Long userId) {
        this.jdbcTemplate.update(
                "insert into m_loan_block (loan_id, block_side, active_key, is_automatic, reason_for_block, blocked_on_date, "
                        + "blocked_on_utc, blocked_by) values (?, ?, 1, ?, ?, ?, ?, ?)",
                loanId, side.getValue(), automatic, reason, onDate, at, userId);
    }

    /**
     * Releases one standing block. Guarded on active_key, so releasing a block another request has just released
     * changes nothing.
     *
     * @return 1 when this call released it, 0 when it was no longer standing
     */
    public int release(final Long blockId, final String reason, final LocalDate onDate, final OffsetDateTime at, final Long userId) {
        return this.jdbcTemplate.update("update m_loan_block set active_key = null, reason_for_unblock = ?, released_on_date = ?, "
                + "released_on_utc = ?, released_by = ? where id = ? and active_key = 1", reason, onDate, at, userId, blockId);
    }

    /**
     * The arrears rule, placing: a debit block on every active loan overdue since the cutoff date or earlier that has
     * no standing debit block of any kind. One statement for the whole book.
     *
     * @return the number of loans blocked
     */
    public int blockDebitsOnLoansOverdueSince(final LocalDate overdueOnOrBefore, final String reason, final LocalDate onDate,
            final OffsetDateTime at) {
        return this.jdbcTemplate.update(
                "insert into m_loan_block (loan_id, block_side, active_key, is_automatic, reason_for_block, blocked_on_date, "
                        + "blocked_on_utc) select l.id, ?, 1, ?, ?, ?, ? from m_loan l "
                        + "join m_loan_arrears_aging a on a.loan_id = l.id where l.loan_status_id = ? "
                        + "and a.overdue_since_date_derived is not null and a.overdue_since_date_derived <= ? "
                        + "and not exists (select 1 from m_loan_block b where b.loan_id = l.id and b.block_side = ? and b.active_key = 1)",
                LoanBlockSide.DEBIT.getValue(), true, reason, onDate, at, LOAN_STATUS_ACTIVE, overdueOnOrBefore,
                LoanBlockSide.DEBIT.getValue());
    }

    /**
     * The arrears rule, lifting: releases every block the rule placed on a loan it no longer covers - the loan is no
     * longer active, or is no longer overdue since the cutoff date or earlier. Blocks a person placed are not touched.
     *
     * @return the number of blocks lifted
     */
    public int releaseAutomaticBlocksNoLongerDue(final LocalDate overdueOnOrBefore, final String reason, final LocalDate onDate,
            final OffsetDateTime at) {
        return this.jdbcTemplate.update(
                "update m_loan_block set active_key = null, reason_for_unblock = ?, released_on_date = ?, released_on_utc = ?, "
                        + "released_by = null where active_key = 1 and is_automatic = ? and not exists (select 1 from m_loan l "
                        + "join m_loan_arrears_aging a on a.loan_id = l.id where l.id = m_loan_block.loan_id and l.loan_status_id = ? "
                        + "and a.overdue_since_date_derived is not null and a.overdue_since_date_derived <= ?)",
                reason, onDate, at, true, LOAN_STATUS_ACTIVE, overdueOnOrBefore);
    }

    /**
     * Releases every block the rule placed, for when the rule is switched off.
     *
     * @return the number of blocks lifted
     */
    public int releaseAllAutomaticBlocks(final String reason, final LocalDate onDate, final OffsetDateTime at) {
        return this.jdbcTemplate.update("update m_loan_block set active_key = null, reason_for_unblock = ?, released_on_date = ?, "
                + "released_on_utc = ?, released_by = null where active_key = 1 and is_automatic = ?", reason, onDate, at, true);
    }

    /** Every block a loan has had, standing ones first, then newest first. */
    public List<LoanBlockData> history(final Long loanId) {
        final String sql = "select " + BLOCK_COLUMNS + " from m_loan_block b" + BLOCK_USER_JOINS
                + "where b.loan_id = ? order by case when b.active_key = 1 then 0 else 1 end, b.id desc";
        return this.jdbcTemplate.query(sql, new BlockMapper(false), loanId);
    }

    /**
     * The select and from clauses of the bank-wide list of standing blocks; the caller adds filters, order and paging.
     *
     * @param calcFoundRows
     *            the dialect's found-rows hint (MySQL's SQL_CALC_FOUND_ROWS, empty elsewhere), which the paging helper
     *            needs in the select to count the whole result
     */
    String standingBlocksListSql(final String calcFoundRows) {
        return "select " + calcFoundRows + " " + BLOCK_COLUMNS
                + ", l.account_no as loanAccountNo, c.id as clientId, c.display_name as clientName, "
                + "o.id as officeId, o.name as officeName from m_loan_block b join m_loan l on l.id = b.loan_id "
                + "left join m_client c on c.id = l.client_id left join m_group g on g.id = l.group_id "
                + "join m_office o on o.id = coalesce(c.office_id, g.office_id)" + BLOCK_USER_JOINS
                + "where b.active_key = 1 and o.hierarchy like ?";
    }

    RowMapper<LoanBlockData> listMapper() {
        return new BlockMapper(true);
    }

    private static final class BlockMapper implements RowMapper<LoanBlockData> {

        private final boolean withLoan;

        private BlockMapper(final boolean withLoan) {
            this.withLoan = withLoan;
        }

        @Override
        public LoanBlockData mapRow(final ResultSet rs, final int rowNum) throws SQLException {
            final LoanBlockData.LoanBlockDataBuilder block = LoanBlockData.builder() //
                    .id(rs.getLong("id")) //
                    .loanId(rs.getLong("loanId")) //
                    .side(LoanBlockSide.fromInt(rs.getInt("blockSide")).toData()) //
                    .active(JdbcSupport.getInteger(rs, "activeKey") != null) //
                    .automatic(rs.getBoolean("isAutomatic")) //
                    .reasonForBlock(rs.getString("reasonForBlock")) //
                    .blockedOnDate(JdbcSupport.getLocalDate(rs, "blockedOnDate")) //
                    .blockedAt(JdbcSupport.getOffsetDateTime(rs, "blockedOnUtc")) //
                    .blockedByUserId(JdbcSupport.getLong(rs, "blockedBy")) //
                    .blockedByUsername(rs.getString("blockedByUsername")) //
                    .reasonForUnblock(rs.getString("reasonForUnblock")) //
                    .releasedOnDate(JdbcSupport.getLocalDate(rs, "releasedOnDate")) //
                    .releasedAt(JdbcSupport.getOffsetDateTime(rs, "releasedOnUtc")) //
                    .releasedByUserId(JdbcSupport.getLong(rs, "releasedBy")) //
                    .releasedByUsername(rs.getString("releasedByUsername"));
            if (this.withLoan) {
                block.loanAccountNo(rs.getString("loanAccountNo")) //
                        .clientId(JdbcSupport.getLong(rs, "clientId")) //
                        .clientName(rs.getString("clientName")) //
                        .officeId(JdbcSupport.getLong(rs, "officeId")) //
                        .officeName(rs.getString("officeName"));
            }
            return block.build();
        }
    }
}
