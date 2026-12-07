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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.apache.fineract.infrastructure.businessdate.domain.BusinessDateType;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.domain.FineractPlatformTenant;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.organisation.office.domain.Office;
import org.apache.fineract.portfolio.client.deceased.ClientDeceasedAccountType;
import org.apache.fineract.portfolio.client.deceased.exception.ClientDeceasedStateException;
import org.apache.fineract.portfolio.client.deceased.service.ClientDeceasedCommandValidator.FlagRequest;
import org.apache.fineract.portfolio.client.deceased.service.ClientDeceasedCommandValidator.UpdateRequest;
import org.apache.fineract.portfolio.client.deceased.service.ClientDeceasedStore.ClientFacts;
import org.apache.fineract.portfolio.client.deceased.service.ClientDeceasedStore.FlaggedAccount;
import org.apache.fineract.portfolio.client.deceased.service.ClientDeceasedStore.SavingsToBlock;
import org.apache.fineract.portfolio.client.deceased.service.ClientDeceasedStore.StandingFlag;
import org.apache.fineract.portfolio.client.exception.ClientNotFoundException;
import org.apache.fineract.portfolio.loanaccount.block.LoanBlockSide;
import org.apache.fineract.portfolio.loanaccount.block.service.LoanBlockStore;
import org.apache.fineract.portfolio.loanaccount.block.service.LoanBlockStore.StandingBlock;
import org.apache.fineract.useradministration.domain.AppUser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.dao.DuplicateKeyException;

/**
 * What a flag stops and what removing it gives back, and what each command refuses. The SQL itself, and the two row
 * locks, are covered by ClientDeceasedSqlPostgreSQLTest.
 */
class ClientDeceasedWritePlatformServiceImplTest {

