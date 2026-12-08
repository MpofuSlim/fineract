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
package org.apache.fineract.portfolio.creditarrangement;

import com.google.gson.JsonElement;
import com.google.gson.JsonPrimitive;
import com.google.gson.reflect.TypeToken;
import java.lang.reflect.Type;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.infrastructure.core.exception.InvalidJsonException;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;

/** Reading command bodies strictly: unknown parameters refused, every problem reported at once. */
public final class CreditJson {

    private CreditJson() {}

    public static JsonElement parse(final FromJsonHelper helper, final String json, final Set<String> supported) {
        if (json == null || json.isBlank()) {
            throw new InvalidJsonException();
        }
        final Type typeOfMap = new TypeToken<Map<String, Object>>() {}.getType();
        helper.checkForUnsupportedParameters(typeOfMap, json, supported);
        return helper.parse(json);
    }

    public static boolean has(final JsonElement element, final String name) {
        return element != null && element.isJsonObject() && element.getAsJsonObject().has(name)
                && !element.getAsJsonObject().get(name).isJsonNull();
    }

    public static String text(final JsonElement element, final String name) {
        if (!has(element, name) || !element.getAsJsonObject().get(name).isJsonPrimitive()) {
            return null;
        }
        final String value = element.getAsJsonObject().get(name).getAsString().trim();
        return value.isEmpty() ? null : value;
    }

    public static String upper(final JsonElement element, final String name) {
        final String value = text(element, name);
        return value == null ? null : value.toUpperCase(Locale.ROOT);
    }

    public static BigDecimal number(final JsonElement element, final String name) {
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

    public static Long whole(final JsonElement element, final String name) {
        final BigDecimal value = number(element, name);
        try {
            return value == null ? null : value.longValueExact();
        } catch (ArithmeticException e) {
            return null;
        }
    }

    /** A date as yyyy-MM-dd, or in the body's own dateFormat and locale when it gives them. */
    public static LocalDate date(final JsonElement element, final String name) {
        final String value = text(element, name);
        if (value == null) {
            return null;
        }
        final String format = text(element, "dateFormat");
        final String locale = text(element, "locale");
        try {
            if (format == null) {
                return LocalDate.parse(value);
            }
            return LocalDate.parse(value,
                    DateTimeFormatter.ofPattern(format, locale == null ? Locale.ENGLISH : Locale.forLanguageTag(locale.replace('_', '-'))));
        } catch (DateTimeParseException | IllegalArgumentException e) {
            return null;
        }
    }

    /** A moment as ISO-8601: with an offset, or without one in UTC. */
    public static LocalDateTime moment(final JsonElement element, final String name) {
        final String value = text(element, name);
        if (value == null) {
            return null;
        }
        try {
            return OffsetDateTime.parse(value).withOffsetSameInstant(ZoneOffset.UTC).toLocalDateTime();
        } catch (DateTimeParseException e) {
            try {
                return LocalDateTime.parse(value);
            } catch (DateTimeParseException again) {
                return null;
            }
        }
    }

    public static ApiParameterError fail(final String resource, final String parameter, final String reason, final String message,
            final Object value) {
        return ApiParameterError.parameterError("validation.msg." + resource + "." + parameter + "." + reason, message, message, parameter,
                value);
    }

    public static void throwIf(final List<ApiParameterError> errors) {
        if (!errors.isEmpty()) {
            throw new PlatformApiDataValidationException(errors);
        }
    }
}
