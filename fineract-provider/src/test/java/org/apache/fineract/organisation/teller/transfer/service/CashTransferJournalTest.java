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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.apache.fineract.accounting.common.AccountingConstants.FinancialActivity;
import org.apache.fineract.accounting.glaccount.domain.GLAccount;
import org.apache.fineract.accounting.glaccount.domain.GLAccountRepositoryWrapper;
import org.apache.fineract.accounting.glaccount.domain.GLAccountType;
import org.apache.fineract.accounting.journalentry.domain.JournalEntry;
import org.apache.fineract.accounting.journalentry.domain.JournalEntryRepository;
import org.apache.fineract.accounting.journalentry.domain.JournalEntryType;
import org.apache.fineract.infrastructure.businessdate.domain.BusinessDateType;
import org.apache.fineract.infrastructure.core.domain.FineractPlatformTenant;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.apache.fineract.organisation.office.domain.Office;
import org.apache.fineract.organisation.office.domain.OfficeRepositoryWrapper;
import org.apache.fineract.organisation.teller.transfer.exception.CashTransferStateException;
import org.apache.fineract.organisation.teller.transfer.service.CashTransferJournal.Line;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class CashTransferJournalTest {

    private static final Long OFFICE = 2L;
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 7);

    private CashTransferStore store;
    private GLAccountRepositoryWrapper glAccounts;
    private JournalEntryRepository journalEntries;
    private Office office;
    private CashTransferJournal underTest;

    @BeforeEach
    void setUp() {
        ThreadLocalContextUtil.setTenant(new FineractPlatformTenant(1L, "default", "Default", "Africa/Harare", null));
        ThreadLocalContextUtil.setBusinessDates(
                new HashMap<>(Map.of(BusinessDateType.BUSINESS_DATE, TODAY, BusinessDateType.COB_DATE, TODAY.minusDays(1))));

        this.store = mock(CashTransferStore.class);
        when(this.store.latestClosure(OFFICE)).thenReturn(Optional.empty());
        this.glAccounts = mock(GLAccountRepositoryWrapper.class);
        this.journalEntries = mock(JournalEntryRepository.class);
        this.office = mock(Office.class);
        final OfficeRepositoryWrapper offices = mock(OfficeRepositoryWrapper.class);
        when(offices.findOneWithNotFoundDetection(OFFICE)).thenReturn(this.office);
        this.underTest = new CashTransferJournal(this.store, offices, this.glAccounts, this.journalEntries);
    }

    @AfterEach
    void tearDown() {
        ThreadLocalContextUtil.reset();
    }

    // ---- posting ---------------------------------------------------------------------------------------------------

    @Test
    void aStepIsOneBalancedTransactionInOneOffice() {
        final GLAccount vault = account(101L, GLAccountType.ASSET, false, true);
        final GLAccount shortage = account(500L, GLAccountType.EXPENSE, false, true);
        final GLAccount transit = account(104L, GLAccountType.ASSET, false, true);

        this.underTest.post("CT77-R", OFFICE, TODAY, "USD", "Cash transfer 77 received", "SEAL-1",
                List.of(Line.debit(vault, amount("19980")), Line.debit(shortage, amount("20")), Line.credit(transit, amount("20000"))));

        final ArgumentCaptor<JournalEntry> saved = ArgumentCaptor.forClass(JournalEntry.class);
        verify(this.journalEntries, times(3)).saveAndFlush(saved.capture());
        final List<JournalEntry> entries = saved.getAllValues();
        assertThat(entries).allSatisfy(entry -> {
            assertThat(entry.getTransactionId()).isEqualTo("CT77-R");
            assertThat(entry.getOffice()).isSameAs(this.office);
            assertThat(entry.getTransactionDate()).isEqualTo(TODAY);
            assertThat(entry.getCurrencyCode()).isEqualTo("USD");
            assertThat(entry.getDescription()).isEqualTo("Cash transfer 77 received");
            assertThat(entry.getReferenceNumber()).isEqualTo("SEAL-1");
            // not a manual entry: it is not reversed from the journal screen, where the transfer would not know of it
            assertThat(entry.isManualEntry()).isFalse();
        });
        assertThat(entries.get(0).getGlAccount()).isSameAs(vault);
        assertThat(entries.get(0).getType()).isEqualTo(JournalEntryType.DEBIT.getValue());
        assertThat(entries.get(0).getAmount()).isEqualByComparingTo("19980");
        assertThat(entries.get(1).getGlAccount()).isSameAs(shortage);
        assertThat(entries.get(1).getType()).isEqualTo(JournalEntryType.DEBIT.getValue());
        assertThat(entries.get(2).getGlAccount()).isSameAs(transit);
        assertThat(entries.get(2).getType()).isEqualTo(JournalEntryType.CREDIT.getValue());
        assertThat(entries.get(2).getAmount()).isEqualByComparingTo("20000");
    }

    @Test
    void aLineOfZeroIsLeftOut() {
        final GLAccount vault = account(101L, GLAccountType.ASSET, false, true);
        final GLAccount shortage = account(500L, GLAccountType.EXPENSE, false, true);
        final GLAccount transit = account(104L, GLAccountType.ASSET, false, true);

        this.underTest.post("CT77-R", OFFICE, TODAY, "USD", "Cash transfer 77 received", null,
                List.of(Line.debit(vault, amount("0")), Line.debit(shortage, amount("20000")), Line.credit(transit, amount("20000"))));

        final ArgumentCaptor<JournalEntry> saved = ArgumentCaptor.forClass(JournalEntry.class);
        verify(this.journalEntries, times(2)).saveAndFlush(saved.capture());
        assertThat(saved.getAllValues()).extracting(JournalEntry::getGlAccount).containsExactly(shortage, transit);
    }

    @Test
    void aTransactionThatDoesNotBalanceIsNeverWritten() {
        final GLAccount vault = account(101L, GLAccountType.ASSET, false, true);
        final GLAccount transit = account(104L, GLAccountType.ASSET, false, true);

        assertThatThrownBy(() -> this.underTest.post("CT77-S", OFFICE, TODAY, "USD", "x", null,
                List.of(Line.debit(transit, amount("20000")), Line.credit(vault, amount("19999.99")))))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("does not balance");
        verify(this.journalEntries, never()).saveAndFlush(any());
    }

    @Test
    void nothingIsBookedIntoAClosedPeriod() {
        final GLAccount vault = account(101L, GLAccountType.ASSET, false, true);
        final GLAccount transit = account(104L, GLAccountType.ASSET, false, true);
        final List<Line> lines = List.of(Line.debit(transit, amount("5")), Line.credit(vault, amount("5")));

        // closed up to today, and up to a later day: refused
        when(this.store.latestClosure(OFFICE)).thenReturn(Optional.of(TODAY));
        assertRefused(() -> this.underTest.post("CT77-S", OFFICE, TODAY, "USD", "x", null, lines),
                "error.msg.cash.transfer.accounting.closed");
        when(this.store.latestClosure(OFFICE)).thenReturn(Optional.of(TODAY.plusDays(3)));
        assertRefused(() -> this.underTest.post("CT77-S", OFFICE, TODAY, "USD", "x", null, lines),
                "error.msg.cash.transfer.accounting.closed");
        verify(this.journalEntries, never()).saveAndFlush(any());

        // closed up to yesterday: today is open
        when(this.store.latestClosure(OFFICE)).thenReturn(Optional.of(TODAY.minusDays(1)));
        this.underTest.post("CT77-S", OFFICE, TODAY, "USD", "x", null, lines);
        verify(this.journalEntries, times(2)).saveAndFlush(any());
    }

    // ---- the accounts ----------------------------------------------------------------------------------------------

    @Test
    void theAccountOfAFinancialActivityMustBeMappedAndFitToPostTo() {
        when(this.store.financialActivityAccount(FinancialActivity.CASH_IN_TRANSIT.getValue())).thenReturn(Optional.empty());
        assertThatThrownBy(() -> this.underTest.account(FinancialActivity.CASH_IN_TRANSIT))
                .isInstanceOfSatisfying(CashTransferStateException.class, e -> {
                    assertThat(e.getGlobalisationMessageCode()).isEqualTo("error.msg.cash.transfer.account.not.mapped");
                    assertThat(e.getMessage()).contains("cashInTransit");
                });

        when(this.store.financialActivityAccount(FinancialActivity.CASH_IN_TRANSIT.getValue())).thenReturn(Optional.of(104L));
        final GLAccount transit = account(104L, GLAccountType.ASSET, false, true);
        assertThat(this.underTest.account(FinancialActivity.CASH_IN_TRANSIT)).isSameAs(transit);

        account(104L, GLAccountType.ASSET, true, true);
        assertRefused(() -> this.underTest.account(FinancialActivity.CASH_IN_TRANSIT), "error.msg.cash.transfer.gl.account.not.usable");
        account(104L, GLAccountType.ASSET, false, false);
        assertRefused(() -> this.underTest.account(FinancialActivity.CASH_IN_TRANSIT), "error.msg.cash.transfer.gl.account.not.usable");
    }

    @Test
    void aBankAccountIsAnAssetAccountThatIsNotOneOfTheCashAccounts() {
        when(this.store.financialActivityAccount(FinancialActivity.CASH_AT_MAINVAULT.getValue())).thenReturn(Optional.of(101L));
        when(this.store.financialActivityAccount(FinancialActivity.CASH_AT_TELLER.getValue())).thenReturn(Optional.of(102L));
        when(this.store.financialActivityAccount(FinancialActivity.CASH_IN_TRANSIT.getValue())).thenReturn(Optional.of(104L));

        final GLAccount bank = account(31L, GLAccountType.ASSET, false, true);
        assertThat(this.underTest.bankAccount(31L)).isSameAs(bank);

        account(32L, GLAccountType.LIABILITY, false, true);
        assertRefused(() -> this.underTest.bankAccount(32L), "error.msg.cash.transfer.gl.account.not.usable");
        account(33L, GLAccountType.ASSET, true, true);
        assertRefused(() -> this.underTest.bankAccount(33L), "error.msg.cash.transfer.gl.account.not.usable");
        account(34L, GLAccountType.ASSET, false, false);
        assertRefused(() -> this.underTest.bankAccount(34L), "error.msg.cash.transfer.gl.account.not.usable");
        // the vault's own account, the tills' and the in-transit account are not bank accounts
        for (final long cashAccount : new long[] { 101L, 102L, 104L }) {
            account(cashAccount, GLAccountType.ASSET, false, true);
            assertRefused(() -> this.underTest.bankAccount(cashAccount), "error.msg.cash.transfer.gl.account.not.usable");
        }
    }

    // ---- stand-ins -------------------------------------------------------------------------------------------------

    private GLAccount account(final Long id, final GLAccountType type, final boolean disabled, final boolean detail) {
        final GLAccount account = mock(GLAccount.class);
        when(account.getId()).thenReturn(id);
        when(account.getType()).thenReturn(type.getValue());
        when(account.isDisabled()).thenReturn(disabled);
        when(account.isDetailAccount()).thenReturn(detail);
        when(this.glAccounts.findOneWithNotFoundDetection(id)).thenReturn(account);
        return account;
    }

    private static BigDecimal amount(final String amount) {
        return new BigDecimal(amount);
    }

    private static void assertRefused(final ThrowingCallable call, final String code) {
        assertThatThrownBy(call).isInstanceOfSatisfying(CashTransferStateException.class,
                e -> assertThat(e.getGlobalisationMessageCode()).isEqualTo(code));
    }
}
