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

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.OptionalInt;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.commands.domain.CommandSource;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.portfolio.accountalert.exception.AlertAcknowledgementRequiredException;
import org.apache.fineract.portfolio.accountalert.service.AccountAlertStore.Targets;
import org.apache.fineract.useradministration.domain.AppUser;
import org.springframework.stereotype.Component;

/**
 * Refuses a cash posting at the counter until the teller has read the alerts that require it (row 136): a cash deposit
 * or withdrawal on a savings account, or a cash loan repayment, while an alert in effect on the account, its holder or
 * anyone else on it requires acknowledgement and the user who made the posting has not acknowledged it (for its current
 * revision) in the minutes before. Cash: the payment type is a cash one, or none is given (the teller module's rule).
 * Postings by another channel (the app's wallet payment type, a transfer) are not held. For a posting approved by a
 * checker, the maker is the one who must have acknowledged: they were at the counter.
 */
@Component
@RequiredArgsConstructor
public class AccountAlertGuard {

    /** How much later than the posting an acknowledgement may be stamped: two instances' clocks can differ a little. */
    static final long CLOCK_SLACK_SECONDS = 60;

    private final AccountAlertStore store;

    public void check(final CommandSource commandSource, final JsonCommand command) {
        // cheapest first: most commands are not postings, and the app's postings are not cash
        if (!heldPosting(commandSource.getEntityName(), commandSource.getActionName())) {
            return;
        }
        final AppUser maker = commandSource.getMaker();
        if (maker == null || maker.getId() == null) {
            return;
        }
        final OptionalInt minutes = this.store.acknowledgementMinutes();
        if (minutes.isEmpty() || !cash(command)) {
            return;
        }
        final Targets targets = targets(commandSource.getEntityName(), commandSource.getActionName(), command);
        if (targets == null) {
            return;
        }
        final LocalDateTime madeAt = commandSource.getMadeOnDate() == null ? AccountAlertStore.now()
                : commandSource.getMadeOnDate().withOffsetSameInstant(ZoneOffset.UTC).toLocalDateTime();
        final List<Long> waiting = this.store.unacknowledged(targets, DateUtils.getBusinessLocalDate(), maker.getId(),
                madeAt.minusMinutes(minutes.getAsInt()), madeAt.plusSeconds(CLOCK_SLACK_SECONDS));
        if (!waiting.isEmpty()) {
            throw new AlertAcknowledgementRequiredException(waiting, minutes.getAsInt());
        }
    }

    /** A cash deposit or withdrawal on a savings account, or a loan repayment. */
    static boolean heldPosting(final String entity, final String action) {
        if (entity == null || action == null) {
            return false;
        }
        return (("SAVINGSACCOUNT".equals(entity) || "RECURRINGDEPOSITACCOUNT".equals(entity))
                && ("DEPOSIT".equals(action) || "WITHDRAWAL".equals(action))) || ("LOAN".equals(entity) && "REPAYMENT".equals(action));
    }

    /** What the posting is on, with everyone around it; null when it is not a posting this guard holds. */
    Targets targets(final String entity, final String action, final JsonCommand command) {
        if (entity == null || action == null) {
            return null;
        }
        if (("SAVINGSACCOUNT".equals(entity) || "RECURRINGDEPOSITACCOUNT".equals(entity))
                && ("DEPOSIT".equals(action) || "WITHDRAWAL".equals(action))) {
            final Long savingsId = command.getSavingsId() != null ? command.getSavingsId() : command.entityId();
            if (savingsId == null) {
                return null;
            }
            return this.store.savingsFacts(savingsId).map(facts -> this.store.forSavings(savingsId, facts.holderClientId())).orElse(null);
        }
        if ("LOAN".equals(entity) && "REPAYMENT".equals(action)) {
            final Long loanId = command.getLoanId() != null ? command.getLoanId() : command.entityId();
            if (loanId == null) {
                return null;
            }
            return this.store.loanFacts(loanId).map(facts -> this.store.forLoan(loanId, facts.holderClientId())).orElse(null);
        }
        return null;
    }

    private boolean cash(final JsonCommand command) {
        final Long paymentTypeId = command.longValueOfParameterNamed("paymentTypeId");
        return paymentTypeId == null || this.store.isCashPaymentType(paymentTypeId);
    }
}
