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
package org.apache.fineract.portfolio.client.deceased.service;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.domain.JdbcSupport;
import org.apache.fineract.infrastructure.core.service.database.DatabaseSpecificSQLGenerator;
import org.apache.fineract.portfolio.client.deceased.ClientDeceasedAccountType;
import org.apache.fineract.portfolio.client.deceased.data.ClientDeceasedAccountData;
import org.apache.fineract.portfolio.client.deceased.data.ClientDeceasedFlagData;
import org.apache.fineract.portfolio.savings.service.SavingsEnumerations;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Component;

/**
 * Every statement the deceased flag runs. Plain SQL with bound parameters; the one dialect-specific piece is the shared
 * row lock a new-business check takes on the client.
 *
 * A standing flag is a row whose active_key is 1; removing it sets active_key to NULL. The unique key on (client_id,
 * active_key) is what guarantees one standing flag per client.
 *
 * Two locks on the client's row make the flag exact on PostgreSQL, which the cells run. Placing or removing a flag
 * takes the row FOR UPDATE first. Opening an account for the client already holds a key-share lock on that row (the
 * foreign key takes it), and the steps that insert nothing (approve, activate, disburse) take the same lock through
 * {@link #lockClientForNewBusiness(Long)} before they ask whether the client is flagged. The two conflict, so a flag
 * and a new account never pass each other unseen: either the account is there when the flag looks, and is blocked, or
 * the flag is there when the account step looks, and the step is refused.
 */
@Component
@RequiredArgsConstructor
public class ClientDeceasedStore {

    /** Savings sub-status of a fully blocked account (SavingsAccountSubStatusEnum.BLOCK). */
    static final int SAVINGS_FULL_BLOCK = 400;

    /**
     * Savings accounts that can never move money again: withdrawn by applicant (400), rejected (500), closed (600) and
     * closed before maturity (700). Every other one is blocked by a flag, pending applications included, so that one
     * approved and activated later is blocked from its first moment.
     */
    private static final String SAVINGS_FINISHED = "(400, 500, 600, 700)";

    /** Loans that can never move money again: withdrawn (400), rejected (500) and the closed states (600 to 602). */
    private static final String LOANS_FINISHED = "(400, 500, 600, 601, 602)";

    private static final String FLAG_COLUMNS = "f.id as id, f.client_id as clientId, f.active_key as activeKey, "
            + "f.date_of_death as dateOfDeath, f.note as note, f.flagged_on_date as flaggedOnDate, f.flagged_on_utc as flaggedOnUtc, "
            + "f.flagged_by as flaggedBy, fu.username as flaggedByUsername, f.reason_for_unflag as reasonForUnflag, "
            + "f.unflagged_on_date as unflaggedOnDate, f.unflagged_on_utc as unflaggedOnUtc, f.unflagged_by as unflaggedBy, "
            + "uu.username as unflaggedByUsername";

    private static final String FLAG_USER_JOINS = " left join m_appuser fu on fu.id = f.flagged_by "
            + "left join m_appuser uu on uu.id = f.unflagged_by ";

    private final JdbcTemplate jdbcTemplate;
    private final DatabaseSpecificSQLGenerator sqlGenerator;

    /** What a flag command needs to know about its client. */
    public record ClientFacts(Long clientId, Long officeId, LocalDate dateOfBirth) {
    }

    /** The standing flag, as much of it as a command needs. */
    public record StandingFlag(Long id, LocalDate dateOfDeath, String note) {
    }

    /** A savings-type account a flag is about to block, with what it holds now. */
    public record SavingsToBlock(Long id, int subStatus, String reasonForBlock) {
    }

    /** One account a flag blocked, as recorded when it did. */
    public record FlaggedAccount(ClientDeceasedAccountType type, Long accountId, Integer priorSubStatus, String priorReasonForBlock,
            Long loanBlockId) {
    }

