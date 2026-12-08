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
package org.apache.fineract.portfolio.account.data;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.google.gson.JsonParser;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.portfolio.account.domain.AccountTransferDetails;
import org.apache.fineract.portfolio.account.domain.AccountTransferStandingInstruction;
import org.apache.fineract.portfolio.account.domain.AccountTransferType;
import org.apache.fineract.portfolio.loanaccount.domain.Loan;
import org.apache.fineract.portfolio.savings.domain.SavingsAccount;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;

/**
 * Which standing instructions may sweep or top up, on create and on update: only between two savings accounts, with a
 * target balance that a sweep may set to nothing and a top-up may not.
 */
class StandingInstructionSweepValidationTest {

    private static final FromJsonHelper JSON = new FromJsonHelper();
    private final StandingInstructionDataValidator validator = new StandingInstructionDataValidator(JSON,
            new AccountTransfersDetailDataValidator(JSON));

    // ---- create ----------------------------------------------------------------------------------------------------

    @Test
    void aSweepAndATopUpRunBetweenTwoSavingsAccounts() {
        assertThatCode(() -> create(3, 2, 2, "0")).doesNotThrowAnyException();
        assertThatCode(() -> create(3, 2, 2, "1000")).doesNotThrowAnyException();
        assertThatCode(() -> create(4, 2, 2, "1000")).doesNotThrowAnyException();
        // a fixed amount to a savings account is as it was
        assertThatCode(() -> create(1, 2, 2, "250")).doesNotThrowAnyException();
    }

    @Test
    void aTopUpHasATargetAboveZeroAndASweepHasATargetAtAll() {
        assertInvalid(() -> create(4, 2, 2, "0"), "validation.msg.standinginstruction.amount.not.greater.than.zero");
        assertInvalid(() -> create(3, 2, 2, null), "validation.msg.standinginstruction.amount.cannot.be.blank");
        assertInvalid(() -> create(4, 2, 2, null), "validation.msg.standinginstruction.amount.cannot.be.blank");
        assertInvalid(() -> create(3, 2, 2, "-1"), "validation.msg.standinginstruction.amount.not.zero.or.greater");
        // a fixed amount is still above zero
        assertInvalid(() -> create(1, 2, 2, "0"), "validation.msg.standinginstruction.amount.not.greater.than.zero");
    }

    @Test
    void aSweepOrATopUpNeverInvolvesALoan() {
        assertInvalid(() -> create(3, 2, 1, "0"), "validation.msg.standinginstruction.instructionType.needs.two.savings.accounts");
        assertInvalid(() -> create(4, 1, 2, "100"), "validation.msg.standinginstruction.instructionType.needs.two.savings.accounts");
        // dues are still a loan's alone
        assertInvalid(() -> create(2, 2, 2, "100"), "validation.msg.standinginstruction.instructionType.is.not.within.expected.range");
        assertInvalid(() -> create(5, 2, 2, "100"), "validation.msg.standinginstruction.instructionType.is.not.within.expected.range");
    }

    @Test
    void anUpdateMayTurnToASweepOrSetASweepToLeaveNothing() {
        assertThatCode(() -> this.validator.validateForUpdate(command("{\"instructionType\":4,\"locale\":\"en\"}")))
                .doesNotThrowAnyException();
        assertThatCode(() -> this.validator.validateForUpdate(command("{\"amount\":0,\"locale\":\"en\"}"))).doesNotThrowAnyException();
        assertInvalid(() -> this.validator.validateForUpdate(command("{\"instructionType\":5,\"locale\":\"en\"}")),
                "validation.msg.standinginstruction.instructionType.is.not.within.expected.range");
        assertInvalid(() -> this.validator.validateForUpdate(command("{\"amount\":-1,\"locale\":\"en\"}")),
                "validation.msg.standinginstruction.amount.not.zero.or.greater");
    }

    // ---- update, where the instruction knows its own accounts ------------------------------------------------------

    @Test
    void aSweepBetweenSavingsAccountsMayBeSetToLeaveNothingAndATopUpMayNot() {
        final AccountTransferStandingInstruction sweep = instruction(savingsToSavings(), 3, "1000");
        final Map<String, Object> changes = sweep.update(command("{\"amount\":0,\"locale\":\"en\"}"));
        assertThat(changes).containsKey("amount");

        final AccountTransferStandingInstruction topUp = instruction(savingsToSavings(), 4, "1000");
        assertInvalid(() -> topUp.update(command("{\"amount\":0,\"locale\":\"en\"}")),
                "validation.msg.standinginstruction.amount.not.greater.than.zero");
        final AccountTransferStandingInstruction fixed = instruction(savingsToSavings(), 1, "250");
        assertInvalid(() -> fixed.update(command("{\"amount\":0,\"locale\":\"en\"}")),
                "validation.msg.standinginstruction.amount.not.greater.than.zero");
    }

