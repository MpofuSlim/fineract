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
package org.apache.fineract.portfolio.client.blacklist.service;

import com.google.gson.JsonElement;
import com.google.gson.reflect.TypeToken;
import java.lang.reflect.Type;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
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
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.client.blacklist.data.BlacklistEntryData;
import org.apache.fineract.portfolio.client.blacklist.exception.BlacklistEntryNotFoundException;
import org.apache.fineract.portfolio.client.blacklist.service.BlacklistStore.ClientDocument;
import org.apache.fineract.portfolio.client.blacklist.service.BlacklistStore.ClientFacts;
import org.apache.fineract.portfolio.client.blacklist.service.BlacklistStore.NewEntry;
import org.apache.fineract.portfolio.client.exception.ClientNotFoundException;
import org.springframework.stereotype.Service;

/**
 * Adds people to the blacklist, changes an entry's details and takes entries off it (row 181). Who a person is (the
 * client, the document, the mobile number) is fixed when the entry is made: to name them differently, remove the entry
 * and add a new one, so the list's history says what was listed when.
 */
@Service
@RequiredArgsConstructor
public class BlacklistWriteService {

    static final String CLIENT_ID = "clientId";
    static final String DOCUMENT_TYPE_ID = "documentTypeId";
    static final String DOCUMENT_KEY = "documentKey";
    static final String MOBILE_NO = "mobileNo";
    static final String FULL_NAME = "fullName";
    static final String DATE_OF_BIRTH = "dateOfBirth";
    static final String REASON = "reason";
    static final String SOURCE = "source";
    static final String REMOVAL_REASON = "removalReason";
    static final String SCOPE = "scope";
    private static final Set<String> CREATE_PARAMS = Set.of(CLIENT_ID, DOCUMENT_TYPE_ID, DOCUMENT_KEY, MOBILE_NO, FULL_NAME, DATE_OF_BIRTH,
            REASON, SOURCE, SCOPE, "locale", "dateFormat");
    private static final Set<String> UPDATE_PARAMS = Set.of(FULL_NAME, DATE_OF_BIRTH, REASON, SOURCE, SCOPE, "locale", "dateFormat");
    private static final Set<String> REMOVE_PARAMS = Set.of(REMOVAL_REASON);
    private static final String RESOURCE = "blacklist";

    private final BlacklistStore store;
    private final FromJsonHelper fromJsonHelper;
    private final PlatformSecurityContext context;