    /**
     * @return the client, or empty when it does not exist or sits outside the office hierarchy given
     */
    public Optional<ClientFacts> findClient(final Long clientId, final String officeHierarchy) {
        final List<ClientFacts> found = this.jdbcTemplate.query(
                "select c.id as clientId, c.office_id as officeId, c.date_of_birth as dateOfBirth from m_client c "
                        + "join m_office o on o.id = c.office_id where c.id = ? and o.hierarchy like ?",
                (rs, rowNum) -> new ClientFacts(rs.getLong("clientId"), JdbcSupport.getLong(rs, "officeId"),
                        JdbcSupport.getLocalDate(rs, "dateOfBirth")),
                clientId, officeHierarchy + "%");
        return found.stream().findFirst();
    }

    /** The lock a flag command holds from its first statement to its commit. */
    public void lockClientForFlagChange(final Long clientId) {
        this.jdbcTemplate.queryForList("select id from m_client where id = ? for update", Long.class, clientId);
    }

    /**
     * The lock a new-business step holds until it commits. Shared: any number of steps for one client run side by side,
     * and only a flag command waits for them (and they for it).
     */
    public void lockClientForNewBusiness(final Long clientId) {
        final String shared = this.sqlGenerator.getDialect().isPostgres() ? "for key share" : "lock in share mode";
        this.jdbcTemplate.queryForList("select id from m_client where id = ? " + shared, Long.class, clientId);
    }

    /** The one question the new-business checks ask. Served by the unique key. */
    public boolean isDeceased(final Long clientId) {
        final Integer count = this.jdbcTemplate.queryForObject(
                "select count(*) from m_client_deceased_flag where client_id = ? and active_key = 1", Integer.class, clientId);
        return count != null && count > 0;
    }

    public Optional<StandingFlag> standingFlag(final Long clientId) {
        final List<StandingFlag> found = this.jdbcTemplate.query(
                "select id, date_of_death, note from m_client_deceased_flag where client_id = ? and active_key = 1",
                (rs, rowNum) -> new StandingFlag(rs.getLong("id"), JdbcSupport.getLocalDate(rs, "date_of_death"), rs.getString("note")),
                clientId);
        return found.stream().findFirst();
    }

    /**
     * @return the id of the flag just placed
     */
    public Long insertFlag(final Long clientId, final LocalDate dateOfDeath, final String note, final LocalDate onDate,
            final OffsetDateTime at, final Long userId) {
        this.jdbcTemplate.update("insert into m_client_deceased_flag (client_id, active_key, date_of_death, note, flagged_on_date, "
                + "flagged_on_utc, flagged_by) values (?, 1, ?, ?, ?, ?, ?)", clientId, dateOfDeath, note, onDate, at, userId);
        // the unique key makes this the row just written
        return this.jdbcTemplate.queryForObject("select id from m_client_deceased_flag where client_id = ? and active_key = 1", Long.class,
                clientId);
    }

    public void updateFlag(final Long flagId, final LocalDate dateOfDeath, final String note) {
        this.jdbcTemplate.update("update m_client_deceased_flag set date_of_death = ?, note = ? where id = ? and active_key = 1",
                dateOfDeath, note, flagId);
    }

    /**
     * @return 1 when this call removed the flag, 0 when it was no longer standing
     */
    public int removeFlag(final Long flagId, final String reason, final LocalDate onDate, final OffsetDateTime at, final Long userId) {
        return this.jdbcTemplate.update(
                "update m_client_deceased_flag set active_key = null, reason_for_unflag = ?, "
                        + "unflagged_on_date = ?, unflagged_on_utc = ?, unflagged_by = ? where id = ? and active_key = 1",
                reason, onDate, at, userId, flagId);
    }

    /**
     * The client's savings, fixed deposit and recurring deposit accounts a flag has to block: every one that is not
     * finished and not already fully blocked. The rows are locked, so what is read here is what is blocked next.
     */
    public List<SavingsToBlock> lockSavingsToBlock(final Long clientId) {
        return this.jdbcTemplate.query(
                "select id, sub_status_enum, reason_for_block from m_savings_account where client_id = ? and status_enum not in "
                        + SAVINGS_FINISHED + " and sub_status_enum <> ? order by id for update",
                (rs, rowNum) -> new SavingsToBlock(rs.getLong("id"), rs.getInt("sub_status_enum"), rs.getString("reason_for_block")),
                clientId, SAVINGS_FULL_BLOCK);
    }

