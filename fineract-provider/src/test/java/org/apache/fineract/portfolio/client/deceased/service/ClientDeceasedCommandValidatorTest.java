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
package org.apache.fineract.portfolio.client.deceased.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import org.apache.fineract.infrastructure.core.exception.InvalidJsonException;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.infrastructure.core.exception.UnsupportedParameterException;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.portfolio.client.deceased.service.ClientDeceasedCommandValidator.FlagRequest;
import org.apache.fineract.portfolio.client.deceased.service.ClientDeceasedCommandValidator.UpdateRequest;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;

class ClientDeceasedCommandValidatorTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 7);
    private static final LocalDate BORN = LocalDate.of(1950, 3, 14);
    private static final String DATED = "\"dateFormat\":\"yyyy-MM-dd\",\"locale\":\"en\"";

    private final ClientDeceasedCommandValidator underTest = new ClientDeceasedCommandValidator(new FromJsonHelper());

    // ---- flag ------------------------------------------------------------------------------------------------------

    @Test
    void aFlagCarriesItsNoteTrimmedAndItsDate() {
        final FlagRequest request = this.underTest
                .validateFlag("{\"note\":\"  Certificate 44/26 seen \",\"dateOfDeath\":\"2026-11-30\"," + DATED + "}", TODAY, BORN);

        assertThat(request.note()).isEqualTo("Certificate 44/26 seen");
        assertThat(request.dateOfDeath()).isEqualTo(LocalDate.of(2026, 11, 30));
    }

    @Test
    void aFlagNeedsNoDate() {
        final FlagRequest request = this.underTest.validateFlag("{\"note\":\"Reported by phone\"}", TODAY, BORN);

        assertThat(request.dateOfDeath()).isNull();
    }

    @Test
    void aFlagNeedsANote() {
        assertInvalid(() -> this.underTest.validateFlag("{}", TODAY, BORN));
        assertInvalid(() -> this.underTest.validateFlag("{\"note\":\"   \"}", TODAY, BORN));
        assertInvalid(() -> this.underTest.validateFlag("{\"note\":\"" + "x".repeat(501) + "\"}", TODAY, BORN));
        // exactly at the limit is accepted
        assertThat(this.underTest.validateFlag("{\"note\":\"" + "x".repeat(500) + "\"}", TODAY, BORN).note()).hasSize(500);
    }

    @Test
    void theDateOfDeathIsNeverInTheFuture() {
        assertInvalid(
                () -> this.underTest.validateFlag("{\"note\":\"n\",\"dateOfDeath\":\"2026-12-08\"," + DATED + "}", TODAY, BORN));
        // today itself is allowed
        assertThat(this.underTest.validateFlag("{\"note\":\"n\",\"dateOfDeath\":\"2026-12-07\"," + DATED + "}", TODAY, BORN)
                .dateOfDeath()).isEqualTo(TODAY);
    }

    @Test
    void theDateOfDeathIsNeverBeforeTheDateOfBirth() {
        assertInvalid(
                () -> this.underTest.validateFlag("{\"note\":\"n\",\"dateOfDeath\":\"1950-03-13\"," + DATED + "}", TODAY, BORN));
        // a client the bank holds no date of birth for is checked against today only
        assertThat(this.underTest.validateFlag("{\"note\":\"n\",\"dateOfDeath\":\"1950-03-13\"," + DATED + "}", TODAY, null)
                .dateOfDeath()).isEqualTo(LocalDate.of(1950, 3, 13));
    }

    @Test
    void aFlagAcceptsNothingElse() {
        assertThatThrownBy(() -> this.underTest.validateFlag("{\"note\":\"n\",\"reasonForUnflag\":\"x\"}", TODAY, BORN))
                .isInstanceOf(UnsupportedParameterException.class);
        assertThatThrownBy(() -> this.underTest.validateFlag("{\"note\":\"n\",\"clientId\":4}", TODAY, BORN))
                .isInstanceOf(UnsupportedParameterException.class);
    }

    @Test
    void aBodyIsRequired() {
        assertThatThrownBy(() -> this.underTest.validateFlag("", TODAY, BORN)).isInstanceOf(InvalidJsonException.class);
        assertThatThrownBy(() -> this.underTest.validateUpdate(null, TODAY, BORN)).isInstanceOf(InvalidJsonException.class);
        assertThatThrownBy(() -> this.underTest.validateUnflag(" ")).isInstanceOf(InvalidJsonException.class);
    }

    // ---- update ----------------------------------------------------------------------------------------------------

    @Test
    void anUpdateChangesOnlyWhatItNames() {
        final UpdateRequest noteOnly = this.underTest.validateUpdate("{\"note\":\" Certificate 44/26 seen \"}", TODAY, BORN);
        assertThat(noteOnly.hasNote()).isTrue();
        assertThat(noteOnly.note()).isEqualTo("Certificate 44/26 seen");
        assertThat(noteOnly.hasDateOfDeath()).isFalse();

        final UpdateRequest dateOnly = this.underTest.validateUpdate("{\"dateOfDeath\":\"2026-11-30\"," + DATED + "}", TODAY, BORN);
        assertThat(dateOnly.hasDateOfDeath()).isTrue();
        assertThat(dateOnly.dateOfDeath()).isEqualTo(LocalDate.of(2026, 11, 30));
        assertThat(dateOnly.hasNote()).isFalse();
    }

    @Test
    void anUpdateNamesAtLeastOneOfTheTwo() {
        assertInvalid(() -> this.underTest.validateUpdate("{}", TODAY, BORN));
        assertInvalid(() -> this.underTest.validateUpdate("{" + DATED + "}", TODAY, BORN));
    }

    @Test
    void anUpdateHoldsItsFieldsToTheSameRules() {
        assertInvalid(() -> this.underTest.validateUpdate("{\"note\":\"  \"}", TODAY, BORN));
        assertInvalid(() -> this.underTest.validateUpdate("{\"dateOfDeath\":\"2026-12-08\"," + DATED + "}", TODAY, BORN));
        assertInvalid(() -> this.underTest.validateUpdate("{\"dateOfDeath\":\"1950-03-13\"," + DATED + "}", TODAY, BORN));
    }

    @Test
    void anUpdateCannotTakeAKnownDateAway() {
        assertInvalid(() -> this.underTest.validateUpdate("{\"dateOfDeath\":\"\"," + DATED + "}", TODAY, BORN));
    }

    // ---- unflag ----------------------------------------------------------------------------------------------------

    @Test
    void anUnflagCarriesItsReasonTrimmed() {
        assertThat(this.underTest.validateUnflag("{\"reasonForUnflag\":\" Wrong client of the same name \"}"))
                .isEqualTo("Wrong client of the same name");
    }

    @Test
    void anUnflagNeedsAReasonAndAcceptsNothingElse() {
        assertInvalid(() -> this.underTest.validateUnflag("{}"));
        assertInvalid(() -> this.underTest.validateUnflag("{\"reasonForUnflag\":\"\"}"));
        assertInvalid(() -> this.underTest.validateUnflag("{\"reasonForUnflag\":\"" + "x".repeat(501) + "\"}"));
        assertThatThrownBy(() -> this.underTest.validateUnflag("{\"reasonForUnflag\":\"x\",\"note\":\"y\"}"))
                .isInstanceOf(UnsupportedParameterException.class);
    }

    private static void assertInvalid(final ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOf(PlatformApiDataValidationException.class);
    }
}
