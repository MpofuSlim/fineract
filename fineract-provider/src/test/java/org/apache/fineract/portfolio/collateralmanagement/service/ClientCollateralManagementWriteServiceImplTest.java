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
package org.apache.fineract.portfolio.collateralmanagement.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.List;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.portfolio.client.domain.Client;
import org.apache.fineract.portfolio.client.domain.ClientRepositoryWrapper;
import org.apache.fineract.portfolio.collateralmanagement.data.ClientCollateralCreateRequest;
import org.apache.fineract.portfolio.collateralmanagement.data.ClientCollateralUpdateRequest;
import org.apache.fineract.portfolio.collateralmanagement.data.ClientCollateralUpdateResponse;
import org.apache.fineract.portfolio.collateralmanagement.domain.ClientCollateralManagement;
import org.apache.fineract.portfolio.collateralmanagement.domain.ClientCollateralManagementRepositoryWrapper;
import org.apache.fineract.portfolio.collateralmanagement.domain.CollateralManagementDomain;
import org.apache.fineract.portfolio.collateralmanagement.domain.CollateralManagementRepositoryWrapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class ClientCollateralManagementWriteServiceImplTest {

    private static final long CLIENT_ID = 7L;
    private static final long OTHER_CLIENT_ID = 9L;
    private static final long COLLATERAL_TYPE_ID = 3L;

    private ClientCollateralManagementRepositoryWrapper clientCollaterals;
    private CollateralManagementRepositoryWrapper collateralTypes;
    private ClientRepositoryWrapper clients;
    private ClientCollateralManagementWriteServiceImpl service;

    private Client client;
    private Client otherClient;
    private CollateralManagementDomain landTitle;

    @BeforeEach
    void setUp() {
        clientCollaterals = mock(ClientCollateralManagementRepositoryWrapper.class);
        collateralTypes = mock(CollateralManagementRepositoryWrapper.class);
        clients = mock(ClientRepositoryWrapper.class);
        service = new ClientCollateralManagementWriteServiceImpl(clientCollaterals, collateralTypes, clients);

        // Mockito answers 0 for an unstubbed Long getter, which would make every client "the same client".
        client = mock(Client.class);
        when(client.getId()).thenReturn(CLIENT_ID);
        otherClient = mock(Client.class);
        when(otherClient.getId()).thenReturn(OTHER_CLIENT_ID);
        landTitle = mock(CollateralManagementDomain.class);
        when(landTitle.getId()).thenReturn(COLLATERAL_TYPE_ID);

        when(clients.findOneWithNotFoundDetection(CLIENT_ID, false)).thenReturn(client);
        when(collateralTypes.getCollateral(COLLATERAL_TYPE_ID)).thenReturn(landTitle);
    }

    private static ClientCollateralCreateRequest create(final String referenceNumber, final String location) {
        return ClientCollateralCreateRequest.builder().clientId(CLIENT_ID).collateralId(COLLATERAL_TYPE_ID).quantity(BigDecimal.ONE)
                .referenceNumber(referenceNumber).location(location).build();
    }

    private ClientCollateralManagement heldBy(final Client holderClient, final long id) {
        final ClientCollateralManagement holder = mock(ClientCollateralManagement.class);
        when(holder.getId()).thenReturn(id);
        when(holder.getClient()).thenReturn(holderClient);
        return holder;
    }

    @Test
    void referenceKeyIgnoresCaseAndSpacesButKeepsPunctuation() {
        assertEquals("DT1234/2019", ClientCollateralManagement.referenceKeyOf(" dt 1234/2019 "));
        assertEquals("DT1234-2019", ClientCollateralManagement.referenceKeyOf("DT1234-2019"));
        assertNull(ClientCollateralManagement.referenceKeyOf("   "));
        assertNull(ClientCollateralManagement.referenceKeyOf(null));
    }

    @Test
    void createStoresTrimmedReferenceAndLocation() {
        when(clientCollaterals.findByCollateralAndReferenceKey(COLLATERAL_TYPE_ID, "DT1234/2019")).thenReturn(List.of());

        service.createClientCollateralProduct(create("  DT 1234/2019 ", " Stand 42, Borrowdale, Harare "));

        final ArgumentCaptor<ClientCollateralManagement> saved = ArgumentCaptor.forClass(ClientCollateralManagement.class);
        verify(clientCollaterals).saveAndFlush(saved.capture());
        assertEquals("DT 1234/2019", saved.getValue().getReferenceNumber());
        assertEquals("DT1234/2019", saved.getValue().getReferenceKey());
        assertEquals("Stand 42, Borrowdale, Harare", saved.getValue().getLocation());
    }

    @Test
    void createWithoutReferenceSkipsTheDuplicateCheck() {
        service.createClientCollateralProduct(create(null, null));

        verify(clientCollaterals, never()).findByCollateralAndReferenceKey(anyLong(), anyString());
        verify(clientCollaterals).saveAndFlush(any());
    }

    @Test
    void createIsRefusedWhenAnotherClientHoldsTheSameReference() {
        final ClientCollateralManagement holder = heldBy(otherClient, 55L);
        when(clientCollaterals.findByCollateralAndReferenceKey(COLLATERAL_TYPE_ID, "DT1234/2019")).thenReturn(List.of(holder));

        final PlatformApiDataValidationException refused = assertThrows(PlatformApiDataValidationException.class,
                () -> service.createClientCollateralProduct(create("dt1234/2019", null)));

        assertEquals("referenceNumber", refused.getErrors().get(0).getParameterName());
        assertEquals("validation.msg.client-collateral.referenceNumber.already.held.by.another.client",
                refused.getErrors().get(0).getUserMessageGlobalisationCode());
        verify(clientCollaterals, never()).saveAndFlush(any());
    }

    @Test
    void theSameClientMayRecordTheSameReferenceAgain() {
        final ClientCollateralManagement ownEarlierRecord = heldBy(client, 41L);
        when(clientCollaterals.findByCollateralAndReferenceKey(COLLATERAL_TYPE_ID, "DT1234/2019")).thenReturn(List.of(ownEarlierRecord));

        service.createClientCollateralProduct(create("DT1234/2019", null));

        verify(clientCollaterals).saveAndFlush(any());
    }

    @Test
    void createRefusesAReferenceOverOneHundredCharacters() {
        assertThrows(PlatformApiDataValidationException.class, () -> service.createClientCollateralProduct(create("X".repeat(101), null)));
        verify(clientCollaterals, never()).saveAndFlush(any());
    }

    @Test
    void updateMayChangeOnlyTheLocation() {
        final ClientCollateralManagement item = ClientCollateralManagement.createNew(BigDecimal.TEN, client, landTitle, "DT1234/2019",
                "Old yard");
        when(clientCollaterals.getCollateral(5L)).thenReturn(item);

        final ClientCollateralUpdateResponse response = service.updateClientCollateralProduct(
                ClientCollateralUpdateRequest.builder().clientId(CLIENT_ID).collateralId(5L).location("New yard").build());

        assertEquals("New yard", item.getLocation());
        assertEquals(BigDecimal.TEN, item.getQuantity());
        assertEquals("New yard", response.getChanges().getLocation());
        assertNull(response.getChanges().getQuantity());
        verify(clientCollaterals, never()).findByCollateralAndReferenceKey(anyLong(), anyString());
    }

    @Test
    void anEmptyReferenceClearsIt() {
        final ClientCollateralManagement item = ClientCollateralManagement.createNew(BigDecimal.ONE, client, landTitle, "DT1234/2019",
                null);
        when(clientCollaterals.getCollateral(5L)).thenReturn(item);

        final ClientCollateralUpdateResponse response = service.updateClientCollateralProduct(
                ClientCollateralUpdateRequest.builder().clientId(CLIENT_ID).collateralId(5L).referenceNumber("").build());

        assertNull(item.getReferenceNumber());
        assertNull(item.getReferenceKey());
        assertEquals("", response.getChanges().getReferenceNumber());
    }

    @Test
    void updateIsRefusedWhenTheNewReferenceIsAnotherClientsAsset() {
        final ClientCollateralManagement item = ClientCollateralManagement.createNew(BigDecimal.ONE, client, landTitle, null, null);
        when(clientCollaterals.getCollateral(5L)).thenReturn(item);
        final ClientCollateralManagement holder = heldBy(otherClient, 55L);
        when(clientCollaterals.findByCollateralAndReferenceKey(COLLATERAL_TYPE_ID, "AEZ4567")).thenReturn(List.of(holder));

        assertThrows(PlatformApiDataValidationException.class, () -> service.updateClientCollateralProduct(
                ClientCollateralUpdateRequest.builder().clientId(CLIENT_ID).collateralId(5L).referenceNumber("aez 4567").build()));
        verify(clientCollaterals, never()).updateClientCollateralProduct(any());
    }

    @Test
    void updateWithNothingToChangeIsRefused() {
        final ClientCollateralManagement item = ClientCollateralManagement.createNew(BigDecimal.ONE, client, landTitle, null, null);
        when(clientCollaterals.getCollateral(5L)).thenReturn(item);

        assertThrows(PlatformApiDataValidationException.class, () -> service
                .updateClientCollateralProduct(ClientCollateralUpdateRequest.builder().clientId(CLIENT_ID).collateralId(5L).build()));
    }

    @Test
    void updatingOnlyTheQuantityStillWorksAsBefore() {
        final ClientCollateralManagement item = ClientCollateralManagement.createNew(BigDecimal.ONE, client, landTitle, "DT1", "Yard");
        when(clientCollaterals.getCollateral(5L)).thenReturn(item);

        final ClientCollateralUpdateResponse response = service.updateClientCollateralProduct(ClientCollateralUpdateRequest.builder()
                .clientId(CLIENT_ID).collateralId(5L).quantity(BigDecimal.valueOf(3)).locale("en").build());

        assertEquals(BigDecimal.valueOf(3), item.getQuantity());
        assertEquals(BigDecimal.valueOf(3), response.getChanges().getQuantity());
        assertNull(response.getChanges().getReferenceNumber());
        assertEquals("DT1", item.getReferenceNumber());
    }
}
