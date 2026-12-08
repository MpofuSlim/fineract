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
package org.apache.fineract.portfolio.savings.mandate.service;

import com.google.gson.JsonElement;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.portfolio.savings.SavingsApiConstants;

/**
 * Who signed for the debit the current command makes: the command's {@code signedBy}, a list of client ids.
 *
 * <p>
 * The commands that debit a savings account on a person's instruction (a withdrawal, a transfer, a closure that pays
 * the balance out) run their work inside {@link #with}. Everything else that debits an account (a standing instruction,
 * an interoperation transfer, a loan repayment taken from savings) runs with no signatures, so on an account with an
 * operating mandate it is refused.
 */
public final class SavingsSignatures {

    static final int MAX_SIGNERS = 20;
    private static final ThreadLocal<List<Long>> CURRENT = new ThreadLocal<>();

    private SavingsSignatures() {}

    /** The signatures of the command being processed; empty when none were given. */
    public static List<Long> current() {
        final List<Long> signed = CURRENT.get();
        return signed == null ? List.of() : signed;
    }

    public static <T> T with(final JsonCommand command, final Supplier<T> work) {
        final List<Long> outer = CURRENT.get();
        CURRENT.set(parse(command));
        try {
            return work.get();
        } finally {
            if (outer == null) {
                CURRENT.remove();
            } else {
                CURRENT.set(outer);
            }
        }
    }

    static List<Long> parse(final JsonCommand command) {
        final JsonElement json = command == null ? null : command.parsedJson();
        if (json == null || !json.isJsonObject() || !json.getAsJsonObject().has(SavingsApiConstants.signedByParamName)) {
            return List.of();
        }
        final JsonElement value = json.getAsJsonObject().get(SavingsApiConstants.signedByParamName);
        if (value.isJsonNull()) {
            return List.of();
        }
        if (!value.isJsonArray() || value.getAsJsonArray().size() > MAX_SIGNERS) {
            throw invalid(value.toString());
        }
        final Set<Long> ids = new LinkedHashSet<>();
        for (final JsonElement item : value.getAsJsonArray()) {
            if (!item.isJsonPrimitive() || !item.getAsJsonPrimitive().isNumber()) {
                throw invalid(value.toString());
            }
            final double number = item.getAsDouble();
            if (number < 1 || number != Math.rint(number) || number > Long.MAX_VALUE) {
                throw invalid(value.toString());
            }
            ids.add(item.getAsLong());
        }
        return List.copyOf(ids);
    }

    private static PlatformApiDataValidationException invalid(final String value) {
        final String message = SavingsApiConstants.signedByParamName + " must be a list of at most " + MAX_SIGNERS + " client ids.";
        return new PlatformApiDataValidationException(List.of(ApiParameterError.parameterError(
                "validation.msg.savingsaccount.signedBy.invalid", message, message, SavingsApiConstants.signedByParamName, value)));
    }
}
