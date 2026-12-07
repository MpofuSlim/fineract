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

import com.google.gson.JsonElement;
import com.google.gson.reflect.TypeToken;
import java.lang.reflect.Type;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.infrastructure.core.data.DataValidatorBuilder;
import org.apache.fineract.infrastructure.core.exception.InvalidJsonException;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.springframework.stereotype.Component;

/**
 * What the three deceased-flag commands accept.
 *
 * Flagging needs a note: what the bank was told and by whom, or the death certificate seen. A flag stops every account
 * a customer has, and one with nothing on record cannot be reviewed. The date of death is optional because a branch
 * often hears of a death before it sees a certificate, and a guessed date is worse than none; it is added with the
 * update command when it is known. Removing a flag needs a reason for the same cause a flag needs a note.
 */
@Component
@RequiredArgsConstructor
public class ClientDeceasedCommandValidator {

    public static final String DATE_OF_DEATH = "dateOfDeath";
    public static final String NOTE = "note";
    public static final String REASON_FOR_UNFLAG = "reasonForUnflag";
    static final String DATE_FORMAT = "dateFormat";
    static final String LOCALE = "locale";
    static final int TEXT_MAX_LENGTH = 500;
    private static final String RESOURCE = "client.deceased";

    private final FromJsonHelper fromApiJsonHelper;

    /** A flag command: the note, and the date of death when it is known. */
    public record FlagRequest(LocalDate dateOfDeath, String note) {
    }

    /** An update command: each field is changed only when the request names it. */
    public record UpdateRequest(boolean hasDateOfDeath, LocalDate dateOfDeath, boolean hasNote, String note) {
    }

    /**
     * @param today
     *            the business date; a date of death after it is refused
     * @param dateOfBirth
     *            the client's date of birth, or null when the bank does not hold one; a date of death before it is
     *            refused
     */
    public FlagRequest validateFlag(final String json, final LocalDate today, final LocalDate dateOfBirth) {
        final JsonElement element = parse(json, Set.of(DATE_OF_DEATH, NOTE, DATE_FORMAT, LOCALE));
        final LocalDate dateOfDeath = this.fromApiJsonHelper.extractLocalDateNamed(DATE_OF_DEATH, element);
        final String note = StringUtils.trimToNull(this.fromApiJsonHelper.extractStringNamed(NOTE, element));

        final List<ApiParameterError> errors = new ArrayList<>();
        final DataValidatorBuilder validator = new DataValidatorBuilder(errors).resource(RESOURCE);
        validator.reset().parameter(NOTE).value(note).notBlank().notExceedingLengthOf(TEXT_MAX_LENGTH);
        validateDateOfDeath(validator, dateOfDeath, today, dateOfBirth);
        throwIfAny(errors);
        return new FlagRequest(dateOfDeath, note);
    }

    public UpdateRequest validateUpdate(final String json, final LocalDate today, final LocalDate dateOfBirth) {
        final JsonElement element = parse(json, Set.of(DATE_OF_DEATH, NOTE, DATE_FORMAT, LOCALE));
        final boolean hasDateOfDeath = this.fromApiJsonHelper.parameterExists(DATE_OF_DEATH, element);
        final boolean hasNote = this.fromApiJsonHelper.parameterExists(NOTE, element);
        final LocalDate dateOfDeath = hasDateOfDeath ? this.fromApiJsonHelper.extractLocalDateNamed(DATE_OF_DEATH, element) : null;
        final String note = hasNote ? StringUtils.trimToNull(this.fromApiJsonHelper.extractStringNamed(NOTE, element)) : null;

        final List<ApiParameterError> errors = new ArrayList<>();
        final DataValidatorBuilder validator = new DataValidatorBuilder(errors).resource(RESOURCE);
        if (!hasDateOfDeath && !hasNote) {
            // an update changes the note, the date of death, or both; this request names neither
            validator.reset().parameter(NOTE).failWithCode("or.dateOfDeath.is.required");
        }
        if (hasNote) {
            validator.reset().parameter(NOTE).value(note).notBlank().notExceedingLengthOf(TEXT_MAX_LENGTH);
        }
        if (hasDateOfDeath) {
            // a date that is known is corrected, never taken away again
            validator.reset().parameter(DATE_OF_DEATH).value(dateOfDeath).notNull();
            validateDateOfDeath(validator, dateOfDeath, today, dateOfBirth);
        }
        throwIfAny(errors);
        return new UpdateRequest(hasDateOfDeath, dateOfDeath, hasNote, note);
    }

    /**
     * @return the reason, trimmed
     */
    public String validateUnflag(final String json) {
        final JsonElement element = parse(json, Set.of(REASON_FOR_UNFLAG));
        final String reason = StringUtils.trimToNull(this.fromApiJsonHelper.extractStringNamed(REASON_FOR_UNFLAG, element));

        final List<ApiParameterError> errors = new ArrayList<>();
        new DataValidatorBuilder(errors).resource(RESOURCE).parameter(REASON_FOR_UNFLAG).value(reason).notBlank()
                .notExceedingLengthOf(TEXT_MAX_LENGTH);
        throwIfAny(errors);
        return reason;
    }

    private JsonElement parse(final String json, final Set<String> supported) {
        if (StringUtils.isBlank(json)) {
            throw new InvalidJsonException();
        }
        final Type typeOfMap = new TypeToken<Map<String, Object>>() {}.getType();
        this.fromApiJsonHelper.checkForUnsupportedParameters(typeOfMap, json, supported);
        return this.fromApiJsonHelper.parse(json);
    }

    private static void validateDateOfDeath(final DataValidatorBuilder validator, final LocalDate dateOfDeath, final LocalDate today,
            final LocalDate dateOfBirth) {
        if (dateOfDeath == null) {
            return;
        }
        validator.reset().parameter(DATE_OF_DEATH).value(dateOfDeath).validateDateBeforeOrEqual(today)
                .validateDateAfterOrEqual(dateOfBirth);
    }

    private static void throwIfAny(final List<ApiParameterError> errors) {
        if (!errors.isEmpty()) {
            throw new PlatformApiDataValidationException("validation.msg.validation.errors.exist", "Validation errors exist.", errors);
        }
    }
}
