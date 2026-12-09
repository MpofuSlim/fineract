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
package org.apache.fineract.portfolio.loanaccount.servicing;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.springframework.stereotype.Component;

/**
 * Loan rules checked as a command takes effect, inside its transaction (so a refusal undoes it): a loan is approved and
 * disbursed only with the security cover its product requires and within its product's cost cap, and a charge is added
 * only within the cap. A loan whose product has neither rule is left alone; otherwise the command's changes are flushed
 * first, so the checks read the loan as it now stands.
 */
@Component
@RequiredArgsConstructor
public class LoanServicingGuard {

    private static final Set<String> DISBURSE = Set.of("DISBURSE", "DISBURSETOSAVINGS", "DISBURSEWITHOUTAUTODOWNPAYMENT");

    private final LoanServicingStore store;
    private final SecurityCoverService securityCover;
    private final LoanCostCapService costCaps;

    @PersistenceContext
    private EntityManager entityManager;

    public void check(final String entity, final String action, final JsonCommand command) {
        if ("LOAN".equals(entity) && ("APPROVE".equals(action) || DISBURSE.contains(action))) {
            final String doing = "APPROVE".equals(action) ? "be approved" : "be disbursed";
            final Long loanId = command.getLoanId() != null ? command.getLoanId() : command.entityId();
            final Long productId = productOf(loanId);
            if (productId == null || !this.store.hasLoanRules(productId)) {
                return;
            }
            flush();
            this.securityCover.requireCover(loanId, doing);
            this.costCaps.requireWithinCap(loanId, doing);
        } else if ("LOANCHARGE".equals(entity) && "CREATE".equals(action) && command.getLoanId() != null) {
            final Long productId = productOf(command.getLoanId());
            if (productId != null && this.store.hasLoanRules(productId)) {
                flush();
                this.costCaps.requireWithinCap(command.getLoanId(), "take this charge");
            }
        }
    }

    private Long productOf(final Long loanId) {
        return loanId == null ? null : this.store.productOfLoan(loanId).orElse(null);
    }

    private void flush() {
        if (this.entityManager != null && this.entityManager.isJoinedToTransaction()) {
            this.entityManager.flush();
        }
    }
}
