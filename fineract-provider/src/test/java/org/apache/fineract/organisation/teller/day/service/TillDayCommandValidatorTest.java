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
package org.apache.fineract.organisation.teller.day.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Arrays;
import java.util.List;
import org.apache.fineract.infrastructure.core.data.ApiErrorMessageArg;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.infrastructure.core.exception.InvalidJsonException;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.infrastructure.core.exception.UnsupportedParameterException;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.organisation.teller.day.TillDayCommandType;
import org.apache.fineract.organisation.teller.day.service.TillDayCommandValidator.CloseRequest;
import org.apache.fineract.organisation.teller.day.service.TillDayCommandValidator.OpenRequest;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;

/**
 * What opening a till's day, counting its cash and deciding on a difference accept.
 */
class TillDayCommandValidatorTest {

    private static final List<String> CURRENCIES = List.of("USD", "ZWG");

    private final TillDayCommandValidator underTest = new TillDayCommandValidator(new FromJsonHelper());

    // ---- opening ---------------------------------------------------------------------------------------------------

    @Test
    void aDayIsOpenedForATillAllocationWithAnOptionalNote() {
        final OpenRequest request = this.underTest.validateOpen("{\"cashierId\":15,\"note\":\"  Float from the vault  \"}");
        assertThat(request.cashierId()).isEqualTo(15L);
        assertThat(request.note()).isEqualTo("Float from the vault");

        assertThat(this.underTest.validateOpen("{\"cashierId\":15}").note()).isNull();
        assertThat(this.underTest.validateOpen("{\"cashierId\":15,\"note\":\"   \"}").note()).isNull();
    }

    @Test
    void openingNamesATillAllocation() {
        assertInvalid(() -> this.underTest.validateOpen("{\"note\":\"x\"}"), "validation.msg.till.day.cashierId.cannot.be.blank");
        assertInvalid(() -> this.underTest.validateOpen("{\"cashierId\":0}"));
        assertInvalid(() -> this.underTest.validateOpen("{\"cashierId\":15,\"note\":\"" + "x".repeat(501) + "\"}"),
                "validation.msg.till.day.note.exceeds.max.length");
        assertThatThrownBy(() -> this.underTest.validateOpen("{\"cashierId\":15,\"tellerId\":3}"))
                .isInstanceOf(UnsupportedParameterException.class);
        assertThatThrownBy(() -> this.underTest.validateOpen(" ")).isInstanceOf(InvalidJsonException.class);
    }

    // ---- counting --------------------------------------------------------------------------------------------------

    @Test
    void theCountIsOneAmountPerCurrencyReadWithTheRequestsLocale() {
        final CloseRequest request = this.underTest.validateClose("{\"declared\":[{\"currencyCode\":\"USD\",\"amount\":\"12,460.50\"},"
                + "{\"currencyCode\":\"ZWG\",\"amount\":0}],\"note\":\" Counted twice \",\"locale\":\"en\"}", CURRENCIES);

        assertThat(request.declared()).containsOnlyKeys("USD", "ZWG");
        assertThat(request.declared().get("USD")).isEqualByComparingTo("12460.50");
        assertThat(request.declared().get("ZWG")).isEqualByComparingTo("0");
        assertThat(request.note()).isEqualTo("Counted twice");

        // a currency the till holds nothing in may be left out of the count; that is for the service to judge
        assertThat(this.underTest.validateClose("{\"declared\":[]}", CURRENCIES).declared()).isEmpty();
    }

    @Test
    void theCountIsAList() {
        assertInvalid(() -> this.underTest.validateClose("{\"note\":\"x\"}", CURRENCIES),
                "validation.msg.till.day.declared.cannot.be.blank");
        assertInvalid(() -> this.underTest.validateClose("{\"declared\":{\"currencyCode\":\"USD\",\"amount\":5}}", CURRENCIES),
                "validation.msg.till.day.declared.cannot.be.blank");
        assertInvalid(() -> this.underTest.validateClose("{\"declared\":[5]}", CURRENCIES),
                "validation.msg.till.day.declared.currencyCode.cannot.be.blank");
    }

