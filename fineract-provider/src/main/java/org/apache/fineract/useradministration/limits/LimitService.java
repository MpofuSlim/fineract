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
package org.apache.fineract.useradministration.limits;

import com.google.gson.JsonElement;
import com.google.gson.JsonPrimitive;
import com.google.gson.reflect.TypeToken;
import java.lang.reflect.Type;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResultBuilder;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.exception.InvalidJsonException;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.useradministration.domain.AppUser;
import org.springframework.stereotype.Service;

/**
 * Setting posting limits on users and roles, and exposure limits on clients. Nobody sets, changes or removes a posting
 * limit that binds themselves: on their own user, or on a role they hold.
 */
@Service
@RequiredArgsConstructor
public class LimitService {

    private static final String USER_LIMIT = "userlimit";
    private static final String EXPOSURE_LIMIT = "clientexposurelimit";
    private static final BigDecimal MAX_AMOUNT = new BigDecimal("1E13");
    private static final Set<String> CREATE_PARAMS = Set.of("scope", "roleId", "userId", "limitType", "currencyCode", "maxAmount",
            "locale");
    private static final Set<String> UPDATE_PARAMS = Set.of("maxAmount", "locale");
    private static final Set<String> EXPOSURE_CREATE_PARAMS = Set.of("currencyCode", "legalFormId", "maxAmount", "locale");

    private final LimitStore store;
    private final FromJsonHelper fromJsonHelper;
    private final PlatformSecurityContext context;

    // ----- posting limits

    public CommandProcessingResult createLimit(final JsonCommand command) {
        final JsonElement element = parse(command.json(), CREATE_PARAMS);
        final List<ApiParameterError> errors = new ArrayList<>();
        final String scope = upper(text(element, "scope"));
        Long scopeId = null;
        if ("ROLE".equals(scope)) {
            scopeId = whole(element, "roleId");
            if (scopeId == null || !this.store.roleExists(scopeId)) {
                errors.add(fail(USER_LIMIT, "roleId", "not.found", "No such role.", text(element, "roleId")));
            }
            if (has(element, "userId")) {
                errors.add(fail(USER_LIMIT, "userId", "not.supported", "A role's limit names no user.", null));
            }
        } else if ("USER".equals(scope)) {
            scopeId = whole(element, "userId");
            if (scopeId == null || !this.store.userExists(scopeId)) {
                errors.add(fail(USER_LIMIT, "userId", "not.found", "No such user.", text(element, "userId")));
            }
            if (has(element, "roleId")) {
                errors.add(fail(USER_LIMIT, "roleId", "not.supported", "A user's limit names no role.", null));
            }
        } else {
            errors.add(fail(USER_LIMIT, "scope", "invalid", "ROLE or USER.", text(element, "scope")));
        }
        final String limitType = upper(text(element, "limitType"));
        if (limitType == null || !LimitType.CODES.contains(limitType)) {
            errors.add(fail(USER_LIMIT, "limitType", "invalid", "One of " + LimitType.CODES + ".", text(element, "limitType")));
        }
        final String currencyCode = upper(text(element, "currencyCode"));
        if (currencyCode == null || !this.store.currencyInUse(currencyCode)) {
            errors.add(fail(USER_LIMIT, "currencyCode", "not.in.use", "A currency the organisation uses.", text(element, "currencyCode")));
        }
        final BigDecimal maxAmount = amount(element, "maxAmount", USER_LIMIT, errors);
        throwIf(errors);
        requireNotOwn(scope, scopeId);
        if (this.store.limitExists(scope, scopeId, limitType, currencyCode)) {
            throw new GeneralPlatformDomainRuleException("error.msg.userlimit.already.exists", "There is already a " + limitType
                    + " limit in " + currencyCode + " for this " + scope.toLowerCase(Locale.ROOT) + ": change it instead.");
        }
        final Long id = this.store.insertLimit(scope, scopeId, limitType, currencyCode, maxAmount,
                this.context.authenticatedUser().getId());
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("scope", scope);
        changes.put("scopeId", scopeId);
        changes.put("limitType", limitType);
        changes.put("currencyCode", currencyCode);
        changes.put("maxAmount", maxAmount);
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(id).with(changes).build();
    }

    public CommandProcessingResult updateLimit(final JsonCommand command) {
        final LimitStore.UserLimit limit = this.store.limit(command.entityId())
                .orElseThrow(() -> new LimitNotFoundException("userlimit", command.entityId()));
        final JsonElement element = parse(command.json(), UPDATE_PARAMS);
        final List<ApiParameterError> errors = new ArrayList<>();
        final BigDecimal maxAmount = amount(element, "maxAmount", USER_LIMIT, errors);
        throwIf(errors);
        requireNotOwn(limit.scope(), limit.scopeId());
        this.store.updateLimit(limit.id(), maxAmount, this.context.authenticatedUser().getId());
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(limit.id())
                .with(Map.of("maxAmount", maxAmount)).build();
    }

    public CommandProcessingResult deleteLimit(final JsonCommand command) {
        final LimitStore.UserLimit limit = this.store.limit(command.entityId())
                .orElseThrow(() -> new LimitNotFoundException("userlimit", command.entityId()));
        requireNotOwn(limit.scope(), limit.scopeId());
        this.store.deleteLimit(limit.id());
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(limit.id()).build();
    }

