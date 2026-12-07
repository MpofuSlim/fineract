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
package org.apache.fineract.organisation.teller.limit.service;

import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.configuration.data.GlobalConfigurationPropertyData;
import org.apache.fineract.infrastructure.configuration.service.ConfigurationReadPlatformService;
import org.springframework.stereotype.Component;

/**
 * How long an approval stays usable after it is given: the configuration teller-limit-approval-valid-minutes, or half
 * an hour when it is disabled, missing or not a positive number.
 */
@Component
@RequiredArgsConstructor
public class TellerLimitApprovalValidity {

    public static final String CONFIGURATION_NAME = "teller-limit-approval-valid-minutes";
    static final long DEFAULT_MINUTES = 30L;
    /** A day: an approval older than the till's working day is never honoured, whatever the setting says. */
    static final long MAX_MINUTES = 1440L;

    private final ConfigurationReadPlatformService configurationReadPlatformService;

    public long minutes() {
        final GlobalConfigurationPropertyData setting = this.configurationReadPlatformService
                .retrieveGlobalConfiguration(CONFIGURATION_NAME);
        if (setting == null || !setting.isEnabled() || setting.getValue() == null || setting.getValue() <= 0) {
            return DEFAULT_MINUTES;
        }
        return Math.min(setting.getValue(), MAX_MINUTES);
    }
}
