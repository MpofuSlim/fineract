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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ClientIdentityServiceTest {

    private ClientIdentityStore store;
    private ClientIdentityService service;
    private final ClientIdentityStore.Facts facts = new ClientIdentityStore.Facts(5L, "t@example.org", "0771234567", "Tendai", "Moyo",
            LocalDate.of(1990, 1, 2), List.of("63123456X18"));

    private static ClientIdentityStore.Candidate client(final long id, final String hierarchy) {
        return new ClientIdentityStore.Candidate(id, "Client " + id, "00000000" + id, 1L, "Branch", hierarchy, 300);
    }

    private void rules(final String email, final String mobile, final String nameDob, final String document) {
        final Map<String, String> outcomes = new LinkedHashMap<>();
        outcomes.put("EMAIL", email);
        outcomes.put("MOBILE", mobile);
        outcomes.put("NAME_DOB", nameDob);
        outcomes.put("DOCUMENT", document);
        when(this.store.outcomes()).thenReturn(outcomes);
    }

    @BeforeEach
    void setUp() {
        this.store = mock(ClientIdentityStore.class);
        this.service = new ClientIdentityService(this.store, null, null);
        when(this.store.byEmail(any(), any())).thenReturn(List.of());
        when(this.store.byMobile(any(), any())).thenReturn(List.of());
        when(this.store.byNameAndBirthDate(any(), any(), any(), any())).thenReturn(List.of());
        when(this.store.byDocument(anyList(), any())).thenReturn(List.of());
    }

    @Test
    void aRuleSetToNoneIsNotLookedAt() {
        rules("NONE", "NONE", "NONE", "NONE");
        assertEquals(List.of(), this.service.matches(this.facts, 5L, "."));
        verify(this.store, never()).byEmail(any(), any());
        verify(this.store, never()).byDocument(anyList(), any());
    }

    @Test
    void aClientMatchedOnSeveralFieldsIsOneMatchWithTheStrongestOutcome() {
        rules("WARNING", "ERROR", "NONE", "WARNING");
        when(this.store.byEmail(any(), any())).thenReturn(List.of(client(9, ".1.")));
        when(this.store.byMobile(any(), any())).thenReturn(List.of(client(9, ".1.")));
        when(this.store.byDocument(anyList(), any())).thenReturn(List.of(client(11, ".1.")));
        final List<ClientIdentityService.Match> matches = this.service.matches(this.facts, 5L, ".");
        assertEquals(2, matches.size());
        assertEquals(List.of("EMAIL", "MOBILE"), matches.get(0).matchedOn());
        assertEquals("ERROR", matches.get(0).outcome());
        assertEquals(List.of("DOCUMENT"), matches.get(1).matchedOn());
        assertEquals("WARNING", matches.get(1).outcome());
    }

    @Test
    void aClientOfAnotherBranchIsNotNamed() {
        rules("WARNING", "NONE", "NONE", "NONE");
        when(this.store.byEmail(any(), any())).thenReturn(List.of(client(9, ".2."), client(10, ".1.4.")));
        final List<ClientIdentityService.Match> matches = this.service.matches(this.facts, 5L, ".1.");
        assertNull(matches.get(0).displayName(), "another branch: no name, no account number");
        assertNull(matches.get(0).accountNo());
        assertEquals("Branch", matches.get(0).officeName());
        assertEquals("Client 10", matches.get(1).displayName(), "under the user's office: named");
    }

    @Test
    void onlyAnErrorRefusesAClient() {
        rules("WARNING", "NONE", "NONE", "NONE");
        when(this.store.facts(5L)).thenReturn(Optional.of(this.facts));
        when(this.store.byEmail(any(), any())).thenReturn(List.of(client(9, ".1.")));
        this.service.requireNotDuplicate(5L);

        rules("ERROR", "NONE", "NONE", "NONE");
        final GeneralPlatformDomainRuleException refused = assertThrows(GeneralPlatformDomainRuleException.class,
                () -> this.service.requireNotDuplicate(5L));
        assertEquals("error.msg.client.duplicate", refused.getGlobalisationMessageCode());
    }

    @Test
    void aDocumentNumberMustMatchItsTypesFormatInFull() {
        when(this.store.identifier(3L)).thenReturn(Optional.of(new ClientIdentityStore.Identifier(3L, 5L, 21, "63-123456X18")));
        when(this.store.format(21)).thenReturn(Optional.of(new ClientIdentityStore.Format(21, "National ID", "\\d{2}-\\d{6,7}[A-Z]\\d{2}",
                "63-123456X18", "two digits, a dash, six or seven digits, a letter, two digits", null, null)));
        this.service.requireFormat(3L);

        when(this.store.identifier(4L)).thenReturn(Optional.of(new ClientIdentityStore.Identifier(4L, 5L, 21, "63-123456X18 extra")));
        assertThrows(PlatformApiDataValidationException.class, () -> this.service.requireFormat(4L));

        // a type with no format takes any number
        when(this.store.identifier(6L)).thenReturn(Optional.of(new ClientIdentityStore.Identifier(6L, 5L, 22, "anything")));
        when(this.store.format(22)).thenReturn(Optional.of(new ClientIdentityStore.Format(22, "Passport", null, null, null, null, null)));
        this.service.requireFormat(6L);
    }

    @Test
    void namesCompareWithoutCaseOrExtraSpaces() {
        assertEquals("TENDAI MOYO", ClientIdentityStore.norm("  tendai   Moyo "));
    }
}
