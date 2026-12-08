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
package org.apache.fineract.infrastructure.security.access;

import com.google.gson.JsonElement;
import java.net.InetAddress;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.configuration.domain.GlobalConfigurationProperty;
import org.apache.fineract.infrastructure.configuration.service.GlobalConfigurationChangeCheck;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResultBuilder;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.useradministration.domain.AppUser;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Changes to the address rules and blocks. None of them can lock out the person making it: enforcing the allow-list,
 * removing a range, adding a range a user is held to, or blocking an address all refuse when they would cut off the
 * caller's own address.
 */
@Service
@RequiredArgsConstructor
public class IpAccessService implements GlobalConfigurationChangeCheck {

    static final int MAX_RULES = 500;
    private static final String RULE = "ipaccessrule";
    private static final String BLOCK = "ipblock";
    private static final Set<String> RULE_PARAMS = Set.of("cidr", "userId", "description");
    private static final Set<String> BLOCK_PARAMS = Set.of("ip", "minutes", "reason");
    private static final Set<String> UNBLOCK_PARAMS = Set.of("ip");

    private final IpAccessStore store;
    private final ClientAddressResolver resolver;
    private final FromJsonHelper fromJsonHelper;
    private final PlatformSecurityContext context;

    // ----- rules

    public CommandProcessingResult createRule(final JsonCommand command) {
        final JsonElement element = AccessJson.parse(this.fromJsonHelper, command.json(), RULE_PARAMS);
        final List<ApiParameterError> errors = new ArrayList<>();
        IpNetwork network = null;
        final String cidr = AccessJson.text(element, "cidr");
        if (cidr == null) {
            errors.add(AccessJson.fail(RULE, "cidr", "cannot.be.blank", "An address or range (a.b.c.d/n) is required.", null));
        } else {
            try {
                network = IpNetwork.parse(cidr);
                if (network.wholeInternet()) {
                    errors.add(AccessJson.fail(RULE, "cidr", "whole.internet",
                            "A range of every address allows everyone: name the " + "addresses instead.", cidr));
                }
            } catch (IllegalArgumentException e) {
                errors.add(AccessJson.fail(RULE, "cidr", "invalid", "Not an IP address or CIDR range: " + cidr + ".", cidr));
            }
        }
        final Long userId = AccessJson.whole(element, "userId");
        if (AccessJson.has(element, "userId") && (userId == null || !this.store.userExists(userId))) {
            errors.add(AccessJson.fail(RULE, "userId", "not.found", "No such user.", AccessJson.text(element, "userId")));
        }
        final String description = AccessJson.text(element, "description");
        if (description != null && description.length() > 200) {
            errors.add(AccessJson.fail(RULE, "description", "exceeds.max.length", "At most 200 characters.", null));
        }
        AccessJson.throwIf(errors);
        if (this.store.ruleExists(network.text(), userId)) {
            throw new GeneralPlatformDomainRuleException("error.msg.ipaccessrule.already.exists",
                    "The range " + network.text() + (userId == null ? " is already on the allow-list." : " is already one of this user's."),
                    network.text());
        }
        if (this.store.rules().size() >= MAX_RULES) {
            throw new GeneralPlatformDomainRuleException("error.msg.ipaccessrule.too.many", "At most " + MAX_RULES + " address rules.");
        }
        final AppUser me = this.context.authenticatedUser();
        if (userId != null && userId.equals(me.getId())) {
            // the first range a user is held to starts holding them at once: not one that leaves the caller outside it
            final InetAddress caller = callerAddress();
            // once a user is held to some range, adding one only lets more in
            if (this.store.snapshot().userAllows(userId, caller) == null && !network.contains(caller)) {
                throw lockout("Your own address " + text(caller) + " is outside " + network.text()
                        + ": the first range you are held to must hold it, or have someone else make this change.");
            }
        }
        final Long id = this.store.insertRule(network.text(), userId, description, me.getId());
        invalidateAfterCommit();
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("cidr", network.text());
        if (userId != null) {
            changes.put("userId", userId);
        }
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(id).with(changes).build();
    }

    public CommandProcessingResult deleteRule(final JsonCommand command) {
        final Long id = command.entityId();
        final IpAccessStore.Rule rule = this.store.rule(id).orElseThrow(() -> new IpAccessRuleNotFoundException(id));
        final InetAddress caller = callerAddress();
        final IpAccessStore.Snapshot snapshot = this.store.snapshot();
        final IpNetwork network = IpNetwork.parse(rule.cidr());
        if (rule.userId() == null) {
            if (snapshot.settings().allowListEnforced() && !this.resolver.isInternal(caller) && network.contains(caller)
                    && !otherTenantRuleHolds(snapshot, rule, caller)) {
                throw lockout("The allow-list is enforced and " + rule.cidr() + " is the only range holding your own address "
                        + text(caller) + ": removing it would cut you off.");
            }
        } else if (rule.userId().equals(this.context.authenticatedUser().getId())) {
            final List<IpNetwork> mine = snapshot.userNetworks().getOrDefault(rule.userId(), List.of());
            final boolean othersRemain = mine.size() > 1;
            final boolean anotherHoldsMe = mine.stream().filter(n -> !n.text().equals(rule.cidr())).anyMatch(n -> n.contains(caller));
            if (othersRemain && !anotherHoldsMe) {
                throw lockout("Removing " + rule.cidr() + " would leave you held to ranges outside your own address " + text(caller) + ".");
            }
        }
        this.store.deleteRule(id);
        invalidateAfterCommit();
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(id).with(Map.of("cidr", rule.cidr()))
                .build();
    }

