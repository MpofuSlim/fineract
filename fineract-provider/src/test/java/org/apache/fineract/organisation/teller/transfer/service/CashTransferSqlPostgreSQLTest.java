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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import javax.sql.DataSource;
import org.apache.fineract.infrastructure.core.domain.FineractPlatformTenant;
import org.apache.fineract.infrastructure.core.service.Page;
import org.apache.fineract.infrastructure.core.service.PaginationHelper;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.apache.fineract.infrastructure.core.service.database.DatabaseSpecificSQLGenerator;
import org.apache.fineract.infrastructure.core.service.database.DatabaseType;
import org.apache.fineract.infrastructure.core.service.database.DatabaseTypeResolver;
import org.apache.fineract.infrastructure.core.service.database.RoutingDataSource;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.organisation.office.domain.Office;
import org.apache.fineract.organisation.office.exception.OfficeNotFoundException;
import org.apache.fineract.organisation.teller.transfer.CashTransferKind;
import org.apache.fineract.organisation.teller.transfer.CashTransferStatus;
import org.apache.fineract.organisation.teller.transfer.data.CashTransferData;
import org.apache.fineract.organisation.teller.transfer.data.VaultPositionData;
import org.apache.fineract.organisation.teller.transfer.exception.CashTransferNotFoundException;
import org.apache.fineract.organisation.teller.transfer.service.CashTransferStore.OfficeCurrencyAmount;
import org.apache.fineract.organisation.teller.transfer.service.CashTransferStore.TillFacts;
import org.apache.fineract.organisation.teller.transfer.service.CashTransferStore.TransferFacts;
import org.apache.fineract.organisation.teller.transfer.service.CashTransferStore.VaultLimit;
import org.apache.fineract.useradministration.domain.AppUser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

/**
 * Runs the vault and cash transfer statements on the PostgreSQL version the InnBucks cell runs: the vault's row and its
 * lock, a vault's cash as a sum over the books, cash on its way, a transfer written, read back, listed and ended once,
 * and the till's side of one. Nothing else executes this SQL before a cell does.
 *
 * The schema is the minimum the statements read, with m_vault and m_cash_transfer as changelog 0247 creates them.
 */
@Testcontainers(disabledWithoutDocker = true)
class CashTransferSqlPostgreSQLTest {

    @Container
    private static final PostgreSQLContainer<?> DATABASE = new PostgreSQLContainer<>(DockerImageName.parse("postgres:18.3"));

