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
package org.apache.fineract.organisation.teller.limit.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.util.List;
import org.apache.fineract.infrastructure.core.exception.InvalidJsonException;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.infrastructure.core.exception.UnsupportedParameterException;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.organisation.teller.limit.TellerLimitApprovalCommandType;
import org.apache.fineract.organisation.teller.limit.TellerLimitTransactionType;
import org.apache.fineract.organisation.teller.limit.service.TellerLimitCommandValidator.ApprovalRequest;
import org.apache.fineract.organisation.teller.limit.service.TellerLimitCommandValidator.LimitRequest;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;

class TellerLimitCommandValidatorTest {

    private static final List<String> CURRENCIES = List.of("USD", "ZWG");

    private final TellerLimitCommandValidator underTest = new TellerLimitCommandValidator(new FromJsonHelper());

    // ---- limits ----------------------------------------------------------------------------------------------------

    @Test
    void aSetOfLimitsIsReadCurrencyByCurrency() {
        final List<LimitRequest> limits = this.underTest
                .validateLimits("{\"limits\":[{\"currencyCode\":\"USD\",\"cashLimit\":50000,\"transactionLimit\":2000},"
                        + "{\"currencyCode\":\"ZWG\",\"transactionLimit\":\"75,000.50\"}],\"locale\":\"en\"}", CURRENCIES);

        assertThat(limits).hasSize(2);
        assertThat(limits.get(0).currencyCode()).isEqualTo("USD");
        assertThat(limits.get(0).cashLimit()).isEqualByComparingTo("50000");
        assertThat(limits.get(0).transactionLimit()).isEqualByComparingTo("2000");
        assertThat(limits.get(1).cashLimit()).isNull();
        assertThat(limits.get(1).transactionLimit()).isEqualByComparingTo("75000.50");
    }

    @Test
    void anEmptyListIsHowAllLimitsAreRemoved() {
        assertThat(this.underTest.validateLimits("{\"limits\":[]}", CURRENCIES)).isEmpty();
    }

    @Test
    void theListItselfIsRequired() {
        assertInvalid(() -> this.underTest.validateLimits("{}", CURRENCIES));
        assertInvalid(() -> this.underTest.validateLimits("{\"limits\":\"USD\"}", CURRENCIES));
        assertInvalid(() -> this.underTest.validateLimits("{\"limits\":[\"USD\"],\"locale\":\"en\"}", CURRENCIES));
    }

    @Test
    void aCurrencyMustBeOneInUseAndNamedOnce() {
        assertInvalid(() -> this.underTest.validateLimits("{\"limits\":[{\"currencyCode\":\"EUR\",\"cashLimit\":10}],\"locale\":\"en\"}",
                CURRENCIES));
        assertInvalid(() -> this.underTest.validateLimits("{\"limits\":[{\"cashLimit\":10}],\"locale\":\"en\"}", CURRENCIES));
        assertInvalid(() -> this.underTest.validateLimits(
                "{\"limits\":[{\"currencyCode\":\"USD\",\"cashLimit\":10},{\"currencyCode\":\"USD\",\"cashLimit\":20}],\"locale\":\"en\"}",
                CURRENCIES));
    }

    @Test
    void anEntryNamesAtLeastOneLimitAndEachIsAboveZero() {
        assertInvalid(() -> this.underTest.validateLimits("{\"limits\":[{\"currencyCode\":\"USD\"}],\"locale\":\"en\"}", CURRENCIES));
        assertInvalid(() -> this.underTest.validateLimits("{\"limits\":[{\"currencyCode\":\"USD\",\"cashLimit\":0}],\"locale\":\"en\"}",
                CURRENCIES));
        assertInvalid(() -> this.underTest
                .validateLimits("{\"limits\":[{\"currencyCode\":\"USD\",\"transactionLimit\":-5}],\"locale\":\"en\"}", CURRENCIES));
    }

    @Test
    void nothingElseIsAcceptedInsideAnEntryOrBesideTheList() {
        assertInvalid(() -> this.underTest.validateLimits(
                "{\"limits\":[{\"currencyCode\":\"USD\",\"cashLimit\":10,\"drawerLimit\":5}],\"locale\":\"en\"}", CURRENCIES));
        assertThatThrownBy(() -> this.underTest.validateLimits("{\"limits\":[],\"tellerId\":4}", CURRENCIES))
                .isInstanceOf(UnsupportedParameterException.class);
        assertThatThrownBy(() -> this.underTest.validateLimits(" ", CURRENCIES)).isInstanceOf(InvalidJsonException.class);
    }

    // ---- a request for approval ------------------------------------------------------------------------------------

    @Test
    void aRequestSaysWhatOnWhichAccountHowMuchAndWhy() {
        final ApprovalRequest request = this.underTest.validateRequest(
                "{\"transactionType\":\"savingsWithdrawal\",\"accountId\":12,\"amount\":\"5,000\",\"note\":\"  School fees \",\"locale\":\"en\"}");

        assertThat(request.type()).isEqualTo(TellerLimitTransactionType.SAVINGS_WITHDRAWAL);
        assertThat(request.accountId()).isEqualTo(12L);
        assertThat(request.amount()).isEqualByComparingTo(new BigDecimal("5000"));
        assertThat(request.note()).isEqualTo("School fees");
    }

