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

import com.google.gson.JsonElement;
import com.google.gson.reflect.TypeToken;
import java.lang.reflect.Type;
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
import org.apache.fineract.portfolio.loanaccount.block.LoanBlockCommandType;
import org.springframework.stereotype.Component;

/**
 * A block command carries one thing: why. A block says reasonForBlock, an unblock says reasonForUnblock, and neither
 * accepts anything else. The reason is required both ways because a block is a credit decision, and one with no reason
 * on record cannot be reviewed.
 */
@Component
@RequiredArgsConstructor
public class LoanBlockCommandValidator {

    public static final String REASON_FOR_BLOCK = "reasonForBlock";
    public static final String REASON_FOR_UNBLOCK = "reasonForUnblock";
    static final int REASON_MAX_LENGTH = 500;

    private final FromJsonHelper fromApiJsonHelper;

    /**
     * @return the reason, trimmed
     */
    public String validateAndExtractReason(final LoanBlockCommandType type, final String json) {
        if (StringUtils.isBlank(json)) {
            throw new InvalidJsonException();
        }
        final String parameter = type.isBlocking() ? REASON_FOR_BLOCK : REASON_FOR_UNBLOCK;

        final Type typeOfMap = new TypeToken<Map<String, Object>>() {}.getType();
        this.fromApiJsonHelper.checkForUnsupportedParameters(typeOfMap, json, Set.of(parameter));

        final JsonElement element = this.fromApiJsonHelper.parse(json);
        final String reason = StringUtils.trimToNull(this.fromApiJsonHelper.extractStringNamed(parameter, element));

        final List<ApiParameterError> errors = new ArrayList<>();
        new DataValidatorBuilder(errors).resource("loan.block").parameter(parameter).value(reason).notBlank()
                .notExceedingLengthOf(REASON_MAX_LENGTH);
        if (!errors.isEmpty()) {
            throw new PlatformApiDataValidationException("validation.msg.validation.errors.exist", "Validation errors exist.", errors);
        }
        return reason;
    }
}
