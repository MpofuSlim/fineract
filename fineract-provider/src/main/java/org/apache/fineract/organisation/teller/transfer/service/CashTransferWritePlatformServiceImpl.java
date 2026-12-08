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
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.accounting.common.AccountingConstants.FinancialActivity;
import org.apache.fineract.accounting.glaccount.domain.GLAccount;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResultBuilder;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.organisation.office.exception.OfficeNotFoundException;
import org.apache.fineract.organisation.teller.day.service.TillDayGuard;
import org.apache.fineract.organisation.teller.exception.CashierNotFoundException;
import org.apache.fineract.organisation.teller.limit.exception.TellerCashLimitExceededException;
import org.apache.fineract.organisation.teller.limit.service.TellerCashPositionReader;
import org.apache.fineract.organisation.teller.limit.service.TellerLimitStore;
import org.apache.fineract.organisation.teller.limit.service.TellerLimitStore.Limits;
import org.apache.fineract.organisation.teller.transfer.CashTransferKind;
import org.apache.fineract.organisation.teller.transfer.CashTransferStatus;
import org.apache.fineract.organisation.teller.transfer.exception.CashTransferNotFoundException;
import org.apache.fineract.organisation.teller.transfer.exception.CashTransferStateException;
import org.apache.fineract.organisation.teller.transfer.exception.VaultCashLimitExceededException;
import org.apache.fineract.organisation.teller.transfer.service.CashTransferCommandValidator.DispatchRequest;
import org.apache.fineract.organisation.teller.transfer.service.CashTransferCommandValidator.ReceiveRequest;
import org.apache.fineract.organisation.teller.transfer.service.CashTransferCommandValidator.VaultLimitRequest;
import org.apache.fineract.organisation.teller.transfer.service.CashTransferJournal.Line;
import org.apache.fineract.organisation.teller.transfer.service.CashTransferStore.OfficeFacts;
import org.apache.fineract.organisation.teller.transfer.service.CashTransferStore.TillFacts;
import org.apache.fineract.organisation.teller.transfer.service.CashTransferStore.TransferFacts;
import org.apache.fineract.organisation.teller.transfer.service.CashTransferStore.VaultLimit;
import org.apache.fineract.useradministration.domain.AppUser;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Moves the bank's own cash in two steps. Sending takes the cash out of where it was at once: a till's cash out, or the
 * vault's ledger balance into the cash-in-transit account. It stays in transit until someone else, on the side it was
 * sent to, says it arrived, or the sender takes it back.
 */
@Service
@RequiredArgsConstructor
public class CashTransferWritePlatformServiceImpl implements CashTransferWritePlatformService {

    private final PlatformSecurityContext context;
    private final CashTransferStore store;
    private final TellerLimitStore tellerStore;
    private final TellerCashPositionReader positionReader;
    private final CashTransferCommandValidator validator;
    private final CashTransferJournal journal;
    private final TillDayGuard tillDayGuard;

    // ---- sending ---------------------------------------------------------------------------------------------------

    @Transactional
    @Override
    public CommandProcessingResult dispatch(final String entity, final JsonCommand command) {
        final AppUser user = this.context.authenticatedUser();
        final DispatchRequest request = this.validator.validateDispatch(command.json(), this.store.organisationCurrencies());
        requireEntity(request.kind(), entity);

        final Long officeId;
        final Long transferId;
        if (request.kind().isTill()) {
            final TillFacts from = this.store.findTill(request.fromCashierId())
                    .orElseThrow(() -> new CashierNotFoundException(request.fromCashierId()));
            officeId = from.officeId();
            transferId = sendBetweenTills(user, request, from);
        } else {
            final OfficeFacts from = request.kind().leavesVault() ? office(request.fromOfficeId()) : null;
            final OfficeFacts to = request.kind().entersVault() ? office(request.toOfficeId()) : null;
            // the side that records the sending: the vault the cash leaves or, for cash drawn from a bank, the vault it
            // is for
            final OfficeFacts acting = request.kind() == CashTransferKind.BANK_TO_VAULT ? to : from;
            if (!acting.within(user.getOffice().getHierarchy())) {
                throw new OfficeNotFoundException(acting.officeId());
            }
            officeId = acting.officeId();
            transferId = sendFromOrToVault(user, request, from, to, acting);
        }

        final Map<String, Object> changes = new LinkedHashMap<>(4);
        changes.put("kind", request.kind().getCode());
        changes.put("currencyCode", request.currencyCode());
        changes.put("amount", request.amount());
        changes.put("status", CashTransferStatus.IN_TRANSIT.getCode());
        return new CommandProcessingResultBuilder() //
                .withCommandId(command.commandId()) //
                .withEntityId(transferId) //
                .withOfficeId(officeId) //
                .with(changes) //
                .build();
    }

