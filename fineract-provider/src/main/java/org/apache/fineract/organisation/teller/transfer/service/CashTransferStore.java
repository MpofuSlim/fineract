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
package org.apache.fineract.organisation.teller.transfer.service;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.domain.JdbcSupport;
import org.apache.fineract.infrastructure.core.service.database.DatabaseTypeResolver;
import org.apache.fineract.organisation.teller.transfer.CashTransferKind;
import org.apache.fineract.organisation.teller.transfer.CashTransferStatus;
import org.apache.fineract.organisation.teller.transfer.data.CashTransferData;
import org.springframework.jdbc.core.ArgumentPreparedStatementSetter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Component;

/**
 * Every statement that reads or writes m_vault and m_cash_transfer, the till's side of a transfer in
 * m_cashier_transactions, and what the transfer rules need from the books. Plain SQL with bound parameters; the one
 * statement that differs between PostgreSQL and MySQL is the insert that makes sure a vault's row exists.
 */
@Component
@RequiredArgsConstructor
public class CashTransferStore {

    /** Cash a till took in, and paid out, as the till summary counts it. */
    static final int CASHIER_TXN_CASH_IN = 103;
    static final int CASHIER_TXN_CASH_OUT = 104;
    /** What a till's own rows for a transfer are marked with. */
    static final String CASHIER_TXN_ENTITY = "cash transfer";

    /** A journal entry's sign in the balance of an asset account: debits (type 2) add, credits take away. */
    private static final String SIGNED_AMOUNT = "case when je.type_enum = 2 then je.amount else -je.amount end";

    private static final String TRANSFER_COLUMNS = "t.id as id, t.transfer_kind as transferKind, t.status as status, "
            + "t.currency_code as currencyCode, t.amount as amount, t.received_amount as receivedAmount, "
            + "t.from_office_id as fromOfficeId, fo.name as fromOfficeName, t.to_office_id as toOfficeId, tofc.name as toOfficeName, "
            + "t.from_cashier_id as fromCashierId, fc.teller_id as fromTellerId, ft.name as fromTellerName, "
            + "fs.display_name as fromStaffName, t.to_cashier_id as toCashierId, tc.teller_id as toTellerId, "
            + "tt.name as toTellerName, ts.display_name as toStaffName, t.bank_gl_account_id as bankGlAccountId, "
            + "gl.name as bankGlAccountName, gl.gl_code as bankGlAccountCode, t.reference as reference, t.carrier as carrier, "
            + "t.note as note, t.sent_date as sentDate, t.sent_by as sentBy, su.username as sentByUsername, "
            + "t.sent_on_utc as sentOnUtc, t.closed_date as closedDate, t.closed_by as closedBy, cu.username as closedByUsername, "
            + "t.closed_on_utc as closedOnUtc, t.close_note as closeNote";

    private static final String TRANSFER_FROM = " from m_cash_transfer t left join m_office fo on fo.id = t.from_office_id "
            + "left join m_office tofc on tofc.id = t.to_office_id left join m_cashiers fc on fc.id = t.from_cashier_id "
            + "left join m_tellers ft on ft.id = fc.teller_id left join m_staff fs on fs.id = fc.staff_id "
            + "left join m_cashiers tc on tc.id = t.to_cashier_id left join m_tellers tt on tt.id = tc.teller_id "
            + "left join m_staff ts on ts.id = tc.staff_id left join acc_gl_account gl on gl.id = t.bank_gl_account_id "
            + "left join m_appuser su on su.id = t.sent_by left join m_appuser cu on cu.id = t.closed_by ";

    /** A transfer is seen by whoever's office covers either of its sides: two parameters, the same hierarchy. */
    private static final String EITHER_SIDE_WITHIN = "(fo.hierarchy like ? or tofc.hierarchy like ?)";

    private final JdbcTemplate jdbcTemplate;
    private final DatabaseTypeResolver databaseTypeResolver;

    /** An office and its place in the hierarchy. */
    public record OfficeFacts(Long officeId, String name, String hierarchy) {

