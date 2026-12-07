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

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResultBuilder;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.loanaccount.block.LoanBlockCommandType;
import org.apache.fineract.portfolio.loanaccount.block.LoanBlockSide;
import org.apache.fineract.portfolio.loanaccount.block.LoanBlockStatus;
import org.apache.fineract.portfolio.loanaccount.block.exception.LoanBlockLoanNotFoundException;
import org.apache.fineract.portfolio.loanaccount.block.exception.LoanBlockStateException;
import org.apache.fineract.portfolio.loanaccount.block.service.LoanBlockStore.LoanFacts;
import org.apache.fineract.portfolio.loanaccount.block.service.LoanBlockStore.StandingBlock;
import org.apache.fineract.useradministration.domain.AppUser;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class LoanBlockWritePlatformServiceImpl implements LoanBlockWritePlatformService {

    static final String REPLACED_BY_MANUAL_BLOCK = "Replaced by a block placed by a person";

    private final PlatformSecurityContext context;
    private final LoanBlockStore store;
    private final LoanBlockCommandValidator validator;

    @Transactional
    @Override
    public CommandProcessingResult apply(final LoanBlockCommandType type, final Long loanId, final JsonCommand command) {
        final AppUser user = this.context.authenticatedUser();
        final String reason = this.validator.validateAndExtractReason(type, command.json());

        final LoanFacts loan = this.store.findLoan(loanId, user.getOffice().getHierarchy())
                .orElseThrow(() -> new LoanBlockLoanNotFoundException(loanId));

        final List<StandingBlock> standing = this.store.standingBlocks(loanId);
        final LocalDate today = DateUtils.getBusinessLocalDate();
        final OffsetDateTime now = DateUtils.getAuditOffsetDateTime();

        final boolean changed = type.isBlocking() ? block(type, loan, standing, reason, today, now, user.getId())
                : unblock(type, standing, reason, today, now, user.getId());
        if (!changed) {
            final String what = describe(type.getSides());
            throw type.isBlocking() ? LoanBlockStateException.alreadyBlocked(loanId, what)
                    : LoanBlockStateException.notBlocked(loanId, what);
        }

        return new CommandProcessingResultBuilder() //
                .withCommandId(command.commandId()) //
                .withEntityId(loanId) //
                .withLoanId(loanId) //
                .withClientId(loan.clientId()) //
                .withGroupId(loan.groupId()) //
                .withOfficeId(loan.officeId()) //
                .with(changes(standing, this.store.standingBlocks(loanId))) //
                .build();
    }

    /**
     * Blocks each side the command names that a person has not already blocked. A side the arrears rule blocked is
     * taken over: the rule's block is released and a manual one put in its place, so the rule will not lift it when the
     * arrears clear.
     */
    private boolean block(final LoanBlockCommandType type, final LoanFacts loan, final List<StandingBlock> standing, final String reason,
            final LocalDate today, final OffsetDateTime now, final Long userId) {
        if (loan.isClosedRejectedOrWithdrawn()) {
            throw LoanBlockStateException.closedLoan(loan.loanId());
        }
        boolean changed = false;
        for (final LoanBlockSide side : type.getSides()) {
            final StandingBlock current = find(standing, side);
            if (current != null && !current.automatic()) {
                continue;
            }
            if (current != null) {
                this.store.release(current.id(), REPLACED_BY_MANUAL_BLOCK, today, now, userId);
            }
            try {
                this.store.insert(loan.loanId(), side, false, reason, today, now, userId);
            } catch (final DuplicateKeyException e) {
                // another request blocked this side between our read and our insert
                throw LoanBlockStateException.alreadyBlocked(loan.loanId(), describe(List.of(side)), e);
            }
            changed = true;
        }
        return changed;
    }

    /** Lifts each side the command names that is blocked, whoever or whatever blocked it. */
    private boolean unblock(final LoanBlockCommandType type, final List<StandingBlock> standing, final String reason, final LocalDate today,
            final OffsetDateTime now, final Long userId) {
        boolean changed = false;
        for (final LoanBlockSide side : type.getSides()) {
            final StandingBlock current = find(standing, side);
            if (current != null && this.store.release(current.id(), reason, today, now, userId) > 0) {
                changed = true;
            }
        }
        return changed;
    }

    private static StandingBlock find(final List<StandingBlock> standing, final LoanBlockSide side) {
        return standing.stream().filter(block -> block.side() == side).findFirst().orElse(null);
    }

    private static boolean isBlocked(final List<StandingBlock> standing, final LoanBlockSide side) {
        return find(standing, side) != null;
    }

    private static String describe(final List<LoanBlockSide> sides) {
        if (sides.size() > 1) {
            return "debits and credits";
        }
        return sides.get(0) == LoanBlockSide.DEBIT ? "debits" : "credits";
    }

    /** What the command changed, for the audit row: the sides whose state moved, and the loan's block status after. */
    private static Map<String, Object> changes(final List<StandingBlock> before, final List<StandingBlock> after) {
        final Map<String, Object> changes = new LinkedHashMap<>(3);
        final boolean debitAfter = isBlocked(after, LoanBlockSide.DEBIT);
        final boolean creditAfter = isBlocked(after, LoanBlockSide.CREDIT);
        if (isBlocked(before, LoanBlockSide.DEBIT) != debitAfter || wasTakenOver(before, after, LoanBlockSide.DEBIT)) {
            changes.put("debitBlocked", debitAfter);
        }
        if (isBlocked(before, LoanBlockSide.CREDIT) != creditAfter || wasTakenOver(before, after, LoanBlockSide.CREDIT)) {
            changes.put("creditBlocked", creditAfter);
        }
        changes.put("status", LoanBlockStatus.of(debitAfter, creditAfter).toData());
        return changes;
    }

    private static boolean wasTakenOver(final List<StandingBlock> before, final List<StandingBlock> after, final LoanBlockSide side) {
        final StandingBlock was = find(before, side);
        final StandingBlock is = find(after, side);
        return was != null && is != null && !was.id().equals(is.id());
    }
}
