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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;

class CreditArrangementUsageTest {

    private static BigDecimal d(final String v) {
        return v == null ? null : new BigDecimal(v);
    }

    private static CreditArrangementStore.LinkedAccount loan(final int status, final String approved, final String disbursed,
            final String outstanding, final boolean tranches) {
        return new CreditArrangementStore.LinkedAccount(1L, 10L, null, "L1", "USD", 5L, null, status, d(approved), d(disbursed),
                d(outstanding), tranches, false, null, null, null, null);
    }

    private static CreditArrangementStore.LinkedAccount savings(final int status, final boolean allow, final String limit,
            final String balance) {
        return new CreditArrangementStore.LinkedAccount(2L, null, 20L, "S1", "USD", 5L, null, status, null, null, null, false, allow,
                d(limit), d(balance), null, null);
    }

    private static void same(final String expected, final BigDecimal actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(actual), () -> "wanted " + expected + ", got " + actual);
    }

    @Test
    void revolving_usesWhatIsOwedAndCommittedNow() {
        same("1000", CreditArrangementUsage.loan("REVOLVING", loan(200, "1000", null, null, false)).amount());
        same("600", CreditArrangementUsage.loan("REVOLVING", loan(300, "1000", "1000", "600", false)).amount());
        same("0", CreditArrangementUsage.loan("REVOLVING", loan(600, "1000", "1000", "0", false)).amount());
        same("0", CreditArrangementUsage.loan("REVOLVING", loan(100, null, null, null, false)).amount());
    }

    @Test
    void fixed_keepsWhatWasDisbursed_afterItIsRepaid() {
        same("1000", CreditArrangementUsage.loan("FIXED", loan(300, "1000", "1000", "600", false)).amount());
        same("800", CreditArrangementUsage.loan("FIXED", loan(600, "800", "800", "0", false)).amount());
        same("1000", CreditArrangementUsage.loan("FIXED", loan(200, "1000", null, null, false)).amount());
    }

    @Test
    void aLoanInTranches_alsoUsesWhatIsApprovedAndNotYetDisbursed() {
        same("1000", CreditArrangementUsage.loan("REVOLVING", loan(300, "1000", "400", "400", true)).amount());
        same("400", CreditArrangementUsage.loan("REVOLVING", loan(300, "1000", "400", "400", false)).amount());
    }

    @Test
    void anOverdraft_usesItsLimit_orWhatIsOverdrawnIfMore() {
        same("500", CreditArrangementUsage.savings(savings(300, true, "500", "-200")).amount());
        same("700", CreditArrangementUsage.savings(savings(300, true, "500", "-700")).amount());
        same("300", CreditArrangementUsage.savings(savings(300, false, null, "-300")).amount());
        same("0", CreditArrangementUsage.savings(savings(300, false, null, "50")).amount());
    }

    @Test
    void usageAddsUpEveryAccount() {
        final CreditArrangementUsage.Usage u = CreditArrangementUsage.of("REVOLVING",
                List.of(loan(300, "1000", "1000", "600", false), savings(300, true, "500", "0")));
        same("1100", u.used());
        assertEquals(2, u.contributions().size());
    }

    @Test
    void onlyAnAccountNoLongerDrawing_andUnderFixedNeverDisbursed_canBeUnlinked() {
        assertFalse(CreditArrangementUsage.unlinkable("REVOLVING", loan(300, "1000", "1000", "600", false)));
        assertTrue(CreditArrangementUsage.unlinkable("REVOLVING", loan(600, "1000", "1000", "0", false)));
        assertFalse(CreditArrangementUsage.unlinkable("FIXED", loan(600, "1000", "1000", "0", false)));
        assertTrue(CreditArrangementUsage.unlinkable("FIXED", loan(500, "1000", null, null, false)));
        assertFalse(CreditArrangementUsage.unlinkable("REVOLVING", savings(300, true, "500", "0")));
        assertTrue(CreditArrangementUsage.unlinkable("REVOLVING", savings(300, false, null, "10")));
    }
}