        /** Whether a user of the office with that hierarchy acts for this office: theirs, or one under it. */
        public boolean within(final String userHierarchy) {
            return this.hierarchy != null && userHierarchy != null && this.hierarchy.startsWith(userHierarchy);
        }
    }

    /** One allocation of a staff member to a till, and the days it covers. */
    public record TillFacts(Long cashierId, Long tellerId, String tellerName, Long staffId, Long officeId, LocalDate startDate,
            LocalDate endDate) {

        public boolean covers(final LocalDate date) {
            return (this.startDate == null || !date.isBefore(this.startDate)) && (this.endDate == null || !date.isAfter(this.endDate));
        }
    }

    /** What the rules need to know of a transfer, with the hierarchies of its two offices. */
    public record TransferFacts(Long id, CashTransferKind kind, CashTransferStatus status, String currencyCode, BigDecimal amount,
            Long fromOfficeId, String fromOfficeHierarchy, Long toOfficeId, String toOfficeHierarchy, Long fromCashierId,
            Long toCashierId, Long bankGlAccountId, String reference, Long sentBy) {

        /** Whether either side is in an office the user's office covers. */
        public boolean visibleTo(final String userHierarchy) {
            return within(this.fromOfficeHierarchy, userHierarchy) || within(this.toOfficeHierarchy, userHierarchy);
        }

        public static boolean within(final String officeHierarchy, final String userHierarchy) {
            return officeHierarchy != null && userHierarchy != null && officeHierarchy.startsWith(userHierarchy);
        }
    }

    /** A vault's row: its limit, which may be null, and who last set it. */
    public record VaultLimit(Long officeId, String currencyCode, BigDecimal cashLimit, OffsetDateTime updatedAt,
            String updatedByUsername) {
    }

    /** A sum for one office and currency. */
    public record OfficeCurrencyAmount(Long officeId, String currencyCode, BigDecimal amount) {
    }

    // ---- offices and tills -----------------------------------------------------------------------------------------

    public Optional<OfficeFacts> findOffice(final Long officeId) {
        final List<OfficeFacts> found = this.jdbcTemplate.query("select o.id, o.name, o.hierarchy from m_office o where o.id = ?",
                CashTransferStore::office, officeId);
        return found.stream().findFirst();
    }

    /** The offices a user's office covers, its own first, in hierarchy order. */
    public List<OfficeFacts> officesWithin(final String userHierarchy) {
        return this.jdbcTemplate.query("select o.id, o.name, o.hierarchy from m_office o where o.hierarchy like ? order by o.hierarchy",
                CashTransferStore::office, userHierarchy + "%");
    }

    private static OfficeFacts office(final ResultSet rs, final int rowNum) throws SQLException {
        return new OfficeFacts(rs.getLong("id"), rs.getString("name"), rs.getString("hierarchy"));
    }

    public Optional<TillFacts> findTill(final Long cashierId) {
        final List<TillFacts> found = this.jdbcTemplate.query(
                "select c.id as cashierId, c.teller_id as tellerId, t.name as tellerName, c.staff_id as staffId, "
                        + "t.office_id as officeId, c.start_date as startDate, c.end_date as endDate from m_cashiers c "
                        + "join m_tellers t on t.id = c.teller_id where c.id = ?",
                (rs, rowNum) -> new TillFacts(rs.getLong("cashierId"), rs.getLong("tellerId"), rs.getString("tellerName"),
                        JdbcSupport.getLong(rs, "staffId"), rs.getLong("officeId"), JdbcSupport.getLocalDate(rs, "startDate"),
                        JdbcSupport.getLocalDate(rs, "endDate")),
                cashierId);
        return found.stream().findFirst();
    }

    // ---- vaults ----------------------------------------------------------------------------------------------------

    /**
     * Makes sure the vault has a row, without failing when another request writes it at the same moment.
     */
    public void ensureVault(final Long officeId, final String currencyCode) {
        final String sql = this.databaseTypeResolver.isPostgreSQL()
                ? "insert into m_vault (office_id, currency_code) values (?, ?) on conflict (office_id, currency_code) do nothing"
                : "insert ignore into m_vault (office_id, currency_code) values (?, ?)";
        this.jdbcTemplate.update(sql, officeId, currencyCode);
    }

