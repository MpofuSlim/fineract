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
package org.apache.fineract.portfolio.client.blacklist.exception;

import org.apache.fineract.infrastructure.core.exception.AbstractPlatformDomainRuleException;
import org.apache.fineract.portfolio.client.blacklist.data.BlacklistEntryData;

/** A loan step refused because the client is on the bank's blacklist (403). */
public class ClientBlacklistedException extends AbstractPlatformDomainRuleException {

    public ClientBlacklistedException(final Long clientId, final BlacklistEntryData entry) {
        super("error.msg.client.blacklisted",
                "Client " + clientId + " is on the blacklist (entry " + entry.id() + ", matched by " + entry.matchedBy() + "): "
                        + entry.reason() + ". No loan can be made, approved or disbursed while the entry stands.",
                clientId, entry.id(), entry.matchedBy());
    }

    /** Business other than a loan step, refused by an entry: all new business under ALL, credit under LENDING. */
    public ClientBlacklistedException(final Long clientId, final BlacklistEntryData entry, final String refused) {
        super("error.msg.client.blacklisted",
                (clientId == null ? "This person" : "Client " + clientId) + " is on the blacklist (entry " + entry.id() + ", matched by "
                        + entry.matchedBy() + "): " + entry.reason() + ". "
                        + (entry.freezesAllNewBusiness() ? "All new business is frozen" : "No credit may be extended")
                        + " while the entry stands, so " + refused + " is refused.",
                clientId, entry.id(), entry.matchedBy());
    }
}
