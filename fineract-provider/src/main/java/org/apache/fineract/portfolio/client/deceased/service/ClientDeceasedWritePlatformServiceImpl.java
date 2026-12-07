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

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResultBuilder;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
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
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Places, corrects and removes the deceased flag on a client.
 *
 * Flagging stops the accounts the client has, in the flag's own transaction:
 *
 * Every savings, fixed deposit and recurring deposit account that is not finished is fully blocked, with the block
 * savings accounts already have, so every deposit and withdrawal on it is refused by whatever route it comes: the API,
 * a transfer, a standing instruction, a closure that pays the balance out. What the account held before is recorded.
 *
 * Every loan that is not finished has its debits blocked: nothing more is disbursed or refunded. Its credits stay open
 * on purpose, so that the estate, an insurer or a guarantor can still repay it. A debit block the arrears rule placed
 * is replaced by the flag's own, so the rule does not lift it when the arrears clear; one a person placed is left as it
 * is and is not the flag's to lift.
 *
 * Removing the flag undoes exactly what the flag did and still stands. An account a person unblocked meanwhile (to pay
 * out the estate) stays unblocked, and a block a person placed stays placed.
 */
@Service
@RequiredArgsConstructor
public class ClientDeceasedWritePlatformServiceImpl implements ClientDeceasedWritePlatformService {

    /**
     * The reason written on every block a flag places. It is fixed, and it is how the flag's own savings block is told
     * from one a person placed, so it must never change once a cell has flagged a client.
     */
    public static final String BLOCK_REASON = "Client flagged as deceased";
    static final String REPLACED_BY_DECEASED_FLAG = "Replaced by the block of the deceased flag on the client";
    static final String FLAG_REMOVED = "The deceased flag on the client was removed";

    private final PlatformSecurityContext context;
    private final ClientDeceasedStore store;
    private final LoanBlockStore loanBlockStore;
    private final ClientDeceasedCommandValidator validator;

    @Transactional
    @Override
    public CommandProcessingResult flag(final Long clientId, final JsonCommand command) {
        final AppUser user = this.context.authenticatedUser();
        final ClientFacts client = findClient(clientId, user);
        final LocalDate today = DateUtils.getBusinessLocalDate();
        final FlagRequest request = this.validator.validateFlag(command.json(), today, client.dateOfBirth());

        this.store.lockClientForFlagChange(clientId);
        if (this.store.standingFlag(clientId).isPresent()) {
            throw ClientDeceasedStateException.alreadyFlagged(clientId);
        }
        final OffsetDateTime now = DateUtils.getAuditOffsetDateTime();
        final Long flagId;
        try {
            flagId = this.store.insertFlag(clientId, request.dateOfDeath(), request.note(), today, now, user.getId());
        } catch (final DuplicateKeyException e) {
            // only reachable where the row lock did not serialise two flag commands
            throw ClientDeceasedStateException.alreadyFlagged(clientId, e);
        }

        final int savingsBlocked = blockSavings(flagId, clientId);
        final int loansBlocked = blockLoanDebits(flagId, clientId, today, now, user.getId());

        final Map<String, Object> changes = new LinkedHashMap<>(5);
        changes.put("deceased", true);
        if (request.dateOfDeath() != null) {
            changes.put(ClientDeceasedCommandValidator.DATE_OF_DEATH,
                    command.stringValueOfParameterNamed(ClientDeceasedCommandValidator.DATE_OF_DEATH));
        }
        changes.put(ClientDeceasedCommandValidator.NOTE, request.note());
        changes.put("savingsAccountsBlocked", savingsBlocked);
        changes.put("loansBlocked", loansBlocked);
        return result(command, client, changes);
    }

    @Transactional
    @Override
    public CommandProcessingResult update(final Long clientId, final JsonCommand command) {
        final AppUser user = this.context.authenticatedUser();
        final ClientFacts client = findClient(clientId, user);
        final UpdateRequest request = this.validator.validateUpdate(command.json(), DateUtils.getBusinessLocalDate(),
                client.dateOfBirth());

        this.store.lockClientForFlagChange(clientId);
        final StandingFlag flag = this.store.standingFlag(clientId).orElseThrow(() -> ClientDeceasedStateException.notFlagged(clientId));

        final LocalDate dateOfDeath = request.hasDateOfDeath() ? request.dateOfDeath() : flag.dateOfDeath();
        final String note = request.hasNote() ? request.note() : flag.note();

        final Map<String, Object> changes = new LinkedHashMap<>(2);
        if (!Objects.equals(dateOfDeath, flag.dateOfDeath())) {
            changes.put(ClientDeceasedCommandValidator.DATE_OF_DEATH,
                    command.stringValueOfParameterNamed(ClientDeceasedCommandValidator.DATE_OF_DEATH));
        }
        if (!Objects.equals(note, flag.note())) {
            changes.put(ClientDeceasedCommandValidator.NOTE, note);
        }
        if (!changes.isEmpty()) {
            this.store.updateFlag(flag.id(), dateOfDeath, note);
        }
        return result(command, client, changes);
    }