    private Long sendBetweenTills(final AppUser user, final DispatchRequest request, final TillFacts from) {
        if (request.fromCashierId().equals(request.toCashierId())) {
            throw CashTransferStateException.sameTill(request.fromCashierId());
        }
        final TillFacts to = this.store.findTill(request.toCashierId())
                .orElseThrow(() -> new CashierNotFoundException(request.toCashierId()));
        if (!worksTill(user, from.cashierId())) {
            throw CashTransferStateException.notOwnTill(from.cashierId());
        }
        if (!from.officeId().equals(to.officeId())) {
            throw CashTransferStateException.otherOffice(from.cashierId(), to.cashierId());
        }
        final LocalDate tenantDate = DateUtils.getLocalDateOfTenant();
        if (!to.covers(tenantDate)) {
            throw CashTransferStateException.tillNotAllocatedToday(to.cashierId(), tenantDate);
        }

        // both tills' rows, lower id first, so two transfers between the same two tills cannot wait on each other
        this.tellerStore.lockCashier(Math.min(from.cashierId(), to.cashierId()));
        this.tellerStore.lockCashier(Math.max(from.cashierId(), to.cashierId()));
        // a till whose day has been counted neither sends cash nor is sent any
        this.tillDayGuard.checkNotClosed(from.cashierId());
        this.tillDayGuard.checkNotClosed(to.cashierId());

        final String currencyCode = request.currencyCode();
        final BigDecimal held = this.positionReader.netCash(from.cashierId(), currencyCode);
        if (held.compareTo(request.amount()) < 0) {
            throw CashTransferStateException.insufficientCash("till", currencyCode, held, request.amount());
        }
        final BigDecimal limit = this.tellerStore.limitsOf(to.tellerId(), currencyCode).map(Limits::cashLimit).orElse(null);
        if (limit != null) {
            final BigDecimal wouldHold = this.positionReader.netCash(to.cashierId(), currencyCode)
                    .add(this.store.inTransitToTill(to.cashierId(), currencyCode)).add(request.amount());
            if (wouldHold.compareTo(limit) > 0) {
                throw new TellerCashLimitExceededException(to.tellerId(), currencyCode, wouldHold, limit);
            }
        }

        final LocalDate businessDate = DateUtils.getBusinessLocalDate();
        final Long transferId = this.store.insertTransfer(CashTransferKind.TILL_TO_TILL, currencyCode, request.amount(), from.officeId(),
                to.officeId(), from.cashierId(), to.cashierId(), null, null, null, request.note(), businessDate, user.getId(),
                DateUtils.getAuditOffsetDateTime());
        // the cash has left the drawer: the sender's till is down by it from now
        this.store.insertCashierTransaction(from.cashierId(), CashTransferStore.CASHIER_TXN_CASH_OUT, request.amount(), businessDate,
                DateUtils.getLocalDateTimeOfSystem(), transferId, tillNote("Cash transfer " + transferId + " to till ", to.tellerName()),
                currencyCode);
        return transferId;
    }

    private Long sendFromOrToVault(final AppUser user, final DispatchRequest request, final OfficeFacts from, final OfficeFacts to,
            final OfficeFacts acting) {
        final CashTransferKind kind = request.kind();
        if (from != null && to != null && from.officeId().equals(to.officeId())) {
            throw CashTransferStateException.sameOffice(from.officeId());
        }
        final GLAccount vaultAccount = this.journal.account(FinancialActivity.CASH_AT_MAINVAULT);
        final GLAccount transitAccount = this.journal.account(FinancialActivity.CASH_IN_TRANSIT);
        final GLAccount bankAccount = kind.hasBankAccount() ? this.journal.bankAccount(request.bankGlAccountId()) : null;

        final String currencyCode = request.currencyCode();
        lockVaults(from, to, currencyCode);
        if (from != null) {
            final BigDecimal held = this.store.ledgerBalance(vaultAccount.getId(), from.officeId(), currencyCode);
            if (held.compareTo(request.amount()) < 0) {
                throw CashTransferStateException.insufficientCash("vault", currencyCode, held, request.amount());
            }
        }
        if (to != null) {
            final BigDecimal limit = this.store.vaultCashLimit(to.officeId(), currencyCode).orElse(null);
            if (limit != null) {
                final BigDecimal wouldHold = this.store.ledgerBalance(vaultAccount.getId(), to.officeId(), currencyCode)
                        .add(this.store.inTransitToVault(to.officeId(), currencyCode)).add(request.amount());
                if (wouldHold.compareTo(limit) > 0) {
                    throw new VaultCashLimitExceededException(to.officeId(), currencyCode, wouldHold, limit);
                }
            }
        }

        final LocalDate businessDate = DateUtils.getBusinessLocalDate();
        final Long transferId = this.store.insertTransfer(kind, currencyCode, request.amount(), from == null ? null : from.officeId(),
                to == null ? null : to.officeId(), null, null, bankAccount == null ? null : bankAccount.getId(), request.reference(),
                request.carrier(), request.note(), businessDate, user.getId(), DateUtils.getAuditOffsetDateTime());

        // out of the vault, or out of the bank account, and into transit
        final GLAccount source = kind == CashTransferKind.BANK_TO_VAULT ? bankAccount : vaultAccount;
        this.journal.post(CashTransferStore.dispatchJournalId(transferId), acting.officeId(), businessDate, currencyCode,
                "Cash transfer " + transferId + " sent", request.reference(),
                List.of(Line.debit(transitAccount, request.amount()), Line.credit(source, request.amount())));
        return transferId;
    }

