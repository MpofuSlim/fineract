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
package org.apache.fineract.portfolio.account.bulk.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import java.time.LocalDate;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.infrastructure.core.exception.InvalidJsonException;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.infrastructure.core.exception.UnsupportedParameterException;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.portfolio.account.PortfolioAccountType;
import org.apache.fineract.portfolio.account.bulk.service.BulkTransferCommandValidator.BulkTransferRequest;
import org.apache.fineract.portfolio.account.bulk.service.BulkTransferCommandValidator.Payment;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;

/**
 * What a bulk transfer request accepts.
 */
class BulkTransferCommandValidatorTest {

    private static final String HEAD = "{\"fromAccountId\":12,\"transferDate\":\"07 December 2026\",\"dateFormat\":\"dd MMMM yyyy\","
            + "\"locale\":\"en\",\"reference\":\"PAYROLL-2026-12\",";

    private final BulkTransferCommandValidator underTest = new BulkTransferCommandValidator(new FromJsonHelper());

    @Test
    void aRequestIsReadPaymentByPaymentInTheOrderGiven() {
        final BulkTransferRequest request = this.underTest.validate(HEAD + "\"description\":\" Staff salaries \",\"fromAccountType\":2,"
                + "\"transfers\":[{\"toAccountType\":2,\"toAccountId\":88,\"transferAmount\":\"1,200.50\",\"transferDescription\":"
                + "\" December salary \"},{\"toAccountType\":1,\"toAccountId\":88,\"transferAmount\":149.5}]}");

        assertThat(request.fromAccountId()).isEqualTo(12L);
        assertThat(request.transferDate()).isEqualTo(LocalDate.of(2026, 12, 7));
        assertThat(request.reference()).isEqualTo("PAYROLL-2026-12");
        assertThat(request.description()).isEqualTo("Staff salaries");
        assertThat(request.formatter().format(request.transferDate())).isEqualTo("07 December 2026");
        // the same id as a savings account and as a loan is two accounts
        assertThat(request.payments()).extracting(Payment::legNo, Payment::toAccountType, Payment::toAccountId, Payment::description)
                .containsExactly(tuple(1, PortfolioAccountType.SAVINGS, 88L, "December salary"),
                        tuple(2, PortfolioAccountType.LOAN, 88L, null));
        assertThat(request.payments().get(0).amount()).isEqualByComparingTo("1200.50");
        assertThat(request.payments().get(1).amount()).isEqualByComparingTo("149.5");
        assertThat(request.total()).isEqualByComparingTo("1350");
    }

    @Test
    void theRequestNamesThePayingAccountADateAndAReference() {
        assertInvalid(
                () -> this.underTest.validate("{\"transferDate\":\"07 December 2026\",\"dateFormat\":\"dd MMMM yyyy\",\"locale\":"
                        + "\"en\",\"reference\":\"R\",\"transfers\":[{\"toAccountType\":2,\"toAccountId\":88,\"transferAmount\":1}]}"),
                "validation.msg.bulk.transfer.fromAccountId.cannot.be.blank");
        assertInvalid(() -> this.underTest.validate("{\"fromAccountId\":12,\"transferDate\":\"07 December 2026\",\"dateFormat\":"
                + "\"dd MMMM yyyy\",\"locale\":\"en\",\"transfers\":[{\"toAccountType\":2,\"toAccountId\":88,\"transferAmount\":1}]}"),
                "validation.msg.bulk.transfer.reference.cannot.be.blank");
        assertInvalid(() -> this.underTest.validate(HEAD.replace("PAYROLL-2026-12", "R".repeat(51)) + payments(1)),
                "validation.msg.bulk.transfer.reference.exceeds.max.length");
        assertInvalid(
                () -> this.underTest.validate(
                        "{\"fromAccountId\":12,\"dateFormat\":\"dd MMMM yyyy\",\"locale\":\"en\"," + "\"reference\":\"R\"," + payments(1)),
                "validation.msg.bulk.transfer.transferDate.cannot.be.blank");
        // the date and the amounts are read in the request's own format and locale
        assertInvalid(
                () -> this.underTest
                        .validate("{\"fromAccountId\":12,\"transferDate\":\"07 December 2026\",\"reference\":\"R\"," + payments(1)),
                "validation.msg.bulk.transfer.dateFormat.cannot.be.blank");
        assertInvalid(() -> this.underTest.validate(HEAD + "\"fromAccountType\":1," + payments(1)),
                "validation.msg.bulk.transfer.fromAccountType.must.be.a.savings.account");
        assertThatThrownBy(() -> this.underTest.validate(HEAD + "\"paymentTypeId\":1," + payments(1)))
                .isInstanceOf(UnsupportedParameterException.class);
        assertThatThrownBy(() -> this.underTest.validate("")).isInstanceOf(InvalidJsonException.class);
    }

