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
package org.apache.fineract.portfolio.savings.mandate.exception;

import java.util.ArrayList;
import java.util.List;
import org.apache.fineract.infrastructure.core.exception.AbstractPlatformDomainRuleException;
import org.apache.fineract.portfolio.savings.mandate.domain.MandateRule.Refusal;

/** A debit refused because the people who signed for it are not enough under the account's operating mandate (403). */
public class SavingsMandateNotSatisfiedException extends AbstractPlatformDomainRuleException {

    public SavingsMandateNotSatisfiedException(final Long accountId, final Refusal refusal) {
        super("error.msg.savingsaccount.mandate." + refusal.code(), "Savings account " + accountId + ": " + refusal.message(),
                args(accountId, refusal));
    }

    private static Object[] args(final Long accountId, final Refusal refusal) {
        final List<Object> args = new ArrayList<>();
        args.add(accountId);
        args.addAll(refusal.args());
        return args.toArray();
    }
}
