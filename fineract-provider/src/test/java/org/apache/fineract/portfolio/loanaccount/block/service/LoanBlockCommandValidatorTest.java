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
package org.apache.fineract.portfolio.loanaccount.block.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.apache.fineract.infrastructure.core.exception.InvalidJsonException;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.infrastructure.core.exception.UnsupportedParameterException;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.portfolio.loanaccount.block.LoanBlockCommandType;
import org.junit.jupiter.api.Test;

class LoanBlockCommandValidatorTest {

    private final LoanBlockCommandValidator underTest = new LoanBlockCommandValidator(new FromJsonHelper());

    @Test
    void aBlockCarriesItsReasonTrimmed() {
        assertThat(
                this.underTest.validateAndExtractReason(LoanBlockCommandType.BLOCK_DEBIT, "{\"reasonForBlock\":\"  Court order 44/26 \"}"))
                .isEqualTo("Court order 44/26");
    }

    @Test
    void anUnblockCarriesItsOwnReason() {
        assertThat(this.underTest.validateAndExtractReason(LoanBlockCommandType.UNBLOCK, "{\"reasonForUnblock\":\"Order lifted\"}"))
                .isEqualTo("Order lifted");
    }

    @Test
    void theReasonIsRequired() {
        assertThatThrownBy(() -> this.underTest.validateAndExtractReason(LoanBlockCommandType.BLOCK, "{}"))
                .isInstanceOf(PlatformApiDataValidationException.class);
        assertThatThrownBy(() -> this.underTest.validateAndExtractReason(LoanBlockCommandType.BLOCK, "{\"reasonForBlock\":\"   \"}"))
                .isInstanceOf(PlatformApiDataValidationException.class);
        assertThatThrownBy(() -> this.underTest.validateAndExtractReason(LoanBlockCommandType.UNBLOCK_CREDIT, "{}"))
                .isInstanceOf(PlatformApiDataValidationException.class);
    }

    @Test
    void aBodyIsRequired() {
        assertThatThrownBy(() -> this.underTest.validateAndExtractReason(LoanBlockCommandType.BLOCK, ""))
                .isInstanceOf(InvalidJsonException.class);
        assertThatThrownBy(() -> this.underTest.validateAndExtractReason(LoanBlockCommandType.BLOCK, null))
                .isInstanceOf(InvalidJsonException.class);
    }

    @Test
    void aBlockDoesNotAcceptTheUnblockReasonNorTheOtherWayRound() {
        assertThatThrownBy(() -> this.underTest.validateAndExtractReason(LoanBlockCommandType.BLOCK, "{\"reasonForUnblock\":\"x\"}"))
                .isInstanceOf(UnsupportedParameterException.class);
        assertThatThrownBy(() -> this.underTest.validateAndExtractReason(LoanBlockCommandType.UNBLOCK, "{\"reasonForBlock\":\"x\"}"))
                .isInstanceOf(UnsupportedParameterException.class);
    }

    @Test
    void nothingButTheReasonIsAccepted() {
        assertThatThrownBy(
                () -> this.underTest.validateAndExtractReason(LoanBlockCommandType.BLOCK, "{\"reasonForBlock\":\"x\",\"automatic\":true}"))
                .isInstanceOf(UnsupportedParameterException.class);
    }

    @Test
    void aReasonLongerThanTheColumnIsRefused() {
        final String tooLong = "x".repeat(LoanBlockCommandValidator.REASON_MAX_LENGTH + 1);
        assertThatThrownBy(
                () -> this.underTest.validateAndExtractReason(LoanBlockCommandType.BLOCK, "{\"reasonForBlock\":\"" + tooLong + "\"}"))
                .isInstanceOf(PlatformApiDataValidationException.class);

        final String longest = "x".repeat(LoanBlockCommandValidator.REASON_MAX_LENGTH);
        assertThat(this.underTest.validateAndExtractReason(LoanBlockCommandType.BLOCK, "{\"reasonForBlock\":\"" + longest + "\"}"))
                .hasSize(LoanBlockCommandValidator.REASON_MAX_LENGTH);
    }
}
