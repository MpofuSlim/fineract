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

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.fineract.portfolio.loanaccount.insurance.service.LoanInsuranceStore.LoanTransactionFacts;
import org.apache.fineract.portfolio.loanaccount.insurance.service.LoanInsuranceStore.PendingPremium;

/**
 * The rules of loan insurance (row 183), kept apart from the database so they can be tested on their own.
 *
 * A policy is ACTIVE from the loan's disbursal, CANCELLED when someone takes the cover off (or the disbursal is undone
 * after a claim was made on it), and CLAIMED once a claim on it is paid. A claim is LODGED, then PAID (the insurer's
 * money has arrived as a repayment on the loan) or REJECTED. A policy has at most one open claim; a rejected claim does
 * not stop another one being lodged.
 */
public final class LoanInsuranceRules {

    public static final String ACTIVE = "ACTIVE";
    public static final String CANCELLED = "CANCELLED";
    public static final String CLAIMED = "CLAIMED";
    public static final List<String> POLICY_STATUSES = List.of(ACTIVE, CANCELLED, CLAIMED);

    public static final String LODGED = "LODGED";
    public static final String PAID = "PAID";
    public static final String REJECTED = "REJECTED";

    public static final List<String> CLAIM_TYPES = List.of("DEATH", "DISABILITY", "RETRENCHMENT", "CRITICAL_ILLNESS", "OTHER");

    /** Policy numbers the system makes start with this; a number someone types may not. */
    public static final String GENERATED_PREFIX = "LI-";

    /** LoanTransactionType.REPAYMENT: the insurer's money arrives on the loan as a repayment. */
    static final int REPAYMENT = 2;

    /** A refusal: its error code and what to tell the user. */
    public record Refusal(String code, String message) {
    }

    /** Collected premium in one office and currency: what a remittance posts as one line. */
    public record RemittanceGroup(Long officeId, String officeName, String currencyCode, BigDecimal amount, List<PendingPremium> items) {
    }

    private LoanInsuranceRules() {}

    static String policyNumber(final String loanAccountNo, final Long insuranceProductId) {
        return GENERATED_PREFIX + loanAccountNo + "-" + insuranceProductId;
    }

    /** Why a claim cannot be lodged on the policy, or null when it can. */
    static Refusal lodgeRefusal(final String policyStatus, final boolean openClaim, final LocalDate coverStart, final LocalDate coverEnd,
            final LocalDate eventDate) {
        if (!ACTIVE.equals(policyStatus)) {
            return new Refusal("error.msg.loan.insurance.policy.not.active",
                    "The policy is " + policyStatus + ": a claim can only be lodged on an active policy.");
        }
        if (openClaim) {
            return new Refusal("error.msg.loan.insurance.claim.already.open",
                    "The policy already has a claim waiting for the insurer's decision: settle or reject it first.");
        }
        if (eventDate.isBefore(coverStart) || coverEnd != null && eventDate.isAfter(coverEnd)) {
            return new Refusal("error.msg.loan.insurance.event.outside.cover", "The event on " + eventDate
                    + " is outside the cover, which runs from " + coverStart + (coverEnd == null ? "" : " to " + coverEnd) + ".");
        }
        return null;
    }

    /** Why the loan transaction cannot settle the claim, or null when it can. */
    static Refusal settleRefusal(final String claimStatus, final Long policyLoanId, final LocalDate eventDate,
            final LoanTransactionFacts transaction, final boolean transactionAlreadySettlesAClaim) {
        if (!LODGED.equals(claimStatus)) {
            return new Refusal("error.msg.loan.insurance.claim.not.open",
                    "The claim is " + claimStatus + ": only a lodged claim is settled.");
        }
        if (!transaction.loanId().equals(policyLoanId)) {
            return new Refusal("error.msg.loan.insurance.claim.transaction.other.loan",
                    "Transaction " + transaction.id() + " is not on the insured loan.");
        }
        if (transaction.type() != REPAYMENT) {
            return new Refusal("error.msg.loan.insurance.claim.transaction.not.repayment",
                    "Transaction " + transaction.id() + " is not a repayment: post the insurer's payment as a repayment on the loan.");
        }
        if (transaction.reversed()) {
            return new Refusal("error.msg.loan.insurance.claim.transaction.reversed", "Transaction " + transaction.id() + " was undone.");
        }
        if (transaction.date().isBefore(eventDate)) {
            return new Refusal("error.msg.loan.insurance.claim.transaction.before.event",
                    "Transaction " + transaction.id() + " on " + transaction.date() + " is before the event on " + eventDate + ".");
        }
        if (transactionAlreadySettlesAClaim) {
            return new Refusal("error.msg.loan.insurance.claim.transaction.used",
                    "Transaction " + transaction.id() + " already settles another claim.");
        }
        return null;
    }

    /**
     * Groups collected premium by office and currency, in the order first seen. Only groups with premium to pay are
     * kept: a group that comes to nothing or less (a repayment undone after its premium was paid over) waits until more
     * premium is collected there.
     */
    static List<RemittanceGroup> group(final List<PendingPremium> items) {
        final Map<String, List<PendingPremium>> groups = new LinkedHashMap<>();
        for (final PendingPremium item : items) {
            groups.computeIfAbsent(item.officeId() + "|" + item.currencyCode(), key -> new ArrayList<>()).add(item);
        }
        final List<RemittanceGroup> result = new ArrayList<>();
        for (final List<PendingPremium> members : groups.values()) {
            final BigDecimal total = members.stream().map(PendingPremium::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
            if (total.signum() > 0) {
                final PendingPremium first = members.get(0);
                result.add(new RemittanceGroup(first.officeId(), first.officeName(), first.currencyCode(), total, members));
            }
        }
        return result;
    }
}
