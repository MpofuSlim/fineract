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
package org.apache.fineract.portfolio.savings.mandate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonParser;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.portfolio.savings.mandate.domain.MandateRule;
import org.apache.fineract.portfolio.savings.mandate.domain.MandateRule.Mandate;
import org.apache.fineract.portfolio.savings.mandate.domain.MandateRule.Party;
import org.apache.fineract.portfolio.savings.mandate.domain.MandateRule.Refusal;
import org.apache.fineract.portfolio.savings.mandate.domain.MandateRule.Role;
import org.apache.fineract.portfolio.savings.mandate.domain.MandateRule.Rule;
import org.apache.fineract.portfolio.savings.mandate.service.SavingsSignatures;
import org.junit.jupiter.api.Test;

class SavingsMandateRuleTest {

    private static final LocalDate TODAY = LocalDate.of(2027, 3, 15);
    private static final Long PRIMARY = 1L;
    private static final Long JOINT = 2L;
    private static final Long OTHER_JOINT = 3L;
    private static final Long ATTORNEY = 4L;
    private static final Long THIRD_PARTY = 5L;
    private static final Long STRANGER = 9L;

    private static Mandate person(final Rule rule, final Integer count, final String above) {
        return new Mandate(rule, count, above == null ? null : new BigDecimal(above), PRIMARY, true);
    }

    private static Party party(final Long client, final Role role) {
        return new Party(client, role, null, null, null, null);
    }

    private static String code(final Mandate mandate, final List<Party> parties, final String amount, final Long... signedBy) {
        final Refusal refusal = MandateRule.check(mandate, parties, new BigDecimal(amount), TODAY, List.of(signedBy), id -> "client " + id);
        return refusal == null ? "ok" : refusal.code();
    }

    @Test
    void aGovernedAccountNeedsSomeoneToSign() {
        assertEquals("not.signed", code(person(Rule.ANY_ONE, null, null), List.of(), "10"));
    }

    @Test
    void anyOneHolderSignsAlone() {
        final List<Party> parties = List.of(party(JOINT, Role.JOINT_HOLDER));
        assertEquals("ok", code(person(Rule.ANY_ONE, null, null), parties, "10", PRIMARY));
        assertEquals("ok", code(person(Rule.ANY_ONE, null, null), parties, "10", JOINT));
        assertEquals("signer.not.on.account", code(person(Rule.ANY_ONE, null, null), parties, "10", STRANGER));
    }

    @Test
    void anyTwoNeedsTwoDifferentPeople() {
        final List<Party> parties = List.of(party(JOINT, Role.JOINT_HOLDER), party(OTHER_JOINT, Role.JOINT_HOLDER));
        final Mandate anyTwo = person(Rule.ANY_N, 2, null);
        assertEquals("more.signatures", code(anyTwo, parties, "10", PRIMARY));
        assertEquals("more.signatures", code(anyTwo, parties, "10", PRIMARY, PRIMARY));
        assertEquals("ok", code(anyTwo, parties, "10", PRIMARY, OTHER_JOINT));
    }

    @Test
    void allMeansEveryHolderAndNamesWhoIsMissing() {
        final List<Party> parties = List.of(party(JOINT, Role.JOINT_HOLDER));
        final Refusal refusal = MandateRule.check(person(Rule.ALL, null, null), parties, BigDecimal.TEN, TODAY, List.of(PRIMARY),
                id -> "client " + id);
        assertEquals("all.must.sign", refusal.code());
        assertTrue(refusal.message().contains("client 2"), refusal.message());
        assertEquals("ok", code(person(Rule.ALL, null, null), parties, "10", PRIMARY, JOINT));
    }

    @Test
    void theRuleAppliesOnlyAboveTheAmount() {
        final List<Party> parties = List.of(party(JOINT, Role.JOINT_HOLDER));
        final Mandate allAboveAThousand = person(Rule.ALL, null, "1000");
        assertEquals("ok", code(allAboveAThousand, parties, "1000", JOINT));
        assertEquals("all.must.sign", code(allAboveAThousand, parties, "1000.01", JOINT));
    }

