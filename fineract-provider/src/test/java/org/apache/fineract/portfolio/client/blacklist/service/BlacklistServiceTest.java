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
package org.apache.fineract.portfolio.client.blacklist.service;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.google.gson.JsonParser;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.apache.fineract.infrastructure.businessdate.domain.BusinessDateType;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.domain.FineractPlatformTenant;
import org.apache.fineract.infrastructure.core.exception.AbstractPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.apache.fineract.infrastructure.event.business.service.BusinessEventNotifierService;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.client.blacklist.data.BlacklistEntryData;
import org.apache.fineract.portfolio.client.blacklist.exception.ClientBlacklistedException;
import org.apache.fineract.portfolio.client.blacklist.service.BlacklistStore.ClientDocument;
import org.apache.fineract.portfolio.client.blacklist.service.BlacklistStore.ClientFacts;
import org.apache.fineract.portfolio.client.blacklist.service.BlacklistStore.NewEntry;
import org.apache.fineract.useradministration.domain.AppUser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class BlacklistServiceTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 8);
    private static final int NATIONAL_ID = 21;
    private static final int PASSPORT = 22;

    private BlacklistStore store;
    private BlacklistWriteService writeService;
    private BlacklistGuard guard;

    @BeforeEach
    void setUp() {
        ThreadLocalContextUtil.setTenant(new FineractPlatformTenant(1L, "default", "Default", "Africa/Harare", null));
        ThreadLocalContextUtil.setBusinessDates(new HashMap<>(Map.of(BusinessDateType.BUSINESS_DATE, TODAY)));
        store = mock(BlacklistStore.class);
        final PlatformSecurityContext context = mock(PlatformSecurityContext.class);
        final AppUser user = mock(AppUser.class);
        when(user.getId()).thenReturn(1L);
        when(context.authenticatedUser()).thenReturn(user);
        writeService = new BlacklistWriteService(store, new FromJsonHelper(), context);
        guard = new BlacklistGuard(mock(BusinessEventNotifierService.class), store);
    }

    @AfterEach
    void tearDown() {
        ThreadLocalContextUtil.reset();
    }

    private static JsonCommand command(final String body) {
        return JsonCommand.from(body, JsonParser.parseString(body), new FromJsonHelper(), "BLACKLIST", null, null, null, null, null, null,
                null, null, null, null, null, null, null);
    }

    private static BlacklistEntryData entry(final long id, final Long clientId, final Integer documentTypeId, final boolean active) {
        return new BlacklistEntryData(id, clientId, null, documentTypeId, null, "63-123456X18", null, "Tendai Moyo", null, "Fraud", null,
                active, "mifos", TODAY, null, null, null, null, "LENDING");
    }

    @Test
    void documentNumbersCompareWithoutCaseSpacesDashesSlashesOrDots() {
        assertEquals("63123456X18", BlacklistKeys.documentKey(" 63-123456 x 18 "));
        assertEquals("AB1234567", BlacklistKeys.documentKey("ab.123/4567"));
        assertNull(BlacklistKeys.documentKey(" - "));
    }

    @Test
    void mobileNumbersCompareOnTheirLastNineDigits() {
        assertEquals("771234567", BlacklistKeys.mobileKey("+263 77 123 4567"));
        assertEquals("771234567", BlacklistKeys.mobileKey("0771234567"));
        assertEquals("771234567", BlacklistKeys.mobileKey("263771234567"));
        assertNull(BlacklistKeys.mobileKey("12345"));
    }

    @Test
    void aDocumentOfAnotherTypeDoesNotMatch() {
        final List<ClientDocument> passport = List.of(new ClientDocument(PASSPORT, "63123456X18"));
        assertNull(BlacklistStore.howItMatches(entry(1, null, NATIONAL_ID, true), "63123456X18", null, 5L, passport, null));
        assertEquals("document", BlacklistStore.howItMatches(entry(1, null, null, true), "63123456X18", null, 5L, passport, null));
        assertEquals("client", BlacklistStore.howItMatches(entry(1, 5L, null, true), null, null, 5L, List.of(), null));
        assertEquals("mobile", BlacklistStore.howItMatches(entry(1, null, null, true), null, "771234567", 5L, List.of(), "771234567"));
    }

    @Test
    void theGuardRefusesAListedClient() {
        final ClientFacts facts = new ClientFacts(5L, "Tendai Moyo", "0771234567", List.of());
        when(store.clientFacts(5L)).thenReturn(Optional.of(facts));
        when(store.activeMatchesForClient(facts)).thenReturn(List.of(entry(3, 5L, null, true).withMatchedBy("client")));

        final ClientBlacklistedException refused = assertThrows(ClientBlacklistedException.class, () -> guard.refuseIfBlacklisted(5L));
        assertEquals("error.msg.client.blacklisted", refused.getGlobalisationMessageCode());
    }

    @Test
    void theGuardLetsAnUnlistedClientAndAGroupThrough() {
        final ClientFacts facts = new ClientFacts(6L, "Rudo Banda", null, List.of());
        when(store.clientFacts(6L)).thenReturn(Optional.of(facts));
        when(store.activeMatchesForClient(facts)).thenReturn(List.of());

        assertDoesNotThrow(() -> guard.refuseIfBlacklisted(6L));
        assertDoesNotThrow(() -> guard.refuseIfBlacklisted(null));
    }

    @Test
    void addingByClientTakesTheClientsNameAndStampsTheBusinessDate() {
        final ClientFacts facts = new ClientFacts(5L, "Tendai Moyo", "0771234567", List.of());
        when(store.clientFacts(5L)).thenReturn(Optional.of(facts));
        when(store.activeMatches(any(), anyList(), any())).thenReturn(List.of());
        when(store.activeMatchesForClient(facts)).thenReturn(List.of());
        when(store.insert(any())).thenReturn(3L);

        writeService.create(command("{\"clientId\":5,\"reason\":\"Fraud\"}"));

        final ArgumentCaptor<NewEntry> saved = ArgumentCaptor.forClass(NewEntry.class);
        verify(store).insert(saved.capture());
        assertEquals("Tendai Moyo", saved.getValue().fullName());
        assertEquals(TODAY, saved.getValue().addedOnDate());
        assertEquals(1L, saved.getValue().addedBy());
    }

    @Test
    void addingByClientRecordsTheirMobileAndFirstDocumentSoTheSamePersonMatchesAsANewClient() {
        final ClientFacts facts = new ClientFacts(5L, "Tendai Moyo", "0771234567",
                List.of(new ClientDocument(NATIONAL_ID, "63123456X18"), new ClientDocument(NATIONAL_ID + 1, "FN123456")));
        when(store.clientFacts(5L)).thenReturn(Optional.of(facts));
        when(store.activeMatches(any(), anyList(), any())).thenReturn(List.of());
        when(store.activeMatchesForClient(facts)).thenReturn(List.of());
        when(store.insert(any())).thenReturn(3L);

        writeService.create(command("{\"clientId\":5,\"reason\":\"Fraud\"}"));

        final ArgumentCaptor<NewEntry> saved = ArgumentCaptor.forClass(NewEntry.class);
        verify(store).insert(saved.capture());
        assertEquals("0771234567", saved.getValue().mobileNo());
        assertEquals(NATIONAL_ID, saved.getValue().documentTypeId());
        assertEquals("63123456X18", saved.getValue().documentKey());
    }

    @Test
    void whatTheRequestNamesIsKeptOverTheClientsOwn() {
        final ClientFacts facts = new ClientFacts(5L, "Tendai Moyo", "0771234567", List.of(new ClientDocument(NATIONAL_ID, "63123456X18")));
        when(store.clientFacts(5L)).thenReturn(Optional.of(facts));
        when(store.activeMatches(any(), anyList(), any())).thenReturn(List.of());
        when(store.activeMatchesForClient(facts)).thenReturn(List.of());
        when(store.isIdentityDocumentType(NATIONAL_ID)).thenReturn(true);
        when(store.insert(any())).thenReturn(3L);

        writeService.create(command("{\"clientId\":5,\"mobileNo\":\"0712000000\",\"documentTypeId\":" + NATIONAL_ID
                + ",\"documentKey\":\"63-999999-Z-18\",\"reason\":\"Fraud\"}"));

        final ArgumentCaptor<NewEntry> saved = ArgumentCaptor.forClass(NewEntry.class);
        verify(store).insert(saved.capture());
        assertEquals("0712000000", saved.getValue().mobileNo());
        assertEquals("63-999999-Z-18", saved.getValue().documentKey());
    }

    @Test
    void anEntryMustNameSomeone() {
        final PlatformApiDataValidationException refused = assertThrows(PlatformApiDataValidationException.class,
                () -> writeService.create(command("{\"fullName\":\"Nobody\",\"reason\":\"x\"}")));

        assertEquals("validation.msg.blacklist.clientId.person.not.named", refused.getErrors().get(0).getUserMessageGlobalisationCode());
        verify(store, never()).insert(any());
    }

    @Test
    void aClientAlreadyListedByTheirDocumentIsNotListedAgain() {
        final ClientFacts facts = new ClientFacts(5L, "Tendai Moyo", null, List.of(new ClientDocument(NATIONAL_ID, "63123456X18")));
        when(store.clientFacts(5L)).thenReturn(Optional.of(facts));
        when(store.activeMatches(any(), anyList(), any())).thenReturn(List.of());
        when(store.activeMatchesForClient(facts)).thenReturn(List.of(entry(2, null, NATIONAL_ID, true).withMatchedBy("document")));

        final PlatformApiDataValidationException refused = assertThrows(PlatformApiDataValidationException.class,
                () -> writeService.create(command("{\"clientId\":5,\"reason\":\"Fraud\"}")));

        assertEquals("validation.msg.blacklist.documentKey.already.listed", refused.getErrors().get(0).getUserMessageGlobalisationCode());
        verify(store, never()).insert(any());
    }

    @Test
    void aShortMobileNumberIsRefused() {
        assertThrows(PlatformApiDataValidationException.class,
                () -> writeService.create(command("{\"mobileNo\":\"12345\",\"fullName\":\"X\",\"reason\":\"x\"}")));
    }

    @Test
    void removingNeedsAReasonAndHappensOnce() {
        when(store.findOne(3L)).thenReturn(Optional.of(entry(3, 5L, null, true)));
        assertThrows(PlatformApiDataValidationException.class, () -> writeService.remove(3L, command("{}")));

        when(store.remove(3L, 1L, TODAY, "Settled")).thenReturn(true);
        writeService.remove(3L, command("{\"removalReason\":\"Settled\"}"));
        verify(store).remove(3L, 1L, TODAY, "Settled");

        when(store.findOne(4L)).thenReturn(Optional.of(entry(4, 5L, null, false)));
        assertThrows(AbstractPlatformDomainRuleException.class, () -> writeService.remove(4L, command("{\"removalReason\":\"Again\"}")));
    }

    @Test
    void whoAnEntryNamesCannotBeChanged() {
        when(store.findOne(3L)).thenReturn(Optional.of(entry(3, 5L, null, true)));

        assertThrows(RuntimeException.class, () -> writeService.update(3L, command("{\"clientId\":6}")));
        verify(store, never()).updateDetails(anyLong(), any(), any(), any(), any(), any());
    }
}