    private static final Long CLIENT = 12L;
    private static final Long FLAG = 3L;
    private static final Long USER = 9L;
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 7);
    private static final LocalDate BORN = LocalDate.of(1950, 3, 14);
    private static final LocalDate DIED = LocalDate.of(2026, 11, 30);
    private static final String NOTE = "Certificate 44/26 seen";
    private static final String BLOCK_REASON = ClientDeceasedWritePlatformServiceImpl.BLOCK_REASON;

    private ClientDeceasedStore store;
    private LoanBlockStore loanBlockStore;
    private ClientDeceasedCommandValidator validator;
    private JsonCommand command;
    private ClientDeceasedWritePlatformServiceImpl underTest;

    @BeforeEach
    void setUp() {
        ThreadLocalContextUtil.setTenant(new FineractPlatformTenant(1L, "default", "Default", "Africa/Harare", null));
        ThreadLocalContextUtil.setBusinessDates(new HashMap<>(Map.of(BusinessDateType.BUSINESS_DATE, TODAY)));

        final Office office = mock(Office.class);
        when(office.getHierarchy()).thenReturn(".2.");
        final AppUser user = mock(AppUser.class);
        when(user.getOffice()).thenReturn(office);
        when(user.getId()).thenReturn(USER);
        final PlatformSecurityContext context = mock(PlatformSecurityContext.class);
        when(context.authenticatedUser()).thenReturn(user);

        this.store = mock(ClientDeceasedStore.class);
        when(this.store.findClient(CLIENT, ".2.")).thenReturn(Optional.of(new ClientFacts(CLIENT, 2L, BORN)));
        when(this.store.standingFlag(CLIENT)).thenReturn(Optional.empty());
        when(this.store.insertFlag(eq(CLIENT), any(), any(), any(), any(), any())).thenReturn(FLAG);
        when(this.store.removeFlag(eq(FLAG), any(), any(), any(), any())).thenReturn(1);

        this.loanBlockStore = mock(LoanBlockStore.class);
        when(this.loanBlockStore.release(anyLong(), any(), any(), any(), any())).thenReturn(1);

        this.validator = mock(ClientDeceasedCommandValidator.class);
        when(this.validator.validateFlag(any(), eq(TODAY), eq(BORN))).thenReturn(new FlagRequest(DIED, NOTE));
        when(this.validator.validateUnflag(any())).thenReturn("Wrong client of the same name");

        this.command = mock(JsonCommand.class);
        when(this.command.stringValueOfParameterNamed("dateOfDeath")).thenReturn("30 November 2026");
        this.underTest = new ClientDeceasedWritePlatformServiceImpl(context, this.store, this.loanBlockStore, this.validator);
    }

    @AfterEach
    void tearDown() {
        ThreadLocalContextUtil.reset();
    }

    // ---- flag ------------------------------------------------------------------------------------------------------

    @Test
    void aFlagFullyBlocksEverySavingsAccountAndRecordsWhatEachHeld() {
        final SavingsToBlock plain = new SavingsToBlock(31L, 0, null);
        final SavingsToBlock debitBlocked = new SavingsToBlock(32L, 600, "Court order 44/26");
        when(this.store.lockSavingsToBlock(CLIENT)).thenReturn(List.of(plain, debitBlocked));

        final CommandProcessingResult result = this.underTest.flag(CLIENT, this.command);

        verify(this.store).insertFlag(eq(CLIENT), eq(DIED), eq(NOTE), eq(TODAY), any(), eq(USER));
        verify(this.store).blockSavings(31L, BLOCK_REASON);
        verify(this.store).recordSavings(FLAG, plain);
        verify(this.store).blockSavings(32L, BLOCK_REASON);
        verify(this.store).recordSavings(FLAG, debitBlocked);
        assertThat(result.getClientId()).isEqualTo(CLIENT);
        assertThat(result.getOfficeId()).isEqualTo(2L);
        assertThat(result.getChanges()).containsEntry("deceased", true).containsEntry("dateOfDeath", "30 November 2026")
                .containsEntry("note", NOTE).containsEntry("savingsAccountsBlocked", 2).containsEntry("loansBlocked", 0);
    }

    @Test
    void theClientIsLockedBeforeAnythingIsReadOrWritten() {
        this.underTest.flag(CLIENT, this.command);

        final InOrder order = inOrder(this.store);
        order.verify(this.store).lockClientForFlagChange(CLIENT);
        order.verify(this.store).standingFlag(CLIENT);
        order.verify(this.store).insertFlag(eq(CLIENT), any(), any(), any(), any(), any());
        order.verify(this.store).lockSavingsToBlock(CLIENT);
        order.verify(this.store).openLoanIds(CLIENT);
    }

    @Test
    void aFlagBlocksTheDebitsOfEveryOpenLoanAndLeavesItsCreditsOpen() {
        when(this.store.openLoanIds(CLIENT)).thenReturn(List.of(41L));
        when(this.loanBlockStore.standingBlocks(41L)).thenReturn(List.of(), List.of(new StandingBlock(77L, LoanBlockSide.DEBIT, false)));

        final CommandProcessingResult result = this.underTest.flag(CLIENT, this.command);

        verify(this.loanBlockStore).insert(eq(41L), eq(LoanBlockSide.DEBIT), eq(false), eq(BLOCK_REASON), eq(TODAY), any(), eq(USER));
        verify(this.loanBlockStore, never()).insert(anyLong(), eq(LoanBlockSide.CREDIT), anyBoolean(), any(), any(), any(), any());
        verify(this.store).recordLoan(FLAG, 41L, 77L);
        assertThat(result.getChanges()).containsEntry("loansBlocked", 1);
    }

    @Test
    void aDebitBlockTheArrearsRulePlacedIsReplacedSoTheRuleCannotLiftIt() {
        when(this.store.openLoanIds(CLIENT)).thenReturn(List.of(41L));
        when(this.loanBlockStore.standingBlocks(41L)).thenReturn(List.of(new StandingBlock(70L, LoanBlockSide.DEBIT, true)),
                List.of(new StandingBlock(77L, LoanBlockSide.DEBIT, false)));

        this.underTest.flag(CLIENT, this.command);

        final InOrder order = inOrder(this.loanBlockStore);
        order.verify(this.loanBlockStore).release(eq(70L), eq(ClientDeceasedWritePlatformServiceImpl.REPLACED_BY_DECEASED_FLAG),
                eq(TODAY), any(), eq(USER));
        order.verify(this.loanBlockStore).insert(eq(41L), eq(LoanBlockSide.DEBIT), eq(false), eq(BLOCK_REASON), eq(TODAY), any(),
                eq(USER));
        verify(this.store).recordLoan(FLAG, 41L, 77L);
    }

    @Test
    void aDebitBlockAPersonPlacedIsLeftAndIsNotTheFlagsToLift() {
        when(this.store.openLoanIds(CLIENT)).thenReturn(List.of(41L));
        // the credit block beside it is nothing to do with the flag either
        when(this.loanBlockStore.standingBlocks(41L))
                .thenReturn(List.of(new StandingBlock(70L, LoanBlockSide.DEBIT, false), new StandingBlock(71L, LoanBlockSide.CREDIT, false)));

        final CommandProcessingResult result = this.underTest.flag(CLIENT, this.command);

        verify(this.loanBlockStore, never()).release(anyLong(), any(), any(), any(), any());
        verify(this.loanBlockStore, never()).insert(anyLong(), any(), anyBoolean(), any(), any(), any(), any());
        verify(this.store, never()).recordLoan(anyLong(), anyLong(), any());
        assertThat(result.getChanges()).containsEntry("loansBlocked", 0);
    }

    @Test
    void aFlagWithNoDateSaysNothingOfOne() {
        when(this.validator.validateFlag(any(), eq(TODAY), eq(BORN))).thenReturn(new FlagRequest(null, NOTE));

        final CommandProcessingResult result = this.underTest.flag(CLIENT, this.command);

        verify(this.store).insertFlag(eq(CLIENT), eq(null), eq(NOTE), eq(TODAY), any(), eq(USER));
        assertThat(result.getChanges()).doesNotContainKey("dateOfDeath");
    }

    @Test
    void aClientAlreadyFlaggedIsNotFlaggedAgain() {
        when(this.store.standingFlag(CLIENT)).thenReturn(Optional.of(new StandingFlag(FLAG, DIED, NOTE)));

        assertThatThrownBy(() -> this.underTest.flag(CLIENT, this.command)).isInstanceOfSatisfying(ClientDeceasedStateException.class,
                e -> assertThat(e.getGlobalisationMessageCode()).isEqualTo("error.msg.client.deceased.already.flagged"));
        verify(this.store, never()).insertFlag(anyLong(), any(), any(), any(), any(), any());
        verify(this.store, never()).lockSavingsToBlock(anyLong());
    }

    @Test
    void aFlagLostToAnotherAtTheSameInstantIsRefusedWithItsCauseKept() {
        final DuplicateKeyException duplicate = new DuplicateKeyException("uk_m_client_deceased_flag_one_active");
        when(this.store.insertFlag(eq(CLIENT), any(), any(), any(), any(), any())).thenThrow(duplicate);

        assertThatThrownBy(() -> this.underTest.flag(CLIENT, this.command)).isInstanceOfSatisfying(ClientDeceasedStateException.class,
                e -> {
                    assertThat(e.getGlobalisationMessageCode()).isEqualTo("error.msg.client.deceased.already.flagged");
                    assertThat(e.getCause()).isSameAs(duplicate);
                    assertThat(e.getDefaultUserMessageArgs()).containsExactly(CLIENT);
                });
    }

    @Test
    void aLoanBlockedBySomeoneElseAtTheSameInstantFailsTheWholeFlag() {
        when(this.store.openLoanIds(CLIENT)).thenReturn(List.of(41L));
        when(this.loanBlockStore.standingBlocks(41L)).thenReturn(List.of());
        final DuplicateKeyException duplicate = new DuplicateKeyException("uk_m_loan_block_one_active_per_side");
        doThrow(duplicate).when(this.loanBlockStore).insert(anyLong(), any(), anyBoolean(), any(), any(), any(), any());

        assertThatThrownBy(() -> this.underTest.flag(CLIENT, this.command)).isInstanceOfSatisfying(ClientDeceasedStateException.class, e -> {
            assertThat(e.getGlobalisationMessageCode()).isEqualTo("error.msg.client.deceased.accounts.changed");
            assertThat(e.getCause()).isSameAs(duplicate);
        });
    }

    @Test
    void aClientOutsideTheCallersOfficesIsNotFound() {
        when(this.store.findClient(CLIENT, ".2.")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> this.underTest.flag(CLIENT, this.command)).isInstanceOf(ClientNotFoundException.class);
        assertThatThrownBy(() -> this.underTest.update(CLIENT, this.command)).isInstanceOf(ClientNotFoundException.class);
        assertThatThrownBy(() -> this.underTest.unflag(CLIENT, this.command)).isInstanceOf(ClientNotFoundException.class);
        verify(this.store, never()).lockClientForFlagChange(anyLong());
    }

    // ---- update ----------------------------------------------------------------------------------------------------

    @Test
    void anUpdateChangesWhatItNamesAndKeepsTheRest() {
        when(this.store.standingFlag(CLIENT)).thenReturn(Optional.of(new StandingFlag(FLAG, null, "Reported by phone")));
        when(this.validator.validateUpdate(any(), eq(TODAY), eq(BORN))).thenReturn(new UpdateRequest(true, DIED, false, null));

        final CommandProcessingResult result = this.underTest.update(CLIENT, this.command);

        verify(this.store).updateFlag(FLAG, DIED, "Reported by phone");
        assertThat(result.getChanges()).containsOnlyKeys("dateOfDeath");
        // an update touches no account
        verify(this.store, never()).lockSavingsToBlock(anyLong());
        verify(this.store, never()).openLoanIds(anyLong());
    }

    @Test
    void anUpdateThatChangesNothingWritesNothing() {
        when(this.store.standingFlag(CLIENT)).thenReturn(Optional.of(new StandingFlag(FLAG, DIED, NOTE)));
        when(this.validator.validateUpdate(any(), eq(TODAY), eq(BORN))).thenReturn(new UpdateRequest(true, DIED, true, NOTE));

        final CommandProcessingResult result = this.underTest.update(CLIENT, this.command);

        verify(this.store, never()).updateFlag(anyLong(), any(), any());
        assertThat(result.getChanges()).isNullOrEmpty();
    }

    @Test
    void aClientNotFlaggedCannotBeUpdatedOrUnflagged() {
        when(this.validator.validateUpdate(any(), eq(TODAY), eq(BORN))).thenReturn(new UpdateRequest(false, null, true, NOTE));

        assertThatThrownBy(() -> this.underTest.update(CLIENT, this.command)).isInstanceOfSatisfying(ClientDeceasedStateException.class,
                e -> assertThat(e.getGlobalisationMessageCode()).isEqualTo("error.msg.client.deceased.not.flagged"));
        assertThatThrownBy(() -> this.underTest.unflag(CLIENT, this.command)).isInstanceOfSatisfying(ClientDeceasedStateException.class,
                e -> assertThat(e.getGlobalisationMessageCode()).isEqualTo("error.msg.client.deceased.not.flagged"));
        verify(this.store, never()).removeFlag(anyLong(), any(), any(), any(), any());
    }

    // ---- unflag ----------------------------------------------------------------------------------------------------

    @Test
    void removingAFlagGivesBackWhatItBlockedAndCountsOnlyWhatWasStillBlocked() {
        when(this.store.standingFlag(CLIENT)).thenReturn(Optional.of(new StandingFlag(FLAG, DIED, NOTE)));
        when(this.store.flaggedAccounts(FLAG)).thenReturn(List.of(new FlaggedAccount(ClientDeceasedAccountType.SAVINGS, 31L, 0, null, null),
                new FlaggedAccount(ClientDeceasedAccountType.SAVINGS, 32L, 600, "Court order 44/26", null),
                new FlaggedAccount(ClientDeceasedAccountType.SAVINGS, 33L, 0, null, null),
                new FlaggedAccount(ClientDeceasedAccountType.LOAN, 41L, null, null, 77L),
                new FlaggedAccount(ClientDeceasedAccountType.LOAN, 42L, null, null, 78L)));
        when(this.store.restoreSavings(eq(31L), anyInt(), any(), any())).thenReturn(1);
        when(this.store.restoreSavings(eq(32L), anyInt(), any(), any())).thenReturn(1);
        // a person unblocked account 33 to pay out the estate, and lifted loan 42's block: neither is the flag's now
        when(this.store.restoreSavings(eq(33L), anyInt(), any(), any())).thenReturn(0);
        when(this.loanBlockStore.release(eq(78L), any(), any(), any(), any())).thenReturn(0);

        final CommandProcessingResult result = this.underTest.unflag(CLIENT, this.command);

        verify(this.store).restoreSavings(31L, 0, null, BLOCK_REASON);
        // an account a person had blocked for debits goes back to exactly that, reason and all
        verify(this.store).restoreSavings(32L, 600, "Court order 44/26", BLOCK_REASON);
        verify(this.loanBlockStore).release(eq(77L), eq(ClientDeceasedWritePlatformServiceImpl.FLAG_REMOVED), eq(TODAY), any(), eq(USER));
        verify(this.store).removeFlag(eq(FLAG), eq("Wrong client of the same name"), eq(TODAY), any(), eq(USER));
        assertThat(result.getChanges()).containsEntry("deceased", false).containsEntry("reasonForUnflag", "Wrong client of the same name")
                .containsEntry("savingsAccountsUnblocked", 2).containsEntry("loansUnblocked", 1);
    }

    @Test
    void aFlagRemovedBySomeoneElseAtTheSameInstantIsNotRemovedTwice() {
        when(this.store.standingFlag(CLIENT)).thenReturn(Optional.of(new StandingFlag(FLAG, DIED, NOTE)));
        when(this.store.flaggedAccounts(FLAG)).thenReturn(List.of());
        when(this.store.removeFlag(eq(FLAG), any(), any(), any(), any())).thenReturn(0);

        assertThatThrownBy(() -> this.underTest.unflag(CLIENT, this.command)).isInstanceOfSatisfying(ClientDeceasedStateException.class,
                e -> assertThat(e.getGlobalisationMessageCode()).isEqualTo("error.msg.client.deceased.not.flagged"));
    }
}
