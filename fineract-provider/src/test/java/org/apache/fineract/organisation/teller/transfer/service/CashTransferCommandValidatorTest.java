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
package org.apache.fineract.organisation.teller.transfer.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.util.List;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.infrastructure.core.exception.InvalidJsonException;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.infrastructure.core.exception.UnsupportedParameterException;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.organisation.teller.transfer.CashTransferKind;
import org.apache.fineract.organisation.teller.transfer.service.CashTransferCommandValidator.DispatchRequest;
import org.apache.fineract.organisation.teller.transfer.service.CashTransferCommandValidator.ReceiveRequest;
import org.apache.fineract.organisation.teller.transfer.service.CashTransferCommandValidator.VaultLimitRequest;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;

class CashTransferCommandValidatorTest {

    private static final List<String> CURRENCIES = List.of("USD", "ZWG");
    private static final String MONEY = ",\"currencyCode\":\"USD\",\"amount\":\"20,000.50\",\"locale\":\"en\"}";

    private final CashTransferCommandValidator underTest = new CashTransferCommandValidator(new FromJsonHelper());

    // ---- sending ---------------------------------------------------------------------------------------------------

    @Test
    void theKindIsReadBeforeAnythingElse() {
        for (final CashTransferKind kind : CashTransferKind.values()) {
            assertThat(this.underTest.kindOf("{\"kind\":\"" + kind.getCode() + "\"}")).isEqualTo(kind);
        }
        // the letter case of a code is not what tells one kind from another
        assertThat(this.underTest.kindOf("{\"kind\":\"VAULTTOVAULT\"}")).isEqualTo(CashTransferKind.VAULT_TO_VAULT);
        assertInvalid(() -> this.underTest.kindOf("{}"), "validation.msg.cash.transfer.kind.cannot.be.blank");
        assertInvalid(() -> this.underTest.kindOf("{\"kind\":\"tillToVault\"}"));
        assertThatThrownBy(() -> this.underTest.kindOf(" ")).isInstanceOf(InvalidJsonException.class);
        assertThatThrownBy(() -> this.underTest.kindOf("{\"kind\":\"tillToTill\",\"tellerId\":3}"))
                .isInstanceOf(UnsupportedParameterException.class);
    }

    @Test
    void aTransferBetweenTillsNamesTheTwoTillAllocations() {
        final DispatchRequest request = this.underTest.validateDispatch(
                "{\"kind\":\"tillToTill\",\"fromCashierId\":15,\"toCashierId\":16,\"note\":\"  Float \"" + MONEY, CURRENCIES);

        assertThat(request.kind()).isEqualTo(CashTransferKind.TILL_TO_TILL);
        assertThat(request.fromCashierId()).isEqualTo(15L);
        assertThat(request.toCashierId()).isEqualTo(16L);
        assertThat(request.fromOfficeId()).isNull();
        assertThat(request.toOfficeId()).isNull();
        assertThat(request.bankGlAccountId()).isNull();
        assertThat(request.currencyCode()).isEqualTo("USD");
        assertThat(request.amount()).isEqualByComparingTo(new BigDecimal("20000.50"));
        assertThat(request.note()).isEqualTo("Float");

        assertInvalid(() -> this.underTest.validateDispatch("{\"kind\":\"tillToTill\",\"fromCashierId\":15" + MONEY, CURRENCIES),
                "validation.msg.cash.transfer.toCashierId.cannot.be.blank");
        assertInvalid(() -> this.underTest.validateDispatch("{\"kind\":\"tillToTill\",\"fromCashierId\":0,\"toCashierId\":16" + MONEY,
                CURRENCIES));
    }

    @Test
    void eachOtherKindNamesItsOwnTwoSides() {
        final DispatchRequest vaults = this.underTest.validateDispatch("{\"kind\":\"vaultToVault\",\"fromOfficeId\":2,\"toOfficeId\":3,"
                + "\"reference\":\" SEAL-1 \",\"carrier\":\" Fawcett \"" + MONEY, CURRENCIES);
        assertThat(vaults.fromOfficeId()).isEqualTo(2L);
        assertThat(vaults.toOfficeId()).isEqualTo(3L);
        assertThat(vaults.reference()).isEqualTo("SEAL-1");
        assertThat(vaults.carrier()).isEqualTo("Fawcett");

        final DispatchRequest fromBank = this.underTest
                .validateDispatch("{\"kind\":\"bankToVault\",\"toOfficeId\":3,\"bankGlAccountId\":31" + MONEY, CURRENCIES);
        assertThat(fromBank.fromOfficeId()).isNull();
        assertThat(fromBank.toOfficeId()).isEqualTo(3L);
        assertThat(fromBank.bankGlAccountId()).isEqualTo(31L);

        final DispatchRequest toBank = this.underTest
                .validateDispatch("{\"kind\":\"vaultToBank\",\"fromOfficeId\":2,\"bankGlAccountId\":31" + MONEY, CURRENCIES);
        assertThat(toBank.fromOfficeId()).isEqualTo(2L);
        assertThat(toBank.toOfficeId()).isNull();

        assertInvalid(() -> this.underTest.validateDispatch("{\"kind\":\"vaultToVault\",\"fromOfficeId\":2" + MONEY, CURRENCIES),
                "validation.msg.cash.transfer.toOfficeId.cannot.be.blank");
        assertInvalid(() -> this.underTest.validateDispatch("{\"kind\":\"bankToVault\",\"toOfficeId\":3" + MONEY, CURRENCIES),
                "validation.msg.cash.transfer.bankGlAccountId.cannot.be.blank");
        assertInvalid(() -> this.underTest.validateDispatch("{\"kind\":\"vaultToBank\",\"bankGlAccountId\":31" + MONEY, CURRENCIES),
                "validation.msg.cash.transfer.fromOfficeId.cannot.be.blank");
    }

