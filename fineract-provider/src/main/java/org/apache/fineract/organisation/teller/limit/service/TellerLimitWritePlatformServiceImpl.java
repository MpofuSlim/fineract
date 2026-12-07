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
package org.apache.fineract.organisation.teller.limit.service;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResultBuilder;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.organisation.teller.exception.CashierNotFoundException;
import org.apache.fineract.organisation.teller.exception.TellerNotFoundException;
import org.apache.fineract.organisation.teller.limit.TellerLimitApprovalCommandType;
import org.apache.fineract.organisation.teller.limit.TellerLimitApprovalStatus;
import org.apache.fineract.organisation.teller.limit.data.TellerCashLimitData;
import org.apache.fineract.organisation.teller.limit.data.TellerLimitApprovalData;
import org.apache.fineract.organisation.teller.limit.exception.TellerLimitApprovalNotFoundException;
import org.apache.fineract.organisation.teller.limit.exception.TellerLimitApprovalStateException;
import org.apache.fineract.organisation.teller.limit.service.TellerLimitCommandValidator.ApprovalRequest;
import org.apache.fineract.organisation.teller.limit.service.TellerLimitCommandValidator.LimitRequest;
import org.apache.fineract.organisation.teller.limit.service.TellerLimitStore.AccountFacts;
import org.apache.fineract.organisation.teller.limit.service.TellerLimitStore.CashierFacts;
import org.apache.fineract.organisation.teller.limit.service.TellerLimitStore.Limits;
import org.apache.fineract.organisation.teller.limit.service.TellerLimitStore.TellerFacts;
import org.apache.fineract.useradministration.domain.AppUser;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class TellerLimitWritePlatformServiceImpl implements TellerLimitWritePlatformService {

    private final PlatformSecurityContext context;
    private final TellerLimitStore store;
    private final TellerLimitCommandValidator validator;
    private final TellerLimitApprovalValidity validity;

    @Transactional
    @Override
    public CommandProcessingResult updateLimits(final Long tellerId, final JsonCommand command) {
        final AppUser user = this.context.authenticatedUser();
        final List<LimitRequest> requested = this.validator.validateLimits(command.json(), this.store.organisationCurrencies());
        final TellerFacts teller = this.store.findTeller(tellerId, user.getOffice().getHierarchy())
                .orElseThrow(() -> new TellerNotFoundException(tellerId));

        // one request at a time for this till: what it had is read, and what it gets is written, under its lock
        this.store.lockTeller(tellerId);
        final List<TellerCashLimitData> before = this.store.limits(tellerId);
        final OffsetDateTime now = DateUtils.getAuditOffsetDateTime();
        final List<String> kept = requested.stream().map(LimitRequest::currencyCode).toList();
        int changed = this.store.deleteLimitsExcept(tellerId, kept);
        for (final LimitRequest limit : requested) {
            if (!sameAs(before, limit)) {
                this.store.saveLimits(tellerId, limit.currencyCode(), limit.cashLimit(), limit.transactionLimit(), now, user.getId());
                changed++;
            }
        }

        final Map<String, Object> changes = new LinkedHashMap<>(1);
        if (changed > 0) {
            // the audit entry holds the limits as they were, beside the request that replaced them
            changes.put("limitsBefore", describe(before));
            changes.put("limits", describeRequested(requested));
        }
        return new CommandProcessingResultBuilder() //
                .withCommandId(command.commandId()) //
                .withEntityId(tellerId) //
                .withOfficeId(teller.officeId()) //
                .with(changes) //
                .build();
    }

    @Transactional
    @Override
    public CommandProcessingResult requestApproval(final Long tellerId, final Long cashierId, final JsonCommand command) {
        final AppUser user = this.context.authenticatedUser();
        final ApprovalRequest request = this.validator.validateRequest(command.json());
        final CashierFacts cashier = this.store.findCashier(tellerId, cashierId).orElseThrow(() -> new CashierNotFoundException(cashierId));

        // asked for by the person working the till now, and nobody on their behalf: the approval lets their own next
        // transaction through
        final OffsetDateTime tenantNow = DateUtils.getOffsetDateTimeOfTenant(ChronoUnit.SECONDS);
        final Optional<CashierFacts> working = user.getStaffId() == null ? Optional.empty()
                : this.store.workingTill(user.getStaffId(), tenantNow.toLocalDate(), tenantNow.toLocalTime());
        if (working.isEmpty() || !working.get().cashierId().equals(cashierId)) {
            throw TellerLimitApprovalStateException.notOwnTill(cashierId);
        }

        final AccountFacts account = this.store.findAccount(request.type(), request.accountId())
                .orElseThrow(() -> TellerLimitCommandValidator.accountNotFound(request.accountId()));
        final BigDecimal limit = this.store.limitsOf(tellerId, account.currencyCode()).map(Limits::transactionLimit).orElse(null);
        if (limit == null || request.amount().compareTo(limit) <= 0) {
            throw TellerLimitApprovalStateException.notNeeded(tellerId, account.currencyCode());
        }

        // One request at a time for this till, and the one already waiting is looked for before anything is written.
        // Meeting the unique key instead would end the transaction on PostgreSQL, and nothing more could be read in it
        // to say which request is waiting.
        this.store.lockCashier(cashierId);
        final Optional<Long> waiting = this.store.waitingApprovalId(cashierId, request.type(), request.accountId(), request.amount());
        if (waiting.isPresent()) {
            throw TellerLimitApprovalStateException.alreadyRequested(waiting.get());
        }
        final Long approvalId;
        try {
            approvalId = this.store.insertApproval(cashier, request.type(), account, request.amount(), request.note(), user.getId(),
                    DateUtils.getAuditOffsetDateTime());
        } catch (final DuplicateKeyException e) {
            // the unique key is the backstop; nothing more is read after it
            throw TellerLimitApprovalStateException.alreadyRequested(e);
        }

        final Map<String, Object> changes = new LinkedHashMap<>(4);
        changes.put("transactionType", request.type().getCode());
        changes.put("accountId", request.accountId());
        changes.put("currencyCode", account.currencyCode());
        changes.put("amount", request.amount());
        return new CommandProcessingResultBuilder() //
                .withCommandId(command.commandId()) //
                .withEntityId(approvalId) //
                .withSubEntityId(cashierId) //
                .withOfficeId(cashier.officeId()) //
                .with(changes) //
                .build();
    }

    @Transactional
    @Override
    public CommandProcessingResult decide(final TellerLimitApprovalCommandType type, final Long approvalId, final JsonCommand command) {
        final AppUser user = this.context.authenticatedUser();
        final String note = this.validator.validateDecision(type, command.json());
        final OffsetDateTime now = DateUtils.getAuditOffsetDateTime();
        final long validMinutes = this.validity.minutes();

        final TellerLimitApprovalData approval = this.store.findApproval(approvalId, user.getOffice().getHierarchy(), validMinutes, now)
                .orElseThrow(() -> new TellerLimitApprovalNotFoundException(approvalId));
        if (user.getId().equals(approval.getRequestedByUserId())) {
            throw TellerLimitApprovalStateException.ownRequest(approvalId);
        }
        final TellerLimitApprovalStatus decision = type == TellerLimitApprovalCommandType.APPROVE ? TellerLimitApprovalStatus.APPROVED
                : TellerLimitApprovalStatus.REJECTED;
        if (this.store.decide(approvalId, decision, note, user.getId(), now) == 0) {
            // decided already, by this person a moment ago or by someone else: say how it stands now
            final String standing = this.store.findApproval(approvalId, user.getOffice().getHierarchy(), validMinutes, now)
                    .map(current -> current.getStatus().getCode()).orElse(approval.getStatus().getCode());
            throw TellerLimitApprovalStateException.notPending(approvalId, standing);
        }

        final Map<String, Object> changes = new LinkedHashMap<>(2);
        changes.put("status", decision.getCode());
        if (decision == TellerLimitApprovalStatus.APPROVED) {
            changes.put("validUntil", now.plusMinutes(validMinutes).toString());
        }
        return new CommandProcessingResultBuilder() //
                .withCommandId(command.commandId()) //
                .withEntityId(approvalId) //
                .withOfficeId(approval.getOfficeId()) //
                .with(changes) //
                .build();
    }

    private static boolean sameAs(final List<TellerCashLimitData> before, final LimitRequest limit) {
        return before.stream().anyMatch(was -> was.getCurrencyCode().equals(limit.currencyCode())
                && sameAmount(was.getCashLimit(), limit.cashLimit()) && sameAmount(was.getTransactionLimit(), limit.transactionLimit()));
    }

    private static boolean sameAmount(final BigDecimal one, final BigDecimal other) {
        return one == null ? other == null : other != null && one.compareTo(other) == 0;
    }

    private static List<Map<String, Object>> describe(final List<TellerCashLimitData> limits) {
        final List<Map<String, Object>> described = new ArrayList<>(limits.size());
        for (final TellerCashLimitData limit : limits) {
            described.add(row(limit.getCurrencyCode(), limit.getCashLimit(), limit.getTransactionLimit()));
        }
        return described;
    }

    private static List<Map<String, Object>> describeRequested(final List<LimitRequest> limits) {
        final List<Map<String, Object>> described = new ArrayList<>(limits.size());
        for (final LimitRequest limit : limits) {
            described.add(row(limit.currencyCode(), limit.cashLimit(), limit.transactionLimit()));
        }
        return described;
    }

    private static Map<String, Object> row(final String currencyCode, final BigDecimal cashLimit, final BigDecimal transactionLimit) {
        final Map<String, Object> row = new LinkedHashMap<>(3);
        row.put("currencyCode", currencyCode);
        row.put("cashLimit", cashLimit == null ? null : cashLimit.stripTrailingZeros().toPlainString());
        row.put("transactionLimit", transactionLimit == null ? null : transactionLimit.stripTrailingZeros().toPlainString());
        return row;
    }
}
