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

import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.security.service.OfficeScope;
import org.apache.fineract.portfolio.loanaccount.exception.LoanNotFoundException;
import org.springframework.stereotype.Component;

/** Which loans a user may read or act on here: those of their office and the offices under it. */
@Component
@RequiredArgsConstructor
public class LoanServicingAccess {

    private final LoanServicingStore store;
    private final OfficeScope officeScope;

    /** The loan, if the user's office tree holds it; else not found, the same answer as a loan that does not exist. */
    public void requireVisible(final Long loanId) {
        final Long officeId = this.store.loan(loanId).map(LoanServicingStore.Loan::officeId).orElse(null);
        if (!this.officeScope.sees(officeId)) {
            throw new LoanNotFoundException(loanId);
        }
    }

    public String officePattern() {
        return this.officeScope.pattern();
    }
}
