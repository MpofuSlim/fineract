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
package org.apache.fineract.portfolio.savings.mandate.service;

import java.time.LocalDate;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.portfolio.savings.mandate.data.AccountRoleData;
import org.apache.fineract.portfolio.savings.mandate.data.ClientSignatureData;
import org.apache.fineract.portfolio.savings.mandate.data.ClientSignatureData.Specimen;
import org.apache.fineract.portfolio.savings.mandate.data.SavingsAccountPartyData;
import org.apache.fineract.portfolio.savings.mandate.data.SavingsMandateData;
import org.apache.fineract.portfolio.savings.mandate.data.SavingsMandateData.PrimaryHolder;
import org.apache.fineract.portfolio.savings.mandate.domain.MandateRule;
import org.apache.fineract.portfolio.savings.mandate.domain.MandateRule.Mandate;
import org.apache.fineract.portfolio.savings.mandate.domain.MandateRule.Role;
import org.apache.fineract.portfolio.savings.mandate.service.SavingsMandateStore.AccountFacts;
import org.apache.fineract.portfolio.savings.mandate.service.SavingsMandateStore.ClientPicture;
import org.apache.fineract.portfolio.savings.mandate.service.SavingsMandateStore.MandateRow;
import org.springframework.stereotype.Service;

/**
 * What the console shows: an account's holders and mandate, a client's signature, and the accounts a client signs on.
 */
@Service
@RequiredArgsConstructor
public class SavingsMandateReadService {

    private final SavingsMandateStore store;
    private final SavingsMandateWriteService writeService;

    public SavingsMandateData mandate(final Long accountId, final boolean includeRevoked) {
        final AccountFacts account = this.writeService.visibleAccount(accountId);
        final LocalDate today = DateUtils.getBusinessLocalDate();
        final MandateRow row = this.store.mandate(accountId).orElse(null);
        final List<SavingsAccountPartyData> parties = this.store.parties(accountId, includeRevoked, today);
        final Mandate mandate = row == null ? this.writeService.mandateOrDefault(account) : row.mandate();
        final int holders = MandateRule.holders(mandate, this.store.activeParties(accountId), today).size();

        final String name = account.clientId() != null ? this.store.displayName(account.clientId())
                : account.groupId() != null ? this.store.groupName(account.groupId()) : null;
        final ClientPicture picture = this.store.picture(account.clientId());
        final PrimaryHolder primary = new PrimaryHolder(account.clientId(), account.groupId(), name, account.primaryIsPerson(),
                picture.hasPhoto(), picture.signatureDocumentId());
        return new SavingsMandateData(accountId, account.accountNo(), category(account, parties), row != null,
                row == null ? null : row.mandate().rule().name(), row == null ? null : row.mandate().requiredCount(),
                row == null ? null : row.mandate().aboveAmount(), holders, primary, parties, row == null ? null : row.setBy(),
                row == null ? null : row.setOnDate());
    }

    public ClientSignatureData signature(final Long clientId) {
        this.writeService.visibleClient(clientId);
        final List<Specimen> history = this.store.signatures(clientId);
        return new ClientSignatureData(clientId, history.stream().filter(Specimen::active).findFirst().orElse(null), history);
    }

    public List<AccountRoleData> accountRoles(final Long clientId) {
        this.writeService.visibleClient(clientId);
        return this.store.accountRoles(clientId);
    }

    static String category(final AccountFacts account, final List<SavingsAccountPartyData> parties) {
        if (account.clientId() == null) {
            return "GROUP";
        }
        if (!account.primaryIsPerson()) {
            return "CORPORATE";
        }
        final boolean joint = parties.stream().anyMatch(p -> p.active() && Role.JOINT_HOLDER.name().equals(p.role()));
        return joint ? "JOINT" : "INDIVIDUAL";
    }
}
