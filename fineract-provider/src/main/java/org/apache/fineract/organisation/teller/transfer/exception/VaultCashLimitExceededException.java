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
package org.apache.fineract.organisation.teller.transfer.exception;

import java.math.BigDecimal;
import org.apache.fineract.infrastructure.core.exception.AbstractPlatformDomainRuleException;

/**
 * Cash sent to a vault that would take what it holds, with what is already on its way, past its cash limit.
 */
public class VaultCashLimitExceededException extends AbstractPlatformDomainRuleException {

    public VaultCashLimitExceededException(final Long officeId, final String currencyCode, final BigDecimal wouldHold,
            final BigDecimal limit) {
        super("error.msg.vault.cash.limit.exceeded", "The vault would hold " + wouldHold.stripTrailingZeros().toPlainString() + " "
                + currencyCode + ", above its cash limit of " + limit.stripTrailingZeros().toPlainString(), officeId, currencyCode,
                wouldHold, limit);
    }
}
