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
package org.apache.fineract.organisation.teller.transfer.service;

import java.math.BigDecimal;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.accounting.common.AccountingConstants.FinancialActivity;
import org.apache.fineract.organisation.teller.transfer.exception.CashTransferStateException;
import org.springframework.stereotype.Component;

/**
 * The vault's side of an allocation of cash to a till. Fineract books an allocation out of the vault's ledger account
 * without asking whether the vault holds that much. With the configuration vault-cash-required-for-allocation enabled,
 * it is asked.
 */
@Component
@RequiredArgsConstructor
public class VaultCashGuard {

    private final CashTransferSettings settings;
    private final CashTransferStore store;

    /**
     * Refuses an allocation the vault's books cannot cover. Takes the vault's row lock first, so two allocations and
     * transfers out of one vault are checked one after the other.
     */
    public void checkVaultCoversAllocation(final Long officeId, final String currencyCode, final BigDecimal amount) {
        if (officeId == null || currencyCode == null || amount == null || !this.settings.vaultCashRequiredForAllocation()) {
            return;
        }
        final Long vaultAccount = this.store.financialActivityAccount(FinancialActivity.CASH_AT_MAINVAULT.getValue()).orElse(null);
        if (vaultAccount == null) {
            // the allocation itself fails for want of the mapping
            return;
        }
        this.store.lockVault(officeId, currencyCode);
        final BigDecimal held = this.store.ledgerBalance(vaultAccount, officeId, currencyCode);
        if (held.compareTo(amount) < 0) {
            throw CashTransferStateException.insufficientCash("vault", currencyCode, held, amount);
        }
    }
}