    private static final OffsetDateTime NOW = OffsetDateTime.of(2026, 12, 7, 8, 15, 30, 0, ZoneOffset.UTC);
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 7);
    private static final long HEAD_OFFICE = 1L;
    private static final long BRANCH = 2L;
    private static final long OTHER_BRANCH = 3L;
    private static final long VAULT_ACCOUNT = 101L;
    private static final long TELLER_ACCOUNT = 102L;
    private static final long BANK_ACCOUNT = 31L;
    private static final long FROM_TILL = 15L;
    private static final long TO_TILL = 16L;
    private static final long USER = 21L;
    private static final long CUSTODIAN = 4L;

    private static DataSource dataSource;

    private JdbcTemplate jdbc;
    private CashTransferStore store;

    @BeforeEach
    void setUp() {
        ThreadLocalContextUtil.setTenant(new FineractPlatformTenant(1L, "default", "Default", "Africa/Harare", null));
        if (dataSource == null) {
            dataSource = new SingleConnectionDataSource(DATABASE.getJdbcUrl(), DATABASE.getUsername(), DATABASE.getPassword(), true);
        }
        this.jdbc = new JdbcTemplate(dataSource);
        createSchema();
        this.store = new CashTransferStore(this.jdbc, postgres());
    }

    @AfterEach
    void tearDown() {
        ThreadLocalContextUtil.reset();
    }

    // ---- offices and tills -----------------------------------------------------------------------------------------

    @Test
    void anOfficeKnowsWhichUsersActForIt() {
        assertThat(this.store.findOffice(BRANCH)).hasValueSatisfying(office -> {
            assertThat(office.name()).isEqualTo("Harare Branch");
            assertThat(office.within(".")).isTrue();
            assertThat(office.within(".2.")).isTrue();
            assertThat(office.within(".3.")).isFalse();
        });
        assertThat(this.store.findOffice(99L)).isEmpty();
        assertThat(this.store.officesWithin(".")).extracting(CashTransferStore.OfficeFacts::officeId).containsExactly(HEAD_OFFICE, BRANCH,
                OTHER_BRANCH);
        assertThat(this.store.officesWithin(".3.")).extracting(CashTransferStore.OfficeFacts::officeId).containsExactly(OTHER_BRANCH);
    }

    @Test
    void aTillAllocationIsReadWithItsTillItsOfficeAndItsDays() {
        assertThat(this.store.findTill(FROM_TILL)).contains(new TillFacts(FROM_TILL, 3L, "Till 1", 9L, BRANCH, TODAY, TODAY.plusDays(30)));
        assertThat(this.store.findTill(99L)).isEmpty();

        final TillFacts till = this.store.findTill(FROM_TILL).orElseThrow();
        assertThat(till.covers(TODAY)).isTrue();
        assertThat(till.covers(TODAY.plusDays(30))).isTrue();
        assertThat(till.covers(TODAY.minusDays(1))).isFalse();
        assertThat(till.covers(TODAY.plusDays(31))).isFalse();
    }

    // ---- vaults ----------------------------------------------------------------------------------------------------

    @Test
    void aVaultsRowIsWrittenOnceHoweverOftenItIsAskedForAndCanBeLocked() {
        this.store.ensureVault(BRANCH, "USD");
        this.store.ensureVault(BRANCH, "USD");
        this.store.lockVault(BRANCH, "USD");
        // locking a vault that has no row yet writes it
        this.store.lockVault(BRANCH, "ZWG");
        this.store.lockVault(OTHER_BRANCH, "USD");

        assertThat(this.jdbc.queryForObject("select count(*) from m_vault", Integer.class)).isEqualTo(3);
        // a row written to be locked has no limit and nobody who set one
        assertThat(this.store.vaultCashLimit(BRANCH, "USD")).isEmpty();
        assertThat(this.store.vaultLimits(BRANCH)).isEmpty();
    }

    @Test
    void aVaultsLimitIsSetChangedAndRemovedCurrencyByCurrency() {
        this.store.saveVaultLimit(BRANCH, "USD", new BigDecimal("250000"), NOW, CUSTODIAN);
        this.store.saveVaultLimit(BRANCH, "ZWG", new BigDecimal("9000000.50"), NOW, CUSTODIAN);
        this.store.saveVaultLimit(OTHER_BRANCH, "USD", new BigDecimal("100000"), NOW, CUSTODIAN);

        assertThat(this.store.vaultCashLimit(BRANCH, "USD")).hasValueSatisfying(limit -> assertThat(limit).isEqualByComparingTo("250000"));
        assertThat(this.store.vaultCashLimit(BRANCH, "EUR")).isEmpty();
        final List<VaultLimit> limits = this.store.vaultLimits(BRANCH);
        assertThat(limits).extracting(VaultLimit::currencyCode).containsExactly("USD", "ZWG");
        assertThat(limits.get(1).cashLimit()).isEqualByComparingTo("9000000.50");
        assertThat(limits.get(0).updatedAt()).isAtSameInstantAs(NOW);
        assertThat(limits.get(0).updatedByUsername()).isEqualTo("vault.custodian");

        // changed where it stands, by someone else
        this.store.saveVaultLimit(BRANCH, "USD", new BigDecimal("300000"), NOW.plusMinutes(5), USER);
        assertThat(this.store.vaultLimits(BRANCH).get(0).cashLimit()).isEqualByComparingTo("300000");
        assertThat(this.store.vaultLimits(BRANCH).get(0).updatedByUsername()).isEqualTo("t.moyo");
        assertThat(this.jdbc.queryForObject("select count(*) from m_vault where office_id = ?", Integer.class, BRANCH)).isEqualTo(2);

        // a branch user sees their own vault's limits; head office sees every branch's
        assertThat(this.store.vaultLimitsWithin(".2.")).extracting(VaultLimit::officeId).containsExactly(BRANCH, BRANCH);
        assertThat(this.store.vaultLimitsWithin(".")).hasSize(3);

        // removing keeps the row, which movements lock, and takes the limit off it
        assertThat(this.store.clearVaultLimitsExcept(BRANCH, List.of("USD"), NOW.plusMinutes(9), USER)).isEqualTo(1);
        assertThat(this.store.vaultLimits(BRANCH)).extracting(VaultLimit::currencyCode).containsExactly("USD");
        assertThat(this.store.clearVaultLimitsExcept(BRANCH, List.of("USD"), NOW.plusMinutes(9), USER)).isZero();
        assertThat(this.store.clearVaultLimitsExcept(BRANCH, List.of(), NOW.plusMinutes(9), USER)).isEqualTo(1);
        assertThat(this.store.vaultLimits(BRANCH)).isEmpty();
        assertThat(this.jdbc.queryForObject("select count(*) from m_vault where office_id = ?", Integer.class, BRANCH)).isEqualTo(2);
        assertThat(this.store.vaultLimits(OTHER_BRANCH)).hasSize(1);
    }

    // ---- the books -------------------------------------------------------------------------------------------------

    @Test
    void aVaultsCashIsEveryDebitLessEveryCreditOfTheVaultAccountInThatOfficeAndCurrency() {
        entry(VAULT_ACCOUNT, BRANCH, "USD", 2, "100000", false);
        entry(VAULT_ACCOUNT, BRANCH, "USD", 1, "30000.25", false);
        // an entry that was reversed and the entry that reversed it are both there, and cancel out
        entry(VAULT_ACCOUNT, BRANCH, "USD", 2, "500", true);
        entry(VAULT_ACCOUNT, BRANCH, "USD", 1, "500", false);
        // another currency, another office and another account are other balances
        entry(VAULT_ACCOUNT, BRANCH, "ZWG", 2, "7", false);
        entry(VAULT_ACCOUNT, OTHER_BRANCH, "USD", 2, "40", false);
        entry(TELLER_ACCOUNT, BRANCH, "USD", 2, "999", false);

        assertThat(this.store.ledgerBalance(VAULT_ACCOUNT, BRANCH, "USD")).isEqualByComparingTo("69999.75");
        assertThat(this.store.ledgerBalance(VAULT_ACCOUNT, BRANCH, "ZWG")).isEqualByComparingTo("7");
        assertThat(this.store.ledgerBalance(VAULT_ACCOUNT, HEAD_OFFICE, "USD")).isEqualByComparingTo("0");

        assertThat(amounts(this.store.ledgerBalancesWithin(VAULT_ACCOUNT, ".")))
                .containsExactlyInAnyOrderEntriesOf(Map.of("2:USD", "69999.75", "2:ZWG", "7", "3:USD", "40"));
        assertThat(amounts(this.store.ledgerBalancesWithin(VAULT_ACCOUNT, ".3."))).containsExactlyEntriesOf(Map.of("3:USD", "40"));
    }

    @Test
    void theAccountOfAFinancialActivityAndTheDateTheBooksAreClosedUpTo() {
        assertThat(this.store.financialActivityAccount(101)).contains(VAULT_ACCOUNT);
        assertThat(this.store.financialActivityAccount(104)).isEmpty();

        assertThat(this.store.latestClosure(BRANCH)).isEmpty();
        this.jdbc.update(
                "insert into acc_gl_closure (id, office_id, closing_date, is_deleted) values (1, ?, ?, false), (2, ?, ?, false), "
                        + "(3, ?, ?, true), (4, ?, ?, false)",
                BRANCH, TODAY.minusDays(40), BRANCH, TODAY.minusDays(7), BRANCH, TODAY, OTHER_BRANCH, TODAY.plusDays(1));
        // the latest closure of that office that was not deleted
        assertThat(this.store.latestClosure(BRANCH)).contains(TODAY.minusDays(7));
        assertThat(this.store.latestClosure(HEAD_OFFICE)).isEmpty();
    }

    // ---- transfers -------------------------------------------------------------------------------------------------

    @Test
    void aTransferIsWrittenInTransitAndReadBackWithBothItsSides() {
        final Long id = this.store.insertTransfer(CashTransferKind.VAULT_TO_VAULT, "USD", new BigDecimal("20000"), BRANCH, OTHER_BRANCH,
                null, null, null, "SEAL-004417", "Fawcett", "Month end", TODAY, USER, NOW);
        final Long next = this.store.insertTransfer(CashTransferKind.BANK_TO_VAULT, "USD", new BigDecimal("5"), null, BRANCH, null, null,
                BANK_ACCOUNT, null, null, null, TODAY, USER, NOW);
        assertThat(next).isGreaterThan(id);

        assertThat(this.store.findFacts(id)).hasValueSatisfying(facts -> {
            assertThat(facts.kind()).isEqualTo(CashTransferKind.VAULT_TO_VAULT);
            assertThat(facts.status()).isEqualTo(CashTransferStatus.IN_TRANSIT);
            assertThat(facts.amount()).isEqualByComparingTo("20000");
            assertThat(facts.fromOfficeHierarchy()).isEqualTo(".2.");
            assertThat(facts.toOfficeHierarchy()).isEqualTo(".3.");
            assertThat(facts.reference()).isEqualTo("SEAL-004417");
            assertThat(facts.sentBy()).isEqualTo(USER);
            assertThat(facts.fromCashierId()).isNull();
            assertThat(facts.bankGlAccountId()).isNull();
            assertThat(facts.visibleTo(".2.")).isTrue();
            assertThat(facts.visibleTo(".3.")).isTrue();
            assertThat(facts.visibleTo(".")).isTrue();
            assertThat(facts.visibleTo(".9.")).isFalse();
        });
        // a side that is a bank account has no office, and so nobody acts for it
        final TransferFacts fromBank = this.store.findFacts(next).orElseThrow();
        assertThat(fromBank.fromOfficeId()).isNull();
        assertThat(fromBank.bankGlAccountId()).isEqualTo(BANK_ACCOUNT);
        assertThat(fromBank.visibleTo(".2.")).isTrue();
        assertThat(fromBank.visibleTo(".3.")).isFalse();
        assertThat(this.store.findFacts(999L)).isEmpty();

        final CashTransferData transfer = this.store.findTransfer(id, ".3.", 24L, NOW.plusHours(3).plusMinutes(59)).orElseThrow();
        assertThat(transfer.getKind().getCode()).isEqualTo("vaultToVault");
        assertThat(transfer.getStatus().getCode()).isEqualTo("inTransit");
        assertThat(transfer.getFromOfficeName()).isEqualTo("Harare Branch");
        assertThat(transfer.getToOfficeName()).isEqualTo("Bulawayo Branch");
        assertThat(transfer.getCarrier()).isEqualTo("Fawcett");
        assertThat(transfer.getNote()).isEqualTo("Month end");
        assertThat(transfer.getSentDate()).isEqualTo(TODAY);
        assertThat(transfer.getSentByUsername()).isEqualTo("t.moyo");
        assertThat(transfer.getSentAt()).isAtSameInstantAs(NOW);
        assertThat(transfer.getReceivedAmount()).isNull();
        assertThat(transfer.getDifference()).isNull();
        assertThat(transfer.getHoursInTransit()).isEqualTo(3L);
        assertThat(transfer.isOverdue()).isFalse();
        assertThat(transfer.getDispatchJournalId()).isEqualTo("CT" + id + "-S");
        assertThat(transfer.getCloseJournalId()).isNull();

        assertThat(this.store.findTransfer(next, ".2.", 24L, NOW).orElseThrow().getBankGlAccountName()).isEqualTo("Nostro - CBZ");
        assertThat(this.store.findTransfer(next, ".2.", 24L, NOW).orElseThrow().getBankGlAccountCode()).isEqualTo("110201");
        // a branch that is neither side does not see it
        assertThat(this.store.findTransfer(next, ".3.", 24L, NOW)).isEmpty();
    }

    @Test
    void aTransferIsOverdueOnceItHasBeenInTransitLongerThanAllowedAndNeverWhenNothingIsAllowed() {
        final Long id = this.store.insertTransfer(CashTransferKind.VAULT_TO_VAULT, "USD", new BigDecimal("20000"), BRANCH, OTHER_BRANCH,
                null, null, null, null, null, null, TODAY, USER, NOW);

        assertThat(this.store.findTransfer(id, ".", 24L, NOW.plusHours(24)).orElseThrow().isOverdue()).isFalse();
        final CashTransferData late = this.store.findTransfer(id, ".", 24L, NOW.plusHours(24).plusSeconds(1)).orElseThrow();
        assertThat(late.isOverdue()).isTrue();
        assertThat(late.getHoursInTransit()).isEqualTo(24L);
        assertThat(this.store.findTransfer(id, ".", null, NOW.plusDays(90)).orElseThrow().isOverdue()).isFalse();
    }

    @Test
    void aTransferIsEndedOnceAndSaysHowItEnded() {
        final Long id = this.store.insertTransfer(CashTransferKind.VAULT_TO_VAULT, "USD", new BigDecimal("20000"), BRANCH, OTHER_BRANCH,
                null, null, null, null, null, null, TODAY, USER, NOW);

        assertThat(this.store.close(id, CashTransferStatus.RECEIVED, new BigDecimal("19980"), "One bundle short", CUSTODIAN,
                NOW.plusHours(2), TODAY.plusDays(1))).isEqualTo(1);
        // whoever comes second ends nothing, whatever they meant to do
        assertThat(this.store.close(id, CashTransferStatus.CANCELLED, null, "too late", USER, NOW.plusHours(3), TODAY.plusDays(1)))
                .isZero();
        assertThat(this.store.close(id, CashTransferStatus.RECEIVED, new BigDecimal("20000"), null, CUSTODIAN, NOW.plusHours(3),
                TODAY.plusDays(1))).isZero();
        assertThat(this.store.close(999L, CashTransferStatus.RECEIVED, BigDecimal.ONE, null, CUSTODIAN, NOW, TODAY)).isZero();

        final CashTransferData transfer = this.store.findTransfer(id, ".", 24L, NOW.plusDays(9)).orElseThrow();
        assertThat(transfer.getStatus().getCode()).isEqualTo("received");
        assertThat(transfer.getReceivedAmount()).isEqualByComparingTo("19980");
        assertThat(transfer.getDifference()).isEqualByComparingTo("-20");
        assertThat(transfer.getClosedDate()).isEqualTo(TODAY.plusDays(1));
        assertThat(transfer.getClosedByUsername()).isEqualTo("vault.custodian");
        assertThat(transfer.getClosedAt()).isAtSameInstantAs(NOW.plusHours(2));
        assertThat(transfer.getCloseNote()).isEqualTo("One bundle short");
        // no longer in transit: not overdue however long ago it was sent, and booked under its receipt
        assertThat(transfer.isOverdue()).isFalse();
        assertThat(transfer.getHoursInTransit()).isNull();
        assertThat(transfer.getCloseJournalId()).isEqualTo("CT" + id + "-R");

        final Long cancelled = this.store.insertTransfer(CashTransferKind.VAULT_TO_BANK, "USD", new BigDecimal("7"), BRANCH, null, null,
                null, BANK_ACCOUNT, null, null, null, TODAY, USER, NOW);
        assertThat(this.store.close(cancelled, CashTransferStatus.CANCELLED, null, "Vehicle did not come", USER, NOW, TODAY)).isEqualTo(1);
        final CashTransferData back = this.store.findTransfer(cancelled, ".", 24L, NOW).orElseThrow();
        assertThat(back.getStatus().getCode()).isEqualTo("cancelled");
        assertThat(back.getReceivedAmount()).isNull();
        assertThat(back.getCloseJournalId()).isEqualTo("CT" + cancelled + "-C");
    }

    @Test
    void aTransferBetweenTillsNamesBothTillsAndIsBookedNowhere() {
        final Long id = this.store.insertTransfer(CashTransferKind.TILL_TO_TILL, "USD", new BigDecimal("1500"), BRANCH, BRANCH, FROM_TILL,
                TO_TILL, null, null, null, "Float", TODAY, USER, NOW);

        final CashTransferData transfer = this.store.findTransfer(id, ".2.", 24L, NOW).orElseThrow();
        assertThat(transfer.getFromCashierId()).isEqualTo(FROM_TILL);
        assertThat(transfer.getFromTellerId()).isEqualTo(3L);
        assertThat(transfer.getFromTellerName()).isEqualTo("Till 1");
        assertThat(transfer.getFromStaffName()).isEqualTo("Moyo, Tendai");
        assertThat(transfer.getToCashierId()).isEqualTo(TO_TILL);
        assertThat(transfer.getToTellerName()).isEqualTo("Till 2");
        assertThat(transfer.getToStaffName()).isEqualTo("Ncube, Sipho");
        assertThat(transfer.getBankGlAccountId()).isNull();
        assertThat(transfer.getDispatchJournalId()).isNull();
        assertThat(transfer.getCloseJournalId()).isNull();
    }

    // ---- cash on its way -------------------------------------------------------------------------------------------

    @Test
    void cashOnItsWayIsCountedOnTheSideItIsGoingToAndTheSideItLeftUntilItArrivesOrComesBack() {
        send(CashTransferKind.VAULT_TO_VAULT, "USD", "20000", BRANCH, OTHER_BRANCH, null, null);
        send(CashTransferKind.BANK_TO_VAULT, "USD", "5000", null, OTHER_BRANCH, null, null);
        send(CashTransferKind.VAULT_TO_BANK, "USD", "700", OTHER_BRANCH, null, null, null);
        send(CashTransferKind.VAULT_TO_VAULT, "ZWG", "9", BRANCH, OTHER_BRANCH, null, null);
        final Long received = send(CashTransferKind.VAULT_TO_VAULT, "USD", "1", BRANCH, OTHER_BRANCH, null, null);
        final Long cancelled = send(CashTransferKind.VAULT_TO_VAULT, "USD", "2", BRANCH, OTHER_BRANCH, null, null);
        this.store.close(received, CashTransferStatus.RECEIVED, BigDecimal.ONE, null, CUSTODIAN, NOW, TODAY);
        this.store.close(cancelled, CashTransferStatus.CANCELLED, null, "n", USER, NOW, TODAY);
        // cash between tills is no vault's cash, though both tills stand in the branch
        send(CashTransferKind.TILL_TO_TILL, "USD", "1500", BRANCH, BRANCH, FROM_TILL, TO_TILL);
        send(CashTransferKind.TILL_TO_TILL, "USD", "250", BRANCH, BRANCH, FROM_TILL, TO_TILL);
        send(CashTransferKind.TILL_TO_TILL, "USD", "40", BRANCH, BRANCH, TO_TILL, FROM_TILL);

        assertThat(this.store.inTransitToVault(OTHER_BRANCH, "USD")).isEqualByComparingTo("25000");
        assertThat(this.store.inTransitToVault(OTHER_BRANCH, "ZWG")).isEqualByComparingTo("9");
        assertThat(this.store.inTransitToVault(BRANCH, "USD")).isEqualByComparingTo("0");
        assertThat(amounts(this.store.inTransitToVaultsWithin(".")))
                .containsExactlyInAnyOrderEntriesOf(Map.of("3:USD", "25000", "3:ZWG", "9"));
        assertThat(amounts(this.store.inTransitFromVaultsWithin(".")))
                .containsExactlyInAnyOrderEntriesOf(Map.of("2:USD", "20000", "2:ZWG", "9", "3:USD", "700"));
        // a branch sees what is coming to it and going from it, and nothing of another branch's
        assertThat(amounts(this.store.inTransitFromVaultsWithin(".3."))).containsExactlyEntriesOf(Map.of("3:USD", "700"));
        assertThat(amounts(this.store.inTransitToVaultsWithin(".2."))).isEmpty();

        assertThat(this.store.inTransitToTill(TO_TILL, "USD")).isEqualByComparingTo("1750");
        assertThat(this.store.inTransitFromTill(FROM_TILL, "USD")).isEqualByComparingTo("1750");
        assertThat(this.store.inTransitToTill(FROM_TILL, "USD")).isEqualByComparingTo("40");
        assertThat(this.store.inTransitToTill(TO_TILL, "ZWG")).isEqualByComparingTo("0");
    }

    @Test
    void theTillsSideOfATransferIsWrittenWhereTheTillSummaryReadsIt() {
        this.store.insertCashierTransaction(FROM_TILL, CashTransferStore.CASHIER_TXN_CASH_OUT, new BigDecimal("1500"), TODAY,
                LocalDateTime.of(2026, 12, 7, 10, 15, 30), 77L, "Cash transfer 77 to till Till 2", "USD");

        final Map<String, Object> row = this.jdbc.queryForMap("select * from m_cashier_transactions where cashier_id = ?", FROM_TILL);
        assertThat(row.get("txn_type")).hasToString("104");
        assertThat((BigDecimal) row.get("txn_amount")).isEqualByComparingTo("1500");
        assertThat(row.get("entity_type")).isEqualTo("cash transfer");
        assertThat(row.get("entity_id")).isEqualTo(77L);
        assertThat(row.get("txn_note")).isEqualTo("Cash transfer 77 to till Till 2");
        assertThat(row.get("currency_code")).isEqualTo("USD");
        assertThat(row.get("txn_date")).hasToString("2026-12-07");
    }

    // ---- the register and the vault positions, through the read service
    // -----------------------------------------------

    @Test
    void theRegisterIsFilteredByStatusKindSideAndAgeAndSeenBySide() {
        final Long vaults = send(CashTransferKind.VAULT_TO_VAULT, "USD", "20000", BRANCH, OTHER_BRANCH, null, null);
        final Long fromBank = send(CashTransferKind.BANK_TO_VAULT, "USD", "5000", null, OTHER_BRANCH, null, null);
        final Long tills = send(CashTransferKind.TILL_TO_TILL, "USD", "1500", BRANCH, BRANCH, FROM_TILL, TO_TILL);
        final Long done = send(CashTransferKind.VAULT_TO_BANK, "USD", "700", BRANCH, null, null, null);
        this.store.close(done, CashTransferStatus.RECEIVED, new BigDecimal("700"), null, CUSTODIAN, NOW, TODAY);
        // one sent two days ago and still not there
        final Long late = this.store.insertTransfer(CashTransferKind.VAULT_TO_VAULT, "USD", new BigDecimal("3"), OTHER_BRANCH, BRANCH, null,
                null, null, null, null, null, TODAY.minusDays(2), USER, NOW.minusDays(2));

        final CashTransferReadPlatformServiceImpl asHeadOffice = readServiceAt(".", 24L);
        assertThat(ids(asHeadOffice.retrieveTransfers(null, null, null, null, null, null, null))).containsExactly(late, done, tills,
                fromBank, vaults);
        assertThat(ids(asHeadOffice.retrieveTransfers("inTransit", null, null, null, null, null, null))).containsExactly(late, tills,
                fromBank, vaults);
        assertThat(ids(asHeadOffice.retrieveTransfers("received", null, null, null, null, null, null))).containsExactly(done);
        assertThat(ids(asHeadOffice.retrieveTransfers("cancelled", null, null, null, null, null, null))).isEmpty();
        assertThat(ids(asHeadOffice.retrieveTransfers(null, "vaultToVault", null, null, null, null, null))).containsExactly(late, vaults);
        assertThat(ids(asHeadOffice.retrieveTransfers(null, "tillToTill", null, null, null, null, null))).containsExactly(tills);
        // an office or a till is matched on either side
        assertThat(ids(asHeadOffice.retrieveTransfers(null, null, OTHER_BRANCH, null, null, null, null))).containsExactly(late, fromBank,
                vaults);
        assertThat(ids(asHeadOffice.retrieveTransfers(null, null, null, TO_TILL, null, null, null))).containsExactly(tills);
        assertThat(ids(asHeadOffice.retrieveTransfers(null, null, null, 99L, null, null, null))).isEmpty();
        // overdue: in transit for longer than the setting allows
        final Page<CashTransferData> overdue = asHeadOffice.retrieveTransfers(null, null, null, null, true, null, null);
        assertThat(ids(overdue)).containsExactly(late);
        assertThat(overdue.getPageItems().get(0).isOverdue()).isTrue();
        assertThat(overdue.getPageItems().get(0).getHoursInTransit()).isEqualTo(48L);
        // with the setting off nothing is overdue
        assertThat(ids(readServiceAt(".", null).retrieveTransfers(null, null, null, null, true, null, null))).isEmpty();

        // paged, newest first, with the full count
        final Page<CashTransferData> page = asHeadOffice.retrieveTransfers(null, null, null, null, null, 1, 2);
        assertThat(ids(page)).containsExactly(done, tills);
        assertThat(page.getTotalFilteredRecords()).isEqualTo(5);

        // the other branch sees what has it as a side, and reads none of the rest even by id
        final CashTransferReadPlatformServiceImpl asOtherBranch = readServiceAt(".3.", 24L);
        assertThat(ids(asOtherBranch.retrieveTransfers(null, null, null, null, null, null, null))).containsExactly(late, fromBank, vaults);
        assertThat(asOtherBranch.retrieveTransfer(vaults).getId()).isEqualTo(vaults);
        assertThat(asOtherBranch.kindOf(fromBank)).isEqualTo(CashTransferKind.BANK_TO_VAULT);
        assertThatThrownBy(() -> asOtherBranch.retrieveTransfer(tills)).isInstanceOf(CashTransferNotFoundException.class);
        assertThatThrownBy(() -> asOtherBranch.kindOf(done)).isInstanceOf(CashTransferNotFoundException.class);
        assertThatThrownBy(() -> asHeadOffice.retrieveTransfer(999L)).isInstanceOf(CashTransferNotFoundException.class);
    }

    @Test
    void aVaultsPositionIsWhatTheBooksSayItHoldsItsLimitAndWhatIsOnItsWay() {
        entry(VAULT_ACCOUNT, BRANCH, "USD", 2, "260000", false);
        entry(VAULT_ACCOUNT, OTHER_BRANCH, "USD", 2, "40", false);
        this.store.saveVaultLimit(BRANCH, "USD", new BigDecimal("250000"), NOW, CUSTODIAN);
        send(CashTransferKind.VAULT_TO_VAULT, "USD", "20000", BRANCH, OTHER_BRANCH, null, null);
        send(CashTransferKind.BANK_TO_VAULT, "USD", "5000", null, BRANCH, null, null);

        final List<VaultPositionData> all = readServiceAt(".", 24L).retrieveVaults(null);
        // every office the caller covers, in each currency the organisation works in
        assertThat(all).extracting(vault -> vault.getOfficeId() + ":" + vault.getCurrencyCode()).containsExactly("1:USD", "1:ZWG", "2:USD",
                "2:ZWG", "3:USD", "3:ZWG");

        final VaultPositionData branch = all.get(2);
        assertThat(branch.getOfficeName()).isEqualTo("Harare Branch");
        assertThat(branch.getCash()).isEqualByComparingTo("260000");
        assertThat(branch.getCashLimit()).isEqualByComparingTo("250000");
        assertThat(branch.getOverCashLimitBy()).isEqualByComparingTo("10000");
        assertThat(branch.getInTransitIn()).isEqualByComparingTo("5000");
        assertThat(branch.getInTransitOut()).isEqualByComparingTo("20000");
        assertThat(branch.getLimitUpdatedByUsername()).isEqualTo("vault.custodian");

        final VaultPositionData other = all.get(4);
        assertThat(other.getCash()).isEqualByComparingTo("40");
        assertThat(other.getCashLimit()).isNull();
        assertThat(other.getOverCashLimitBy()).isEqualByComparingTo("0");
        assertThat(other.getInTransitIn()).isEqualByComparingTo("20000");
        // a vault nothing has happened in holds nothing, and says so as zero
        assertThat(all.get(0).getCash()).isEqualByComparingTo("0");

        // one office, and an office outside the caller's own
        assertThat(readServiceAt(".", 24L).retrieveVaults(BRANCH)).hasSize(2);
        assertThat(readServiceAt(".2.", 24L).retrieveVaults(null)).extracting(VaultPositionData::getOfficeId).containsExactly(BRANCH,
                BRANCH);
        assertThatThrownBy(() -> readServiceAt(".2.", 24L).retrieveVaults(OTHER_BRANCH)).isInstanceOf(OfficeNotFoundException.class);

        // with no account mapped to the vault, what it holds is not known, and is not shown as zero
        this.jdbc.update("delete from acc_gl_financial_activity_account");
        final VaultPositionData unknown = readServiceAt(".", 24L).retrieveVaults(BRANCH).get(0);
        assertThat(unknown.getCash()).isNull();
        assertThat(unknown.getOverCashLimitBy()).isEqualByComparingTo("0");
        assertThat(unknown.getCashLimit()).isEqualByComparingTo("250000");
    }

    // ---- stand-ins -------------------------------------------------------------------------------------------------

    private Long send(final CashTransferKind kind, final String currencyCode, final String amount, final Long fromOfficeId,
            final Long toOfficeId, final Long fromCashierId, final Long toCashierId) {
        return this.store.insertTransfer(kind, currencyCode, new BigDecimal(amount), fromOfficeId, toOfficeId, fromCashierId, toCashierId,
                kind.hasBankAccount() ? BANK_ACCOUNT : null, null, null, null, TODAY, USER, NOW);
    }

    private void entry(final long accountId, final long officeId, final String currencyCode, final int type, final String amount,
            final boolean reversed) {
        this.jdbc.update("insert into acc_gl_journal_entry (account_id, office_id, currency_code, type_enum, amount, reversed) "
                + "values (?, ?, ?, ?, ?, ?)", accountId, officeId, currencyCode, type, new BigDecimal(amount), reversed);
    }

    private static Map<String, String> amounts(final List<OfficeCurrencyAmount> amounts) {
        final Map<String, String> byVault = new TreeMap<>();
        amounts.forEach(one -> byVault.put(one.officeId() + ":" + one.currencyCode(), one.amount().stripTrailingZeros().toPlainString()));
        return byVault;
    }

    private static List<Long> ids(final Page<CashTransferData> page) {
        return page.getPageItems().stream().map(CashTransferData::getId).toList();
    }

    private static DatabaseTypeResolver postgres() {
        final DatabaseTypeResolver resolver = mock(DatabaseTypeResolver.class);
        when(resolver.databaseType()).thenReturn(DatabaseType.POSTGRESQL);
        when(resolver.isPostgreSQL()).thenReturn(true);
        return resolver;
    }

    private CashTransferReadPlatformServiceImpl readServiceAt(final String hierarchy, final Long overdueAfterHours) {
        final Office office = mock(Office.class);
        when(office.getHierarchy()).thenReturn(hierarchy);
        final AppUser user = mock(AppUser.class);
        when(user.getOffice()).thenReturn(office);
        final PlatformSecurityContext context = mock(PlatformSecurityContext.class);
        when(context.authenticatedUser()).thenReturn(user);
        final DatabaseTypeResolver resolver = postgres();
        final DatabaseSpecificSQLGenerator sqlGenerator = new DatabaseSpecificSQLGenerator(resolver, mock(RoutingDataSource.class));
        final CashTransferSettings settings = mock(CashTransferSettings.class);
        when(settings.overdueAfterHours()).thenReturn(overdueAfterHours);
        return new CashTransferReadPlatformServiceImpl(context, this.store, settings, this.jdbc,
                new PaginationHelper(sqlGenerator, resolver), sqlGenerator) {

            @Override
            OffsetDateTime now() {
                return NOW;
            }
        };
    }

    private void createSchema() {
        for (final String table : List.of("m_cash_transfer", "m_vault", "m_cashier_transactions", "acc_gl_journal_entry", "acc_gl_closure",
                "acc_gl_financial_activity_account", "acc_gl_account", "m_cashiers", "m_tellers", "m_staff", "m_organisation_currency",
                "m_appuser", "m_office")) {
            this.jdbc.execute("drop table if exists " + table + " cascade");
        }
        this.jdbc.execute("create table m_office (id bigint primary key, hierarchy varchar(100), name varchar(100))");
        this.jdbc.execute("create table m_appuser (id bigint primary key, username varchar(100))");
        this.jdbc.execute("create table m_staff (id bigint primary key, display_name varchar(100))");
        this.jdbc.execute("create table m_tellers (id bigint primary key, office_id bigint not null, name varchar(100))");
        this.jdbc.execute("create table m_cashiers (id bigint primary key, staff_id bigint, teller_id bigint, start_date date not null, "
                + "end_date date not null, full_day boolean, start_time varchar(10), end_time varchar(10))");
        this.jdbc.execute("create table m_organisation_currency (id bigint primary key, code varchar(3))");
        this.jdbc.execute("create table acc_gl_account (id bigint primary key, name varchar(200), gl_code varchar(45))");
        this.jdbc.execute("create table acc_gl_financial_activity_account (id bigint primary key, gl_account_id bigint not null, "
                + "financial_activity_type smallint not null)");
        this.jdbc.execute("create table acc_gl_closure (id bigint primary key, office_id bigint not null, closing_date date not null, "
                + "is_deleted boolean not null)");
        this.jdbc.execute("create table acc_gl_journal_entry (id bigint generated by default as identity primary key, "
                + "account_id bigint not null, office_id bigint not null, currency_code varchar(3) not null, type_enum smallint not null, "
                + "amount decimal(19, 6) not null, reversed boolean not null)");
        this.jdbc.execute("create table m_cashier_transactions (id bigint generated by default as identity primary key, "
                + "cashier_id bigint not null, txn_type smallint not null, txn_amount decimal(19, 6) not null, txn_date date not null, "
                + "created_date timestamp not null, entity_type varchar(50), entity_id bigint, txn_note varchar(200), "
                + "currency_code varchar(3))");
        this.jdbc.execute("create table m_vault (id bigint generated by default as identity primary key, "
                + "office_id bigint not null references m_office (id), currency_code varchar(3) not null, cash_limit decimal(19, 6), "
                + "updated_on_utc timestamp with time zone, updated_by bigint references m_appuser (id), "
                + "constraint uk_m_vault_office_currency unique (office_id, currency_code))");
        this.jdbc.execute("create table m_cash_transfer (id bigint generated by default as identity primary key, "
                + "transfer_kind smallint not null, status smallint not null, currency_code varchar(3) not null, "
                + "amount decimal(19, 6) not null, received_amount decimal(19, 6), from_office_id bigint references m_office (id), "
                + "to_office_id bigint references m_office (id), from_cashier_id bigint, to_cashier_id bigint, "
                + "bank_gl_account_id bigint references acc_gl_account (id), reference varchar(100), carrier varchar(100), "
                + "note varchar(500), sent_date date not null, sent_by bigint not null references m_appuser (id), "
                + "sent_on_utc timestamp with time zone not null, closed_date date, closed_by bigint references m_appuser (id), "
                + "closed_on_utc timestamp with time zone, close_note varchar(500))");

        this.jdbc.update("insert into m_office (id, hierarchy, name) values (?, '.', 'Head Office'), (?, '.2.', 'Harare Branch'), "
                + "(?, '.3.', 'Bulawayo Branch')", HEAD_OFFICE, BRANCH, OTHER_BRANCH);
        this.jdbc.update("insert into m_appuser (id, username) values (?, 't.moyo'), (?, 'vault.custodian')", USER, CUSTODIAN);
        this.jdbc.update("insert into m_staff (id, display_name) values (9, 'Moyo, Tendai'), (10, 'Ncube, Sipho')");
        this.jdbc.update("insert into m_tellers (id, office_id, name) values (3, ?, 'Till 1'), (4, ?, 'Till 2')", BRANCH, BRANCH);
        this.jdbc.update(
                "insert into m_cashiers (id, staff_id, teller_id, start_date, end_date, full_day, start_time, end_time) "
                        + "values (?, 9, 3, ?, ?, true, ' ', ' '), (?, 10, 4, ?, ?, true, ' ', ' ')",
                FROM_TILL, TODAY, TODAY.plusDays(30), TO_TILL, TODAY, TODAY.plusDays(30));
        this.jdbc.update("insert into m_organisation_currency (id, code) values (1, 'ZWG'), (2, 'USD')");
        this.jdbc.update("insert into acc_gl_account (id, name, gl_code) values (?, 'Cash at main vault', '110101'), "
                + "(?, 'Cash at tellers', '110102'), (?, 'Nostro - CBZ', '110201')", VAULT_ACCOUNT, TELLER_ACCOUNT, BANK_ACCOUNT);
        this.jdbc.update("insert into acc_gl_financial_activity_account (id, gl_account_id, financial_activity_type) "
                + "values (1, ?, 101), (2, ?, 102)", VAULT_ACCOUNT, TELLER_ACCOUNT);
    }
}