    @Test
    void eachEntryNamesACurrencyInUseOnceAndAnAmountOfZeroOrMore() {
        assertInvalid(() -> this.underTest.validateClose("{\"declared\":[{\"currencyCode\":\"EUR\",\"amount\":5}]}", CURRENCIES),
                "validation.msg.till.day.declared.is.not.a.currency.in.use");
        assertInvalid(
                () -> this.underTest.validateClose(
                        "{\"declared\":[{\"currencyCode\":\"USD\",\"amount\":5},{\"currencyCode\":\"USD\",\"amount\":6}]}", CURRENCIES),
                "validation.msg.till.day.declared.is.repeated");
        assertInvalid(() -> this.underTest.validateClose("{\"declared\":[{\"amount\":5}]}", CURRENCIES),
                "validation.msg.till.day.declared.currencyCode.cannot.be.blank");
        assertInvalid(() -> this.underTest.validateClose("{\"declared\":[{\"currencyCode\":\"USD\"}]}", CURRENCIES),
                "validation.msg.till.day.declared.amount.cannot.be.blank");
        assertInvalid(() -> this.underTest.validateClose("{\"declared\":[{\"currencyCode\":\"USD\",\"amount\":null}]}", CURRENCIES),
                "validation.msg.till.day.declared.amount.cannot.be.blank");
        assertInvalid(() -> this.underTest.validateClose("{\"declared\":[{\"currencyCode\":\"USD\",\"amount\":-0.01}]}", CURRENCIES),
                "validation.msg.till.day.declared.not.zero.or.greater");
        assertInvalid(() -> this.underTest
                .validateClose("{\"declared\":[{\"currencyCode\":\"USD\",\"amount\":5,\"denomination\":\"100\"}]}", CURRENCIES),
                "validation.msg.till.day.declared.is.not.supported");
    }

    @Test
    void everyProblemWithACountIsReportedTogether() {
        assertThatThrownBy(() -> this.underTest.validateClose("{\"declared\":[{\"currencyCode\":\"EUR\",\"amount\":5},"
                + "{\"currencyCode\":\"USD\",\"amount\":-1}],\"note\":\"" + "x".repeat(501) + "\"}", CURRENCIES))
                .isInstanceOfSatisfying(PlatformApiDataValidationException.class,
                        e -> assertThat(codes(e)).containsExactly("validation.msg.till.day.declared.is.not.a.currency.in.use",
                                "validation.msg.till.day.declared.not.zero.or.greater", "validation.msg.till.day.note.exceeds.max.length"));
    }

    @Test
    void aCurrencyTheTillHoldsCashInIsNamedWhenItIsLeftOut() {
        final PlatformApiDataValidationException refused = TillDayCommandValidator.currencyNotCounted("USD");
        assertThat(codes(refused)).containsExactly("validation.msg.till.day.declared.is.missing.a.currency.the.till.holds");
        // the arguments carry the parameter's value first, then the message arguments
        assertThat(Arrays.deepToString(refused.getErrors().get(0).getArgs().stream().map(ApiErrorMessageArg::getValue).toArray()))
                .contains("USD");
    }

    // ---- deciding --------------------------------------------------------------------------------------------------

    @Test
    void sendingACountBackSaysWhyAndAuthorisingMay() {
        assertThat(this.underTest.validateDecision(TillDayCommandType.AUTHORISE, "{}")).isNull();
        assertThat(this.underTest.validateDecision(TillDayCommandType.AUTHORISE, "")).isNull();
        assertThat(this.underTest.validateDecision(TillDayCommandType.AUTHORISE, "{\"note\":\" Counted with the cashier \"}"))
                .isEqualTo("Counted with the cashier");
        assertThat(this.underTest.validateDecision(TillDayCommandType.REJECT, "{\"note\":\"Count the notes again\"}"))
                .isEqualTo("Count the notes again");

        assertInvalid(() -> this.underTest.validateDecision(TillDayCommandType.REJECT, "{}"),
                "validation.msg.till.day.note.cannot.be.blank");
        assertInvalid(() -> this.underTest.validateDecision(TillDayCommandType.REJECT, "{\"note\":\"  \"}"),
                "validation.msg.till.day.note.cannot.be.blank");
        assertInvalid(() -> this.underTest.validateDecision(TillDayCommandType.AUTHORISE, "{\"note\":\"" + "x".repeat(501) + "\"}"),
                "validation.msg.till.day.note.exceeds.max.length");
        assertThatThrownBy(() -> this.underTest.validateDecision(TillDayCommandType.AUTHORISE, "{\"declared\":[]}"))
                .isInstanceOf(UnsupportedParameterException.class);
    }

    // ---- stand-ins -------------------------------------------------------------------------------------------------

    private static void assertInvalid(final ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOf(PlatformApiDataValidationException.class);
    }

    private static void assertInvalid(final ThrowingCallable call, final String code) {
        assertThatThrownBy(call).isInstanceOfSatisfying(PlatformApiDataValidationException.class, e -> assertThat(codes(e)).contains(code));
    }

    private static List<String> codes(final PlatformApiDataValidationException e) {
        return e.getErrors().stream().map(ApiParameterError::getUserMessageGlobalisationCode).toList();
    }
}
