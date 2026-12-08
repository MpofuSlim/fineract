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
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.google.gson.JsonParser;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.portfolio.loanproduct.code.data.LoanProductCodeData;
import org.apache.fineract.portfolio.loanproduct.code.service.LoanProductCodeStore.LoanTerms;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class LoanProductCodeLoanRulesTest {

    private static final long LOAN = 30L;
    private static final long PRODUCT = 2L;

    private LoanProductCodeStore store;
    private LoanProductCodeLoanRules rules;

    @BeforeEach
    void setUp() {
        store = mock(LoanProductCodeStore.class);
        rules = new LoanProductCodeLoanRules(store);
    }

    private static LoanProductCodeData code(final long id, final boolean active) {
        // SAL12: 1.5% a period, 12 repayments, 500 to 5000
        return new LoanProductCodeData(id, PRODUCT, "SAL12", "Salary, 12 months", new BigDecimal("1.5"), 12, new BigDecimal("500"),
                new BigDecimal("5000"), active, 0);
    }

    private static LoanTerms terms(final String principal, final String rate, final int repayments) {
        return new LoanTerms(LOAN, PRODUCT, new BigDecimal(principal), new BigDecimal(rate), repayments);
    }

    private static JsonCommand command(final String body) {
        return JsonCommand.fromJsonElement(LOAN, JsonParser.parseString(body), new FromJsonHelper());
    }

    @Test
    void aLoanOnTheCodesTermsHasNoErrors() {
        assertTrue(LoanProductCodeLoanRules.termErrors(terms("1000", "1.50", 12), code(4L, true)).isEmpty());
    }

    @Test
    void everyTermTheCodeFixesDifferentlyIsNamed() {
        final List<ApiParameterError> errors = LoanProductCodeLoanRules.termErrors(terms("6000", "2", 24), code(4L, true));

        assertEquals(List.of("interestRatePerPeriod", "numberOfRepayments", "principal"),
                errors.stream().map(ApiParameterError::getParameterName).toList());
    }

    @Test
    void aPrincipalBelowTheCodesMinimumIsRefused() {
        final List<ApiParameterError> errors = LoanProductCodeLoanRules.termErrors(terms("100", "1.5", 12), code(4L, true));

        assertEquals("validation.msg.loan.principal.below.the.code.minimum", errors.get(0).getUserMessageGlobalisationCode());
    }

    @Test
    void aTermTheCodeLeavesOpenIsNotChecked() {
        final LoanProductCodeData rateOnly = new LoanProductCodeData(5L, PRODUCT, "R15", "Rate only", new BigDecimal("1.5"), null, null,
                null, true, 0);

        assertTrue(LoanProductCodeLoanRules.termErrors(terms("99999", "1.5", 60), rateOnly).isEmpty());
    }

    @Test
    void submitWithoutACodeTouchesNothing() {
        rules.applyOnSubmit(LOAN, command("{\"principal\":1000}"));

        verify(store, never()).loanTerms(anyLong());
        verify(store, never()).setLoanCode(anyLong(), any());
    }

    @Test
    void submitRecordsAMatchingCode() {
        when(store.loanTerms(LOAN)).thenReturn(Optional.of(terms("1000", "1.5", 12)));
        when(store.findOne(PRODUCT, 4L)).thenReturn(Optional.of(code(4L, true)));

        rules.applyOnSubmit(LOAN, command("{\"loanProductCodeId\":4}"));

        verify(store).setLoanCode(LOAN, 4L);
    }

    @Test
    void submitRefusesACodeOfAnotherProduct() {
        when(store.loanTerms(LOAN)).thenReturn(Optional.of(terms("1000", "1.5", 12)));
        when(store.findOne(PRODUCT, 9L)).thenReturn(Optional.empty());

        final PlatformApiDataValidationException refused = assertThrows(PlatformApiDataValidationException.class,
                () -> rules.applyOnSubmit(LOAN, command("{\"loanProductCodeId\":9}")));

        assertEquals("validation.msg.loan.loanProductCodeId.not.a.code.of.the.product",
                refused.getErrors().get(0).getUserMessageGlobalisationCode());
        verify(store, never()).setLoanCode(anyLong(), any());
    }

    @Test
    void submitRefusesASwitchedOffCode() {
        when(store.loanTerms(LOAN)).thenReturn(Optional.of(terms("1000", "1.5", 12)));
        when(store.findOne(PRODUCT, 4L)).thenReturn(Optional.of(code(4L, false)));

        final PlatformApiDataValidationException refused = assertThrows(PlatformApiDataValidationException.class,
                () -> rules.applyOnSubmit(LOAN, command("{\"loanProductCodeId\":4}")));

        assertEquals("validation.msg.loan.loanProductCodeId.inactive", refused.getErrors().get(0).getUserMessageGlobalisationCode());
    }

    @Test
    void submitRefusesTermsThatDoNotMatch() {
        when(store.loanTerms(LOAN)).thenReturn(Optional.of(terms("1000", "2", 12)));
        when(store.findOne(PRODUCT, 4L)).thenReturn(Optional.of(code(4L, true)));

        assertThrows(PlatformApiDataValidationException.class, () -> rules.applyOnSubmit(LOAN, command("{\"loanProductCodeId\":4}")));
        verify(store, never()).setLoanCode(anyLong(), any());
    }

    @Test
    void modifyWithANullCodeRemovesIt() {
        when(store.loanTerms(LOAN)).thenReturn(Optional.of(terms("1000", "2", 12)));
        when(store.findForLoan(LOAN)).thenReturn(Optional.of(code(4L, true)));

        rules.applyOnModify(LOAN, command("{\"loanProductCodeId\":null}"));

        verify(store).setLoanCode(LOAN, null);
    }

    @Test
    void modifyThatBreaksTheLoansCodeIsRefused() {
        when(store.loanTerms(LOAN)).thenReturn(Optional.of(terms("1000", "1.5", 24)));
        when(store.findForLoan(LOAN)).thenReturn(Optional.of(code(4L, true)));

        final PlatformApiDataValidationException refused = assertThrows(PlatformApiDataValidationException.class,
                () -> rules.applyOnModify(LOAN, command("{\"numberOfRepayments\":24}")));

        assertEquals("numberOfRepayments", refused.getErrors().get(0).getParameterName());
    }

    @Test
    void modifyMovingTheLoanToAnotherProductMustDropOrReplaceTheCode() {
        when(store.loanTerms(LOAN)).thenReturn(Optional.of(new LoanTerms(LOAN, 7L, new BigDecimal("1000"), BigDecimal.ONE, 12)));
        when(store.findForLoan(LOAN)).thenReturn(Optional.of(code(4L, true)));

        assertThrows(PlatformApiDataValidationException.class, () -> rules.applyOnModify(LOAN, command("{\"productId\":7}")));
    }

    @Test
    void aLoanMayKeepACodeThatWasSwitchedOffAfterwards() {
        when(store.loanTerms(LOAN)).thenReturn(Optional.of(terms("1000", "1.5", 12)));
        when(store.findForLoan(LOAN)).thenReturn(Optional.of(code(4L, false)));
        when(store.findOne(PRODUCT, 4L)).thenReturn(Optional.of(code(4L, false)));

        rules.applyOnModify(LOAN, command("{\"loanProductCodeId\":4}"));

        verify(store).setLoanCode(LOAN, 4L);
    }
}