    /**
     * Takes the vault's row lock for the rest of the transaction, so two movements of one vault's cash are checked one
     * after the other. A caller that locks two vaults takes them in the order of their office ids.
     */
    public void lockVault(final Long officeId, final String currencyCode) {
        ensureVault(officeId, currencyCode);
        this.jdbcTemplate.queryForList("select v.id from m_vault v where v.office_id = ? and v.currency_code = ? for update", Long.class,
                officeId, currencyCode);
    }

    public Optional<BigDecimal> vaultCashLimit(final Long officeId, final String currencyCode) {
        final List<BigDecimal> found = this.jdbcTemplate.query(
                "select v.cash_limit from m_vault v where v.office_id = ? and v.currency_code = ?",
                (rs, rowNum) -> rs.getBigDecimal("cash_limit"), officeId, currencyCode);
        return found.stream().filter(limit -> limit != null).findFirst();
    }

    /** The rows of the vaults of the offices a user's office covers that have a limit. */
    public List<VaultLimit> vaultLimitsWithin(final String userHierarchy) {
        return this.jdbcTemplate.query(
                "select v.office_id as officeId, v.currency_code as currencyCode, v.cash_limit as cashLimit, "
                        + "v.updated_on_utc as updatedOnUtc, u.username as updatedByUsername from m_vault v "
                        + "join m_office o on o.id = v.office_id left join m_appuser u on u.id = v.updated_by "
                        + "where o.hierarchy like ? and v.cash_limit is not null order by v.office_id, v.currency_code",
                CashTransferStore::vaultLimit, userHierarchy + "%");
    }

    private static VaultLimit vaultLimit(final ResultSet rs, final int rowNum) throws SQLException {
        return new VaultLimit(rs.getLong("officeId"), rs.getString("currencyCode"), rs.getBigDecimal("cashLimit"),
                JdbcSupport.getOffsetDateTime(rs, "updatedOnUtc"), rs.getString("updatedByUsername"));
    }

    /** The limits of one office's vault, by currency. */
    public List<VaultLimit> vaultLimits(final Long officeId) {
        return this.jdbcTemplate.query(
                "select v.office_id as officeId, v.currency_code as currencyCode, v.cash_limit as cashLimit, "
                        + "v.updated_on_utc as updatedOnUtc, u.username as updatedByUsername from m_vault v "
                        + "left join m_appuser u on u.id = v.updated_by where v.office_id = ? and v.cash_limit is not null "
                        + "order by v.currency_code",
                CashTransferStore::vaultLimit, officeId);
    }

    /** Sets one vault's limit, whether it had a row or not. */
    public void saveVaultLimit(final Long officeId, final String currencyCode, final BigDecimal cashLimit, final OffsetDateTime at,
            final Long userId) {
        ensureVault(officeId, currencyCode);
        this.jdbcTemplate.update(
                "update m_vault set cash_limit = ?, updated_on_utc = ?, updated_by = ? where office_id = ? and currency_code = ?",
                cashLimit, at, userId, officeId, currencyCode);
    }

    /**
     * Removes the office's vault limit in every currency not named. The rows stay: they are what movements lock.
     *
     * @return the number of currencies whose limit was removed
     */
    public int clearVaultLimitsExcept(final Long officeId, final Collection<String> currencyCodes, final OffsetDateTime at,
            final Long userId) {
        final List<Object> arguments = new ArrayList<>();
        arguments.add(at);
        arguments.add(userId);
        arguments.add(officeId);
        final StringBuilder sql = new StringBuilder(
                "update m_vault set cash_limit = null, updated_on_utc = ?, updated_by = ? where office_id = ? and cash_limit is not null");
        if (!currencyCodes.isEmpty()) {
            sql.append(" and currency_code not in (").append(String.join(", ", currencyCodes.stream().map(code -> "?").toList()))
                    .append(')');
            arguments.addAll(currencyCodes);
        }
        return this.jdbcTemplate.update(sql.toString(), arguments.toArray());
    }

