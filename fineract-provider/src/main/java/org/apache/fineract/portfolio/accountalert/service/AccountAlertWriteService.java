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
package org.apache.fineract.portfolio.accountalert.service;

import com.google.gson.JsonElement;
import com.google.gson.reflect.TypeToken;
import java.lang.reflect.Type;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResultBuilder;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.exception.InvalidJsonException;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.accountalert.data.AccountAlertData;
import org.apache.fineract.portfolio.accountalert.service.AccountAlertStore.NewAlert;
import org.apache.fineract.portfolio.accountalert.service.AccountAlertStore.TargetFacts;
import org.springframework.stereotype.Service;

/**
 * Puts alerts on clients, savings accounts and loans, changes and closes them, and records acknowledgements (row 136).
 * What an alert is put on is fixed when it is made: to move it, close it and put a new one on.
 */
@Service
@RequiredArgsConstructor
public class AccountAlertWriteService {

    static final String CLIENT_ID = "clientId";
    static final String SAVINGS_ACCOUNT_ID = "savingsAccountId";
    static final String LOAN_ID = "loanId";
    static final String ALERT_TYPE_ID = "alertTypeId";
    static final String SEVERITY = "severity";
    static final String MESSAGE = "message";
    static final String START_DATE = "startDate";
    static final String END_DATE = "endDate";
    static final String REQUIRES_ACKNOWLEDGEMENT = "requiresAcknowledgement";
    static final String CLOSE_REASON = "closeReason";
    private static final Set<String> CREATE_PARAMS = Set.of(CLIENT_ID, SAVINGS_ACCOUNT_ID, LOAN_ID, ALERT_TYPE_ID, SEVERITY, MESSAGE,
            START_DATE, END_DATE, REQUIRES_ACKNOWLEDGEMENT, "locale", "dateFormat");
    private static final Set<String> UPDATE_PARAMS = Set.of(ALERT_TYPE_ID, SEVERITY, MESSAGE, START_DATE, END_DATE,
            REQUIRES_ACKNOWLEDGEMENT, "locale", "dateFormat");
    private static final Set<String> CLOSE_PARAMS = Set.of(CLOSE_REASON);
    private static final String RESOURCE = "accountalert";

    private final AccountAlertStore store;
    private final AccountAlertReadService readService;
    private final FromJsonHelper fromJsonHelper;
    private final PlatformSecurityContext context;

    public CommandProcessingResult create(final JsonCommand command) {
        final JsonElement element = parse(command.json(), CREATE_PARAMS);
        final Long clientId = this.fromJsonHelper.extractLongNamed(CLIENT_ID, element);
        final Long savingsId = this.fromJsonHelper.extractLongNamed(SAVINGS_ACCOUNT_ID, element);
        final Long loanId = this.fromJsonHelper.extractLongNamed(LOAN_ID, element);
        final List<ApiParameterError> errors = new ArrayList<>();
        TargetFacts facts = null;
        if (Stream.of(clientId, savingsId, loanId).filter(Objects::nonNull).count() != 1) {
            errors.add(
                    fail(CLIENT_ID, "one.target.required", "Put the alert on exactly one of clientId, savingsAccountId and loanId.", null));
        } else {
            facts = this.readService.visibleTarget(clientId, savingsId, loanId);
        }
        final Integer alertTypeId = alertType(element, errors, null);
        final String severity = severity(element, errors, AccountAlertData.INFO);
        final String message = trim(this.fromJsonHelper.extractStringNamed(MESSAGE, element));
        requireText(errors, MESSAGE, message, 500);
        final LocalDate startDate = this.fromJsonHelper.extractLocalDateNamed(START_DATE, element);
        final LocalDate endDate = this.fromJsonHelper.extractLocalDateNamed(END_DATE, element);
        checkDates(errors, startDate, endDate, true);
        final Boolean requiresAcknowledgement = this.fromJsonHelper.extractBooleanNamed(REQUIRES_ACKNOWLEDGEMENT, element);
        if (!errors.isEmpty()) {
            throw new PlatformApiDataValidationException(errors);
        }
        final Long alertId = this.store.insert(new NewAlert(clientId, savingsId, loanId, alertTypeId, severity, message, startDate, endDate,
                Boolean.TRUE.equals(requiresAcknowledgement), this.context.authenticatedUser().getId()));
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(alertId)
                .withClientId(facts.holderClientId()).withSavingsId(savingsId).withLoanId(loanId).withOfficeId(facts.officeId()).build();
    }