    /**
     * Fully blocks one savings-type account. The version goes up with it: a deposit or withdrawal that read the account
     * before the block and saves after it then fails on its version check, instead of going through on what it read.
     */
    public void blockSavings(final Long savingsId, final String reason) {
        this.jdbcTemplate.update(
                "update m_savings_account set sub_status_enum = ?, reason_for_block = ?, version = version + 1 where id = ?",
                SAVINGS_FULL_BLOCK, reason, savingsId);
    }

    /**
     * Puts back what a savings-type account held before the flag blocked it, if the flag's block is still what stands
     * on it. An account a person has unblocked since, or blocked again in their own words, is left as it is.
     *
     * @return 1 when the account was put back, 0 when it was left alone
     */
    public int restoreSavings(final Long savingsId, final int priorSubStatus, final String priorReasonForBlock,
            final String flagBlockReason) {
        return this.jdbcTemplate.update(
                "update m_savings_account set sub_status_enum = ?, reason_for_block = ?, version = version + 1 "
                        + "where id = ? and sub_status_enum = ? and reason_for_block = ?",
                priorSubStatus, priorReasonForBlock, savingsId, SAVINGS_FULL_BLOCK, flagBlockReason);
    }

    /** The client's loans that can still move money. */
    public List<Long> openLoanIds(final Long clientId) {
        return this.jdbcTemplate.queryForList(
                "select id from m_loan where client_id = ? and loan_status_id not in " + LOANS_FINISHED + " order by id", Long.class,
                clientId);
    }

    public void recordSavings(final Long flagId, final SavingsToBlock account) {
        this.jdbcTemplate.update(
                "insert into m_client_deceased_flag_account (flag_id, account_type, account_id, prior_sub_status, "
                        + "prior_reason_for_block) values (?, ?, ?, ?, ?)",
                flagId, ClientDeceasedAccountType.SAVINGS.getValue(), account.id(), account.subStatus(), account.reasonForBlock());
    }

    public void recordLoan(final Long flagId, final Long loanId, final Long loanBlockId) {
        this.jdbcTemplate.update(
                "insert into m_client_deceased_flag_account (flag_id, account_type, account_id, loan_block_id) values (?, ?, ?, ?)", flagId,
                ClientDeceasedAccountType.LOAN.getValue(), loanId, loanBlockId);
    }

    public List<FlaggedAccount> flaggedAccounts(final Long flagId) {
        return this.jdbcTemplate.query(
                "select account_type, account_id, prior_sub_status, prior_reason_for_block, loan_block_id "
                        + "from m_client_deceased_flag_account where flag_id = ? order by account_type, account_id",
                (rs, rowNum) -> new FlaggedAccount(ClientDeceasedAccountType.fromInt(rs.getInt("account_type")), rs.getLong("account_id"),
                        JdbcSupport.getInteger(rs, "prior_sub_status"), rs.getString("prior_reason_for_block"),
                        JdbcSupport.getLong(rs, "loan_block_id")),
                flagId);
    }

    /** Every flag a client has had, the standing one first, then newest first. */
    public List<ClientDeceasedFlagData> history(final Long clientId) {
        final String sql = "select " + FLAG_COLUMNS + " from m_client_deceased_flag f" + FLAG_USER_JOINS
                + "where f.client_id = ? order by case when f.active_key = 1 then 0 else 1 end, f.id desc";
        return this.jdbcTemplate.query(sql, new FlagMapper(false), clientId);
    }

