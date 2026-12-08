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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import java.math.BigDecimal;
import java.util.Optional;
import java.util.Set;
import org.apache.fineract.infrastructure.codes.domain.CodeValueRepositoryWrapper;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.portfolio.client.domain.Client;
import org.apache.fineract.portfolio.collateralmanagement.domain.ClientCollateralManagement;
import org.apache.fineract.portfolio.collateralmanagement.domain.ClientCollateralManagementRepositoryWrapper;
import org.apache.fineract.portfolio.collateralmanagement.domain.CollateralManagementDomain;
import org.apache.fineract.portfolio.loanaccount.domain.LoanCollateralManagement;
import org.apache.fineract.portfolio.loanaccount.domain.LoanCollateralManagementRepository;
import org.apache.fineract.portfolio.loanaccount.exception.InvalidAmountOfCollateralQuantity;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class LoanCollateralAssemblerTest {

    private ClientCollateralManagementRepositoryWrapper clientCollaterals;
    private LoanCollateralManagementRepository pledges;
    private LoanCollateralAssembler assembler;

    @BeforeEach
    void setUp() {
        clientCollaterals = mock(ClientCollateralManagementRepositoryWrapper.class);
        pledges = mock(LoanCollateralManagementRepository.class);
        assembler = new LoanCollateralAssembler(new FromJsonHelper(), mock(CodeValueRepositoryWrapper.class), pledges, clientCollaterals);
    }

    private ClientCollateralManagement clientCollateral(final long id, final String quantity) {
        final ClientCollateralManagement item = ClientCollateralManagement.createNew(new BigDecimal(quantity), mock(Client.class),
                mock(CollateralManagementDomain.class));
        when(clientCollaterals.getCollateral(id)).thenReturn(item);
        return item;
    }

    private static JsonElement request(final String collateral) {
        return JsonParser.parseString("{\"locale\":\"en\",\"collateral\":[" + collateral + "]}");
    }

    @Test
    void theValidatorsPassChangesNoClientCollateral() {
        final ClientCollateralManagement house = clientCollateral(4L, "1");

        final Set<LoanCollateralManagement> pledged = assembler.checkFromParsedJson(request("{\"clientCollateralId\":4,\"quantity\":1}"));

        assertEquals(1, pledged.size());
        assertEquals(0, BigDecimal.ONE.compareTo(house.getQuantity()));
    }

    @Test
    void anApplicationPledgingAllOfAnItemTakesItOnce() {
        // What a loan application does: the validator checks, then the assembler saves. Upstream took the quantity
        // twice, so pledging a house (quantity 1) was refused at the second pass.
        final ClientCollateralManagement house = clientCollateral(4L, "1");
        final JsonElement application = request("{\"clientCollateralId\":4,\"quantity\":1}");

        assembler.checkFromParsedJson(application);
        assembler.fromParsedJson(application);

        assertEquals(0, BigDecimal.ZERO.compareTo(house.getQuantity()));
    }

    @Test
    void anApplicationTakesAPartOfAnItemOnce() {
        final ClientCollateralManagement cattle = clientCollateral(5L, "10");
        final JsonElement application = request("{\"clientCollateralId\":5,\"quantity\":3}");

        assembler.checkFromParsedJson(application);
        assembler.fromParsedJson(application);

        assertEquals(0, new BigDecimal("7").compareTo(cattle.getQuantity()));
    }

    @Test
    void pledgingMoreThanTheClientHasIsRefusedByTheCheck() {
        final ClientCollateralManagement cattle = clientCollateral(5L, "2");

        assertThrows(InvalidAmountOfCollateralQuantity.class,
                () -> assembler.checkFromParsedJson(request("{\"clientCollateralId\":5,\"quantity\":3}")));
        assertEquals(0, new BigDecimal("2").compareTo(cattle.getQuantity()));
    }

    @Test
    void anExistingPledgeKeepingItsQuantityLeavesTheClientsFreeQuantityAlone() {
        // 10 head of cattle, 3 already pledged to this loan: 7 are free. Modifying the application without changing
        // the pledge must leave 7 free; upstream set the free quantity to the pledged one (3).
        final ClientCollateralManagement cattle = clientCollateral(5L, "7");
        final LoanCollateralManagement existing = LoanCollateralManagement.fromExisting(cattle, new BigDecimal("3"), null, null, 21L);
        when(pledges.findById(21L)).thenReturn(Optional.of(existing));

        assembler.fromParsedJson(request("{\"id\":21,\"clientCollateralId\":5,\"quantity\":3}"));

        assertEquals(0, new BigDecimal("7").compareTo(cattle.getQuantity()));
    }

    @Test
    void anExistingPledgeThatGrowsTakesTheDifference() {
        final ClientCollateralManagement cattle = clientCollateral(5L, "7");
        final LoanCollateralManagement existing = LoanCollateralManagement.fromExisting(cattle, new BigDecimal("3"), null, null, 21L);
        when(pledges.findById(21L)).thenReturn(Optional.of(existing));

        assembler.fromParsedJson(request("{\"id\":21,\"clientCollateralId\":5,\"quantity\":5}"));

        assertEquals(0, new BigDecimal("5").compareTo(cattle.getQuantity()));
    }
}