    public CommandProcessingResult create(final JsonCommand command) {
        final JsonElement element = parse(command.json(), CREATE_PARAMS);
        final Long clientId = this.fromJsonHelper.extractLongNamed(CLIENT_ID, element);
        final Long documentTypeLong = this.fromJsonHelper.extractLongNamed(DOCUMENT_TYPE_ID, element);
        final Integer documentTypeId = documentTypeLong == null ? null : documentTypeLong.intValue();
        final String documentKey = trim(this.fromJsonHelper.extractStringNamed(DOCUMENT_KEY, element));
        final String mobileNo = trim(this.fromJsonHelper.extractStringNamed(MOBILE_NO, element));
        String fullName = trim(this.fromJsonHelper.extractStringNamed(FULL_NAME, element));
        final LocalDate dateOfBirth = this.fromJsonHelper.extractLocalDateNamed(DATE_OF_BIRTH, element);
        final String reason = trim(this.fromJsonHelper.extractStringNamed(REASON, element));
        final String source = trim(this.fromJsonHelper.extractStringNamed(SOURCE, element));
        final String scope = scope(element, BlacklistEntryData.LENDING);

        final List<ApiParameterError> errors = new ArrayList<>();
        requireScope(errors, scope);
        if (clientId == null && documentKey == null && mobileNo == null) {
            errors.add(fail(CLIENT_ID, "person.not.named", "Name the person: a clientId, a documentKey or a mobileNo.", null));
        }
        ClientFacts facts = null;
        if (clientId != null) {
            facts = this.store.clientFacts(clientId).orElseThrow(() -> new ClientNotFoundException(clientId));
            if (fullName == null) {
                fullName = facts.displayName();
            }
        }
        if (documentTypeId != null && documentKey == null) {
            errors.add(fail(DOCUMENT_TYPE_ID, "needs.documentKey", "A document type needs a documentKey.", documentTypeId));
        }
        if (documentTypeId != null && !this.store.isIdentityDocumentType(documentTypeId)) {
            errors.add(fail(DOCUMENT_TYPE_ID, "not.an.identity.document.type",
                    "documentTypeId must be a value of the Customer Identifier code.", documentTypeId));
        }
        if (documentKey != null && (BlacklistKeys.documentKey(documentKey) == null || documentKey.length() > 100)) {
            errors.add(fail(DOCUMENT_KEY, "invalid", "documentKey must have a letter or digit and at most 100 characters.", documentKey));
        }
        if (mobileNo != null && (BlacklistKeys.mobileKey(mobileNo) == null || mobileNo.length() > 50)) {
            errors.add(fail(MOBILE_NO, "invalid", "mobileNo must have at least seven digits and at most 50 characters.", mobileNo));
        }
        requireText(errors, FULL_NAME, fullName, 200);
        requireText(errors, REASON, reason, 500);
        if (source != null && source.length() > 100) {
            errors.add(fail(SOURCE, "exceeds.max.length", "source is at most 100 characters.", source));
        }
        if (errors.isEmpty()) {
            // Already listed: an entry naming what this one names, or, for a client, anything the client is known by
            // (the same comparison the loan guard makes).
            final List<ClientDocument> documents = documentKey == null ? List.of()
                    : List.of(new ClientDocument(documentTypeId, BlacklistKeys.documentKey(documentKey)));
            final List<BlacklistEntryData> already = new ArrayList<>(
                    this.store.activeMatches(clientId, documents, BlacklistKeys.mobileKey(mobileNo)));
            if (facts != null) {
                already.addAll(this.store.activeMatchesForClient(facts));
            }
            if (!already.isEmpty()) {
                final BlacklistEntryData first = already.get(0);
                errors.add(fail(
                        first.matchedBy().equals("client") ? CLIENT_ID : first.matchedBy().equals("document") ? DOCUMENT_KEY : MOBILE_NO,
                        "already.listed", "This person is already listed by " + first.matchedBy() + " (entry " + first.id() + ").",
                        first.id()));
            }
        }
        if (!errors.isEmpty()) {
            throw new PlatformApiDataValidationException(errors);
        }
        // An entry naming a client also records the client's mobile number and first identity document, when the
        // request
        // gives none: the person, not only the record, is listed, so the same person coming back as a new client (the
        // number written another way, the document with other separators) still matches.
        String recordedMobile = mobileNo;
        Integer recordedDocumentType = documentTypeId;
        String recordedDocument = documentKey;
        if (facts != null) {
            if (recordedMobile == null && BlacklistKeys.mobileKey(facts.mobileNo()) != null) {
                recordedMobile = facts.mobileNo();
            }
            if (recordedDocument == null && recordedDocumentType == null && !facts.documents().isEmpty()) {
                recordedDocumentType = facts.documents().get(0).documentTypeId();
                recordedDocument = facts.documents().get(0).documentKey();
            }
        }
        final Long entryId = this.store.insert(new NewEntry(clientId, recordedDocumentType, recordedDocument, recordedMobile, fullName,
                dateOfBirth, reason, source, this.context.authenticatedUser().getId(), DateUtils.getBusinessLocalDate(), scope));
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(entryId).withClientId(clientId).build();
    }