    /** The currencies the organisation works in, in code order. */
    public List<String> organisationCurrencies() {
        return this.jdbcTemplate.queryForList("select code from m_organisation_currency order by code", String.class);
    }

    // ---- the books -------------------------------------------------------------------------------------------------

    /**
     * @return the ledger account mapped to a financial activity, or empty when none is
     */
    public Optional<Long> financialActivityAccount(final int financialActivity) {
        final List<Long> found = this.jdbcTemplate.queryForList(
                "select a.gl_account_id from acc_gl_financial_activity_account a where a.financial_activity_type = ?", Long.class,
                financialActivity);
        return found.stream().findFirst();
    }

    /**
     * The balance of an asset account in one office and currency: every debit less every credit. A reversed entry and
     * the entry that reversed it are both counted, and cancel out.
     */
    public BigDecimal ledgerBalance(final Long glAccountId, final Long officeId, final String currencyCode) {
        final BigDecimal balance = this.jdbcTemplate.queryForObject("select coalesce(sum(" + SIGNED_AMOUNT
                + "), 0) from acc_gl_journal_entry je where je.account_id = ? and je.office_id = ? and je.currency_code = ?",
                BigDecimal.class, glAccountId, officeId, currencyCode);
        return balance == null ? BigDecimal.ZERO : balance;
    }

    /** The same balance for every office a user's office covers, by office and currency. */
    public List<OfficeCurrencyAmount> ledgerBalancesWithin(final Long glAccountId, final String userHierarchy) {
        return this.jdbcTemplate.query(
                "select je.office_id as officeId, je.currency_code as currencyCode, sum(" + SIGNED_AMOUNT + ") as amount "
                        + "from acc_gl_journal_entry je join m_office o on o.id = je.office_id "
                        + "where je.account_id = ? and o.hierarchy like ? group by je.office_id, je.currency_code",
                CashTransferStore::officeCurrencyAmount, glAccountId, userHierarchy + "%");
    }

    /**
     * @return the date up to which the office's books are closed, or empty when they never were
     */
    public Optional<LocalDate> latestClosure(final Long officeId) {
        final List<LocalDate> found = this.jdbcTemplate.query(
                "select max(c.closing_date) as closedUpTo from acc_gl_closure c where c.office_id = ? and c.is_deleted = false",
                (rs, rowNum) -> JdbcSupport.getLocalDate(rs, "closedUpTo"), officeId);
        return found.stream().filter(date -> date != null).findFirst();
    }

    // ---- cash on its way -------------------------------------------------------------------------------------------

    public BigDecimal inTransitToVault(final Long officeId, final String currencyCode) {
        return sum("select coalesce(sum(t.amount), 0) from m_cash_transfer t where t.status = ? and t.transfer_kind in (2, 3) "
                + "and t.to_office_id = ? and t.currency_code = ?", officeId, currencyCode);
    }

    public BigDecimal inTransitToTill(final Long cashierId, final String currencyCode) {
        return sum("select coalesce(sum(t.amount), 0) from m_cash_transfer t where t.status = ? and t.to_cashier_id = ? "
                + "and t.currency_code = ?", cashierId, currencyCode);
    }

    public BigDecimal inTransitFromTill(final Long cashierId, final String currencyCode) {
        return sum("select coalesce(sum(t.amount), 0) from m_cash_transfer t where t.status = ? and t.from_cashier_id = ? "
                + "and t.currency_code = ?", cashierId, currencyCode);
    }

    /**
     * @return how many transfers a till allocation has sent or is to receive that are still in transit, in any currency
     */
    public int countInTransitOfTill(final Long cashierId) {
        final Integer found = this.jdbcTemplate.queryForObject(
                "select count(*) from m_cash_transfer t where t.status = ? and (t.from_cashier_id = ? or t.to_cashier_id = ?)",
                Integer.class, CashTransferStatus.IN_TRANSIT.getValue(), cashierId, cashierId);
        return found == null ? 0 : found;
    }