    // ---- receiving -------------------------------------------------------------------------------------------------

    @Transactional
    @Override
    public CommandProcessingResult receive(final String entity, final Long transferId, final JsonCommand command) {
        final AppUser user = this.context.authenticatedUser();
        final TransferFacts transfer = visible(transferId, user);
        requireEntity(transfer.kind(), entity);
        final ReceiveRequest request = this.validator.validateReceive(command.json());
        requireInTransit(transfer);
        if (user.getId().equals(transfer.sentBy())) {
            throw CashTransferStateException.ownTransfer(transferId);
        }

        final LocalDate businessDate = DateUtils.getBusinessLocalDate();
        final OffsetDateTime now = DateUtils.getAuditOffsetDateTime();
        final BigDecimal received;
        final Long officeId;
        if (transfer.kind().isTill()) {
            if (!worksTill(user, transfer.toCashierId())) {
                throw CashTransferStateException.notOwnTill(transfer.toCashierId());
            }
            if (request.receivedAmount() != null && request.receivedAmount().compareTo(transfer.amount()) != 0) {
                throw CashTransferStateException.tillAmountDiffers(transferId);
            }
            // the till's row, so receiving and a count of that till happen one after the other
            this.tellerStore.lockCashier(transfer.toCashierId());
            this.tillDayGuard.checkNotClosed(transfer.toCashierId());
            received = transfer.amount();
            officeId = transfer.toOfficeId();
            close(transfer, CashTransferStatus.RECEIVED, received, request.note(), user, now, businessDate);
            final String fromTill = this.store.findTill(transfer.fromCashierId()).map(TillFacts::tellerName).orElse(null);
            this.store.insertCashierTransaction(transfer.toCashierId(), CashTransferStore.CASHIER_TXN_CASH_IN, received, businessDate,
                    DateUtils.getLocalDateTimeOfSystem(), transferId, tillNote("Cash transfer " + transferId + " from till ", fromTill),
                    transfer.currencyCode());
        } else {
            // cash banked is confirmed by the office that banked it; anything else by the office it was sent to
            final boolean banked = transfer.kind() == CashTransferKind.VAULT_TO_BANK;
            officeId = banked ? transfer.fromOfficeId() : transfer.toOfficeId();
            final String officeHierarchy = banked ? transfer.fromOfficeHierarchy() : transfer.toOfficeHierarchy();
            if (!TransferFacts.within(officeHierarchy, user.getOffice().getHierarchy())) {
                throw CashTransferStateException.notReceivingSide(transferId);
            }
            received = request.receivedAmount() == null ? transfer.amount() : request.receivedAmount();
            final BigDecimal difference = received.subtract(transfer.amount());
            if (difference.signum() != 0 && request.note() == null) {
                throw CashTransferCommandValidator.noteRequiredForDifference();
            }

            final GLAccount transitAccount = this.journal.account(FinancialActivity.CASH_IN_TRANSIT);
            final GLAccount destination = banked ? this.journal.bankAccount(transfer.bankGlAccountId())
                    : this.journal.account(FinancialActivity.CASH_AT_MAINVAULT);
            final List<Line> lines = new ArrayList<>(3);
            lines.add(Line.debit(destination, received));
            if (difference.signum() < 0) {
                lines.add(Line.debit(this.journal.account(FinancialActivity.CASH_SHORTAGE), difference.negate()));
            } else if (difference.signum() > 0) {
                lines.add(Line.credit(this.journal.account(FinancialActivity.CASH_EXCESS), difference));
            }
            lines.add(Line.credit(transitAccount, transfer.amount()));

            close(transfer, CashTransferStatus.RECEIVED, received, request.note(), user, now, businessDate);
            this.journal.post(CashTransferStore.closeJournalId(transferId, CashTransferStatus.RECEIVED), officeId, businessDate,
                    transfer.currencyCode(), "Cash transfer " + transferId + " received", transfer.reference(), lines);
        }

        final Map<String, Object> changes = new LinkedHashMap<>(2);
        changes.put("status", CashTransferStatus.RECEIVED.getCode());
        changes.put("receivedAmount", received);
        return new CommandProcessingResultBuilder() //
                .withCommandId(command.commandId()) //
                .withEntityId(transferId) //
                .withOfficeId(officeId) //
                .with(changes) //
                .build();
    }