    /**
     * The accounts one flag blocked, each with whether the flag's block is still on it.
     *
     * @param flagBlockReason
     *            the reason a flag writes on a savings block, which is how its block is told from a person's
     */
    public List<ClientDeceasedAccountData> accountsBlockedBy(final Long flagId, final String flagBlockReason) {
        final String sql = "select a.account_type as accountType, a.account_id as accountId, s.account_no as savingsAccountNo, "
                + "s.deposit_type_enum as depositType, s.sub_status_enum as subStatus, s.reason_for_block as savingsReason, "
                + "l.account_no as loanAccountNo, b.active_key as loanBlockActiveKey from m_client_deceased_flag_account a "
                + "left join m_savings_account s on a.account_type = 1 and s.id = a.account_id "
                + "left join m_loan l on a.account_type = 2 and l.id = a.account_id "
                + "left join m_loan_block b on b.id = a.loan_block_id where a.flag_id = ? order by a.account_type, a.account_id";
        return this.jdbcTemplate.query(sql, (rs, rowNum) -> {
            final ClientDeceasedAccountType type = ClientDeceasedAccountType.fromInt(rs.getInt("accountType"));
            if (type == ClientDeceasedAccountType.LOAN) {
                return new ClientDeceasedAccountData(type.toData(), rs.getLong("accountId"), rs.getString("loanAccountNo"), null,
                        JdbcSupport.getInteger(rs, "loanBlockActiveKey") != null);
            }
            final Integer subStatus = JdbcSupport.getInteger(rs, "subStatus");
            final boolean standing = subStatus != null && subStatus == SAVINGS_FULL_BLOCK
                    && flagBlockReason.equals(rs.getString("savingsReason"));
            final Integer depositType = JdbcSupport.getInteger(rs, "depositType");
            return new ClientDeceasedAccountData(type.toData(), rs.getLong("accountId"), rs.getString("savingsAccountNo"),
                    depositType == null ? null : SavingsEnumerations.depositType(depositType), standing);
        }, flagId);
    }

    /**
     * The select and from clauses of the bank-wide list of standing flags; the caller adds order and paging.
     *
     * @param calcFoundRows
     *            the dialect's found-rows hint (MySQL's SQL_CALC_FOUND_ROWS, empty elsewhere), which the paging helper
     *            needs in the select to count the whole result
     */
    String standingFlagsListSql(final String calcFoundRows) {
        return "select " + calcFoundRows + " " + FLAG_COLUMNS
                + ", c.account_no as clientAccountNo, c.display_name as clientName, o.id as officeId, o.name as officeName "
                + "from m_client_deceased_flag f join m_client c on c.id = f.client_id join m_office o on o.id = c.office_id"
                + FLAG_USER_JOINS + "where f.active_key = 1 and o.hierarchy like ?";
    }

    RowMapper<ClientDeceasedFlagData> listMapper() {
        return new FlagMapper(true);
    }

    private static final class FlagMapper implements RowMapper<ClientDeceasedFlagData> {

        private final boolean withClient;

        private FlagMapper(final boolean withClient) {
            this.withClient = withClient;
        }

        @Override
        public ClientDeceasedFlagData mapRow(final ResultSet rs, final int rowNum) throws SQLException {
            final ClientDeceasedFlagData.ClientDeceasedFlagDataBuilder flag = ClientDeceasedFlagData.builder() //
                    .id(rs.getLong("id")) //
                    .clientId(rs.getLong("clientId")) //
                    .active(JdbcSupport.getInteger(rs, "activeKey") != null) //
                    .dateOfDeath(JdbcSupport.getLocalDate(rs, "dateOfDeath")) //
                    .note(rs.getString("note")) //
                    .flaggedOnDate(JdbcSupport.getLocalDate(rs, "flaggedOnDate")) //
                    .flaggedAt(JdbcSupport.getOffsetDateTime(rs, "flaggedOnUtc")) //
                    .flaggedByUserId(JdbcSupport.getLong(rs, "flaggedBy")) //
                    .flaggedByUsername(rs.getString("flaggedByUsername")) //
                    .reasonForUnflag(rs.getString("reasonForUnflag")) //
                    .unflaggedOnDate(JdbcSupport.getLocalDate(rs, "unflaggedOnDate")) //
                    .unflaggedAt(JdbcSupport.getOffsetDateTime(rs, "unflaggedOnUtc")) //
                    .unflaggedByUserId(JdbcSupport.getLong(rs, "unflaggedBy")) //
                    .unflaggedByUsername(rs.getString("unflaggedByUsername"));
            if (this.withClient) {
                flag.clientAccountNo(rs.getString("clientAccountNo")) //
                        .clientName(rs.getString("clientName")) //
                        .officeId(JdbcSupport.getLong(rs, "officeId")) //
                        .officeName(rs.getString("officeName"));
            }
            return flag.build();
        }
    }
}
