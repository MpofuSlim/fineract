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
package org.apache.fineract.portfolio.client.blacklist.service;

import jakarta.annotation.PostConstruct;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.event.business.domain.loan.LoanApprovedBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.loan.LoanCreatedBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.loan.LoanDisbursalBusinessEvent;
import org.apache.fineract.infrastructure.event.business.service.BusinessEventNotifierService;
import org.apache.fineract.portfolio.client.blacklist.data.BlacklistEntryData;
import org.apache.fineract.portfolio.client.blacklist.exception.ClientBlacklistedException;
import org.springframework.stereotype.Component;

/**
 * Refuses lending to a client on the blacklist (row 181): a loan application, its approval and every disbursement.
 * Checked at each step, so a person listed after applying is still stopped before any money moves.
 *
 * Each step announces itself as a business event from the one place every route to it passes through (the API, a bulk
 * import, a batch request), and the listeners run inside the step's own transaction: one that throws rolls the step
 * back. The same hooks the deceased flag uses (ClientDeceasedGuard), so no loan module file changes.
 *
 * A group's own loan has no client and is not checked; a member's loan in a group (JLG) is.
 */
@Component
@RequiredArgsConstructor
public class BlacklistGuard {

    private final BusinessEventNotifierService businessEventNotifierService;
    private final BlacklistStore store;

    @PostConstruct
    public void registerListeners() {
        this.businessEventNotifierService.addPostBusinessEventListener(LoanCreatedBusinessEvent.class,
                event -> refuseIfBlacklisted(event.get().getClientId()));
        this.businessEventNotifierService.addPostBusinessEventListener(LoanApprovedBusinessEvent.class,
                event -> refuseIfBlacklisted(event.get().getClientId()));
        this.businessEventNotifierService.addPreBusinessEventListener(LoanDisbursalBusinessEvent.class,
                event -> refuseIfBlacklisted(event.get().getClientId()));
    }

    void refuseIfBlacklisted(final Long clientId) {
        if (clientId == null) {
            return;
        }
        this.store.clientFacts(clientId).ifPresent(facts -> {
            final List<BlacklistEntryData> matches = this.store.activeMatchesForClient(facts);
            if (!matches.isEmpty()) {
                throw new ClientBlacklistedException(clientId, matches.get(0));
            }
        });
    }
}
