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
package org.apache.fineract.portfolio.savings.mandate.service;

import java.math.BigDecimal;
import java.time.LocalDate;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.portfolio.savings.domain.SavingsAccount;
import org.apache.fineract.portfolio.savings.mandate.domain.MandateRule;
import org.apache.fineract.portfolio.savings.mandate.domain.MandateRule.Refusal;
import org.apache.fineract.portfolio.savings.mandate.exception.SavingsMandateNotSatisfiedException;
import org.apache.fineract.portfolio.savings.mandate.service.SavingsMandateStore.MandateRow;
import org.springframework.stereotype.Component;

/**
 * Refuses a debit of a savings account with an operating mandate unless the people who signed for it are enough (rows
 * 50, 52, 67). Called from the one place every savings debit passes through, so no route around it: a teller
 * withdrawal, a transfer, a closure that pays the balance out, a standing instruction, an interoperation transfer or a
 * loan repayment taken from the account. Only the commands a person instructs carry signatures
 * ({@link SavingsSignatures}); the rest are refused on a governed account. An account with no mandate is not checked.
 */
@Component
@RequiredArgsConstructor
public class SavingsMandateGuard {

    private final SavingsMandateStore store;

    public void check(final SavingsAccount account, final BigDecimal amount, final LocalDate transactionDate) {
        if (account.getId() == null) {
            return;
        }
        final MandateRow row = this.store.mandate(account.getId()).orElse(null);
        if (row == null) {
            return;
        }
        final Refusal refusal = MandateRule.check(row.mandate(), this.store.activeParties(account.getId()), amount, transactionDate,
                SavingsSignatures.current(), this.store::displayName);
        if (refusal != null) {
            throw new SavingsMandateNotSatisfiedException(account.getId(), refusal);
        }
    }

    /** A standing instruction debits with no one signing, so an account with a mandate cannot have one. */
    public void refuseStandingInstruction(final Long savingsAccountId) {
        if (this.store.mandate(savingsAccountId).isPresent()) {
            throw new GeneralPlatformDomainRuleException("error.msg.savingsaccount.mandate.no.standing.instruction",
                    "Savings account " + savingsAccountId + " has an operating mandate, so it cannot fund a standing instruction: "
                            + "each debit needs the people who signed for it.",
                    savingsAccountId);
        }
    }
}