    @Test
    void anAttorneyCountsAsTheHolderTheySignFor() {
        final List<Party> parties = List.of(party(JOINT, Role.JOINT_HOLDER),
                new Party(ATTORNEY, Role.ATTORNEY, JOINT, new BigDecimal("500"), null, null));
        final Mandate anyTwo = person(Rule.ANY_N, 2, null);
        assertEquals("ok", code(anyTwo, parties, "400", PRIMARY, ATTORNEY));
        // the holder and their attorney are one signature, not two
        assertEquals("more.signatures", code(anyTwo, parties, "400", JOINT, ATTORNEY));
        assertEquals("signer.over.limit", code(anyTwo, parties, "600", PRIMARY, ATTORNEY));
    }

    @Test
    void anAttorneyForSomeoneNoLongerOnTheAccountSignsForNoOne() {
        final List<Party> parties = List.of(new Party(ATTORNEY, Role.ATTORNEY, JOINT, null, null, null));
        assertEquals("attorney.for.someone.gone", code(person(Rule.ANY_ONE, null, null), parties, "10", ATTORNEY));
    }

    @Test
    void aMandateHolderAuthorisesAloneWithinTheLimit() {
        final List<Party> parties = List.of(party(JOINT, Role.JOINT_HOLDER),
                new Party(THIRD_PARTY, Role.MANDATE, null, new BigDecimal("200"), null, null));
        assertEquals("ok", code(person(Rule.ALL, null, null), parties, "200", THIRD_PARTY));
        assertEquals("signer.over.limit", code(person(Rule.ALL, null, null), parties, "200.50", THIRD_PARTY));
    }

    @Test
    void aPartyCountsOnlyBetweenItsDates() {
        final List<Party> parties = List.of(new Party(JOINT, Role.JOINT_HOLDER, null, null, null, TODAY.minusDays(1)),
                new Party(OTHER_JOINT, Role.JOINT_HOLDER, null, null, TODAY.plusDays(1), null));
        assertEquals("signer.not.on.account", code(person(Rule.ANY_ONE, null, null), parties, "10", JOINT));
        assertEquals("signer.not.on.account", code(person(Rule.ANY_ONE, null, null), parties, "10", OTHER_JOINT));
        // and the ALL rule counts only those in force
        assertEquals("ok", code(person(Rule.ALL, null, null), parties, "10", PRIMARY));
    }

    @Test
    void aCompanyDoesNotSignItsSignatoriesDo() {
        final Mandate company = new Mandate(Rule.ANY_N, 2, null, PRIMARY, false);
        final List<Party> parties = List.of(party(JOINT, Role.SIGNATORY), party(OTHER_JOINT, Role.SIGNATORY));
        assertEquals("signer.not.on.account", code(company, parties, "10", PRIMARY, JOINT));
        assertEquals("ok", code(company, parties, "10", JOINT, OTHER_JOINT));
        assertEquals(2, MandateRule.holders(company, parties, TODAY).size());
    }

    @Test
    void signedByIsAListOfClientIds() {
        assertEquals(List.of(), SavingsSignatures.current());
        assertEquals(List.of(3L, 5L), SavingsSignatures.with(command("{\"signedBy\": [3, 3, 5]}"), SavingsSignatures::current));
        assertEquals(List.of(), SavingsSignatures.current());
        assertEquals(List.of(), SavingsSignatures.with(command("{\"transactionAmount\": 5}"), SavingsSignatures::current));
        for (final String bad : List.of("{\"signedBy\": 3}", "{\"signedBy\": [\"3\"]}", "{\"signedBy\": [1.5]}", "{\"signedBy\": [0]}")) {
            assertThrows(PlatformApiDataValidationException.class, () -> SavingsSignatures.with(command(bad), SavingsSignatures::current),
                    bad);
            assertEquals(List.of(), SavingsSignatures.current(), bad);
        }
    }

    private static JsonCommand command(final String json) {
        return JsonCommand.fromJsonElement(1L, JsonParser.parseString(json));
    }
}