    public CommandProcessingResult update(final Long alertId, final JsonCommand command) {
        final AccountAlertData current = this.readService.visible(alertId);
        if (!current.active()) {
            throw new GeneralPlatformDomainRuleException("error.msg.account.alert.closed",
                    "Account alert " + alertId + " is closed and can no longer change.", alertId);
        }
        final JsonElement element = parse(command.json(), UPDATE_PARAMS);
        final List<ApiParameterError> errors = new ArrayList<>();
        final Integer alertTypeId = alertType(element, errors, current.alertTypeId());
        final String severity = severity(element, errors, current.severity());
        final String message = has(element, MESSAGE) ? trim(this.fromJsonHelper.extractStringNamed(MESSAGE, element)) : current.message();
        requireText(errors, MESSAGE, message, 500);
        final LocalDate startDate = has(element, START_DATE) ? this.fromJsonHelper.extractLocalDateNamed(START_DATE, element)
                : current.startDate();
        final LocalDate endDate = has(element, END_DATE) ? this.fromJsonHelper.extractLocalDateNamed(END_DATE, element) : current.endDate();
        checkDates(errors, startDate, endDate, has(element, END_DATE));
        final boolean requiresAcknowledgement = has(element, REQUIRES_ACKNOWLEDGEMENT)
                ? Boolean.TRUE.equals(this.fromJsonHelper.extractBooleanNamed(REQUIRES_ACKNOWLEDGEMENT, element))
                : current.requiresAcknowledgement();
        if (!errors.isEmpty()) {
            throw new PlatformApiDataValidationException(errors);
        }
        final Map<String, Object> changes = new LinkedHashMap<>();
        putIfChanged(changes, ALERT_TYPE_ID, current.alertTypeId(), alertTypeId);
        putIfChanged(changes, SEVERITY, current.severity(), severity);
        putIfChanged(changes, MESSAGE, current.message(), message);
        putIfChanged(changes, START_DATE, current.startDate(), startDate);
        putIfChanged(changes, END_DATE, current.endDate(), endDate);
        putIfChanged(changes, REQUIRES_ACKNOWLEDGEMENT, current.requiresAcknowledgement(), requiresAcknowledgement);
        // what the alert says changed: an acknowledgement of the old words no longer counts
        final boolean newRevision = changes.containsKey(ALERT_TYPE_ID) || changes.containsKey(SEVERITY) || changes.containsKey(MESSAGE)
                || changes.containsKey(REQUIRES_ACKNOWLEDGEMENT);
        if (!changes.isEmpty() && !this.store.update(alertId, alertTypeId, severity, message, startDate, endDate, requiresAcknowledgement,
                newRevision, this.context.authenticatedUser().getId())) {
            throw new GeneralPlatformDomainRuleException("error.msg.account.alert.closed",
                    "Account alert " + alertId + " is closed and can no longer change.", alertId);
        }
        if (newRevision) {
            changes.put("revision", current.revision() + 1);
        }
        return result(command, current).with(changes).build();
    }

    public CommandProcessingResult close(final Long alertId, final JsonCommand command) {
        final AccountAlertData current = this.readService.visible(alertId);
        final JsonElement element = parse(command.json(), CLOSE_PARAMS);
        final String reason = trim(this.fromJsonHelper.extractStringNamed(CLOSE_REASON, element));
        final List<ApiParameterError> errors = new ArrayList<>();
        requireText(errors, CLOSE_REASON, reason, 500);
        if (!errors.isEmpty()) {
            throw new PlatformApiDataValidationException(errors);
        }
        if (!current.active() || !this.store.close(alertId, this.context.authenticatedUser().getId(), reason)) {
            throw new GeneralPlatformDomainRuleException("error.msg.account.alert.already.closed",
                    "Account alert " + alertId + " is already closed.", alertId);
        }
        return result(command, current).with(Map.of("status", AccountAlertData.CLOSED, CLOSE_REASON, reason)).build();
    }

