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
package org.apache.fineract.organisation.teller.day.service;

import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.configuration.data.GlobalConfigurationPropertyData;
import org.apache.fineract.infrastructure.configuration.service.ConfigurationReadPlatformService;
import org.springframework.stereotype.Component;

/**
 * The one setting of till days, read from the global configuration.
 */
@Component
@RequiredArgsConstructor
public class TillDaySettings {

    public static final String DAY_REQUIRED = "till-day-required-for-cash-transactions";

    private final ConfigurationReadPlatformService configurationReadPlatformService;

    /** Whether a cashier posts cash only after opening the day of the till they work. */
    public boolean dayRequiredForCash() {
        final GlobalConfigurationPropertyData setting = this.configurationReadPlatformService.retrieveGlobalConfiguration(DAY_REQUIRED);
        return setting != null && setting.isEnabled();
    }
}