    @Test
    void anInstructionToASavingsAccountMayTurnIntoASweepButNotIntoDues() {
        assertThatCode(() -> instruction(savingsToSavings(), 1, "250").update(command("{\"instructionType\":3,\"locale\":\"en\"}")))
                .doesNotThrowAnyException();
        assertInvalid(() -> instruction(savingsToSavings(), 3, "250").update(command("{\"instructionType\":2,\"locale\":\"en\"}")),
                "validation.msg.standinginstruction.instructionType.is.not.within.expected.range");
    }

    @Test
    void anInstructionThatPaysALoanCannotTurnIntoASweep() {
        assertInvalid(() -> instruction(savingsToLoan(), 2, "250").update(command("{\"instructionType\":3,\"locale\":\"en\"}")),
                "validation.msg.standinginstruction.instructionType.needs.two.savings.accounts");
        assertInvalid(() -> instruction(savingsToLoan(), 2, "250").update(command("{\"instructionType\":4,\"locale\":\"en\"}")),
                "validation.msg.standinginstruction.instructionType.needs.two.savings.accounts");
    }

    // ---- stand-ins -------------------------------------------------------------------------------------------------

    private void create(final int instructionType, final int fromAccountType, final int toAccountType, final String amount) {
        final String json = "{\"fromOfficeId\":2,\"fromClientId\":5,\"fromAccountId\":12,\"fromAccountType\":" + fromAccountType
                + ",\"toOfficeId\":2,\"toClientId\":6,\"toAccountId\":88,\"toAccountType\":" + toAccountType + ",\"transferType\":"
                + (toAccountType == 1 ? 2 : 1) + ",\"priority\":1,\"instructionType\":" + instructionType + ",\"status\":1,"
                + (amount == null ? "" : "\"amount\":" + amount + ",")
                + "\"validFrom\":\"07 December 2026\",\"dateFormat\":\"dd MMMM yyyy\","
                + "\"locale\":\"en\",\"recurrenceType\":1,\"recurrenceFrequency\":0,\"recurrenceInterval\":1,\"name\":\"Sweep to main\"}";
        this.validator.validateForCreate(command(json));
    }

    private static JsonCommand command(final String json) {
        return JsonCommand.from(json, JsonParser.parseString(json), JSON, null, null, null, null, null, null, null, null, null, null, null,
                null, null, null);
    }

    private static AccountTransferStandingInstruction instruction(final AccountTransferDetails details, final int instructionType,
            final String amount) {
        return AccountTransferStandingInstruction.create(details, "Sweep to main", 1, instructionType, 1, new BigDecimal(amount),
                LocalDate.of(2026, 12, 7), null, 1, 0, 1, null);
    }

    private static AccountTransferDetails savingsToSavings() {
        final AccountTransferDetails details = mock(AccountTransferDetails.class);
        when(details.fromSavingsAccount()).thenReturn(mock(SavingsAccount.class));
        when(details.toSavingsAccount()).thenReturn(mock(SavingsAccount.class));
        when(details.transferType()).thenReturn(AccountTransferType.ACCOUNT_TRANSFER);
        return details;
    }

    private static AccountTransferDetails savingsToLoan() {
        final AccountTransferDetails details = mock(AccountTransferDetails.class);
        when(details.fromSavingsAccount()).thenReturn(mock(SavingsAccount.class));
        when(details.toLoanAccount()).thenReturn(mock(Loan.class));
        when(details.transferType()).thenReturn(AccountTransferType.LOAN_REPAYMENT);
        return details;
    }

    private static void assertInvalid(final ThrowingCallable call, final String code) {
        assertThatThrownBy(call).isInstanceOfSatisfying(PlatformApiDataValidationException.class, e -> assertThat(codes(e)).contains(code));
    }

    private static List<String> codes(final PlatformApiDataValidationException e) {
        return e.getErrors().stream().map(ApiParameterError::getUserMessageGlobalisationCode).toList();
    }
}