    @Test
    void aSideTheKindDoesNotHaveIsRefusedAndNotIgnored() {
        assertInvalid(
                () -> this.underTest.validateDispatch(
                        "{\"kind\":\"tillToTill\",\"fromCashierId\":15,\"toCashierId\":16,\"toOfficeId\":3" + MONEY, CURRENCIES),
                "validation.msg.cash.transfer.toOfficeId.is.not.supported.for.this.kind");
        assertInvalid(
                () -> this.underTest.validateDispatch(
                        "{\"kind\":\"vaultToVault\",\"fromOfficeId\":2,\"toOfficeId\":3,\"bankGlAccountId\":31" + MONEY, CURRENCIES),
                "validation.msg.cash.transfer.bankGlAccountId.is.not.supported.for.this.kind");
        assertInvalid(
                () -> this.underTest.validateDispatch(
                        "{\"kind\":\"bankToVault\",\"fromOfficeId\":2,\"toOfficeId\":3,\"bankGlAccountId\":31" + MONEY, CURRENCIES),
                "validation.msg.cash.transfer.fromOfficeId.is.not.supported.for.this.kind");
        assertInvalid(
                () -> this.underTest.validateDispatch(
                        "{\"kind\":\"vaultToBank\",\"fromOfficeId\":2,\"bankGlAccountId\":31,\"toCashierId\":16" + MONEY, CURRENCIES),
                "validation.msg.cash.transfer.toCashierId.is.not.supported.for.this.kind");
    }

    @Test
    void theCurrencyIsOneInUseAndTheAmountIsAboveZero() {
        final String sides = "{\"kind\":\"vaultToVault\",\"fromOfficeId\":2,\"toOfficeId\":3";
        assertInvalid(
                () -> this.underTest.validateDispatch(sides + ",\"currencyCode\":\"EUR\",\"amount\":10,\"locale\":\"en\"}", CURRENCIES),
                "validation.msg.cash.transfer.currencyCode.is.not.a.currency.in.use");
        assertInvalid(() -> this.underTest.validateDispatch(sides + ",\"amount\":10,\"locale\":\"en\"}", CURRENCIES),
                "validation.msg.cash.transfer.currencyCode.cannot.be.blank");
        assertInvalid(() -> this.underTest.validateDispatch(sides + ",\"currencyCode\":\"USD\",\"locale\":\"en\"}", CURRENCIES),
                "validation.msg.cash.transfer.amount.cannot.be.blank");
        assertInvalid(
                () -> this.underTest.validateDispatch(sides + ",\"currencyCode\":\"USD\",\"amount\":0,\"locale\":\"en\"}", CURRENCIES));
        assertInvalid(
                () -> this.underTest.validateDispatch(sides + ",\"currencyCode\":\"USD\",\"amount\":-5,\"locale\":\"en\"}", CURRENCIES));
    }

    @Test
    void theWordsThatTravelWithTheCashHaveALength() {
        final String sides = "{\"kind\":\"vaultToVault\",\"fromOfficeId\":2,\"toOfficeId\":3";
        assertInvalid(() -> this.underTest.validateDispatch(sides + ",\"reference\":\"" + "x".repeat(101) + "\"" + MONEY, CURRENCIES));
        assertInvalid(() -> this.underTest.validateDispatch(sides + ",\"carrier\":\"" + "x".repeat(101) + "\"" + MONEY, CURRENCIES));
        assertInvalid(() -> this.underTest.validateDispatch(sides + ",\"note\":\"" + "x".repeat(501) + "\"" + MONEY, CURRENCIES));
        assertThat(this.underTest.validateDispatch(sides + ",\"reference\":\"" + "x".repeat(100) + "\"" + MONEY, CURRENCIES).reference())
                .hasSize(100);
    }

    // ---- receiving and cancelling ----------------------------------------------------------------------------------