    private void requireNotOwn(final String scope, final Long scopeId) {
        final AppUser me = this.context.authenticatedUser();
        final boolean own = "USER".equals(scope) ? scopeId.equals(me.getId()) : this.store.roleHeldBy(scopeId, me.getId());
        if (own) {
            throw new GeneralPlatformDomainRuleException("error.msg.userlimit.own",
                    "This limit binds you" + ("USER".equals(scope) ? "" : " through a role you hold") + ": someone else sets it.");
        }
    }

    // ----- exposure limits

    public CommandProcessingResult createExposureLimit(final JsonCommand command) {
        final JsonElement element = parse(command.json(), EXPOSURE_CREATE_PARAMS);
        final List<ApiParameterError> errors = new ArrayList<>();
        final String currencyCode = upper(text(element, "currencyCode"));
        if (currencyCode == null || !this.store.currencyInUse(currencyCode)) {
            errors.add(
                    fail(EXPOSURE_LIMIT, "currencyCode", "not.in.use", "A currency the organisation uses.", text(element, "currencyCode")));
        }
        Integer legalFormId = null;
        if (has(element, "legalFormId")) {
            final Long form = whole(element, "legalFormId");
            if (form == null || form < 1 || form > 2) {
                errors.add(fail(EXPOSURE_LIMIT, "legalFormId", "invalid", "1 (person) or 2 (entity); leave it out for every client.",
                        text(element, "legalFormId")));
            } else {
                legalFormId = form.intValue();
            }
        }
        final BigDecimal maxAmount = amount(element, "maxAmount", EXPOSURE_LIMIT, errors);
        throwIf(errors);
        if (this.store.exposureLimitExists(currencyCode, legalFormId)) {
            throw new GeneralPlatformDomainRuleException("error.msg.clientexposurelimit.already.exists",
                    "There is already an exposure limit " + "in " + currencyCode + " for "
                            + (legalFormId == null ? "every client" : legalFormId == 1 ? "persons" : "entities") + ": change it instead.");
        }
        final Long id = this.store.insertExposureLimit(currencyCode, legalFormId, maxAmount, this.context.authenticatedUser().getId());
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("currencyCode", currencyCode);
        changes.put("legalFormId", legalFormId);
        changes.put("maxAmount", maxAmount);
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(id).with(changes).build();
    }

    public CommandProcessingResult updateExposureLimit(final JsonCommand command) {
        final LimitStore.ExposureLimit limit = this.store.exposureLimit(command.entityId())
                .orElseThrow(() -> new LimitNotFoundException("clientexposurelimit", command.entityId()));
        final JsonElement element = parse(command.json(), UPDATE_PARAMS);
        final List<ApiParameterError> errors = new ArrayList<>();
        final BigDecimal maxAmount = amount(element, "maxAmount", EXPOSURE_LIMIT, errors);
        throwIf(errors);
        this.store.updateExposureLimit(limit.id(), maxAmount, this.context.authenticatedUser().getId());
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(limit.id())
                .with(Map.of("maxAmount", maxAmount)).build();
    }

    public CommandProcessingResult deleteExposureLimit(final JsonCommand command) {
        final LimitStore.ExposureLimit limit = this.store.exposureLimit(command.entityId())
                .orElseThrow(() -> new LimitNotFoundException("clientexposurelimit", command.entityId()));
        this.store.deleteExposureLimit(limit.id());
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(limit.id()).build();
    }

    // ----- JSON

    private JsonElement parse(final String json, final Set<String> supported) {
        if (json == null || json.isBlank()) {
            throw new InvalidJsonException();
        }
        final Type typeOfMap = new TypeToken<Map<String, Object>>() {}.getType();
        this.fromJsonHelper.checkForUnsupportedParameters(typeOfMap, json, supported);
        return this.fromJsonHelper.parse(json);
    }

    private static BigDecimal amount(final JsonElement element, final String name, final String resource,
            final List<ApiParameterError> errors) {
        final BigDecimal value = number(element, name);
        if (value == null || value.signum() < 0 || value.compareTo(MAX_AMOUNT) >= 0 || value.scale() > 6) {
            errors.add(fail(resource, name, "invalid", "An amount of 0 or more (0: nothing without approval).", text(element, name)));
            return null;
        }
        return value;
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

    static Long whole(final JsonElement element, final String name) {
        final BigDecimal value = number(element, name);
        try {
            return value == null ? null : value.longValueExact();
        } catch (ArithmeticException e) {
            return null;
        }
    }

    private static String upper(final String value) {
        return value == null ? null : value.toUpperCase(Locale.ROOT);
    }

    private static ApiParameterError fail(final String resource, final String parameter, final String reason, final String message,
            final Object value) {
        return ApiParameterError.parameterError("validation.msg." + resource + "." + parameter + "." + reason, message, message, parameter,
                value);
    }

    private static void throwIf(final List<ApiParameterError> errors) {
        if (!errors.isEmpty()) {
            throw new PlatformApiDataValidationException(errors);
        }
    }
}