    @Test
    void aBulkTransferHasOneToFiveHundredPayments() {
        assertInvalid(() -> this.underTest.validate(HEAD + "\"transfers\":[]}"), "validation.msg.bulk.transfer.transfers.cannot.be.empty");
        assertInvalid(() -> this.underTest.validate(HEAD.substring(0, HEAD.length() - 1) + "}"),
                "validation.msg.bulk.transfer.transfers.cannot.be.blank");
        assertThat(this.underTest.validate(HEAD + payments(500)).payments()).hasSize(500);
        assertInvalid(() -> this.underTest.validate(HEAD + payments(501)),
                "validation.msg.bulk.transfer.transfers.has.more.than.the.maximum.of.payments");
    }

    @Test
    void eachPaymentNamesALoanOrSavingsAccountAndAnAmountAboveZero() {
        assertInvalid(
                () -> this.underTest.validate(HEAD + "\"transfers\":[{\"toAccountType\":3,\"toAccountId\":88,\"transferAmount\":1}]}"),
                "validation.msg.bulk.transfer.transfers.must.be.a.loan.or.savings.account");
        assertInvalid(() -> this.underTest.validate(HEAD + "\"transfers\":[{\"toAccountId\":88,\"transferAmount\":1}]}"),
                "validation.msg.bulk.transfer.transfers.toAccountType.cannot.be.blank");
        assertInvalid(() -> this.underTest.validate(HEAD + "\"transfers\":[{\"toAccountType\":2,\"transferAmount\":1}]}"),
                "validation.msg.bulk.transfer.transfers.toAccountId.cannot.be.blank");
        assertInvalid(() -> this.underTest.validate(HEAD + "\"transfers\":[{\"toAccountType\":2,\"toAccountId\":88}]}"),
                "validation.msg.bulk.transfer.transfers.transferAmount.cannot.be.blank");
        assertInvalid(
                () -> this.underTest.validate(HEAD + "\"transfers\":[{\"toAccountType\":2,\"toAccountId\":88,\"transferAmount\":0}]}"),
                "validation.msg.bulk.transfer.transfers.not.greater.than.zero");
        assertInvalid(
                () -> this.underTest.validate(HEAD + "\"transfers\":[{\"toAccountType\":2,\"toAccountId\":88,\"transferAmount\":1,"
                        + "\"transferDescription\":\"" + "x".repeat(101) + "\"}]}"),
                "validation.msg.bulk.transfer.transfers.exceeds.max.length");
        assertInvalid(
                () -> this.underTest.validate(
                        HEAD + "\"transfers\":[{\"toAccountType\":2,\"toAccountId\":88,\"transferAmount\":1," + "\"paymentTypeId\":1}]}"),
                "validation.msg.bulk.transfer.transfers.is.not.supported");
        assertInvalid(() -> this.underTest.validate(HEAD + "\"transfers\":[5]}"),
                "validation.msg.bulk.transfer.transfers.toAccountId.cannot.be.blank");
    }

    @Test
    void anAccountIsPaidOnceAndNeverThePayingAccountItself() {
        assertInvalid(
                () -> this.underTest.validate(HEAD + "\"transfers\":[{\"toAccountType\":2,\"toAccountId\":88,\"transferAmount\":1},"
                        + "{\"toAccountType\":2,\"toAccountId\":88,\"transferAmount\":2}]}"),
                "validation.msg.bulk.transfer.transfers.is.repeated");
        assertInvalid(
                () -> this.underTest.validate(HEAD + "\"transfers\":[{\"toAccountType\":2,\"toAccountId\":12,\"transferAmount\":1}]}"),
                "validation.msg.bulk.transfer.transfers.cannot.be.the.paying.account");
        // a loan with the paying account's id is another account
        assertThat(
                this.underTest.validate(HEAD + "\"transfers\":[{\"toAccountType\":1,\"toAccountId\":12,\"transferAmount\":1}]}").payments())
                .hasSize(1);
    }

    @Test
    void everyProblemWithARequestIsReportedTogether() {
        assertThatThrownBy(() -> this.underTest.validate("{\"transferDate\":\"07 December 2026\",\"dateFormat\":\"dd MMMM yyyy\","
                + "\"locale\":\"en\",\"transfers\":[{\"toAccountType\":2,\"toAccountId\":88,\"transferAmount\":-1}]}"))
                .isInstanceOfSatisfying(PlatformApiDataValidationException.class,
                        e -> assertThat(codes(e)).containsExactly("validation.msg.bulk.transfer.fromAccountId.cannot.be.blank",
                                "validation.msg.bulk.transfer.reference.cannot.be.blank",
                                "validation.msg.bulk.transfer.transfers.not.greater.than.zero"));
    }

    // ---- stand-ins -------------------------------------------------------------------------------------------------

    private static String payments(final int count) {
        return "\"transfers\":[" + IntStream.rangeClosed(1, count)
                .mapToObj(i -> "{\"toAccountType\":2,\"toAccountId\":" + (1000 + i) + ",\"transferAmount\":10}")
                .collect(Collectors.joining(",")) + "]}";
    }

    private static void assertInvalid(final ThrowingCallable call, final String code) {
        assertThatThrownBy(call).isInstanceOfSatisfying(PlatformApiDataValidationException.class, e -> assertThat(codes(e)).contains(code));
    }

    private static List<String> codes(final PlatformApiDataValidationException e) {
        return e.getErrors().stream().map(ApiParameterError::getUserMessageGlobalisationCode).toList();
    }
}
