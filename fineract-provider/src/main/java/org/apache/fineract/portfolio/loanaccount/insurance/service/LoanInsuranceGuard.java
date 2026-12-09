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
package org.apache.fineract.portfolio.loanaccount.insurance.service;

import jakarta.annotation.PostConstruct;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Map;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.event.business.domain.loan.LoanDisbursalBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.loan.LoanUndoDisbursalBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.loan.LoanUndoLastDisbursalBusinessEvent;
import org.apache.fineract.infrastructure.event.business.service.BusinessEventNotifierService;
import org.apache.fineract.portfolio.loanaccount.domain.Loan;
import org.apache.fineract.portfolio.loanaccount.insurance.service.LoanInsuranceStore.OfferedInsurance;
import org.springframework.stereotype.Component;

/**
 * Ties loan insurance to the loan's life (row 183). Every route to a disbursal announces it as a business event inside
 * its own transaction, so a refusal here rolls the disbursal back.
 * <ul>
 * <li>Before a disbursal: a loan product that requires an insurance refuses to disburse a loan without its premium
 * charge, and a loan carrying a premium charge must have the premium booked to the insurer's payable account (else the
 * premium would land somewhere a remittance cannot pay it from).</li>
 * <li>After a disbursal: the loan gets a policy for each active insurance whose premium charge it carries, covering
 * what was disbursed until maturity. A later tranche raises the cover.</li>
 * <li>Undoing the disbursal: refused while a claim waits for the insurer's decision. Otherwise the policies go, unless
 * a claim was made on one or premium on one was paid over: those are cancelled and stay on record.</li>
 * <li>Undoing the last tranche: the cover goes back to what is still disbursed.</li>
 * </ul>
 */
@Component
@RequiredArgsConstructor
public class LoanInsuranceGuard {

    private final BusinessEventNotifierService businessEventNotifierService;
    private final LoanInsuranceStore store;

    @PostConstruct
    public void registerListeners() {
        this.businessEventNotifierService.addPreBusinessEventListener(LoanDisbursalBusinessEvent.class,
                event -> beforeDisbursal(event.get()));
        this.businessEventNotifierService.addPostBusinessEventListener(LoanDisbursalBusinessEvent.class,
                event -> afterDisbursal(event.get()));
        this.businessEventNotifierService.addPreBusinessEventListener(LoanUndoDisbursalBusinessEvent.class,
                event -> beforeUndoDisbursal(event.get()));
        this.businessEventNotifierService.addPostBusinessEventListener(LoanUndoDisbursalBusinessEvent.class,
                event -> afterUndoDisbursal(event.get()));
        this.businessEventNotifierService.addPostBusinessEventListener(LoanUndoLastDisbursalBusinessEvent.class,
                event -> afterUndoLastDisbursal(event.get()));
    }

    void beforeDisbursal(final Loan loan) {
        if (loan == null || loan.productId() == null) {
            return;
        }
        for (final OfferedInsurance offer : this.store.offeredOn(loan.productId())) {
            if (!offer.active()) {
                continue;
            }
            if (!carries(loan, offer.chargeId())) {
                if (offer.mandatory()) {
                    throw new GeneralPlatformDomainRuleException(
                            "error.msg.loan.insurance.required", "The loan product requires the insurance '" + offer.name()
                                    + "': add its premium charge '" + offer.chargeName() + "' to the loan before disbursing it.",
                            offer.insuranceProductId(), offer.chargeId());
                }
                continue;
            }
            if (!this.store.premiumBookedTo(loan.productId(), offer.chargeId(), offer.premiumPayableAccountId())) {
                throw new GeneralPlatformDomainRuleException("error.msg.loan.insurance.premium.not.booked",
                        "The loan product does not book the premium charge '" + offer.chargeName()
                                + "' to the insurer's payable account of the insurance '" + offer.name()
                                + "': map the charge to that account in the loan product's accounting.",
                        offer.insuranceProductId(), offer.chargeId());
            }
        }
    }

    void afterDisbursal(final Loan loan) {
        if (loan == null || loan.productId() == null) {
            return;
        }
        final LocalDate coverEnd = loan.getMaturityDate() != null ? loan.getMaturityDate() : loan.getExpectedMaturityDate();
        for (final OfferedInsurance offer : this.store.offeredOn(loan.productId())) {
            if (!offer.active() || !carries(loan, offer.chargeId())) {
                continue;
            }
            final Optional<String[]> existing = this.store.lockPolicyOf(loan.getId(), offer.insuranceProductId());
            if (existing.isEmpty()) {
                this.store.insertPolicy(loan.getId(), offer.insuranceProductId(),
                        LoanInsuranceRules.policyNumber(loan.getAccountNumber(), offer.insuranceProductId()), loan.getCurrencyCode(),
                        principalLent(loan), loan.getDisbursementDate(), coverEnd);
            } else if (LoanInsuranceRules.ACTIVE.equals(existing.get()[1])) {
                this.store.updateCover(Long.valueOf(existing.get()[0]), principalLent(loan), coverEnd);
            }
        }
    }

    void beforeUndoDisbursal(final Loan loan) {
        if (loan != null && this.store.hasOpenClaimOnLoan(loan.getId())) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.insurance.claim.open.on.loan",
                    "An insurance claim on this loan waits for the insurer's decision: settle or reject it before undoing the disbursal.",
                    loan.getId());
        }
    }

    void afterUndoDisbursal(final Loan loan) {
        if (loan == null) {
            return;
        }
        for (final Map.Entry<Long, Integer> policy : this.store.lockPoliciesOfLoan(loan.getId()).entrySet()) {
            if (policy.getValue() == 0 && !this.store.remitted(policy.getKey())) {
                this.store.deletePolicy(policy.getKey());
            } else {
                this.store.cancel(policy.getKey(), "The disbursal was undone.", null);
            }
        }
    }

    void afterUndoLastDisbursal(final Loan loan) {
        if (loan != null) {
            this.store.updateCoverOfActive(loan.getId(), principalLent(loan));
        }
    }

    /**
     * The principal lent: every tranche paid out on a loan disbursed in tranches, else the loan's principal. Not
     * {@link Loan#getDisbursedAmount()} on a single disbursal, which is net of the charges taken at disbursal (the
     * premium among them).
     */
    static BigDecimal principalLent(final Loan loan) {
        if (loan.isMultiDisburmentLoan()) {
            return loan.getDisbursedAmount();
        }
        return loan.getPrincipal().getAmount();
    }

    private static boolean carries(final Loan loan, final Long chargeId) {
        return loan.getActiveCharges().stream()
                .anyMatch(charge -> charge.getCharge() != null && chargeId.equals(charge.getCharge().getId()));
    }
}