    @Transactional
    @Override
    public CommandProcessingResult unflag(final Long clientId, final JsonCommand command) {
        final AppUser user = this.context.authenticatedUser();
        final ClientFacts client = findClient(clientId, user);
        final String reason = this.validator.validateUnflag(command.json());

        this.store.lockClientForFlagChange(clientId);
        final StandingFlag flag = this.store.standingFlag(clientId).orElseThrow(() -> ClientDeceasedStateException.notFlagged(clientId));

        final LocalDate today = DateUtils.getBusinessLocalDate();
        final OffsetDateTime now = DateUtils.getAuditOffsetDateTime();
        int savingsUnblocked = 0;
        int loansUnblocked = 0;
        for (final FlaggedAccount account : this.store.flaggedAccounts(flag.id())) {
            if (account.type() == ClientDeceasedAccountType.SAVINGS) {
                final int prior = account.priorSubStatus() == null ? 0 : account.priorSubStatus();
                savingsUnblocked += this.store.restoreSavings(account.accountId(), prior, account.priorReasonForBlock(), BLOCK_REASON);
            } else if (account.loanBlockId() != null) {
                loansUnblocked += this.loanBlockStore.release(account.loanBlockId(), FLAG_REMOVED, today, now, user.getId());
            }
        }
        if (this.store.removeFlag(flag.id(), reason, today, now, user.getId()) == 0) {
            throw ClientDeceasedStateException.notFlagged(clientId);
        }

        final Map<String, Object> changes = new LinkedHashMap<>(4);
        changes.put("deceased", false);
        changes.put(ClientDeceasedCommandValidator.REASON_FOR_UNFLAG, reason);
        changes.put("savingsAccountsUnblocked", savingsUnblocked);
        changes.put("loansUnblocked", loansUnblocked);
        return result(command, client, changes);
    }

    private ClientFacts findClient(final Long clientId, final AppUser user) {
        return this.store.findClient(clientId, user.getOffice().getHierarchy()).orElseThrow(() -> new ClientNotFoundException(clientId));
    }

    private int blockSavings(final Long flagId, final Long clientId) {
        final List<SavingsToBlock> accounts = this.store.lockSavingsToBlock(clientId);
        for (final SavingsToBlock account : accounts) {
            this.store.blockSavings(account.id(), BLOCK_REASON);
            this.store.recordSavings(flagId, account);
        }
        return accounts.size();
    }

    private int blockLoanDebits(final Long flagId, final Long clientId, final LocalDate today, final OffsetDateTime now,
            final Long userId) {
        int blocked = 0;
        for (final Long loanId : this.store.openLoanIds(clientId)) {
            final StandingBlock current = standingDebitBlock(loanId);
            if (current != null && !current.automatic()) {
                // a person blocked it already: it is stopped, and that block is theirs to lift, not the flag's
                continue;
            }
            if (current != null) {
                this.loanBlockStore.release(current.id(), REPLACED_BY_DECEASED_FLAG, today, now, userId);
            }
            try {
                this.loanBlockStore.insert(loanId, LoanBlockSide.DEBIT, false, BLOCK_REASON, today, now, userId);
            } catch (final DuplicateKeyException e) {
                // someone blocked this loan between our read and our insert; the whole command rolls back
                throw ClientDeceasedStateException.accountsChanged(clientId, e);
            }
            final StandingBlock placed = standingDebitBlock(loanId);
            this.store.recordLoan(flagId, loanId, placed == null ? null : placed.id());
            blocked++;
        }
        return blocked;
    }

    private StandingBlock standingDebitBlock(final Long loanId) {
        return this.loanBlockStore.standingBlocks(loanId).stream().filter(block -> block.side() == LoanBlockSide.DEBIT).findFirst()
                .orElse(null);
    }

    private static CommandProcessingResult result(final JsonCommand command, final ClientFacts client,
            final Map<String, Object> changes) {
        return new CommandProcessingResultBuilder() //
                .withCommandId(command.commandId()) //
                .withEntityId(client.clientId()) //
                .withClientId(client.clientId()) //
                .withOfficeId(client.officeId()) //
                .with(changes) //
                .build();
    }
}
