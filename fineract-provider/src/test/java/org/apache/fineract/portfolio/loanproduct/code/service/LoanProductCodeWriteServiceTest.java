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
package org.apache.fineract.portfolio.loanproduct.code.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.google.gson.JsonParser;
import java.math.BigDecimal;
import java.util.Optional;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.portfolio.loanproduct.code.data.LoanProductCodeData;
import org.apache.fineract.portfolio.loanproduct.code.service.LoanProductCodeStore.ProductRanges;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class LoanProductCodeWriteServiceTest {

    private static final long PRODUCT = 2L;

    private LoanProductCodeStore store;
    private LoanProductCodeWriteService service;

    @BeforeEach
    void setUp() {
        store = mock(LoanProductCodeStore.class);
        service = new LoanProductCodeWriteService(store, new FromJsonHelper());
        // the product lends 100 to 10,000 over 3 to 36 repayments at 1 to 3% a period
        when(store.productRanges(PRODUCT)).thenReturn(
                Optional.of(new ProductRanges(new BigDecimal("100"), new BigDecimal("10000"), BigDecimal.ONE, new BigDecimal("3"), 3, 36)));
    }

    private static JsonCommand command(final String body) {
        return JsonCommand.from(body, JsonParser.parseString(body), new FromJsonHelper(), "LOANPRODUCTCODE", PRODUCT, null, null, null,
                null, null, null, null, null, null, null, null, null);
    }

    private static LoanProductCodeData existing(final long loans) {
        return new LoanProductCodeData(4L, PRODUCT, "SAL12", "Salary, 12 months", new BigDecimal("1.5"), 12, null, null, true, loans);
    }

    @Test
    void createStoresACodeInsideTheProductsRanges() {
        when(store.insert(eq(PRODUCT), eq("SAL12"), anyString(), any(), any(), any(), any(), anyBoolean())).thenReturn(4L);

        final CommandProcessingResult result = service.create(PRODUCT, command(
                "{\"code\":\"SAL12\",\"name\":\"Salary, 12 months\",\"interestRatePerPeriod\":1.5,\"numberOfRepayments\":12,\"locale\":\"en\"}"));

        assertEquals(4L, result.getResourceId());
        verify(store).insert(PRODUCT, "SAL12", "Salary, 12 months", new BigDecimal("1.5"), 12, null, null, true);
    }

    @Test
    void aTermOutsideTheProductsRangeIsRefused() {
        final PlatformApiDataValidationException refused = assertThrows(PlatformApiDataValidationException.class, () -> service
                .create(PRODUCT, command("{\"code\":\"X\",\"name\":\"Too long\",\"numberOfRepayments\":48,\"locale\":\"en\"}")));

        assertEquals("validation.msg.loanproduct.code.numberOfRepayments.outside.the.product.range",
                refused.getErrors().get(0).getUserMessageGlobalisationCode());
        verify(store, never()).insert(anyLong(), anyString(), anyString(), any(), any(), any(), any(), anyBoolean());
    }

    @Test
    void aBadCodeAndAMissingNameAreBothNamed() {
        final PlatformApiDataValidationException refused = assertThrows(PlatformApiDataValidationException.class,
                () -> service.create(PRODUCT, command("{\"code\":\"has space\"}")));

        assertTrue(refused.getErrors().stream().anyMatch(e -> "code".equals(e.getParameterName())));
        assertTrue(refused.getErrors().stream().anyMatch(e -> "name".equals(e.getParameterName())));
    }

    @Test
    void aMinimumAboveTheMaximumIsRefused() {
        assertThrows(PlatformApiDataValidationException.class, () -> service.create(PRODUCT,
                command("{\"code\":\"P\",\"name\":\"P\",\"minPrincipal\":5000,\"maxPrincipal\":500,\"locale\":\"en\"}")));
    }

    @Test
    void aCodeTheProductAlreadyHasIsRefused() {
        when(store.codeTaken(PRODUCT, "sal12", null)).thenReturn(true);

        final PlatformApiDataValidationException refused = assertThrows(PlatformApiDataValidationException.class,
                () -> service.create(PRODUCT, command("{\"code\":\"sal12\",\"name\":\"Again\"}")));

        assertEquals("validation.msg.loanproduct.code.code.already.used.on.the.product",
                refused.getErrors().get(0).getUserMessageGlobalisationCode());
    }

    @Test
    void aCodeWithLoansMayBeRenamedAndSwitchedOff() {
        when(store.findOne(PRODUCT, 4L)).thenReturn(Optional.of(existing(3)));

        final CommandProcessingResult result = service.update(PRODUCT, 4L,
                command("{\"name\":\"Salary, one year\",\"active\":false}"));

        assertEquals("Salary, one year", result.getChanges().get("name"));
        assertEquals(false, result.getChanges().get("active"));
        verify(store).update(4L, "SAL12", "Salary, one year", new BigDecimal("1.5"), 12, null, null, false);
    }

    @Test
    void theTermsOfACodeWithLoansCannotChange() {
        when(store.findOne(PRODUCT, 4L)).thenReturn(Optional.of(existing(3)));

        assertThrows(GeneralPlatformDomainRuleException.class,
                () -> service.update(PRODUCT, 4L, command("{\"interestRatePerPeriod\":2,\"locale\":\"en\"}")));
        verify(store, never()).update(anyLong(), anyString(), anyString(), any(), any(), any(), any(), anyBoolean());
    }

    @Test
    void aTermSentAsNullIsNoLongerFixed() {
        when(store.findOne(PRODUCT, 4L)).thenReturn(Optional.of(existing(0)));

        service.update(PRODUCT, 4L, command("{\"numberOfRepayments\":null}"));

        verify(store).update(4L, "SAL12", "Salary, 12 months", new BigDecimal("1.5"), null, null, null, true);
    }

    @Test
    void aCodeWithLoansCannotBeDeleted() {
        when(store.findOne(PRODUCT, 4L)).thenReturn(Optional.of(existing(1)));

        assertThrows(GeneralPlatformDomainRuleException.class, () -> service.delete(PRODUCT, 4L, command("{}")));
        verify(store, never()).delete(anyLong());
    }

    @Test
    void anUnusedCodeIsDeleted() {
        when(store.findOne(PRODUCT, 4L)).thenReturn(Optional.of(existing(0)));

        service.delete(PRODUCT, 4L, command("{}"));

        verify(store).delete(4L);
    }
}