    // ---- cancelling ------------------------------------------------------------------------------------------------

    @Transactional
    @Override
    public CommandProcessingResult cancel(final String entity, final Long transferId, final JsonCommand command) {
        final AppUser user = this.context.authenticatedUser();
        final TransferFacts transfer = visible(transferId, user);
        requireEntity(transfer.kind(), entity);
        final String note = this.validator.validateCancel(command.json());
        requireInTransit(transfer);

        final LocalDate businessDate = DateUtils.getBusinessLocalDate();
        final OffsetDateTime now = DateUtils.getAuditOffsetDateTime();
        final Long officeId;
        if (transfer.kind().isTill()) {
            // the person who sent it, wherever they are now, or whoever works the till it left
            if (!user.getId().equals(transfer.sentBy()) && !worksTill(user, transfer.fromCashierId())) {
                throw CashTransferStateException.notSender(transferId);
            }
            officeId = transfer.fromOfficeId();
            close(transfer, CashTransferStatus.CANCELLED, null, note, user, now, businessDate);
            // back in the drawer it left
            this.store.insertCashierTransaction(transfer.fromCashierId(), CashTransferStore.CASHIER_TXN_CASH_IN, transfer.amount(),
                    businessDate, DateUtils.getLocalDateTimeOfSystem(), transferId, "Cash transfer " + transferId + " cancelled",
                    transfer.currencyCode());
        } else {
            // cash drawn from a bank was recorded by the office it was for; anything else by the office it left
            final boolean fromBank = transfer.kind() == CashTransferKind.BANK_TO_VAULT;
            officeId = fromBank ? transfer.toOfficeId() : transfer.fromOfficeId();
            final String officeHierarchy = fromBank ? transfer.toOfficeHierarchy() : transfer.fromOfficeHierarchy();
            if (!TransferFacts.within(officeHierarchy, user.getOffice().getHierarchy())) {
                throw CashTransferStateException.notSendingSide(transferId);
            }
            final GLAccount transitAccount = this.journal.account(FinancialActivity.CASH_IN_TRANSIT);
            final GLAccount source = fromBank ? this.journal.bankAccount(transfer.bankGlAccountId())
                    : this.journal.account(FinancialActivity.CASH_AT_MAINVAULT);

            close(transfer, CashTransferStatus.CANCELLED, null, note, user, now, businessDate);
            // out of transit and back where it came from
            this.journal.post(CashTransferStore.closeJournalId(transferId, CashTransferStatus.CANCELLED), officeId, businessDate,
                    transfer.currencyCode(), "Cash transfer " + transferId + " cancelled", transfer.reference(),
                    List.of(Line.debit(source, transfer.amount()), Line.credit(transitAccount, transfer.amount())));
        }

        final Map<String, Object> changes = new LinkedHashMap<>(1);
        changes.put("status", CashTransferStatus.CANCELLED.getCode());
        return new CommandProcessingResultBuilder() //
                .withCommandId(command.commandId()) //
                .withEntityId(transferId) //
                .withOfficeId(officeId) //
                .with(changes) //
                .build();
    }

    // ---- vault limits ----------------------------------------------------------------------------------------------

