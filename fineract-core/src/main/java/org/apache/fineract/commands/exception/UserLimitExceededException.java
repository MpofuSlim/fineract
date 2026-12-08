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
package org.apache.fineract.commands.exception;

import org.apache.fineract.commands.service.CommandPostingGuard.LimitBreach;
import org.apache.fineract.infrastructure.core.exception.AbstractPlatformDomainRuleException;

/**
 * A posting above the limit of the user who would make it take effect, when it cannot wait for a checker instead: the
 * user is the checker approving it, or its permission does not allow maker-checker.
 */
public class UserLimitExceededException extends AbstractPlatformDomainRuleException {

    public UserLimitExceededException(final LimitBreach breach, final boolean approving) {
        super("error.msg.user.limit.exceeded",
                (approving ? "Approving this is above your " : "This is above your ") + breach.limitType().toLowerCase().replace('_', ' ')
                        + " limit of " + breach.limit().stripTrailingZeros().toPlainString() + " " + breach.currencyCode() + ".",
                breach.limitType(), breach.currencyCode(), breach.amount(), breach.limit());
    }
}
