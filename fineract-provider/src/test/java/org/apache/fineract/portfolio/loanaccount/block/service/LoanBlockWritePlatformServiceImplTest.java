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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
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
import org.apache.fineract.infrastructure.core.data.EnumOptionData;
import org.apache.fineract.infrastructure.core.domain.FineractPlatformTenant;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.organisation.office.domain.Office;
import org.apache.fineract.portfolio.loanaccount.block.LoanBlockCommandType;
import org.apache.fineract.portfolio.loanaccount.block.LoanBlockSide;
import org.apache.fineract.portfolio.loanaccount.block.exception.LoanBlockLoanNotFoundException;
import org.apache.fineract.portfolio.loanaccount.block.exception.LoanBlockStateException;
import org.apache.fineract.portfolio.loanaccount.block.service.LoanBlockStore.LoanFacts;
import org.apache.fineract.portfolio.loanaccount.block.service.LoanBlockStore.StandingBlock;
import org.apache.fineract.useradministration.domain.AppUser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.dao.DuplicateKeyException;

/**
 * Which blocks a command places and lifts, and what it refuses. The SQL itself is covered by
 * LoanBlockSqlPostgreSQLTest.
 */
class LoanBlockWritePlatformServiceImplTest {

    private static final Long LOAN = 31L;
    private static final Long USER = 9L;
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 7);
    private static final String REASON = "Fraud investigation, case 2026-114";
    private static final LoanFacts ACTIVE_LOAN = new LoanFacts(LOAN, "000000031", 300, 5L, null, 2L);

    private LoanBlockStore store;
    private LoanBlockCommandValidator validator;
    private JsonCommand command;
    private LoanBlockWritePlatformServiceImpl underTest;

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

        this.store = mock(LoanBlockStore.class);
        when(this.store.findLoan(LOAN, ".2.")).thenReturn(Optional.of(ACTIVE_LOAN));
        when(this.store.release(anyLong(), any(), any(), any(), any())).thenReturn(1);

        this.validator = mock(LoanBlockCommandValidator.class);
        when(this.validator.validateAndExtractReason(any(), any())).thenReturn(REASON);

        this.command = mock(JsonCommand.class);
        this.underTest = new LoanBlockWritePlatformServiceImpl(context, this.store, this.validator);
    }

    @AfterEach
    void tearDown() {
        ThreadLocalContextUtil.reset();
    }

    @Test
    void blockDebitBlocksTheDebitSideOnly() {
        standing(List.of(), List.of(new StandingBlock(1L, LoanBlockSide.DEBIT, false)));

        final CommandProcessingResult result = this.underTest.apply(LoanBlockCommandType.BLOCK_DEBIT, LOAN, this.command);

        verify(this.store).insert(eq(LOAN), eq(LoanBlockSide.DEBIT), eq(false), eq(REASON), eq(TODAY), any(), eq(USER));
        verify(this.store, never()).insert(eq(LOAN), eq(LoanBlockSide.CREDIT), anyBoolean(), any(), any(), any(), any());
        assertThat(result.getLoanId()).isEqualTo(LOAN);
        assertThat(result.getClientId()).isEqualTo(5L);
        assertThat(result.getOfficeId()).isEqualTo(2L);
        assertThat(result.getChanges()).containsEntry("debitBlocked", true).doesNotContainKey("creditBlocked");
        assertThat(((EnumOptionData) result.getChanges().get("status")).getId()).isEqualTo(600L);
    }

    @Test
    void blockBlocksOnlyTheSideThatIsNotBlockedYet() {
        standing(List.of(new StandingBlock(1L, LoanBlockSide.DEBIT, false)),
                List.of(new StandingBlock(1L, LoanBlockSide.DEBIT, false), new StandingBlock(2L, LoanBlockSide.CREDIT, false)));

        final CommandProcessingResult result = this.underTest.apply(LoanBlockCommandType.BLOCK, LOAN, this.command);

        verify(this.store).insert(eq(LOAN), eq(LoanBlockSide.CREDIT), eq(false), eq(REASON), eq(TODAY), any(), eq(USER));
        verify(this.store, never()).insert(eq(LOAN), eq(LoanBlockSide.DEBIT), anyBoolean(), any(), any(), any(), any());
        verify(this.store, never()).release(anyLong(), any(), any(), any(), any());
        assertThat(result.getChanges()).containsEntry("creditBlocked", true).doesNotContainKey("debitBlocked");
        assertThat(((EnumOptionData) result.getChanges().get("status")).getId()).isEqualTo(400L);
    }

    @Test
    void aBlockThatWouldChangeNothingIsRefusedAndWritesNothing() {
        standing(List.of(new StandingBlock(1L, LoanBlockSide.DEBIT, false), new StandingBlock(2L, LoanBlockSide.CREDIT, false)), List.of());

        assertThatThrownBy(() -> this.underTest.apply(LoanBlockCommandType.BLOCK, LOAN, this.command))
                .isInstanceOf(LoanBlockStateException.class).hasMessageContaining("already blocked for debits and credits");

        verify(this.store, never()).insert(anyLong(), any(), anyBoolean(), any(), any(), any(), any());
        verify(this.store, never()).release(anyLong(), any(), any(), any(), any());
    }

    @Test
    void aManualBlockTakesOverAnAutomaticOne() {
        standing(List.of(new StandingBlock(1L, LoanBlockSide.DEBIT, true)), List.of(new StandingBlock(7L, LoanBlockSide.DEBIT, false)));

        final CommandProcessingResult result = this.underTest.apply(LoanBlockCommandType.BLOCK_DEBIT, LOAN, this.command);

        // released first: the unique key allows one standing block per side
        final InOrder order = inOrder(this.store);
        order.verify(this.store).release(eq(1L), eq(LoanBlockWritePlatformServiceImpl.REPLACED_BY_MANUAL_BLOCK), eq(TODAY), any(),
                eq(USER));
        order.verify(this.store).insert(eq(LOAN), eq(LoanBlockSide.DEBIT), eq(false), eq(REASON), eq(TODAY), any(), eq(USER));
        // still blocked, but by a person now: reported as a change
        assertThat(result.getChanges()).containsEntry("debitBlocked", true);
    }

    @Test
    void unblockLiftsEverySideThatIsBlockedWhoeverBlockedIt() {
        standing(List.of(new StandingBlock(1L, LoanBlockSide.DEBIT, true), new StandingBlock(2L, LoanBlockSide.CREDIT, false)), List.of());

        final CommandProcessingResult result = this.underTest.apply(LoanBlockCommandType.UNBLOCK, LOAN, this.command);

        verify(this.store).release(eq(1L), eq(REASON), eq(TODAY), any(), eq(USER));
        verify(this.store).release(eq(2L), eq(REASON), eq(TODAY), any(), eq(USER));
        assertThat(result.getChanges()).containsEntry("debitBlocked", false).containsEntry("creditBlocked", false);
        assertThat(((EnumOptionData) result.getChanges().get("status")).getId()).isZero();
    }

    @Test
    void unblockDebitLeavesTheCreditBlockStanding() {
        standing(List.of(new StandingBlock(1L, LoanBlockSide.DEBIT, false), new StandingBlock(2L, LoanBlockSide.CREDIT, false)),
                List.of(new StandingBlock(2L, LoanBlockSide.CREDIT, false)));

        final CommandProcessingResult result = this.underTest.apply(LoanBlockCommandType.UNBLOCK_DEBIT, LOAN, this.command);

        verify(this.store).release(eq(1L), eq(REASON), eq(TODAY), any(), eq(USER));
        verify(this.store, never()).release(eq(2L), any(), any(), any(), any());
        assertThat(result.getChanges()).containsEntry("debitBlocked", false).doesNotContainKey("creditBlocked");
        assertThat(((EnumOptionData) result.getChanges().get("status")).getId()).isEqualTo(500L);
    }

    @Test
    void unblockingASideThatIsNotBlockedIsRefused() {
        standing(List.of(new StandingBlock(2L, LoanBlockSide.CREDIT, false)), List.of());

        assertThatThrownBy(() -> this.underTest.apply(LoanBlockCommandType.UNBLOCK_DEBIT, LOAN, this.command))
                .isInstanceOf(LoanBlockStateException.class).hasMessageContaining("not blocked for debits");

        verify(this.store, never()).release(anyLong(), any(), any(), any(), any());
    }

    @Test
    void aBlockAnotherRequestHasJustReleasedCountsAsNotBlocked() {
        standing(List.of(new StandingBlock(1L, LoanBlockSide.DEBIT, false)), List.of());
        when(this.store.release(eq(1L), any(), any(), any(), any())).thenReturn(0);

        assertThatThrownBy(() -> this.underTest.apply(LoanBlockCommandType.UNBLOCK_DEBIT, LOAN, this.command))
                .isInstanceOf(LoanBlockStateException.class);
    }

    @Test
    void aClosedLoanCannotBeBlockedButCanBeUnblocked() {
        when(this.store.findLoan(LOAN, ".2.")).thenReturn(Optional.of(new LoanFacts(LOAN, "000000031", 600, 5L, null, 2L)));
        standing(List.of(new StandingBlock(1L, LoanBlockSide.DEBIT, false)), List.of());

        assertThatThrownBy(() -> this.underTest.apply(LoanBlockCommandType.BLOCK_CREDIT, LOAN, this.command))
                .isInstanceOf(LoanBlockStateException.class).hasMessageContaining("closed, rejected or withdrawn");
        verify(this.store, never()).insert(anyLong(), any(), anyBoolean(), any(), any(), any(), any());

        standing(List.of(new StandingBlock(1L, LoanBlockSide.DEBIT, false)), List.of());
        this.underTest.apply(LoanBlockCommandType.UNBLOCK_DEBIT, LOAN, this.command);
        verify(this.store).release(eq(1L), eq(REASON), eq(TODAY), any(), eq(USER));
    }

    @Test
    void aLoanOutsideTheCallersOfficesIsNotFound() {
        when(this.store.findLoan(LOAN, ".2.")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> this.underTest.apply(LoanBlockCommandType.BLOCK, LOAN, this.command))
                .isInstanceOf(LoanBlockLoanNotFoundException.class);

        verify(this.store, never()).standingBlocks(anyLong());
        verify(this.store, never()).insert(anyLong(), any(), anyBoolean(), any(), any(), any(), any());
    }

    @Test
    void losingARaceToBlockTheSameSideIsAnAlreadyBlockedRefusal() {
        standing(List.of(), List.of());
        doThrow(new DuplicateKeyException("uk_m_loan_block_one_active_per_side")).when(this.store).insert(eq(LOAN), eq(LoanBlockSide.DEBIT),
                anyBoolean(), any(), any(), any(), any());

        // the database's refusal is kept as the cause, and stays out of the message arguments a client is shown
        assertThatThrownBy(() -> this.underTest.apply(LoanBlockCommandType.BLOCK_DEBIT, LOAN, this.command))
                .isInstanceOfSatisfying(LoanBlockStateException.class, e -> {
                    assertThat(e.getGlobalisationMessageCode()).isEqualTo("error.msg.loan.block.already.blocked");
                    assertThat(e).hasMessageContaining("already blocked for debits").hasCauseInstanceOf(DuplicateKeyException.class);
                    assertThat(e.getDefaultUserMessageArgs()).containsExactly(LOAN, "debits");
                });
    }

    @Test
    void theReasonIsValidatedBeforeTheLoanIsRead() {
        when(this.validator.validateAndExtractReason(any(), any())).thenThrow(new IllegalStateException("no reason"));

        assertThatThrownBy(() -> this.underTest.apply(LoanBlockCommandType.BLOCK, LOAN, this.command))
                .isInstanceOf(IllegalStateException.class);

        verify(this.store, never()).findLoan(anyLong(), any());
    }

    /** The standing blocks the service reads before it acts, and the ones it reads back for its answer. */
    private void standing(final List<StandingBlock> before, final List<StandingBlock> after) {
        when(this.store.standingBlocks(LOAN)).thenReturn(before).thenReturn(after);
    }
}