    @Test
    void everyPartOfARequestIsRequired() {
        final String rest = ",\"accountId\":12,\"amount\":5000,\"note\":\"n\",\"locale\":\"en\"}";
        assertInvalid(() -> this.underTest.validateRequest("{\"transactionType\":\"cashOut\"" + rest));
        assertInvalid(() -> this.underTest.validateRequest("{\"accountId\":12,\"amount\":5000,\"note\":\"n\",\"locale\":\"en\"}"));
        assertInvalid(() -> this.underTest
                .validateRequest("{\"transactionType\":\"loanRepayment\",\"amount\":5000,\"note\":\"n\",\"locale\":\"en\"}"));
        assertInvalid(() -> this.underTest.validateRequest(
                "{\"transactionType\":\"loanRepayment\",\"accountId\":0,\"amount\":5000,\"note\":\"n\",\"locale\":\"en\"}"));
        assertInvalid(() -> this.underTest
                .validateRequest("{\"transactionType\":\"loanRepayment\",\"accountId\":12,\"note\":\"n\",\"locale\":\"en\"}"));
        assertInvalid(() -> this.underTest
                .validateRequest("{\"transactionType\":\"loanRepayment\",\"accountId\":12,\"amount\":0,\"note\":\"n\",\"locale\":\"en\"}"));
        assertInvalid(() -> this.underTest
                .validateRequest("{\"transactionType\":\"loanRepayment\",\"accountId\":12,\"amount\":5000,\"locale\":\"en\"}"));
        assertInvalid(() -> this.underTest.validateRequest("{\"transactionType\":\"loanRepayment\",\"accountId\":12,\"amount\":5000,"
                + "\"note\":\"" + "x".repeat(501) + "\",\"locale\":\"en\"}"));
        assertThatThrownBy(() -> this.underTest.validateRequest(
                "{\"transactionType\":\"loanRepayment\",\"accountId\":12,\"amount\":5000,\"note\":\"n\",\"locale\":\"en\",\"currencyCode\":\"USD\"}"))
                .isInstanceOf(UnsupportedParameterException.class);
    }

    @Test
    void everyTransactionTypeTheLimitCoversCanBeAskedFor() {
        for (final TellerLimitTransactionType type : TellerLimitTransactionType.values()) {
            assertThat(this.underTest.validateRequest(
                    "{\"transactionType\":\"" + type.getCode() + "\",\"accountId\":12,\"amount\":5000,\"note\":\"n\",\"locale\":\"en\"}")
                    .type()).isEqualTo(type);
        }
    }

    @Test
    void theLetterCaseOfATransactionTypeIsNotWhatTellsOneFromAnother() {
        // the validation accepts a type in any letter case, so the request must come out with that type and never none
        assertThat(this.underTest
                .validateRequest(
                        "{\"transactionType\":\"SAVINGSDEPOSIT\",\"accountId\":12,\"amount\":5000,\"note\":\"n\",\"locale\":\"en\"}")
                .type()).isEqualTo(TellerLimitTransactionType.SAVINGS_DEPOSIT);
        assertThat(
                this.underTest
                        .validateRequest(
                                "{\"transactionType\":\"loanrepayment\",\"accountId\":12,\"amount\":5000,\"note\":\"n\",\"locale\":\"en\"}")
                        .type())
                .isEqualTo(TellerLimitTransactionType.LOAN_REPAYMENT);
    }

    // ---- a decision ------------------------------------------------------------------------------------------------

    @Test
    void approvingNeedsNoNoteAndRejectingDoes() {
        assertThat(this.underTest.validateDecision(TellerLimitApprovalCommandType.APPROVE, null)).isNull();
        assertThat(this.underTest.validateDecision(TellerLimitApprovalCommandType.APPROVE, "{}")).isNull();
        assertThat(this.underTest.validateDecision(TellerLimitApprovalCommandType.APPROVE, "{\"note\":\" ID checked \"}"))
                .isEqualTo("ID checked");
        assertThat(this.underTest.validateDecision(TellerLimitApprovalCommandType.REJECT, "{\"note\":\"Signature differs\"}"))
                .isEqualTo("Signature differs");

        assertInvalid(() -> this.underTest.validateDecision(TellerLimitApprovalCommandType.REJECT, "{}"));
        assertInvalid(() -> this.underTest.validateDecision(TellerLimitApprovalCommandType.REJECT, "{\"note\":\"  \"}"));
        assertInvalid(
                () -> this.underTest.validateDecision(TellerLimitApprovalCommandType.APPROVE, "{\"note\":\"" + "x".repeat(501) + "\"}"));
        assertThatThrownBy(() -> this.underTest.validateDecision(TellerLimitApprovalCommandType.APPROVE, "{\"amount\":1}"))
                .isInstanceOf(UnsupportedParameterException.class);
    }

    private static void assertInvalid(final ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOf(PlatformApiDataValidationException.class);
    }
}