    public CommandProcessingResult update(final Long entryId, final JsonCommand command) {
        final BlacklistEntryData current = this.store.findOne(entryId).orElseThrow(() -> new BlacklistEntryNotFoundException(entryId));
        if (!current.active()) {
            throw new GeneralPlatformDomainRuleException("error.msg.blacklist.entry.removed",
                    "Blacklist entry " + entryId + " was removed and can no longer change.", entryId);
        }
        final JsonElement element = parse(command.json(), UPDATE_PARAMS);
        final String fullName = has(element, FULL_NAME) ? trim(this.fromJsonHelper.extractStringNamed(FULL_NAME, element))
                : current.fullName();
        final LocalDate dateOfBirth = has(element, DATE_OF_BIRTH) ? this.fromJsonHelper.extractLocalDateNamed(DATE_OF_BIRTH, element)
                : current.dateOfBirth();
        final String reason = has(element, REASON) ? trim(this.fromJsonHelper.extractStringNamed(REASON, element)) : current.reason();
        final String source = has(element, SOURCE) ? trim(this.fromJsonHelper.extractStringNamed(SOURCE, element)) : current.source();
        final String scope = scope(element, current.scope());

        final List<ApiParameterError> errors = new ArrayList<>();
        requireScope(errors, scope);
        requireText(errors, FULL_NAME, fullName, 200);
        requireText(errors, REASON, reason, 500);
        if (source != null && source.length() > 100) {
            errors.add(fail(SOURCE, "exceeds.max.length", "source is at most 100 characters.", source));
        }
        if (!errors.isEmpty()) {
            throw new PlatformApiDataValidationException(errors);
        }
        this.store.updateDetails(entryId, fullName, dateOfBirth, reason, source, scope);

        final Map<String, Object> changes = new LinkedHashMap<>();
        putIfChanged(changes, FULL_NAME, current.fullName(), fullName);
        putIfChanged(changes, DATE_OF_BIRTH, current.dateOfBirth(), dateOfBirth);
        putIfChanged(changes, REASON, current.reason(), reason);
        putIfChanged(changes, SOURCE, current.source(), source);
        putIfChanged(changes, SCOPE, current.scope(), scope);
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(entryId)
                .withClientId(current.clientId()).with(changes).build();
    }

    public CommandProcessingResult remove(final Long entryId, final JsonCommand command) {
        final BlacklistEntryData current = this.store.findOne(entryId).orElseThrow(() -> new BlacklistEntryNotFoundException(entryId));
        final JsonElement element = parse(command.json(), REMOVE_PARAMS);
        final String removalReason = trim(this.fromJsonHelper.extractStringNamed(REMOVAL_REASON, element));
        final List<ApiParameterError> errors = new ArrayList<>();
        requireText(errors, REMOVAL_REASON, removalReason, 500);
        if (!errors.isEmpty()) {
            throw new PlatformApiDataValidationException(errors);
        }
        if (!current.active()
                || !this.store.remove(entryId, this.context.authenticatedUser().getId(), DateUtils.getBusinessLocalDate(), removalReason)) {
            throw new GeneralPlatformDomainRuleException("error.msg.blacklist.entry.already.removed",
                    "Blacklist entry " + entryId + " is already off the list.", entryId);
        }
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(entryId)
                .withClientId(current.clientId()).with(Map.of("active", false, REMOVAL_REASON, removalReason)).build();
    }

    private JsonElement parse(final String json, final Set<String> supported) {
        if (json == null || json.isBlank()) {
            throw new InvalidJsonException();
        }
        final Type typeOfMap = new TypeToken<Map<String, Object>>() {}.getType();
        this.fromJsonHelper.checkForUnsupportedParameters(typeOfMap, json, supported);
        return this.fromJsonHelper.parse(json);
    }

    /** LENDING (the default: loans only) or ALL (all new business); null when the body sends something else. */
    private String scope(final JsonElement element, final String otherwise) {
        if (!has(element, SCOPE)) {
            return otherwise;
        }
        final String value = trim(this.fromJsonHelper.extractStringNamed(SCOPE, element));
        final String scope = value == null ? null : value.toUpperCase(java.util.Locale.ROOT);
        return BlacklistEntryData.LENDING.equals(scope) || BlacklistEntryData.ALL.equals(scope) ? scope : "";
    }

    private static void requireScope(final List<ApiParameterError> errors, final String scope) {
        if (scope == null || scope.isEmpty()) {
            errors.add(fail(SCOPE, "invalid", "scope is LENDING (loans only) or ALL (all new business).", null));
        }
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
