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
package org.apache.fineract.portfolio.creditarrangement;

import java.math.BigDecimal;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.commands.domain.CommandSource;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.portfolio.client.identity.ClientIdentityGuard;
import org.apache.fineract.portfolio.loanaccount.servicing.LoanServicingGuard;
import org.apache.fineract.portfolio.savings.overdraft.OverdraftFacilityService;
import org.apache.fineract.portfolio.savings.pricing.WithdrawalLimitService;
import org.springframework.stereotype.Component;

/**
 * Rules on credit that bind whoever posts, checked as a command takes effect (from the posting guard, inside the
 * command's transaction, so a refusal undoes it): a loan drawing on a credit arrangement is approved or disbursed only
 * within it, a loan meets its product's security cover and cost cap ({@link LoanServicingGuard}), a debit keeps within
 * the account's withdrawal limits, and an account whose overdraft facility has expired is not left overdrawn by a
 * debit.
 */
@Component
@RequiredArgsConstructor
public class CreditGuard {

    private static final Set<String> LOAN_DRAWS = Set.of("APPROVE", "DISBURSE", "DISBURSETOSAVINGS", "DISBURSEWITHOUTAUTODOWNPAYMENT");

    private final CreditArrangementStore store;
    private final CreditArrangementService arrangements;
    private final OverdraftFacilityService overdrafts;
    private final WithdrawalLimitService withdrawalLimits;
    private final LoanServicingGuard loanServicing;
    private final ClientIdentityGuard clientIdentity;

    public void check(final CommandSource commandSource, final JsonCommand command, final CommandProcessingResult result) {
        final String entity = commandSource.getEntityName();
        final String action = commandSource.getActionName();
        if (entity == null || action == null) {
            return;
        }
        this.clientIdentity.check(entity, action, command, result);
        this.loanServicing.check(entity, action, command);
        if ("LOAN".equals(entity) && LOAN_DRAWS.contains(action)) {
            final Long loanId = command.getLoanId() != null ? command.getLoanId() : command.entityId();
            this.store.arrangementOfLoan(loanId).ifPresent(id -> this.arrangements.requireRoomFor(id, DateUtils.getBusinessLocalDate(),
                    "APPROVE".equals(action) ? "be approved" : "be disbursed"));
            return;
        }
        final Long debited = debitedSavings(entity, action, command, result);
        if (debited != null) {
            this.withdrawalLimits.requireWithin(debited, debitedAmount(entity, command, result));
            this.overdrafts.requireNotOverdrawnAfterExpiry(debited);
        }
    }

    /** How much a debiting command takes from the savings account. */
    static BigDecimal debitedAmount(final String entity, final JsonCommand command, final CommandProcessingResult result) {
        return switch (entity) {
            case "SAVINGSACCOUNT" -> command.bigDecimalValueOfParameterNamed("transactionAmount");
            case "ACCOUNTTRANSFER" -> command.bigDecimalValueOfParameterNamed("transferAmount");
            case "FXCONVERSION" ->
                result != null && result.getChanges() != null && result.getChanges().get("fromAmount") instanceof BigDecimal a ? a : null;
            default -> null;
        };
    }

    /** The savings account a command debits on a person's instruction, if it does. */
    static Long debitedSavings(final String entity, final String action, final JsonCommand command, final CommandProcessingResult result) {
        switch (entity) {
            case "SAVINGSACCOUNT" -> {
                return "WITHDRAWAL".equals(action) ? (command.getSavingsId() != null ? command.getSavingsId() : command.entityId()) : null;
            }
            case "ACCOUNTTRANSFER" -> {
                if (!"CREATE".equals(action) || !Integer.valueOf(2).equals(command.integerValueOfParameterNamed("fromAccountType"))) {
                    return null;
                }
                return command.longValueOfParameterNamed("fromAccountId");
            }
            case "FXCONVERSION" -> {
                if (!"CREATE".equals(action) || result == null || result.getChanges() == null) {
                    return null;
                }
                return result.getChanges().get("fromSavingsId") instanceof Long id ? id : null;
            }
            default -> {
                return null;
            }
        }
    }
}