    @Transactional
    @Override
    public CommandProcessingResult updateVaultLimits(final Long officeId, final JsonCommand command) {
        final AppUser user = this.context.authenticatedUser();
        final List<VaultLimitRequest> requested = this.validator.validateVaultLimits(command.json(), this.store.organisationCurrencies());
        final OfficeFacts office = this.store.findOffice(officeId).filter(found -> found.within(user.getOffice().getHierarchy()))
                .orElseThrow(() -> new OfficeNotFoundException(officeId));

        final List<VaultLimit> before = this.store.vaultLimits(officeId);
        final OffsetDateTime now = DateUtils.getAuditOffsetDateTime();
        int changed = this.store.clearVaultLimitsExcept(officeId, requested.stream().map(VaultLimitRequest::currencyCode).toList(), now,
                user.getId());
        for (final VaultLimitRequest limit : requested) {
            final boolean same = before.stream()
                    .anyMatch(one -> one.currencyCode().equals(limit.currencyCode()) && one.cashLimit().compareTo(limit.cashLimit()) == 0);
            if (!same) {
                this.store.saveVaultLimit(officeId, limit.currencyCode(), limit.cashLimit(), now, user.getId());
                changed++;
            }
        }

        final Map<String, Object> changes = new LinkedHashMap<>(2);
        if (changed > 0) {
            // the audit entry holds the limits as they were, beside the request that replaced them
            changes.put("limitsBefore", before.stream().map(one -> describe(one.currencyCode(), one.cashLimit())).toList());
            changes.put("limits", requested.stream().map(one -> describe(one.currencyCode(), one.cashLimit())).toList());
        }
        return new CommandProcessingResultBuilder() //
                .withCommandId(command.commandId()) //
                .withEntityId(office.officeId()) //
                .withOfficeId(office.officeId()) //
                .with(changes) //
                .build();
    }

    private static Map<String, Object> describe(final String currencyCode, final BigDecimal cashLimit) {
        final Map<String, Object> one = new LinkedHashMap<>(2);
        one.put("currencyCode", currencyCode);
        one.put("cashLimit", cashLimit.stripTrailingZeros().toPlainString());
        return one;
    }

    // ---- shared ----------------------------------------------------------------------------------------------------

    private OfficeFacts office(final Long officeId) {
        return this.store.findOffice(officeId).orElseThrow(() -> new OfficeNotFoundException(officeId));
    }

    /** A transfer neither of whose sides is in an office of the caller's does not exist for them. */
    private TransferFacts visible(final Long transferId, final AppUser user) {
        return this.store.findFacts(transferId).filter(transfer -> transfer.visibleTo(user.getOffice().getHierarchy()))
                .orElseThrow(() -> new CashTransferNotFoundException(transferId));
    }

    /** A command allowed on one kind of transfer does nothing to the other kind. */
    private static void requireEntity(final CashTransferKind kind, final String entity) {
        if (!kind.entity().equals(entity)) {
            throw CashTransferStateException.wrongKind(kind.getCode(), entity);
        }
    }

    private static void requireInTransit(final TransferFacts transfer) {
        if (transfer.status() != CashTransferStatus.IN_TRANSIT) {
            throw CashTransferStateException.notInTransit(transfer.id(), transfer.status().getCode());
        }
    }

    /** Ends the transfer, or says how it stands when someone else ended it a moment ago. */
    private void close(final TransferFacts transfer, final CashTransferStatus status, final BigDecimal receivedAmount, final String note,
            final AppUser user, final OffsetDateTime at, final LocalDate date) {
        if (this.store.close(transfer.id(), status, receivedAmount, note, user.getId(), at, date) == 0) {
            final String standing = this.store.findFacts(transfer.id()).map(current -> current.status().getCode())
                    .orElse(transfer.status().getCode());
            throw CashTransferStateException.notInTransit(transfer.id(), standing);
        }
    }

    private boolean worksTill(final AppUser user, final Long cashierId) {
        if (user.getStaffId() == null) {
            return false;
        }
        final OffsetDateTime tenantNow = DateUtils.getOffsetDateTimeOfTenant(ChronoUnit.SECONDS);
        return this.tellerStore.worksTill(user.getStaffId(), cashierId, tenantNow.toLocalDate(), tenantNow.toLocalTime());
    }

    /**
     * Takes the row lock of each vault a transfer touches, the lower office id first, so two transfers cannot wait on
     * each other.
     */
    private void lockVaults(final OfficeFacts from, final OfficeFacts to, final String currencyCode) {
        final List<Long> officeIds = new ArrayList<>(2);
        if (from != null) {
            officeIds.add(from.officeId());
        }
        if (to != null) {
            officeIds.add(to.officeId());
        }
        officeIds.stream().sorted().forEach(officeId -> this.store.lockVault(officeId, currencyCode));
    }

    /** What the till's own row says, kept inside the column's 200 characters. */
    private static String tillNote(final String prefix, final String tellerName) {
        final String note = prefix + (tellerName == null ? "" : tellerName);
        return note.length() <= 200 ? note : note.substring(0, 200);
    }
}
