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
package org.apache.fineract.organisation.teller.limit.exception;

import java.math.BigDecimal;
import org.apache.fineract.infrastructure.core.exception.AbstractPlatformDomainRuleException;

/**
 * A cash transaction above the till's transaction limit, with no approval to cover it. Nothing is posted: the cashier
 * asks for an approval and posts the same transaction again once it is given.
 */
public class TellerTransactionLimitExceededException extends AbstractPlatformDomainRuleException {

    public TellerTransactionLimitExceededException(final Long tellerId, final Long cashierId, final String currencyCode,
            final BigDecimal amount, final BigDecimal limit) {
        super("error.msg.teller.transaction.limit.exceeded",
                "A cash transaction of " + amount.stripTrailingZeros().toPlainString() + " " + currencyCode
                        + " is above this till's transaction limit of " + limit.stripTrailingZeros().toPlainString()
                        + " and needs an approval first",
                tellerId, cashierId, currencyCode, amount, limit);
    }
}