    private static boolean otherTenantRuleHolds(final IpAccessStore.Snapshot snapshot, final IpAccessStore.Rule rule,
            final InetAddress caller) {
        return snapshot.tenantNetworks().stream().filter(n -> !n.text().equals(rule.cidr())).anyMatch(n -> n.contains(caller));
    }

    // ----- blocks

    public CommandProcessingResult block(final JsonCommand command) {
        final JsonElement element = AccessJson.parse(this.fromJsonHelper, command.json(), BLOCK_PARAMS);
        final List<ApiParameterError> errors = new ArrayList<>();
        final String ipText = AccessJson.text(element, "ip");
        final InetAddress address = IpNetwork.literal(ipText);
        if (address == null) {
            errors.add(AccessJson.fail(BLOCK, "ip", "invalid", "An IP address is required.", ipText));
        }
        final Long minutes = AccessJson.whole(element, "minutes");
        if (AccessJson.has(element, "minutes") && (minutes == null || minutes < 1 || minutes > 525_600)) {
            errors.add(AccessJson.fail(BLOCK, "minutes", "out.of.range",
                    "From 1 to 525600 minutes; leave it out to block until " + "unblocked.", AccessJson.text(element, "minutes")));
        }
        final String reason = AccessJson.text(element, "reason");
        if (reason == null) {
            errors.add(AccessJson.fail(BLOCK, "reason", "cannot.be.blank", "Say why the address is blocked.", null));
        } else if (reason.length() > 200) {
            errors.add(AccessJson.fail(BLOCK, "reason", "exceeds.max.length", "At most 200 characters.", null));
        }
        AccessJson.throwIf(errors);
        if (this.resolver.isInternal(address)) {
            throw new GeneralPlatformDomainRuleException("error.msg.ipblock.internal",
                    "An internal address is never blocked: the " + "deployment's own services use it.", ipText);
        }
        final InetAddress caller = callerAddress();
        if (address.equals(caller)) {
            throw lockout("That is your own address.");
        }
        final String ip = IpNetwork.canonical(address);
        final LocalDateTime until = minutes == null ? null : IpAccessStore.now().plusMinutes(minutes);
        this.store.blockManually(ip, until, reason, this.context.authenticatedUser().getId());
        invalidateAfterCommit();
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("ip", ip);
        changes.put("until", until == null ? null : until.toString());
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(0L).with(changes).build();
    }

    public CommandProcessingResult unblock(final JsonCommand command) {
        final JsonElement element = AccessJson.parse(this.fromJsonHelper, command.json(), UNBLOCK_PARAMS);
        final InetAddress address = IpNetwork.literal(AccessJson.text(element, "ip"));
        if (address == null) {
            AccessJson.throwIf(List.of(AccessJson.fail(BLOCK, "ip", "invalid", "An IP address is required.", null)));
        }
        final String ip = IpNetwork.canonical(address);
        if (!this.store.unblock(ip, this.context.authenticatedUser().getId())) {
            throw new IpNotBlockedException(ip);
        }
        invalidateAfterCommit();
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(0L).with(Map.of("ip", ip)).build();
    }

    // ----- the allow-list switch, from PUT /configurations

    @Override
    public void check(final GlobalConfigurationProperty property) {
        if (!AccessSettings.NAMES.contains(property.getName())) {
            return;
        }
        if (AccessSettings.ALLOW_LIST.equals(property.getName()) && property.isEnabled()) {
            final IpAccessStore.Snapshot snapshot = this.store.snapshot();
            if (snapshot.tenantNetworks().isEmpty()) {
                throw new GeneralPlatformDomainRuleException("error.msg.ipaccess.allow.list.empty", "Add the addresses that may reach the "
                        + "system before enforcing the allow-list: it is empty, so only internal addresses could.");
            }
            final InetAddress caller = callerAddress();
            if (!this.resolver.isInternal(caller) && !snapshot.tenantAllows(caller)) {
                throw lockout("Your own address " + text(caller) + " is not on the allow-list: add it first.");
            }
        }
        invalidateAfterCommit();
    }

    // -----

    private InetAddress callerAddress() {
        return IpNetwork.literal(ClientAddress.ip());
    }

    private static String text(final InetAddress address) {
        return address == null ? "(unknown)" : IpNetwork.canonical(address);
    }

    private static GeneralPlatformDomainRuleException lockout(final String message) {
        return new GeneralPlatformDomainRuleException("error.msg.ipaccess.would.lock.you.out", message);
    }

    private void invalidateAfterCommit() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {

                @Override
                public void afterCommit() {
                    IpAccessService.this.store.invalidate();
                }
            });
        } else {
            this.store.invalidate();
        }
    }
}
