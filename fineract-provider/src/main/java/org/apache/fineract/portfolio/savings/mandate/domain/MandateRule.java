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
package org.apache.fineract.portfolio.savings.mandate.domain;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;

/**
 * Who may sign for a savings account, and whether the people who signed for a debit are enough (BR comparison rows 50,
 * 52, 67).
 *
 * <ul>
 * <li>The <b>holders</b> are the people whose signatures the mandate counts: the account's own client when it is a
 * person (a company cannot sign), and every joint holder and signatory in force.</li>
 * <li>An <b>attorney</b> signs in place of one holder, and counts as that holder.</li>
 * <li>A <b>mandate holder</b> (a third party) may authorise a debit alone, up to the limit the mandate sets.</li>
 * <li>A party with a limit counts only for debits within it; a party counts only between its valid dates.</li>
 * </ul>
 * The rule says how many holders must sign: any one, any N, or all of them. With an amount set, the rule applies only
 * above it, and one holder's signature is enough at or below it.
 */
public final class MandateRule {

    private MandateRule() {}

    public enum Rule {
        ANY_ONE, ANY_N, ALL
    }

    public enum Role {

        JOINT_HOLDER, SIGNATORY, ATTORNEY, MANDATE;

        /** A joint holder or a signatory: someone the mandate counts in their own right. */
        public boolean holds() {
            return this == JOINT_HOLDER || this == SIGNATORY;
        }
    }

    /**
     * @param primarySigns
     *            whether the account's own client is a person, and so signs
     */
    public record Mandate(Rule rule, Integer requiredCount, BigDecimal aboveAmount, Long primaryClientId, boolean primarySigns) {
    }

    public record Party(Long clientId, Role role, Long forClientId, BigDecimal maxAmount, LocalDate validFrom, LocalDate validTo) {

        public boolean inForceOn(final LocalDate date) {
            return (this.validFrom == null || !date.isBefore(this.validFrom)) && (this.validTo == null || !date.isAfter(this.validTo));
        }

        boolean allows(final BigDecimal amount) {
            return this.maxAmount == null || amount.compareTo(this.maxAmount) <= 0;
        }
    }

    /** Why a debit is refused: a short code, a message for the teller, and the values it names. */
    public record Refusal(String code, String message, List<Object> args) {
    }

    /** The people whose signatures the mandate counts on this date. */
    public static Set<Long> holders(final Mandate mandate, final Collection<Party> parties, final LocalDate date) {
        final Set<Long> holders = new LinkedHashSet<>();
        if (mandate.primarySigns() && mandate.primaryClientId() != null) {
            holders.add(mandate.primaryClientId());
        }
        for (final Party party : parties) {
            if (party.role().holds() && party.inForceOn(date)) {
                holders.add(party.clientId());
            }
        }
        return holders;
    }

    /** How many holders must sign for this amount. */
    public static int needed(final Mandate mandate, final int holderCount, final BigDecimal amount) {
        if (mandate.aboveAmount() != null && amount.compareTo(mandate.aboveAmount()) <= 0) {
            return 1;
        }
        return switch (mandate.rule()) {
            case ANY_ONE -> 1;
            case ANY_N -> mandate.requiredCount() == null ? 1 : mandate.requiredCount();
            case ALL -> holderCount;
        };
    }

    /**
     * @param signedBy
     *            the client ids of the people who signed for the debit, as the teller recorded them
     * @param name
     *            a client's name, for the messages
     * @return null when the signatures are enough, else why not
     */
    public static Refusal check(final Mandate mandate, final Collection<Party> parties, final BigDecimal amount, final LocalDate date,
            final Collection<Long> signedBy, final Function<Long, String> name) {
        if (signedBy == null || signedBy.isEmpty()) {
            return new Refusal("not.signed",
                    "This account has an operating mandate: say who signed for this transaction (signedBy, a list of client ids).",
                    List.of());
        }
        final Set<Long> holders = holders(mandate, parties, date);
        final Set<Long> counted = new LinkedHashSet<>();
        boolean thirdPartyAuthorises = false;
        for (final Long signer : new LinkedHashSet<>(signedBy)) {
            if (Objects.equals(signer, mandate.primaryClientId()) && mandate.primarySigns()) {
                counted.add(signer);
                continue;
            }
            final List<Party> roles = new ArrayList<>();
            for (final Party party : parties) {
                if (Objects.equals(party.clientId(), signer) && party.inForceOn(date)) {
                    roles.add(party);
                }
            }
            if (roles.isEmpty()) {
                return new Refusal("signer.not.on.account", name.apply(signer) + " cannot sign for this account.", List.of(signer));
            }
            boolean signs = false;
            BigDecimal limit = null;
            Long goneFor = null;
            for (final Party party : roles) {
                if (!party.allows(amount)) {
                    limit = limit == null || party.maxAmount().compareTo(limit) > 0 ? party.maxAmount() : limit;
                    continue;
                }
                switch (party.role()) {
                    case JOINT_HOLDER, SIGNATORY -> {
                        counted.add(signer);
                        signs = true;
                    }
                    case ATTORNEY -> {
                        if (holders.contains(party.forClientId())) {
                            counted.add(party.forClientId());
                            signs = true;
                        } else {
                            goneFor = party.forClientId();
                        }
                    }
                    case MANDATE -> {
                        thirdPartyAuthorises = true;
                        signs = true;
                    }
                }
            }
            if (!signs) {
                if (limit != null) {
                    return new Refusal("signer.over.limit",
                            name.apply(signer) + " may sign for up to " + limit.stripTrailingZeros().toPlainString() + " on this account.",
                            List.of(signer, limit));
                }
                return new Refusal("attorney.for.someone.gone",
                        name.apply(signer) + " signs for " + name.apply(goneFor) + ", who can no longer sign for this account.",
                        List.of(signer, goneFor));
            }
        }
        if (thirdPartyAuthorises) {
            return null;
        }
        final int needed = needed(mandate, holders.size(), amount);
        if (mandate.rule() == Rule.ALL && needed == holders.size()) {
            final List<String> missing = new ArrayList<>();
            final List<Object> missingIds = new ArrayList<>();
            for (final Long holder : holders) {
                if (!counted.contains(holder)) {
                    missing.add(name.apply(holder));
                    missingIds.add(holder);
                }
            }
            if (!missing.isEmpty()) {
                return new Refusal("all.must.sign", "Every holder must sign for this account. Missing: " + String.join(", ", missing) + ".",
                        missingIds);
            }
            return null;
        }
        if (counted.size() < needed) {
            return new Refusal("more.signatures",
                    "This transaction needs " + needed + " signatures on this account; " + counted.size() + " given.",
                    List.of(needed, counted.size()));
        }
        return null;
    }
}
