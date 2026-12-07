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
package org.apache.fineract.organisation.teller.day.service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.accounting.common.AccountingConstants.FinancialActivity;
import org.apache.fineract.accounting.glaccount.domain.GLAccount;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResultBuilder;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.organisation.teller.day.TillDayCommandType;
import org.apache.fineract.organisation.teller.day.TillDayStatus;
import org.apache.fineract.organisation.teller.day.exception.TillDayNotFoundException;
import org.apache.fineract.organisation.teller.day.exception.TillDayStateException;
import org.apache.fineract.organisation.teller.day.service.TillDayCommandValidator.CloseRequest;
import org.apache.fineract.organisation.teller.day.service.TillDayCommandValidator.OpenRequest;
import org.apache.fineract.organisation.teller.day.service.TillDayStore.BalanceFacts;
import org.apache.fineract.organisation.teller.day.service.TillDayStore.DayFacts;
import org.apache.fineract.organisation.teller.exception.CashierNotFoundException;
import org.apache.fineract.organisation.teller.limit.service.TellerCashPositionReader;
import org.apache.fineract.organisation.teller.limit.service.TellerLimitStore;
import org.apache.fineract.organisation.teller.transfer.service.CashTransferJournal;
import org.apache.fineract.organisation.teller.transfer.service.CashTransferJournal.Line;
import org.apache.fineract.organisation.teller.transfer.service.CashTransferStore;
import org.apache.fineract.organisation.teller.transfer.service.CashTransferStore.TillFacts;
import org.apache.fineract.useradministration.domain.AppUser;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * A till's working day. The cashier opens it, and ends it by counting the cash. A count that agrees with what the till
 * should hold closes the day. One that does not waits for someone else, who either authorises the shortage or excess,
 * which is then booked so the till holds what was counted, or sends the count back.
 */
@Service
@RequiredArgsConstructor
public class TillDayWritePlatformServiceImpl implements TillDayWritePlatformService {

    /** Who may decide on a difference may also count a till's cash when its cashier is not there to. */
    static final String AUTHORISE_PERMISSION = "AUTHORISE_TILLDAY";

    private final PlatformSecurityContext context;
    private final TillDayStore store;
    private final TellerLimitStore tellerStore;
    private final CashTransferStore transferStore;
    private final TellerCashPositionReader positionReader;
    private final CashTransferJournal journal;
    private final TillDayCommandValidator validator;

    // ---- opening ---------------------------------------------------------------------------------------------------

    @Transactional
    @Override
    public CommandProcessingResult open(final JsonCommand command) {
        final AppUser user = this.context.authenticatedUser();
        final OpenRequest request = this.validator.validateOpen(command.json());
        final TillFacts till = this.transferStore.findTill(request.cashierId())
                .orElseThrow(() -> new CashierNotFoundException(request.cashierId()));
        if (!worksTill(user, till.cashierId())) {
            throw TillDayStateException.notOwnTill(till.cashierId());
        }

        // one request at a time for this till: what it has is read, and its day written, under its lock
        this.tellerStore.lockCashier(till.cashierId());
        final LocalDate today = DateUtils.getBusinessLocalDate();
        final Optional<DayFacts> existing = this.store.findDayOn(till.cashierId(), today);
        if (existing.isPresent()) {
            throw TillDayStateException.alreadyExists(existing.get().id(), today, existing.get().status().getCode());
        }
        // start of day: the day before is finished first, whichever till it was worked on
        final Optional<DayFacts> unclosed = this.store.unclosedDayOfStaff(till.staffId());
        if (unclosed.isPresent()) {
            throw TillDayStateException.previousNotClosed(unclosed.get().id(), unclosed.get().businessDate());
        }

        final Long dayId = this.store.insertDay(till.cashierId(), till.tellerId(), till.officeId(), till.staffId(), today, user.getId(),
                DateUtils.getAuditOffsetDateTime(), request.note());
        final Map<String, Object> opening = new LinkedHashMap<>();
        for (final String currencyCode : this.transferStore.organisationCurrencies()) {
            final BigDecimal held = this.positionReader.netCash(till.cashierId(), currencyCode);
            this.store.insertOpening(dayId, currencyCode, held);
            opening.put(currencyCode, plain(held));
        }

        final Map<String, Object> changes = new LinkedHashMap<>(3);
        changes.put("status", TillDayStatus.OPEN.getCode());
        changes.put("businessDate", today.toString());
        changes.put("openingCash", opening);
        return new CommandProcessingResultBuilder() //
                .withCommandId(command.commandId()) //
                .withEntityId(dayId) //
                .withSubEntityId(till.cashierId()) //
                .withOfficeId(till.officeId()) //
                .with(changes) //
                .build();
    }

