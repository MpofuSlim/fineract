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
package org.apache.fineract.commands.service;

import java.math.BigDecimal;
import org.apache.fineract.commands.domain.CommandSource;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.useradministration.domain.AppUser;

/**
 * Checks a command that is about to take effect against the posting limits of the user who makes it take effect, and
 * against rules that hold whoever posts (a client's exposure). Called inside the command's transaction, after its
 * handler ran, and only when the command takes effect now: never for a command parked for a checker, whose checker is
 * checked when they approve it.
 */
public interface CommandPostingGuard {

    /**
     * A limit the command goes over.
     *
     * @param limitType
     *            what kind of posting it is (DEPOSIT, WITHDRAWAL, ...)
     * @param currencyCode
     *            the posting's currency
     * @param amount
     *            the posting's amount
     * @param limit
     *            the user's limit for that kind of posting in that currency
     * @param parkable
     *            whether the command can wait for a checker instead: its permission allows maker-checker
     */
    record LimitBreach(String limitType, String currencyCode, BigDecimal amount, BigDecimal limit, boolean parkable) {
    }

    /**
     * Refuses the command by throwing when a rule that binds every user forbids it; otherwise returns the limit of
     * {@code user} it goes over, or null when it is within the user's limits.
     *
     * @param result
     *            what the handler returned: for a command whose amount the handler works out (a conversion for a fixed
     *            amount received), where the guard reads it
     */
    LimitBreach check(CommandSource commandSource, JsonCommand command, CommandProcessingResult result, AppUser user);
}
