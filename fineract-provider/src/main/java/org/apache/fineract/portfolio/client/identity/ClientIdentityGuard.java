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
package org.apache.fineract.portfolio.client.identity;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.portfolio.client.blacklist.data.BlacklistEntryData;
import org.apache.fineract.portfolio.client.blacklist.exception.ClientBlacklistedException;
import org.apache.fineract.portfolio.client.blacklist.service.BlacklistKeys;
import org.apache.fineract.portfolio.client.blacklist.service.BlacklistStore;
import org.springframework.stereotype.Component;

/**
 * Client identity rules checked as a command takes effect, inside its transaction (so a refusal undoes it):
 * <ul>
 * <li>a client created or changed into a duplicate, under a rule whose outcome is ERROR, is refused;</li>
 * <li>an identity document whose number does not match its type's format is refused;</li>
 * <li>a person on a blacklist entry that freezes all new business cannot become a client, be activated, or open or
 * activate a savings, deposit or share account;</li>
 * <li>a person on any blacklist entry cannot be named a guarantor: a guarantee is credit, and loans are refused by
 * every entry whatever its scope.</li>
 * </ul>
 * The command's changes are flushed first, so the checks read the records as they now stand.
 */
@Component
@RequiredArgsConstructor
public class ClientIdentityGuard {

    private static final Set<String> ACCOUNTS = Set.of("SAVINGSACCOUNT", "FIXEDDEPOSITACCOUNT", "RECURRINGDEPOSITACCOUNT");
    private static final Set<String> OPENING = Set.of("CREATE", "APPROVE", "ACTIVATE");
    private static final int EXISTING_CLIENT_GUARANTOR = 1;

    private final ClientIdentityService identity;
    private final ClientIdentityStore store;
    private final BlacklistStore blacklist;

    @PersistenceContext
    private EntityManager entityManager;

    public void check(final String entity, final String action, final JsonCommand command, final CommandProcessingResult result) {
        switch (entity) {
            case "CLIENT" -> {
                if (!"CREATE".equals(action) && !"UPDATE".equals(action) && !"ACTIVATE".equals(action)) {
                    return;
                }
                final Long clientId = first(result == null ? null : result.getClientId(), command.entityId(),
                        result == null ? null : result.getResourceId());
                if (clientId == null) {
                    return;
                }
                flush();
                if (!"ACTIVATE".equals(action)) {
                    this.identity.requireNotDuplicate(clientId);
                }
                if (!"UPDATE".equals(action)) {
                    refuseIfFrozen(clientId, "CREATE".equals(action) ? "taking them on as a client" : "activating the client");
                }
            }
            case "CLIENTIDENTIFIER" -> {
                if (!"CREATE".equals(action) && !"UPDATE".equals(action)) {
                    return;
                }
                final Long identifierId = first(result == null ? null : result.getResourceId(), command.subentityId());
                if (identifierId == null) {
                    return;
                }
                flush();
                this.identity.requireFormat(identifierId);
                this.store.identifier(identifierId).ifPresent(identifier -> this.identity.requireNotDuplicate(identifier.clientId()));
            }
            case "SAVINGSACCOUNT", "FIXEDDEPOSITACCOUNT", "RECURRINGDEPOSITACCOUNT" -> {
                if (!OPENING.contains(action)) {
                    return;
                }
                final Long savingsId = first(result == null ? null : result.getSavingsId(), command.getSavingsId(),
                        result == null ? null : result.getResourceId(), command.entityId());
                final Long clientId = first(result == null ? null : result.getClientId(),
                        savingsId == null ? null : this.store.clientOfSavings(savingsId).orElse(null));
                refuseIfFrozen(clientId, "opening an account");
            }
            case "SHAREACCOUNT" -> {
                if (!OPENING.contains(action)) {
                    return;
                }
                final Long shareAccountId = first(result == null ? null : result.getResourceId(), command.entityId());
                final Long clientId = first(result == null ? null : result.getClientId(),
                        shareAccountId == null ? null : this.store.clientOfShareAccount(shareAccountId).orElse(null));
                refuseIfFrozen(clientId, "opening a share account");
            }
            case "GUARANTOR" -> {
                if (!"CREATE".equals(action) && !"UPDATE".equals(action)) {
                    return;
                }
                final Long guarantorId = first(result == null ? null : result.getResourceId(), command.subentityId());
                if (guarantorId == null) {
                    return;
                }
                flush();
                this.store.guarantor(guarantorId).ifPresent(guarantor -> {
                    if (Integer.valueOf(EXISTING_CLIENT_GUARANTOR).equals(guarantor.type())) {
                        refuseIfListed(guarantor.entityId(), "naming them a guarantor", entry -> true);
                    } else {
                        refuseIfListedByMobile(guarantor.mobileNo(), "naming them a guarantor", entry -> true);
                    }
                });
            }
            default -> {
                // nothing else here
            }
        }
    }

    private void refuseIfFrozen(final Long clientId, final String refused) {
        refuseIfListed(clientId, refused, BlacklistEntryData::freezesAllNewBusiness);
    }

    private void refuseIfListed(final Long clientId, final String refused, final Predicate<BlacklistEntryData> applies) {
        if (clientId == null) {
            return;
        }
        this.blacklist.clientFacts(clientId).ifPresent(facts -> {
            final Optional<BlacklistEntryData> entry = this.blacklist.activeMatchesForClient(facts).stream().filter(applies).findFirst();
            if (entry.isPresent()) {
                throw new ClientBlacklistedException(clientId, entry.get(), refused);
            }
        });
    }

    private void refuseIfListedByMobile(final String mobileNo, final String refused, final Predicate<BlacklistEntryData> applies) {
        final String key = BlacklistKeys.mobileKey(mobileNo);
        if (key == null) {
            return;
        }
        this.blacklist.activeMatches(null, List.of(), key).stream().filter(applies).findFirst().ifPresent(entry -> {
            throw new ClientBlacklistedException(null, entry, refused);
        });
    }

    private void flush() {
        if (this.entityManager != null && this.entityManager.isJoinedToTransaction()) {
            this.entityManager.flush();
        }
    }

    private static Long first(final Long... values) {
        for (final Long value : values) {
            if (value != null) {
                return value;
            }
        }
        return null;
    }
}
