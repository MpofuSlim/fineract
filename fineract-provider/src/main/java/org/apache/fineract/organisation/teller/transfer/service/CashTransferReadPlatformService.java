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

import java.util.List;
import org.apache.fineract.infrastructure.core.service.Page;
import org.apache.fineract.organisation.teller.transfer.CashTransferKind;
import org.apache.fineract.organisation.teller.transfer.data.CashTransferData;
import org.apache.fineract.organisation.teller.transfer.data.VaultPositionData;

public interface CashTransferReadPlatformService {

    CashTransferData retrieveTransfer(Long transferId);

    /**
     * @return the kind of a transfer the caller may see, which decides the permission a command on it needs
     */
    CashTransferKind kindOf(Long transferId);

    /**
     * The transfers with a side in the caller's office or an office under it, newest first.
     *
     * @param statusCode
     *            inTransit, received or cancelled; null for all
     * @param kindCode
     *            tillToTill, vaultToVault, bankToVault or vaultToBank; null for all
     * @param overdue
     *            true for those in transit longer than the configuration allows; null or false for no such filter
     */
    Page<CashTransferData> retrieveTransfers(String statusCode, String kindCode, Long officeId, Long cashierId, Boolean overdue,
            Integer offset, Integer limit);

    /**
     * The vaults of the caller's office and the offices under it, one row per office and currency.
     *
     * @param officeId
     *            one office; null for all of them
     */
    List<VaultPositionData> retrieveVaults(Long officeId);
}