    private BigDecimal sum(final String sql, final Long id, final String currencyCode) {
        final BigDecimal total = this.jdbcTemplate.queryForObject(sql, BigDecimal.class, CashTransferStatus.IN_TRANSIT.getValue(), id,
                currencyCode);
        return total == null ? BigDecimal.ZERO : total;
    }

    /** Cash on its way to the vaults of the offices a user's office covers, by office and currency. */
    public List<OfficeCurrencyAmount> inTransitToVaultsWithin(final String userHierarchy) {
        return this.jdbcTemplate.query(
                "select t.to_office_id as officeId, t.currency_code as currencyCode, sum(t.amount) as amount from m_cash_transfer t "
                        + "join m_office o on o.id = t.to_office_id where t.status = ? and t.transfer_kind in (2, 3) "
                        + "and o.hierarchy like ? group by t.to_office_id, t.currency_code",
                CashTransferStore::officeCurrencyAmount, CashTransferStatus.IN_TRANSIT.getValue(), userHierarchy + "%");
    }

    /** Cash on its way from those vaults. */
    public List<OfficeCurrencyAmount> inTransitFromVaultsWithin(final String userHierarchy) {
        return this.jdbcTemplate.query(
                "select t.from_office_id as officeId, t.currency_code as currencyCode, sum(t.amount) as amount from m_cash_transfer t "
                        + "join m_office o on o.id = t.from_office_id where t.status = ? and t.transfer_kind in (2, 4) "
                        + "and o.hierarchy like ? group by t.from_office_id, t.currency_code",
                CashTransferStore::officeCurrencyAmount, CashTransferStatus.IN_TRANSIT.getValue(), userHierarchy + "%");
    }

    private static OfficeCurrencyAmount officeCurrencyAmount(final ResultSet rs, final int rowNum) throws SQLException {
        return new OfficeCurrencyAmount(rs.getLong("officeId"), rs.getString("currencyCode"), rs.getBigDecimal("amount"));
    }

    // ---- transfers -------------------------------------------------------------------------------------------------

