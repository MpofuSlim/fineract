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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.apache.fineract.portfolio.loanaccount.insurance.service.LoanInsuranceRules.RemittanceGroup;
import org.apache.fineract.portfolio.loanaccount.insurance.service.LoanInsuranceStore.LoanTransactionFacts;
import org.apache.fineract.portfolio.loanaccount.insurance.service.LoanInsuranceStore.PendingPremium;
import org.junit.jupiter.api.Test;

class LoanInsuranceRulesTest {

    private static final LocalDate START = LocalDate.of(2026, 1, 10);
    private static final LocalDate END = LocalDate.of(2027, 1, 10);
    private static final LocalDate EVENT = LocalDate.of(2026, 6, 1);

    @Test
    void aClaimIsLodgedOnAnActivePolicyWithinItsCover() {
        assertNull(LoanInsuranceRules.lodgeRefusal("ACTIVE", false, START, END, EVENT));
        assertNull(LoanInsuranceRules.lodgeRefusal("ACTIVE", false, START, END, START), "the first day is covered");
        assertNull(LoanInsuranceRules.lodgeRefusal("ACTIVE", false, START, END, END), "the last day is covered");
        assertNull(LoanInsuranceRules.lodgeRefusal("ACTIVE", false, START, null, LocalDate.of(2030, 1, 1)), "no end: open cover");
    }

    @Test
    void aClaimIsRefusedOnAPolicyThatIsNotActiveOrAlreadyHasOneOpen() {
        assertEquals("error.msg.loan.insurance.policy.not.active",
                LoanInsuranceRules.lodgeRefusal("CANCELLED", false, START, END, EVENT).code());
        assertEquals("error.msg.loan.insurance.policy.not.active",
                LoanInsuranceRules.lodgeRefusal("CLAIMED", false, START, END, EVENT).code());
        assertEquals("error.msg.loan.insurance.claim.already.open",
                LoanInsuranceRules.lodgeRefusal("ACTIVE", true, START, END, EVENT).code());
    }

    @Test
    void anEventOutsideTheCoverIsRefused() {
        assertEquals("error.msg.loan.insurance.event.outside.cover",
                LoanInsuranceRules.lodgeRefusal("ACTIVE", false, START, END, START.minusDays(1)).code());
        assertEquals("error.msg.loan.insurance.event.outside.cover",
                LoanInsuranceRules.lodgeRefusal("ACTIVE", false, START, END, END.plusDays(1)).code());
    }

    @Test
    void aRepaymentOnTheLoanAfterTheEventSettlesAClaim() {
        assertNull(LoanInsuranceRules.settleRefusal("LODGED", 7L, EVENT, repayment(7L, 2, false, EVENT), false));
        assertNull(LoanInsuranceRules.settleRefusal("LODGED", 7L, EVENT, repayment(7L, 2, false, EVENT.plusDays(30)), false));
    }

    @Test
    void settlingIsRefusedForAnythingButAFreshRepaymentOnTheInsuredLoan() {
        assertEquals("error.msg.loan.insurance.claim.not.open",
                LoanInsuranceRules.settleRefusal("PAID", 7L, EVENT, repayment(7L, 2, false, EVENT), false).code());
        assertEquals("error.msg.loan.insurance.claim.not.open",
                LoanInsuranceRules.settleRefusal("REJECTED", 7L, EVENT, repayment(7L, 2, false, EVENT), false).code());
        assertEquals("error.msg.loan.insurance.claim.transaction.other.loan",
                LoanInsuranceRules.settleRefusal("LODGED", 7L, EVENT, repayment(8L, 2, false, EVENT), false).code());
        assertEquals("error.msg.loan.insurance.claim.transaction.not.repayment",
                LoanInsuranceRules.settleRefusal("LODGED", 7L, EVENT, repayment(7L, 1, false, EVENT), false).code(),
                "a disbursement is not the insurer's payment");
        assertEquals("error.msg.loan.insurance.claim.transaction.reversed",
                LoanInsuranceRules.settleRefusal("LODGED", 7L, EVENT, repayment(7L, 2, true, EVENT), false).code());
        assertEquals("error.msg.loan.insurance.claim.transaction.before.event",
                LoanInsuranceRules.settleRefusal("LODGED", 7L, EVENT, repayment(7L, 2, false, EVENT.minusDays(1)), false).code());
        assertEquals("error.msg.loan.insurance.claim.transaction.used",
                LoanInsuranceRules.settleRefusal("LODGED", 7L, EVENT, repayment(7L, 2, false, EVENT), true).code());
    }

    @Test
    void premiumIsRemittedPerOfficeAndCurrencyAndOnlyWhereSomethingIsOwed() {
        final List<PendingPremium> items = List.of(premium(1L, 1L, "USD", "10.00"), premium(2L, 2L, "USD", "5.00"),
                premium(3L, 1L, "USD", "2.50"), premium(4L, 1L, "ZWG", "40.00"), premium(5L, 3L, "USD", "-6.00"),
                premium(6L, 3L, "USD", "4.00"));
        final List<RemittanceGroup> groups = LoanInsuranceRules.group(items);
        assertEquals(3, groups.size(), "office 3 nets to -2.00 and waits for more premium");
        assertEquals(1L, groups.get(0).officeId());
        assertEquals("USD", groups.get(0).currencyCode());
        assertEquals(0, new BigDecimal("12.50").compareTo(groups.get(0).amount()));
        assertEquals(2, groups.get(0).items().size());
        assertEquals(2L, groups.get(1).officeId());
        assertEquals(1L, groups.get(2).officeId());
        assertEquals("ZWG", groups.get(2).currencyCode());
        assertEquals(0, new BigDecimal("40.00").compareTo(groups.get(2).amount()));
    }

    @Test
    void aGeneratedPolicyNumberNamesTheLoanAndTheInsurance() {
        assertEquals("LI-000000042-3", LoanInsuranceRules.policyNumber("000000042", 3L));
    }

    private static LoanTransactionFacts repayment(final Long loanId, final int type, final boolean reversed, final LocalDate date) {
        return new LoanTransactionFacts(99L, loanId, type, reversed, new BigDecimal("300"), date);
    }

    private static PendingPremium premium(final Long loanChargeId, final Long officeId, final String currency, final String amount) {
        return new PendingPremium(loanChargeId, "LI-" + loanChargeId, loanChargeId, "00" + loanChargeId, loanChargeId, officeId,
                "Office " + officeId, currency, new BigDecimal(amount));
    }
}
