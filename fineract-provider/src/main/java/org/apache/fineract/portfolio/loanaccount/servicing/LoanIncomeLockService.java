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

import static org.apache.fineract.portfolio.creditarrangement.CreditJson.fail;
import static org.apache.fineract.portfolio.creditarrangement.CreditJson.text;
import static org.apache.fineract.portfolio.creditarrangement.CreditJson.throwIf;

import com.google.gson.JsonElement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResultBuilder;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.creditarrangement.CreditJson;
import org.apache.fineract.portfolio.loanaccount.exception.LoanNotFoundException;
import org.springframework.stereotype.Service;

/**
 * Locking a loan's income: an officer who judges that a loan's interest will not be collected stops it being earned.
 * The loan is marked non-performing at once, so the accrual job books no more interest or charges on it, and the
 * non-performing job leaves it marked until an officer unlocks it, however its arrears move. Unlocking clears the mark;
 * a loan still in arrears past its product's non-performing days is marked again by the next run of that job. Every
 * lock and unlock is kept with who did it and why.
 */
@Service
@RequiredArgsConstructor
public class LoanIncomeLockService {

    static final int ACTIVE = 300;
    private static final String RESOURCE = "loanincomelock";
    private static final Set<String> SUPPORTED = Set.of("reason");
    private static final int MAX_REASON = 500;

    private final LoanServicingStore store;
    private final FromJsonHelper fromJsonHelper;
    private final PlatformSecurityContext context;

    public CommandProcessingResult lock(final JsonCommand command) {
        final Long loanId = loanId(command);
        final String reason = reason(command);
        this.store.lockLoan(loanId);
        final LoanServicingStore.Loan loan = this.store.loan(loanId).orElseThrow(() -> new LoanNotFoundException(loanId));
        if (loan.status() != ACTIVE) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.income.lock.loan.not.active",
                    "Only an active loan's income can be locked.", loanId);
        }
        if (this.store.openLock(loanId).isPresent()) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.income.lock.already.locked",
                    "This loan's income is already locked.", loanId);
        }
        final Long by = this.context.authenticatedUser().getId();
        this.store.insertLock(loanId, reason, by);
        this.store.setNpa(loanId, true, by);
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("incomeLocked", true);
        changes.put("wasNonPerforming", loan.npa());
        changes.put("reason", reason);
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(loanId).withLoanId(loanId)
                .withOfficeId(loan.officeId()).withClientId(loan.clientId()).with(changes).build();
    }

    public CommandProcessingResult unlock(final JsonCommand command) {
        final Long loanId = loanId(command);
        final String reason = reason(command);
        this.store.lockLoan(loanId);
        final LoanServicingStore.Loan loan = this.store.loan(loanId).orElseThrow(() -> new LoanNotFoundException(loanId));
        final LoanServicingStore.IncomeLock open = this.store.openLock(loanId)
                .orElseThrow(() -> new GeneralPlatformDomainRuleException("error.msg.loan.income.lock.not.locked",
                        "This loan's income is not locked.", loanId));
        final Long by = this.context.authenticatedUser().getId();
        this.store.closeLock(open.id(), reason, by);
        this.store.setNpa(loanId, false, by);
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("incomeLocked", false);
        changes.put("reason", reason);
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(loanId).withLoanId(loanId)
                .withOfficeId(loan.officeId()).withClientId(loan.clientId()).with(changes).build();
    }

    public Map<String, Object> view(final Long loanId) {
        final LoanServicingStore.Loan loan = this.store.loan(loanId).orElseThrow(() -> new LoanNotFoundException(loanId));
        final List<LoanServicingStore.IncomeLock> history = this.store.locks(loanId);
        final Map<String, Object> view = new LinkedHashMap<>();
        view.put("loanId", loanId);
        view.put("accountNo", loan.accountNo());
        view.put("incomeLocked", history.stream().anyMatch(l -> l.unlockedAt() == null));
        view.put("nonPerforming", loan.npa());
        view.put("history", history);
        return view;
    }

    public List<LoanServicingStore.IncomeLock> openLocks(final Long officeId, final Integer limit, final String officePattern) {
        return this.store.openLocks(officeId, limit == null ? 200 : limit, officePattern);
    }

    private static Long loanId(final JsonCommand command) {
        return command.getLoanId() != null ? command.getLoanId() : command.entityId();
    }

    private String reason(final JsonCommand command) {
        final JsonElement element = CreditJson.parse(this.fromJsonHelper, command.json(), SUPPORTED);
        final String reason = text(element, "reason");
        final List<ApiParameterError> errors = new ArrayList<>();
        if (reason == null) {
            errors.add(fail(RESOURCE, "reason", "required", "Give the reason.", null));
        } else if (reason.length() > MAX_REASON) {
            errors.add(fail(RESOURCE, "reason", "too.long", "The reason is at most " + MAX_REASON + " characters.", reason.length()));
        }
        throwIf(errors);
        return reason;
    }
}