    @Test
    void receivingSaysNothingOrWhatWasCounted() {
        assertThat(this.underTest.validateReceive(null)).isEqualTo(new ReceiveRequest(null, null));
        assertThat(this.underTest.validateReceive("{}")).isEqualTo(new ReceiveRequest(null, null));

        final ReceiveRequest counted = this.underTest
                .validateReceive("{\"receivedAmount\":\"19,980\",\"note\":\" One bundle short \",\"locale\":\"en\"}");
        assertThat(counted.receivedAmount()).isEqualByComparingTo(new BigDecimal("19980"));
        assertThat(counted.note()).isEqualTo("One bundle short");

        // nothing at all arriving is an amount too
        assertThat(this.underTest.validateReceive("{\"receivedAmount\":0,\"note\":\"robbed\",\"locale\":\"en\"}").receivedAmount())
                .isEqualByComparingTo(BigDecimal.ZERO);
        assertInvalid(() -> this.underTest.validateReceive("{\"receivedAmount\":-1,\"locale\":\"en\"}"));
        assertInvalid(() -> this.underTest.validateReceive("{\"note\":\"" + "x".repeat(501) + "\"}"));
        assertThatThrownBy(() -> this.underTest.validateReceive("{\"amount\":5}")).isInstanceOf(UnsupportedParameterException.class);
    }

    @Test
    void cancellingSaysWhy() {
        assertThat(this.underTest.validateCancel("{\"note\":\" Wrong till \"}")).isEqualTo("Wrong till");
        assertInvalid(() -> this.underTest.validateCancel(null), "validation.msg.cash.transfer.note.cannot.be.blank");
        assertInvalid(() -> this.underTest.validateCancel("{\"note\":\"  \"}"));
        assertInvalid(() -> this.underTest.validateCancel("{\"note\":\"" + "x".repeat(501) + "\"}"));
        assertThatThrownBy(() -> this.underTest.validateCancel("{\"note\":\"n\",\"receivedAmount\":1}"))
                .isInstanceOf(UnsupportedParameterException.class);
    }

    @Test
    void aDifferenceWithoutANoteIsAValidationError() {
        final PlatformApiDataValidationException e = CashTransferCommandValidator.noteRequiredForDifference();
        assertThat(codes(e)).containsExactly("validation.msg.cash.transfer.note.is.required.when.the.amount.differs");
    }

    // ---- vault limits ----------------------------------------------------------------------------------------------

    @Test
    void aSetOfVaultLimitsIsReadCurrencyByCurrency() {
        final List<VaultLimitRequest> limits = this.underTest.validateVaultLimits(
                "{\"limits\":[{\"currencyCode\":\"USD\",\"cashLimit\":250000},{\"currencyCode\":\"ZWG\",\"cashLimit\":\"9,000,000.50\"}],"
                        + "\"locale\":\"en\"}",
                CURRENCIES);

        assertThat(limits).hasSize(2);
        assertThat(limits.get(0).currencyCode()).isEqualTo("USD");
        assertThat(limits.get(0).cashLimit()).isEqualByComparingTo("250000");
        assertThat(limits.get(1).cashLimit()).isEqualByComparingTo("9000000.50");
        // an empty list is how every limit is removed
        assertThat(this.underTest.validateVaultLimits("{\"limits\":[]}", CURRENCIES)).isEmpty();
    }

    @Test
    void aVaultLimitNamesACurrencyInUseOnceAndAnAmountAboveZero() {
        assertInvalid(() -> this.underTest.validateVaultLimits("{}", CURRENCIES));
        assertInvalid(() -> this.underTest.validateVaultLimits("{\"limits\":\"USD\"}", CURRENCIES));
        assertInvalid(() -> this.underTest.validateVaultLimits("{\"limits\":[\"USD\"],\"locale\":\"en\"}", CURRENCIES));
        assertInvalid(() -> this.underTest
                .validateVaultLimits("{\"limits\":[{\"currencyCode\":\"EUR\",\"cashLimit\":10}],\"locale\":\"en\"}", CURRENCIES));
        assertInvalid(() -> this.underTest.validateVaultLimits(
                "{\"limits\":[{\"currencyCode\":\"USD\",\"cashLimit\":10},{\"currencyCode\":\"USD\",\"cashLimit\":20}],\"locale\":\"en\"}",
                CURRENCIES));
        assertInvalid(() -> this.underTest.validateVaultLimits("{\"limits\":[{\"currencyCode\":\"USD\"}],\"locale\":\"en\"}", CURRENCIES));
        assertInvalid(() -> this.underTest
                .validateVaultLimits("{\"limits\":[{\"currencyCode\":\"USD\",\"cashLimit\":0}],\"locale\":\"en\"}", CURRENCIES));
        assertInvalid(() -> this.underTest.validateVaultLimits(
                "{\"limits\":[{\"currencyCode\":\"USD\",\"cashLimit\":10,\"transactionLimit\":5}],\"locale\":\"en\"}", CURRENCIES));
        assertThatThrownBy(() -> this.underTest.validateVaultLimits("{\"limits\":[],\"officeId\":4}", CURRENCIES))
                .isInstanceOf(UnsupportedParameterException.class);
    }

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