    /** The user who sends this has read the alert. It counts for the alert's current revision. */
    public CommandProcessingResult acknowledge(final Long alertId, final JsonCommand command) {
        final AccountAlertData current = this.readService.visible(alertId);
        if (command.json() != null && !command.json().isBlank()) {
            parse(command.json(), Set.of());
        }
        if (!current.inEffect()) {
            throw new GeneralPlatformDomainRuleException("error.msg.account.alert.not.in.effect",
                    "Account alert " + alertId + " is closed or not in effect today, so there is nothing to acknowledge.", alertId);
        }
        final LocalDateTime at = this.store.acknowledge(alertId, current.revision(), this.context.authenticatedUser().getId());
        return result(command, current).with(Map.of("acknowledgedAt", at.toString(), "revision", current.revision())).build();
    }

    private static CommandProcessingResultBuilder result(final JsonCommand command, final AccountAlertData alert) {
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(alert.id())
                .withClientId(alert.holderClientId()).withSavingsId(alert.savingsAccountId()).withLoanId(alert.loanId())
                .withOfficeId(alert.officeId());
    }

    private Integer alertType(final JsonElement element, final List<ApiParameterError> errors, final Integer otherwise) {
        if (otherwise != null && !has(element, ALERT_TYPE_ID)) {
            return otherwise;
        }
        final Long value = this.fromJsonHelper.extractLongNamed(ALERT_TYPE_ID, element);
        if (value == null) {
            errors.add(fail(ALERT_TYPE_ID, "cannot.be.blank", "alertTypeId is required: a value of the AccountAlertType code.", null));
            return null;
        }
        if (value > Integer.MAX_VALUE || !this.store.isAlertType(value.intValue())) {
            errors.add(
                    fail(ALERT_TYPE_ID, "not.an.alert.type", "alertTypeId must be an active value of the AccountAlertType code.", value));
            return null;
        }
        return value.intValue();
    }

    private String severity(final JsonElement element, final List<ApiParameterError> errors, final String otherwise) {
        if (!has(element, SEVERITY)) {
            return otherwise;
        }
        final String value = trim(this.fromJsonHelper.extractStringNamed(SEVERITY, element));
        final String severity = value == null ? null : value.toUpperCase(Locale.ROOT);
        if (!AccountAlertData.INFO.equals(severity) && !AccountAlertData.WARNING.equals(severity)) {
            errors.add(fail(SEVERITY, "invalid", "severity is INFO or WARNING.", value));
            return otherwise;
        }
        return severity;
    }

    private static void checkDates(final List<ApiParameterError> errors, final LocalDate startDate, final LocalDate endDate,
            final boolean endDateSent) {
        if (startDate != null && endDate != null && endDate.isBefore(startDate)) {
            errors.add(fail(END_DATE, "before.startDate", "endDate cannot be before startDate.", endDate));
        } else if (endDateSent && endDate != null && endDate.isBefore(DateUtils.getBusinessLocalDate())) {
            errors.add(fail(END_DATE, "in.the.past", "endDate cannot be in the past.", endDate));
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

    private static void requireText(final List<ApiParameterError> errors, final String parameter, final String value, final int max) {
        if (value == null || value.isEmpty()) {
            errors.add(fail(parameter, "cannot.be.blank", parameter + " is required.", null));
        } else if (value.length() > max) {
            errors.add(fail(parameter, "exceeds.max.length", parameter + " is at most " + max + " characters.", value));
        }
    }

    private static void putIfChanged(final Map<String, Object> changes, final String name, final Object before, final Object after) {
        if (!Objects.equals(before, after)) {
            changes.put(name, after);
        }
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
