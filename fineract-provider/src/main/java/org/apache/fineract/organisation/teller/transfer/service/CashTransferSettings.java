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

import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.configuration.data.GlobalConfigurationPropertyData;
import org.apache.fineract.infrastructure.configuration.service.ConfigurationReadPlatformService;
import org.springframework.stereotype.Component;

/**
 * The two settings of cash transfers, read from the global configuration.
 */
@Component
@RequiredArgsConstructor
public class CashTransferSettings {

    public static final String OVERDUE_AFTER_HOURS = "cash-transfer-overdue-after-hours";
    public static final String VAULT_CASH_REQUIRED_FOR_ALLOCATION = "vault-cash-required-for-allocation";

    private final ConfigurationReadPlatformService configurationReadPlatformService;

    /**
     * @return how many hours a transfer may be in transit before the register shows it as overdue, or null when the
     *         setting is disabled, missing or not a positive number: then none is
     */
    public Long overdueAfterHours() {
        final GlobalConfigurationPropertyData setting = this.configurationReadPlatformService
                .retrieveGlobalConfiguration(OVERDUE_AFTER_HOURS);
        if (setting == null || !setting.isEnabled() || setting.getValue() == null || setting.getValue() <= 0) {
            return null;
        }
        return setting.getValue();
    }

    /** Whether cash is allocated to a till only when the books show the vault holds it. */
    public boolean vaultCashRequiredForAllocation() {
        final GlobalConfigurationPropertyData setting = this.configurationReadPlatformService
                .retrieveGlobalConfiguration(VAULT_CASH_REQUIRED_FOR_ALLOCATION);
        return setting != null && setting.isEnabled();
    }
}