    /**
     * Records a transfer as sent, in transit.
     *
     * @return its id
     */
    public Long insertTransfer(final CashTransferKind kind, final String currencyCode, final BigDecimal amount, final Long fromOfficeId,
            final Long toOfficeId, final Long fromCashierId, final Long toCashierId, final Long bankGlAccountId, final String reference,
            final String carrier, final String note, final LocalDate sentDate, final Long userId, final OffsetDateTime at) {
        final Object[] arguments = { kind.getValue(), CashTransferStatus.IN_TRANSIT.getValue(), currencyCode, amount, fromOfficeId,
                toOfficeId, fromCashierId, toCashierId, bankGlAccountId, reference, carrier, note, sentDate, userId, at };
        final KeyHolder keyHolder = new GeneratedKeyHolder();
        this.jdbcTemplate.update(connection -> {
            final PreparedStatement statement = connection.prepareStatement(
                    "insert into m_cash_transfer (transfer_kind, status, currency_code, amount, from_office_id, to_office_id, "
                            + "from_cashier_id, to_cashier_id, bank_gl_account_id, reference, carrier, note, sent_date, sent_by, "
                            + "sent_on_utc) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    new String[] { "id" });
            new ArgumentPreparedStatementSetter(arguments).setValues(statement);
            return statement;
        }, keyHolder);
        final Number id = keyHolder.getKey();
        if (id == null) {
            throw new IllegalStateException("The database returned no id for the cash transfer just written");
        }
        return id.longValue();
    }

    public Optional<TransferFacts> findFacts(final Long transferId) {
        final List<TransferFacts> found = this.jdbcTemplate.query(
                "select t.id, t.transfer_kind, t.status, t.currency_code, t.amount, t.from_office_id, fo.hierarchy as fromHierarchy, "
                        + "t.to_office_id, tofc.hierarchy as toHierarchy, t.from_cashier_id, t.to_cashier_id, t.bank_gl_account_id, "
                        + "t.reference, t.sent_by from m_cash_transfer t left join m_office fo on fo.id = t.from_office_id "
                        + "left join m_office tofc on tofc.id = t.to_office_id where t.id = ?",
                (rs, rowNum) -> new TransferFacts(rs.getLong("id"), CashTransferKind.fromInt(rs.getInt("transfer_kind")),
                        CashTransferStatus.fromInt(rs.getInt("status")), rs.getString("currency_code"), rs.getBigDecimal("amount"),
                        JdbcSupport.getLong(rs, "from_office_id"), rs.getString("fromHierarchy"), JdbcSupport.getLong(rs, "to_office_id"),
                        rs.getString("toHierarchy"), JdbcSupport.getLong(rs, "from_cashier_id"), JdbcSupport.getLong(rs, "to_cashier_id"),
                        JdbcSupport.getLong(rs, "bank_gl_account_id"), rs.getString("reference"), rs.getLong("sent_by")),
                transferId);
        return found.stream().findFirst();
    }

    /**
     * Ends a transfer in transit: received, or cancelled. Guarded on its status, so a transfer someone else ended a
     * moment ago is left as they ended it. The row stays locked by this transaction from here on, so whatever is
     * written next for the transfer is written once.
     *
     * @return 1 when this call ended it, 0 when it was no longer in transit
     */
    public int close(final Long transferId, final CashTransferStatus status, final BigDecimal receivedAmount, final String note,
            final Long userId, final OffsetDateTime at, final LocalDate date) {
        return this.jdbcTemplate.update(
                "update m_cash_transfer set status = ?, received_amount = ?, closed_date = ?, closed_by = ?, closed_on_utc = ?, "
                        + "close_note = ? where id = ? and status = ?",
                status.getValue(), receivedAmount, date, userId, at, note, transferId, CashTransferStatus.IN_TRANSIT.getValue());
    }

    /**
     * Writes the till's side of a transfer where the till summary reads it: cash in, or cash out, of one allocation.
     */
    public void insertCashierTransaction(final Long cashierId, final int txnType, final BigDecimal amount, final LocalDate date,
            final LocalDateTime createdAt, final Long transferId, final String note, final String currencyCode) {
        this.jdbcTemplate.update(
                "insert into m_cashier_transactions (cashier_id, txn_type, txn_amount, txn_date, created_date, entity_type, entity_id, "
                        + "txn_note, currency_code) values (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                cashierId, txnType, amount, date, createdAt, CASHIER_TXN_ENTITY, transferId, note, currencyCode);
    }

    /**
     * @param overdueAfterHours
     *            how long a transfer may be in transit before it is called overdue, or null when none ever is
     * @param now
     *            the time to judge that against
     * @return the transfer, or empty when it does not exist or neither side is in an office the hierarchy covers
     */
    public Optional<CashTransferData> findTransfer(final Long transferId, final String userHierarchy, final Long overdueAfterHours,
            final OffsetDateTime now) {
        final List<CashTransferData> found = this.jdbcTemplate.query(
                "select " + TRANSFER_COLUMNS + TRANSFER_FROM + "where t.id = ? and " + EITHER_SIDE_WITHIN,
                new TransferMapper(overdueAfterHours, now), transferId, userHierarchy + "%", userHierarchy + "%");
        return found.stream().findFirst();
    }

    /**
     * The list's select, up to and including its office filter (two parameters, the same hierarchy); the caller adds
     * further filters, order and paging.
     */
    String transfersListSql(final String calcFoundRows) {
        return "select " + calcFoundRows + " " + TRANSFER_COLUMNS + TRANSFER_FROM + "where " + EITHER_SIDE_WITHIN;
    }

    RowMapper<CashTransferData> transferMapper(final Long overdueAfterHours, final OffsetDateTime now) {
        return new TransferMapper(overdueAfterHours, now);
    }

    /** The ledger transaction a transfer's sending is booked under. */
    public static String dispatchJournalId(final Long transferId) {
        return "CT" + transferId + "-S";
    }

    /** The ledger transaction its receipt, or its cancellation, is booked under. */
    public static String closeJournalId(final Long transferId, final CashTransferStatus status) {
        return "CT" + transferId + (status == CashTransferStatus.CANCELLED ? "-C" : "-R");
    }

    private static final class TransferMapper implements RowMapper<CashTransferData> {

        private final Long overdueAfterHours;
        private final OffsetDateTime now;

        private TransferMapper(final Long overdueAfterHours, final OffsetDateTime now) {
            this.overdueAfterHours = overdueAfterHours;
            this.now = now;
        }

        @Override
        public CashTransferData mapRow(final ResultSet rs, final int rowNum) throws SQLException {
            final Long id = rs.getLong("id");
            final CashTransferKind kind = CashTransferKind.fromInt(rs.getInt("transferKind"));
            final CashTransferStatus status = CashTransferStatus.fromInt(rs.getInt("status"));
            final BigDecimal amount = rs.getBigDecimal("amount");
            final BigDecimal receivedAmount = rs.getBigDecimal("receivedAmount");
            final OffsetDateTime sentAt = JdbcSupport.getOffsetDateTime(rs, "sentOnUtc");

            Long hoursInTransit = null;
            boolean overdue = false;
            if (status == CashTransferStatus.IN_TRANSIT && sentAt != null) {
                hoursInTransit = Math.max(0L, Duration.between(sentAt, this.now).toHours());
                overdue = this.overdueAfterHours != null && sentAt.isBefore(this.now.minusHours(this.overdueAfterHours));
            }
            final boolean booked = !kind.isTill();
            return CashTransferData.builder() //
                    .id(id) //
                    .kind(kind.toData()) //
                    .status(status.toData()) //
                    .currencyCode(rs.getString("currencyCode")) //
                    .amount(amount) //
                    .receivedAmount(receivedAmount) //
                    .difference(receivedAmount == null ? null : receivedAmount.subtract(amount)) //
                    .fromOfficeId(JdbcSupport.getLong(rs, "fromOfficeId")) //
                    .fromOfficeName(rs.getString("fromOfficeName")) //
                    .toOfficeId(JdbcSupport.getLong(rs, "toOfficeId")) //
                    .toOfficeName(rs.getString("toOfficeName")) //
                    .fromCashierId(JdbcSupport.getLong(rs, "fromCashierId")) //
                    .fromTellerId(JdbcSupport.getLong(rs, "fromTellerId")) //
                    .fromTellerName(rs.getString("fromTellerName")) //
                    .fromStaffName(rs.getString("fromStaffName")) //
                    .toCashierId(JdbcSupport.getLong(rs, "toCashierId")) //
                    .toTellerId(JdbcSupport.getLong(rs, "toTellerId")) //
                    .toTellerName(rs.getString("toTellerName")) //
                    .toStaffName(rs.getString("toStaffName")) //
                    .bankGlAccountId(JdbcSupport.getLong(rs, "bankGlAccountId")) //
                    .bankGlAccountName(rs.getString("bankGlAccountName")) //
                    .bankGlAccountCode(rs.getString("bankGlAccountCode")) //
                    .reference(rs.getString("reference")) //
                    .carrier(rs.getString("carrier")) //
                    .note(rs.getString("note")) //
                    .sentDate(JdbcSupport.getLocalDate(rs, "sentDate")) //
                    .sentByUserId(JdbcSupport.getLong(rs, "sentBy")) //
                    .sentByUsername(rs.getString("sentByUsername")) //
                    .sentAt(sentAt) //
                    .closedDate(JdbcSupport.getLocalDate(rs, "closedDate")) //
                    .closedByUserId(JdbcSupport.getLong(rs, "closedBy")) //
                    .closedByUsername(rs.getString("closedByUsername")) //
                    .closedAt(JdbcSupport.getOffsetDateTime(rs, "closedOnUtc")) //
                    .closeNote(rs.getString("closeNote")) //
                    .hoursInTransit(hoursInTransit) //
                    .overdue(overdue) //
                    .dispatchJournalId(booked ? dispatchJournalId(id) : null) //
                    .closeJournalId(booked && status != CashTransferStatus.IN_TRANSIT ? closeJournalId(id, status) : null) //
                    .build();
        }
    }
}
