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
package org.apache.fineract.portfolio.accountalert.service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.infrastructure.security.service.OfficeScope;
import org.apache.fineract.portfolio.accountalert.data.AccountAlertData;
import org.apache.fineract.portfolio.accountalert.data.AccountConditionData;
import org.apache.fineract.portfolio.accountalert.data.ActiveAlertsData;
import org.apache.fineract.portfolio.accountalert.exception.AccountAlertNotFoundException;
import org.apache.fineract.portfolio.accountalert.service.AccountAlertStore.TargetFacts;
import org.apache.fineract.portfolio.accountalert.service.AccountAlertStore.Targets;
import org.apache.fineract.portfolio.client.exception.ClientNotFoundException;
import org.apache.fineract.portfolio.loanaccount.exception.LoanNotFoundException;
import org.apache.fineract.portfolio.savings.exception.SavingsAccountNotFoundException;
import org.springframework.stereotype.Service;

/**
 * What a teller sees before acting (row 136). Every read is limited to the user's office and the offices under it: an
 * alert, client or account outside them is not found.
 */
@Service
@RequiredArgsConstructor
public class AccountAlertReadService {

    private final AccountAlertStore store;
    private final OfficeScope officeScope;

    public AccountAlertData visible(final Long alertId) {
        final AccountAlertData alert = this.store.findOne(alertId, DateUtils.getBusinessLocalDate())
                .orElseThrow(() -> new AccountAlertNotFoundException(alertId));
        if (!this.officeScope.sees(alert.officeId())) {
            throw new AccountAlertNotFoundException(alertId);
        }
        return alert;
    }

    public List<AccountAlertData> list(final Long clientId, final Long savingsId, final Long loanId, final String status, final int limit,
            final int offset) {
        return this.store.find(clientId, savingsId, loanId, status, limit, offset, this.officeScope.pattern(),
                DateUtils.getBusinessLocalDate());
    }

    /** The client, account or loan (exactly one given), when the user's offices see it. */
    public TargetFacts visibleTarget(final Long clientId, final Long savingsId, final Long loanId) {
        if (clientId != null) {
            final TargetFacts facts = this.store.clientFacts(clientId).orElseThrow(() -> new ClientNotFoundException(clientId));
            if (!this.officeScope.sees(facts.officeId())) {
                throw new ClientNotFoundException(clientId);
            }
            return facts;
        }
        if (savingsId != null) {
            final TargetFacts facts = this.store.savingsFacts(savingsId).orElseThrow(() -> new SavingsAccountNotFoundException(savingsId));
            if (!this.officeScope.sees(facts.officeId())) {
                throw new SavingsAccountNotFoundException(savingsId);
            }
            return facts;
        }
        final TargetFacts facts = this.store.loanFacts(loanId).orElseThrow(() -> new LoanNotFoundException(loanId));
        if (!this.officeScope.sees(facts.officeId())) {
            throw new LoanNotFoundException(loanId);
        }
        return facts;
    }

    /**
     * The alerts in effect on the client, account or loan and on everyone and everything around it, each with when the
     * user last acknowledged it, and the special conditions read live.
     */
    public ActiveAlertsData active(final Long clientId, final Long savingsId, final Long loanId, final Long userId) {
        final TargetFacts facts = visibleTarget(clientId, savingsId, loanId);
        final Targets targets = clientId != null ? this.store.forClient(clientId)
                : savingsId != null ? this.store.forSavings(savingsId, facts.holderClientId())
                        : this.store.forLoan(loanId, facts.holderClientId());
        final LocalDate today = DateUtils.getBusinessLocalDate();
        final List<AccountAlertData> alerts = this.store.inEffect(targets, today);
        final OptionalInt minutes = this.store.acknowledgementMinutes();
        final Map<Long, LocalDateTime> acknowledged = this.store.lastAcknowledged(alerts.stream().map(AccountAlertData::id).toList(),
                userId);
        final LocalDateTime now = AccountAlertStore.now();
        final List<AccountAlertData> seen = alerts.stream().map(alert -> {
            final LocalDateTime at = acknowledged.get(alert.id());
            final boolean needs = minutes.isPresent() && alert.requiresAcknowledgement()
                    && (at == null || at.isBefore(now.minusMinutes(minutes.getAsInt())));
            return alert.forViewer(at, needs);
        }).toList();
        final List<AccountConditionData> conditions = this.store.conditions(targets, clientId != null);
        return new ActiveAlertsData(clientId, savingsId, loanId, seen, conditions,
                seen.stream().anyMatch(a -> Boolean.TRUE.equals(a.needsYourAcknowledgement())),
                minutes.isPresent() ? minutes.getAsInt() : null);
    }
}
