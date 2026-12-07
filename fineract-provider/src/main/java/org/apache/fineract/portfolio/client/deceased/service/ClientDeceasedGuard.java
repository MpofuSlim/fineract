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
package org.apache.fineract.portfolio.client.deceased.service;

import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.event.business.domain.deposit.FixedDepositAccountCreateBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.deposit.RecurringDepositAccountCreateBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.loan.LoanApprovedBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.loan.LoanCreatedBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.loan.LoanDisbursalBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.savings.SavingsActivateBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.savings.SavingsApproveBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.savings.SavingsCreateBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.share.ShareAccountApproveBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.share.ShareAccountCreateBusinessEvent;
import org.apache.fineract.infrastructure.event.business.service.BusinessEventNotifierService;
import org.apache.fineract.portfolio.client.deceased.exception.ClientDeceasedException;
import org.springframework.stereotype.Component;

/**
 * Refuses new business for a client flagged as deceased: opening, approving or activating an account, and disbursing a
 * loan.
 *
 * Each of those steps announces itself as a business event from the one place every route to it passes through (the
 * API, a bulk import, a batch request), and the listeners run inside the step's own transaction. One that throws stops
 * the step and rolls it back. Listening there covers every route without a line changed in the loan, savings or share
 * modules, which is what keeps this fork mergeable with upstream.
 *
 * Approving and activating a fixed or recurring deposit announce nothing, so they cannot be refused here. They are
 * covered another way: a flag fully blocks every unfinished deposit account the client has, pending applications
 * included, and activating one deposits its principal, which a blocked account refuses.
 *
 * The accounts the client already has are stopped by the flag itself (see ClientDeceasedWritePlatformServiceImpl), not
 * here.
 */
@Component
@RequiredArgsConstructor
public class ClientDeceasedGuard {

    private final BusinessEventNotifierService businessEventNotifierService;
    private final ClientDeceasedStore store;

    @PostConstruct
    public void registerListeners() {
        this.businessEventNotifierService.addPostBusinessEventListener(LoanCreatedBusinessEvent.class,
                event -> refuseIfDeceased(event.get().getClientId()));
        this.businessEventNotifierService.addPostBusinessEventListener(LoanApprovedBusinessEvent.class,
                event -> refuseIfDeceased(event.get().getClientId()));
        // announced before the money moves; a loan the flag saw is already blocked for debits, this covers one it did
        // not
        this.businessEventNotifierService.addPreBusinessEventListener(LoanDisbursalBusinessEvent.class,
                event -> refuseIfDeceased(event.get().getClientId()));

        this.businessEventNotifierService.addPostBusinessEventListener(SavingsCreateBusinessEvent.class,
                event -> refuseIfDeceased(event.get().clientId()));
        this.businessEventNotifierService.addPostBusinessEventListener(SavingsApproveBusinessEvent.class,
                event -> refuseIfDeceased(event.get().clientId()));
        this.businessEventNotifierService.addPostBusinessEventListener(SavingsActivateBusinessEvent.class,
                event -> refuseIfDeceased(event.get().clientId()));
        this.businessEventNotifierService.addPostBusinessEventListener(FixedDepositAccountCreateBusinessEvent.class,
                event -> refuseIfDeceased(event.get().clientId()));
        this.businessEventNotifierService.addPostBusinessEventListener(RecurringDepositAccountCreateBusinessEvent.class,
                event -> refuseIfDeceased(event.get().clientId()));

        this.businessEventNotifierService.addPostBusinessEventListener(ShareAccountCreateBusinessEvent.class,
                event -> refuseIfDeceased(event.get().getClientId()));
        this.businessEventNotifierService.addPostBusinessEventListener(ShareAccountApproveBusinessEvent.class,
                event -> refuseIfDeceased(event.get().getClientId()));
    }

    /**
     * @param clientId
     *            the client the account belongs to; null for a group's account, which no client's death stops
     */
    void refuseIfDeceased(final Long clientId) {
        if (clientId == null) {
            return;
        }
        // held until this step commits, so a flag placed meanwhile waits for it and then blocks what it made
        this.store.lockClientForNewBusiness(clientId);
        if (this.store.isDeceased(clientId)) {
            throw new ClientDeceasedException(clientId);
        }
    }
}
