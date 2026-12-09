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
import static org.apache.fineract.portfolio.creditarrangement.CreditJson.has;
import static org.apache.fineract.portfolio.creditarrangement.CreditJson.number;
import static org.apache.fineract.portfolio.creditarrangement.CreditJson.text;
import static org.apache.fineract.portfolio.creditarrangement.CreditJson.throwIf;

import com.google.gson.JsonElement;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResultBuilder;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.organisation.monetary.domain.MonetaryCurrency;
import org.apache.fineract.portfolio.creditarrangement.CreditJson;
import org.apache.fineract.portfolio.loanaccount.domain.Loan;
import org.apache.fineract.portfolio.loanaccount.domain.LoanCharge;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepaymentScheduleInstallment;
import org.apache.fineract.portfolio.loanaccount.exception.LoanNotFoundException;
import org.apache.fineract.portfolio.loanproduct.exception.LoanProductNotFoundException;
import org.springframework.stereotype.Service;

/**
 * A cap on what a loan may cost its borrower (an in-duplum style rule): interest, fees and penalties together, net of
 * what was waived or written off, may not pass a percent of the principal. A loan whose schedule and charges already
 * pass the cap is refused approval and disbursement; a charge that would take an active loan past it is refused; and
 * the overdue penalty step stops adding penalties once the cap is reached. Loans past their cap (a percentage or
 * recurring penalty can take a loan past it by that one penalty) are listed so the excess can be waived.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LoanCostCapService {

    private static final String RESOURCE = "loancostcap";
    private static final Set<String> SUPPORTED = Set.of("capPercent", "note");
    private static final BigDecimal MAX_PERCENT = new BigDecimal("1000");
    private static final int MAX_NOTE = 500;

    private final LoanServicingStore store;
    private final FromJsonHelper fromJsonHelper;
    private final PlatformSecurityContext context;

    public CommandProcessingResult setCap(final JsonCommand command) {
        final Long productId = command.entityId();
        final JsonElement element = CreditJson.parse(this.fromJsonHelper, command.json(), SUPPORTED);
        final List<ApiParameterError> errors = new ArrayList<>();
        BigDecimal cap = null;
        if (!has(element, "capPercent")) {
            errors.add(fail(RESOURCE, "capPercent", "required", "capPercent is required.", null));
        } else {
            cap = number(element, "capPercent");
            if (cap == null || cap.signum() <= 0 || cap.compareTo(MAX_PERCENT) > 0 || cap.scale() > 4) {
                errors.add(fail(RESOURCE, "capPercent", "invalid", "capPercent must be a percent above 0 and at most 1000.", cap));
            }
        }
        final String note = text(element, "note");
        if (note != null && note.length() > MAX_NOTE) {
            errors.add(fail(RESOURCE, "note", "too.long", "The note is at most " + MAX_NOTE + " characters.", note.length()));
        }
        throwIf(errors);
        this.store.lockProduct(productId);
        this.store.productName(productId).orElseThrow(() -> new LoanProductNotFoundException(productId));
        this.store.upsertCostCap(productId, cap, note, this.context.authenticatedUser().getId());
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("capPercent", cap);
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(productId).withProductId(productId)
                .with(changes).build();
    }

    public CommandProcessingResult deleteCap(final JsonCommand command) {
        final Long productId = command.entityId();
        this.store.lockProduct(productId);
        this.store.productName(productId).orElseThrow(() -> new LoanProductNotFoundException(productId));
        if (this.store.deleteCostCap(productId) == 0) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.cost.cap.no.cap", "This product has no cost cap.", productId);
        }
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(productId).withProductId(productId)
                .build();
    }

    public Map<String, Object> capView(final Long productId) {
        final String name = this.store.productName(productId).orElseThrow(() -> new LoanProductNotFoundException(productId));
        final Map<String, Object> view = new LinkedHashMap<>();
        view.put("productId", productId);
        view.put("productName", name);
        view.put("cap", this.store.costCap(productId).orElse(null));
        return view;
    }

    /** The loan's cost against its product's cap; the cap fields are null when the product has none. */
    public Map<String, Object> loanView(final Long loanId) {
        final LoanServicingStore.Loan loan = this.store.loan(loanId).orElseThrow(() -> new LoanNotFoundException(loanId));
        final LoanServicingStore.Charged charged = this.store.charged(loanId);
        final Optional<LoanServicingStore.CostCap> cap = this.store.costCap(loan.productId());
        final SecurityCover.Cost cost = new SecurityCover.Cost(loan.principal(), charged.interest(), charged.fees(), charged.penalties(),
                cap.map(LoanServicingStore.CostCap::capPercent).orElse(null));
        final Map<String, Object> view = new LinkedHashMap<>();
        view.put("loanId", loanId);
        view.put("accountNo", loan.accountNo());
        view.put("currencyCode", loan.currencyCode());
        view.put("principal", loan.principal());
        view.put("interest", charged.interest());
        view.put("fees", charged.fees());
        view.put("penalties", charged.penalties());
        view.put("charged", cost.total());
        view.put("capPercent", cost.capPercent());
        view.put("cap", cap.isPresent() ? cost.cap() : null);
        view.put("room", cap.isPresent() ? cost.room() : null);
        view.put("over", cap.isPresent() ? cost.total().subtract(cost.cap()).max(BigDecimal.ZERO) : null);
        return view;
    }

    public List<LoanServicingStore.OverCap> overCap(final Long productId, final Integer limit, final String officePattern) {
        return this.store.overCap(productId, limit == null ? 200 : limit, officePattern);
    }

    /**
     * Refuses a loan whose interest, fees and penalties pass its product's cap. Only a loan with a principal to measure
     * against is checked: a pending loan by its approved (else proposed) principal, an active loan by what was
     * disbursed.
     */
    public void requireWithinCap(final Long loanId, final String doing) {
        final LoanServicingStore.Loan loan = this.store.loan(loanId).orElseThrow(() -> new LoanNotFoundException(loanId));
        final Optional<LoanServicingStore.CostCap> cap = this.store.costCap(loan.productId());
        if (cap.isEmpty() || loan.principal().signum() <= 0) {
            return;
        }
        final LoanServicingStore.Charged charged = this.store.charged(loanId);
        final SecurityCover.Cost cost = new SecurityCover.Cost(loan.principal(), charged.interest(), charged.fees(), charged.penalties(),
                cap.get().capPercent());
        if (cost.over()) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.cost.cap.exceeded",
                    "The loan cannot " + doing + ": its interest, fees and penalties (" + cost.total().toPlainString() + ") would pass its "
                            + "product's cost cap of " + cost.cap().toPlainString() + ".",
                    loanId, cost.total(), cost.cap(), cost.total().subtract(cost.cap()));
        }
    }

    /**
     * For the overdue penalty step: what the loan may still be charged before its cap, from the loan as it stands in
     * memory (so penalties added earlier in the same run count); empty when its product has no cap.
     */
    public Optional<BigDecimal> room(final Loan loan) {
        final Optional<LoanServicingStore.CostCap> cap = this.store.costCap(loan.getLoanProduct().getId());
        if (cap.isEmpty()) {
            return Optional.empty();
        }
        final MonetaryCurrency currency = loan.getCurrency();
        BigDecimal interest = BigDecimal.ZERO;
        for (final LoanRepaymentScheduleInstallment installment : loan.getRepaymentScheduleInstallments()) {
            interest = interest.add(installment.getInterestCharged(currency).getAmount())
                    .subtract(installment.getInterestWaived(currency).getAmount())
                    .subtract(installment.getInterestWrittenOff(currency).getAmount());
        }
        BigDecimal fees = BigDecimal.ZERO;
        BigDecimal penalties = BigDecimal.ZERO;
        for (final LoanCharge charge : loan.getActiveCharges()) {
            final BigDecimal net = charge.getAmount(currency).getAmount().subtract(charge.getAmountWaived(currency).getAmount())
                    .subtract(charge.getAmountWrittenOff(currency).getAmount());
            if (charge.isPenaltyCharge()) {
                penalties = penalties.add(net);
            } else {
                fees = fees.add(net);
            }
        }
        final BigDecimal principal = loan.getDisbursedAmount();
        return Optional.of(
                new SecurityCover.Cost(principal == null ? BigDecimal.ZERO : principal, interest, fees, penalties, cap.get().capPercent())
                        .room());
    }
}
