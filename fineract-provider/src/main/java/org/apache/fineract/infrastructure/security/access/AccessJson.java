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
package org.apache.fineract.infrastructure.security.access;

import com.google.gson.JsonElement;
import com.google.gson.JsonPrimitive;
import com.google.gson.reflect.TypeToken;
import java.lang.reflect.Type;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.infrastructure.core.exception.InvalidJsonException;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;

/** Strict reading of the access commands' JSON: unknown fields refused, every problem named by its field. */
final class AccessJson {

    static final BigDecimal MAX_AMOUNT = new BigDecimal("1E13");

    private AccessJson() {}

    static JsonElement parse(final FromJsonHelper helper, final String json, final Set<String> supported) {
        if (json == null || json.isBlank()) {
            throw new InvalidJsonException();
        }
        final Type typeOfMap = new TypeToken<Map<String, Object>>() {}.getType();
        helper.checkForUnsupportedParameters(typeOfMap, json, supported);
        return helper.parse(json);
    }

    static boolean has(final JsonElement element, final String name) {
        return element != null && element.isJsonObject() && element.getAsJsonObject().has(name)
                && !element.getAsJsonObject().get(name).isJsonNull();
    }

    static String text(final JsonElement element, final String name) {
        if (!has(element, name) || !element.getAsJsonObject().get(name).isJsonPrimitive()) {
            return null;
        }
        final String value = element.getAsJsonObject().get(name).getAsString().trim();
        return value.isEmpty() ? null : value;
    }

    /** A JSON number, or a string holding one; null when absent or not a number. */
    static BigDecimal number(final JsonElement element, final String name) {
        if (!has(element, name) || !element.getAsJsonObject().get(name).isJsonPrimitive()) {
            return null;
        }
        final JsonPrimitive primitive = element.getAsJsonObject().get(name).getAsJsonPrimitive();
        try {
            return primitive.isNumber() ? primitive.getAsBigDecimal() : new BigDecimal(primitive.getAsString().trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** A whole number, or null when absent, not a number or not whole. */
    static Long whole(final JsonElement element, final String name) {
        final BigDecimal value = number(element, name);
        if (value == null) {
            return null;
        }
        try {
            return value.longValueExact();
        } catch (ArithmeticException e) {
            return null;
        }
    }

    static ApiParameterError fail(final String resource, final String parameter, final String reason, final String message,
            final Object value) {
        return ApiParameterError.parameterError("validation.msg." + resource + "." + parameter + "." + reason, message, message, parameter,
                value);
    }

    static void throwIf(final List<ApiParameterError> errors) {
        if (!errors.isEmpty()) {
            throw new PlatformApiDataValidationException(errors);
        }
    }
}
