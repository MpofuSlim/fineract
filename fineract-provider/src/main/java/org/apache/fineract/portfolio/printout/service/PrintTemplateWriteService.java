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
package org.apache.fineract.portfolio.printout.service;

import com.github.mustachejava.MustacheException;
import com.google.gson.JsonElement;
import com.google.gson.reflect.TypeToken;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResultBuilder;
import org.apache.fineract.infrastructure.core.exception.InvalidJsonException;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.printout.exception.PrintTemplateNotFoundException;
import org.apache.fineract.portfolio.printout.service.PrintoutStore.PrintTemplateData;
import org.springframework.stereotype.Service;

/**
 * Adds, changes and deletes the bank's print layouts. A layout must compile: a syntax error, or an include of another
 * file, is refused when it is saved, not when a teller prints. A template's kind is fixed when it is made. At most one
 * template of a kind is the default: making one the default takes it from the other.
 */
@Service
@RequiredArgsConstructor
public class PrintTemplateWriteService {

    static final String NAME = "name";
    static final String KIND = "kind";
    static final String BODY = "body";
    static final String IS_DEFAULT = "isDefault";
    static final int MAX_BODY = 200_000;
    private static final Set<String> CREATE_PARAMS = Set.of(NAME, KIND, BODY, IS_DEFAULT);
    private static final Set<String> UPDATE_PARAMS = Set.of(NAME, BODY, IS_DEFAULT);
    private static final String RESOURCE = "printtemplate";

    private final PrintoutStore store;
    private final FromJsonHelper fromJsonHelper;
    private final PlatformSecurityContext context;

    public CommandProcessingResult create(final JsonCommand command) {
        final JsonElement element = parse(command.json(), CREATE_PARAMS);
        final List<ApiParameterError> errors = new ArrayList<>();
        final String name = trim(this.fromJsonHelper.extractStringNamed(NAME, element));
        checkName(errors, name, null);
        final String kindText = this.fromJsonHelper.extractStringNamed(KIND, element);
        final PrintKind kind = PrintKind.of(kindText);
        if (kind == null) {
            errors.add(fail(KIND, "invalid", "kind is one of SAVINGS_RECEIPT, LOAN_RECEIPT, VOUCHER and DEPOSIT_CERTIFICATE.", kindText));
        }
        final String body = this.fromJsonHelper.extractStringNamed(BODY, element);
        checkBody(errors, body, name);
        final boolean isDefault = Boolean.TRUE.equals(this.fromJsonHelper.extractBooleanNamed(IS_DEFAULT, element));
        if (!errors.isEmpty()) {
            throw new PlatformApiDataValidationException(errors);
        }
        final Long id = this.store.insertTemplate(name, kind.name(), body, isDefault, this.context.authenticatedUser().getId());
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(id).build();
    }

    public CommandProcessingResult update(final Long templateId, final JsonCommand command) {
        final PrintTemplateData current = this.store.template(templateId).orElseThrow(() -> new PrintTemplateNotFoundException(templateId));
        final JsonElement element = parse(command.json(), UPDATE_PARAMS);
        final List<ApiParameterError> errors = new ArrayList<>();
        final String name = has(element, NAME) ? trim(this.fromJsonHelper.extractStringNamed(NAME, element)) : current.name();
        if (has(element, NAME)) {
            checkName(errors, name, templateId);
        }
        final String body = has(element, BODY) ? this.fromJsonHelper.extractStringNamed(BODY, element) : current.body();
        if (has(element, BODY)) {
            checkBody(errors, body, name);
        }
        final boolean isDefault = has(element, IS_DEFAULT)
                ? Boolean.TRUE.equals(this.fromJsonHelper.extractBooleanNamed(IS_DEFAULT, element))
                : current.isDefault();
        if (!errors.isEmpty()) {
            throw new PlatformApiDataValidationException(errors);
        }
        this.store.updateTemplate(templateId, current.kind(), name, body, isDefault, this.context.authenticatedUser().getId());
        final Map<String, Object> changes = new LinkedHashMap<>();
        if (!name.equals(current.name())) {
            changes.put(NAME, name);
        }
        if (!body.equals(current.body())) {
            changes.put(BODY, "changed");
        }
        if (isDefault != current.isDefault()) {
            changes.put(IS_DEFAULT, isDefault);
        }
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(templateId).with(changes).build();
    }

    /** Deleting the default leaves the kind on its built-in layout until another template is made the default. */
    public CommandProcessingResult delete(final Long templateId, final JsonCommand command) {
        if (!this.store.deleteTemplate(templateId)) {
            throw new PrintTemplateNotFoundException(templateId);
        }
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(templateId).build();
    }

    private void checkName(final List<ApiParameterError> errors, final String name, final Long exceptId) {
        if (name == null) {
            errors.add(fail(NAME, "cannot.be.blank", "name is required.", null));
        } else if (name.length() > 100) {
            errors.add(fail(NAME, "exceeds.max.length", "name is at most 100 characters.", name));
        } else if (this.store.nameTaken(name, exceptId)) {
            errors.add(fail(NAME, "already.exists", "A print template is already called " + name + ".", name));
        }
    }

    private static void checkBody(final List<ApiParameterError> errors, final String body, final String name) {
        if (body == null || body.isBlank()) {
            errors.add(fail(BODY, "cannot.be.blank", "body is required: the layout, HTML with Mustache placeholders.", null));
            return;
        }
        if (body.length() > MAX_BODY) {
            errors.add(fail(BODY, "exceeds.max.length", "body is at most " + MAX_BODY + " characters.", null));
            return;
        }
        try {
            SafeMustache.compile(body, name == null ? "template" : name);
        } catch (final MustacheException e) {
            errors.add(fail(BODY, "invalid", "The layout does not compile: " + e.getMessage(), null));
        }
    }

    private JsonElement parse(final String json, final Set<String> supported) {
        if (json == null || json.isBlank()) {
            throw new InvalidJsonException();
        }
        final Type typeOfMap = new TypeToken<Map<String, Object>>() {}.getType();
        this.fromJsonHelper.checkForUnsupportedParameters(typeOfMap, json, supported);
        return this.fromJsonHelper.parse(json);
    }

    private static ApiParameterError fail(final String parameter, final String reason, final String message, final Object value) {
        return ApiParameterError.parameterError("validation.msg." + RESOURCE + "." + parameter + "." + reason, message, message, parameter,
                value);
    }

    private static boolean has(final JsonElement element, final String name) {
        return element.isJsonObject() && element.getAsJsonObject().has(name);
    }

    private static String trim(final String value) {
        if (value == null) {
            return null;
        }
        final String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