    // ---- counting --------------------------------------------------------------------------------------------------

    @Transactional
    @Override
    public CommandProcessingResult close(final Long dayId, final JsonCommand command) {
        final AppUser user = this.context.authenticatedUser();
        final DayFacts day = visible(dayId, user);
        final List<String> organisationCurrencies = this.transferStore.organisationCurrencies();
        final CloseRequest request = this.validator.validateClose(command.json(), organisationCurrencies);
        if (day.status() != TillDayStatus.OPEN) {
            throw TillDayStateException.notOpen(dayId, day.status().getCode());
        }
        // the cashier working the till, or someone who may decide on differences, on their behalf
        if (!worksTill(user, day.cashierId()) && user.hasNotPermissionForAnyOf("ALL_FUNCTIONS", AUTHORISE_PERMISSION)) {
            throw TillDayStateException.notAllowedToClose(dayId);
        }

        this.tellerStore.lockCashier(day.cashierId());
        // everything the till started is finished first
        final int inTransit = this.transferStore.countInTransitOfTill(day.cashierId());
        final int waitingApprovals = this.tellerStore.countWaitingApprovals(day.cashierId());
        final int awaitingApproval = this.store.countCommandsAwaitingApproval(day.staffId());
        if (inTransit > 0 || waitingApprovals > 0 || awaitingApproval > 0) {
            throw TillDayStateException.unfinishedBusiness(dayId, inTransit, waitingApprovals, awaitingApproval);
        }

        // every currency the organisation works in, and any the day was opened in
        final Set<String> currencies = new LinkedHashSet<>(organisationCurrencies);
        this.store.balances(dayId).forEach(balance -> currencies.add(balance.currencyCode()));
        final Map<String, Object> differences = new LinkedHashMap<>();
        boolean agrees = true;
        for (final String currencyCode : currencies) {
            final BigDecimal expected = this.positionReader.netCash(day.cashierId(), currencyCode);
            BigDecimal declared = request.declared().get(currencyCode);
            if (declared == null) {
                // a currency the till holds nothing in need not be counted; one it holds cash in must be
                if (expected.signum() != 0) {
                    throw TillDayCommandValidator.currencyNotCounted(currencyCode);
                }
                declared = BigDecimal.ZERO;
            }
            final BigDecimal difference = declared.subtract(expected);
            this.store.saveCount(dayId, currencyCode, expected, declared, difference);
            if (difference.signum() != 0) {
                agrees = false;
                differences.put(currencyCode, plain(difference));
            }
        }

        final TillDayStatus status = agrees ? TillDayStatus.CLOSED : TillDayStatus.AWAITING_AUTHORISATION;
        if (this.store.endCount(dayId, status, user.getId(), DateUtils.getAuditOffsetDateTime(), request.note()) == 0) {
            throw TillDayStateException.notOpen(dayId, standing(day));
        }

        final Map<String, Object> changes = new LinkedHashMap<>(2);
        changes.put("status", status.getCode());
        if (!agrees) {
            changes.put("differences", differences);
        }
        return new CommandProcessingResultBuilder() //
                .withCommandId(command.commandId()) //
                .withEntityId(dayId) //
                .withSubEntityId(day.cashierId()) //
                .withOfficeId(day.officeId()) //
                .with(changes) //
                .build();
    }

    // ---- deciding on a difference ----------------------------------------------------------------------------------

