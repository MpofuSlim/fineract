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
package org.apache.fineract.useradministration.limits;

import java.math.BigDecimal;
import org.apache.fineract.infrastructure.core.exception.AbstractPlatformDomainRuleException;

/** Approving a loan would take a client's exposure in its currency above the limit for clients of their kind. */
public class ClientExposureExceededException extends AbstractPlatformDomainRuleException {

    public ClientExposureExceededException(final Long clientId, final String currencyCode, final BigDecimal exposure,
            final BigDecimal limit) {
        super("error.msg.client.exposure.limit.exceeded", "Approving this loan takes the client's exposure to " + plain(exposure) + " "
                + currencyCode + ", above the limit of " + plain(limit) + " " + currencyCode + ".", clientId, currencyCode, exposure,
                limit);
    }

    private static String plain(final BigDecimal value) {
        return value.stripTrailingZeros().toPlainString();
    }
}