    @Transactional
    @Override
    public CommandProcessingResult decide(final TillDayCommandType type, final Long dayId, final JsonCommand command) {
        final AppUser user = this.context.authenticatedUser();
        final DayFacts day = visible(dayId, user);
        final String note = this.validator.validateDecision(type, command.json());
        if (day.status() != TillDayStatus.AWAITING_AUTHORISATION) {
            throw TillDayStateException.notAwaitingAuthorisation(dayId, day.status().getCode());
        }
        // not the person who counted, and not the cashier whose till it is
        if (user.getId().equals(day.closedBy()) || (user.getStaffId() != null && user.getStaffId().equals(day.staffId()))) {
            throw TillDayStateException.ownCount(dayId);
        }

        final OffsetDateTime now = DateUtils.getAuditOffsetDateTime();
        final TillDayStatus status = type == TillDayCommandType.AUTHORISE ? TillDayStatus.CLOSED : TillDayStatus.OPEN;
        final List<BalanceFacts> balances = this.store.balances(dayId);
        if (this.store.decide(dayId, status, user.getId(), now, note) == 0) {
            throw TillDayStateException.notAwaitingAuthorisation(dayId, standing(day));
        }

        final Map<String, Object> changes = new LinkedHashMap<>(2);
        changes.put("status", status.getCode());
        if (type == TillDayCommandType.AUTHORISE) {
            changes.put("booked", book(day, balances));
        } else {
            this.store.clearCount(dayId);
        }
        return new CommandProcessingResultBuilder() //
                .withCommandId(command.commandId()) //
                .withEntityId(dayId) //
                .withSubEntityId(day.cashierId()) //
                .withOfficeId(day.officeId()) //
                .with(changes) //
                .build();
    }

    /**
     * Books each currency's authorised difference, in the till's office: a shortage out of the tellers' cash into the
     * shortage account, an excess into the tellers' cash from the excess account. The till's own record moves by the
     * same amount, so from here on it holds what was counted.
     *
     * @return what was booked, by currency: negative for a shortage, positive for an excess
     */
    private Map<String, Object> book(final DayFacts day, final List<BalanceFacts> balances) {
        final Map<String, Object> booked = new LinkedHashMap<>();
        final LocalDate businessDate = DateUtils.getBusinessLocalDate();
        for (final BalanceFacts balance : balances) {
            final BigDecimal difference = balance.difference();
            if (difference == null || difference.signum() == 0) {
                continue;
            }
            final boolean shortage = difference.signum() < 0;
            final BigDecimal amount = difference.abs();
            final GLAccount tellerCash = this.journal.account(FinancialActivity.CASH_AT_TELLER);
            final List<Line> lines = new ArrayList<>(2);
            if (shortage) {
                lines.add(Line.debit(this.journal.account(FinancialActivity.CASH_SHORTAGE), amount));
                lines.add(Line.credit(tellerCash, amount));
            } else {
                lines.add(Line.debit(tellerCash, amount));
                lines.add(Line.credit(this.journal.account(FinancialActivity.CASH_EXCESS), amount));
            }
            final String what = "Till day " + day.id() + (shortage ? " cash shortage" : " cash excess");
            this.journal.post(journalId(day.id(), balance.currencyCode()), day.officeId(), businessDate, balance.currencyCode(), what, null,
                    lines);
            this.store.insertCashierTransaction(day.cashierId(),
                    shortage ? TillDayStore.CASHIER_TXN_CASH_OUT : TillDayStore.CASHIER_TXN_CASH_IN, amount, businessDate,
                    DateUtils.getLocalDateTimeOfSystem(), day.id(), what, balance.currencyCode());
            booked.put(balance.currencyCode(), plain(difference));
        }
        return booked;
    }

    /** The ledger transaction a day's authorised difference in one currency is booked under. */
    public static String journalId(final Long dayId, final String currencyCode) {
        return "TD" + dayId + "-" + currencyCode;
    }

    // ---- shared ----------------------------------------------------------------------------------------------------

    /** A day in an office that is not the caller's, or one under it, does not exist for them. */
    private DayFacts visible(final Long dayId, final AppUser user) {
        return this.store.findDay(dayId).filter(day -> day.within(user.getOffice().getHierarchy()))
                .orElseThrow(() -> new TillDayNotFoundException(dayId));
    }

    /** How the day stands now, for a request that found it changed under it. */
    private String standing(final DayFacts day) {
        return this.store.findDay(day.id()).map(current -> current.status().getCode()).orElse(day.status().getCode());
    }

    private boolean worksTill(final AppUser user, final Long cashierId) {
        if (user.getStaffId() == null) {
            return false;
        }
        final OffsetDateTime tenantNow = DateUtils.getOffsetDateTimeOfTenant(ChronoUnit.SECONDS);
        return this.tellerStore.worksTill(user.getStaffId(), cashierId, tenantNow.toLocalDate(), tenantNow.toLocalTime());
    }

    private static String plain(final BigDecimal amount) {
        return amount.stripTrailingZeros().toPlainString();
    }
}
