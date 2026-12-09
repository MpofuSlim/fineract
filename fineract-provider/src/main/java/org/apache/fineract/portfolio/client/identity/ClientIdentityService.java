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
package org.apache.fineract.portfolio.client.identity;

import static org.apache.fineract.portfolio.creditarrangement.CreditJson.fail;
import static org.apache.fineract.portfolio.creditarrangement.CreditJson.has;
import static org.apache.fineract.portfolio.creditarrangement.CreditJson.text;
import static org.apache.fineract.portfolio.creditarrangement.CreditJson.throwIf;

import com.google.gson.JsonElement;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResultBuilder;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.client.blacklist.service.BlacklistKeys;
import org.apache.fineract.portfolio.creditarrangement.CreditJson;
import org.springframework.stereotype.Service;

/**
 * Who a client may be confused with, and what an identity document number must look like.
 *
 * Duplicate rules: each field a duplicate is looked for by (EMAIL; MOBILE, the same number however it is written;
 * NAME_DOB, the same first and last name and date of birth; DOCUMENT, the same document number under any document type)
 * has an outcome: NONE (not looked for), WARNING (shown by the duplicate check, so the console can warn before it
 * creates) or ERROR (a client created or changed into a duplicate is refused). Rejected and withdrawn applications are
 * nobody's duplicate.
 *
 * Document formats: an identity document type may have a pattern its numbers must match in full; a document that does
 * not is refused when it is added or changed.
 */
@Service
@RequiredArgsConstructor
public class ClientIdentityService {

    static final List<String> FIELDS = List.of("EMAIL", "MOBILE", "NAME_DOB", "DOCUMENT");
    static final Set<String> OUTCOMES = Set.of("NONE", "WARNING", "ERROR");
    private static final Set<String> CHECK = Set.of("clientId", "firstname", "lastname", "dateOfBirth", "mobileNo", "emailAddress",
            "documentKeys", "dateFormat", "locale");
    private static final Set<String> FORMAT = Set.of("pattern", "example", "description");
    private static final String RESOURCE = "clientidentity";
    private static final int MAX_PATTERN = 200;

    private final ClientIdentityStore store;
    private final FromJsonHelper fromJsonHelper;
    private final PlatformSecurityContext context;
    private final Map<String, Pattern> compiled = new ConcurrentHashMap<>();

    // ---- duplicates
    // --------------------------------------------------------------------------------------------------

    public record Match(Long clientId, String displayName, String accountNo, String officeName, List<String> matchedOn, String outcome) {
    }

    /** The clients the given details match, with the strongest outcome of the fields each matched on. */
    public List<Match> matches(final ClientIdentityStore.Facts facts, final Long excluding, final String userHierarchy) {
        final Map<String, String> outcomes = this.store.outcomes();
        final Map<Long, ClientIdentityStore.Candidate> clients = new LinkedHashMap<>();
        final Map<Long, Set<String>> on = new LinkedHashMap<>();
        for (final String field : FIELDS) {
            if ("NONE".equals(outcomes.getOrDefault(field, "NONE"))) {
                continue;
            }
            final List<ClientIdentityStore.Candidate> found = switch (field) {
                case "EMAIL" -> this.store.byEmail(facts.email(), excluding);
                case "MOBILE" -> this.store.byMobile(facts.mobileNo(), excluding);
                case "NAME_DOB" -> this.store.byNameAndBirthDate(facts.firstname(), facts.lastname(), facts.dateOfBirth(), excluding);
                default -> this.store.byDocument(facts.documentKeys(), excluding);
            };
            for (final ClientIdentityStore.Candidate candidate : found) {
                clients.putIfAbsent(candidate.clientId(), candidate);
                on.computeIfAbsent(candidate.clientId(), k -> new LinkedHashSet<>()).add(field);
            }
        }
        final List<Match> matches = new ArrayList<>();
        clients.forEach((id, candidate) -> {
            final List<String> fields = List.copyOf(on.get(id));
            final String outcome = fields.stream().anyMatch(f -> "ERROR".equals(outcomes.get(f))) ? "ERROR" : "WARNING";
            // a client of another branch is named only to those who can see that branch
            final boolean visible = userHierarchy == null
                    || candidate.officeHierarchy() != null && candidate.officeHierarchy().startsWith(userHierarchy);
            matches.add(new Match(id, visible ? candidate.displayName() : null, visible ? candidate.accountNo() : null,
                    candidate.officeName(), fields, outcome));
        });
        return matches;
    }

    /** The duplicate check a console makes before it creates or changes a client. */
    public Map<String, Object> check(final String json, final String userHierarchy) {
        final JsonElement element = CreditJson.parse(this.fromJsonHelper, json, CHECK);
        final List<String> documents = new ArrayList<>();
        if (has(element, "documentKeys") && element.getAsJsonObject().get("documentKeys").isJsonArray()) {
            element.getAsJsonObject().get("documentKeys").getAsJsonArray().forEach(e -> {
                if (e.isJsonPrimitive()) {
                    final String key = BlacklistKeys.documentKey(e.getAsString());
                    if (key != null) {
                        documents.add(key);
                    }
                }
            });
        }
        final Long clientId = CreditJson.whole(element, "clientId");
        final LocalDate dateOfBirth = CreditJson.date(element, "dateOfBirth");
        if (has(element, "dateOfBirth") && dateOfBirth == null) {
            throwIf(List.of(fail(RESOURCE, "dateOfBirth", "invalid", "dateOfBirth is yyyy-MM-dd, or in the body's dateFormat.", null)));
        }
        final ClientIdentityStore.Facts facts = new ClientIdentityStore.Facts(clientId, text(element, "emailAddress"),
                text(element, "mobileNo"), text(element, "firstname"), text(element, "lastname"), dateOfBirth, documents);
        final List<Match> matches = matches(facts, clientId, userHierarchy);
        final Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("outcome",
                matches.stream().anyMatch(m -> "ERROR".equals(m.outcome())) ? "ERROR" : matches.isEmpty() ? "NONE" : "WARNING");
        answer.put("matches", matches);
        return answer;
    }

    /** Refuses a client that is a duplicate under a rule whose outcome is ERROR. */
    public void requireNotDuplicate(final Long clientId) {
        this.store.facts(clientId).ifPresent(facts -> {
            final List<Match> errors = matches(facts, clientId, null).stream().filter(m -> "ERROR".equals(m.outcome())).toList();
            if (!errors.isEmpty()) {
                final Match first = errors.get(0);
                throw new GeneralPlatformDomainRuleException("error.msg.client.duplicate",
                        "This client matches client " + first.clientId() + " (same "
                                + String.join(", ", first.matchedOn()).toLowerCase(Locale.ROOT).replace("name_dob",
                                        "name and date of birth")
                                + ")" + (errors.size() > 1 ? " and " + (errors.size() - 1) + " more" : "") + ".",
                        clientId, errors.stream().map(Match::clientId).toList(), first.matchedOn());
            }
        });
    }

    public List<ClientIdentityStore.Rule> rules() {
        return this.store.rules();
    }

    public CommandProcessingResult setRules(final JsonCommand command) {
        final JsonElement element = CreditJson.parse(this.fromJsonHelper, command.json(), Set.copyOf(FIELDS));
        final List<ApiParameterError> errors = new ArrayList<>();
        final Map<String, Object> changes = new LinkedHashMap<>();
        for (final String field : FIELDS) {
            if (!has(element, field)) {
                continue;
            }
            final String outcome = CreditJson.upper(element, field);
            if (outcome == null || !OUTCOMES.contains(outcome)) {
                errors.add(fail(RESOURCE, field, "invalid", field + " must be NONE, WARNING or ERROR.", outcome));
            } else {
                changes.put(field, outcome);
            }
        }
        if (changes.isEmpty() && errors.isEmpty()) {
            errors.add(fail(RESOURCE, "rules", "required", "Name at least one of EMAIL, MOBILE, NAME_DOB, DOCUMENT.", null));
        }
        throwIf(errors);
        final Long by = this.context.authenticatedUser().getId();
        changes.forEach((field, outcome) -> this.store.setRule(field, (String) outcome, by));
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).with(changes).build();
    }

    // ---- document formats
    // --------------------------------------------------------------------------------------------

    public List<ClientIdentityStore.Format> formats() {
        return this.store.formats();
    }

    public CommandProcessingResult setFormat(final JsonCommand command) {
        final Integer documentTypeId = command.entityId().intValue();
        final ClientIdentityStore.Format type = this.store.format(documentTypeId)
                .orElseThrow(() -> new GeneralPlatformDomainRuleException("error.msg.identifier.format.not.a.document.type",
                        "Code value " + documentTypeId + " is not a Customer Identifier document type.", documentTypeId));
        final JsonElement element = CreditJson.parse(this.fromJsonHelper, command.json(), FORMAT);
        final String pattern = text(element, "pattern");
        final String example = text(element, "example");
        final String description = text(element, "description");
        final List<ApiParameterError> errors = new ArrayList<>();
        Pattern compiledPattern = null;
        if (pattern == null) {
            errors.add(
                    fail(RESOURCE, "pattern", "required", "pattern is required: a regular expression a number must match in full.", null));
        } else if (pattern.length() > MAX_PATTERN) {
            errors.add(fail(RESOURCE, "pattern", "too.long", "pattern is at most " + MAX_PATTERN + " characters.", pattern.length()));
        } else {
            try {
                compiledPattern = Pattern.compile(pattern);
            } catch (PatternSyntaxException e) {
                errors.add(fail(RESOURCE, "pattern", "invalid", "pattern is not a valid regular expression: " + e.getDescription() + ".",
                        pattern));
            }
        }
        if (example != null && (example.length() > 100 || (compiledPattern != null && !compiledPattern.matcher(example).matches()))) {
            errors.add(fail(RESOURCE, "example", "does.not.match", "The example must match the pattern (and be at most 100 characters).",
                    example));
        }
        if (description != null && description.length() > 200) {
            errors.add(fail(RESOURCE, "description", "too.long", "description is at most 200 characters.", description.length()));
        }
        throwIf(errors);
        this.store.setFormat(documentTypeId, pattern, example, description, this.context.authenticatedUser().getId());
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("documentType", type.documentType());
        changes.put("pattern", pattern);
        changes.put("example", example);
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(command.entityId()).with(changes)
                .build();
    }

    public CommandProcessingResult deleteFormat(final JsonCommand command) {
        final Integer documentTypeId = command.entityId().intValue();
        if (this.store.deleteFormat(documentTypeId) == 0) {
            throw new GeneralPlatformDomainRuleException("error.msg.identifier.format.not.set",
                    "Document type " + documentTypeId + " has no format.", documentTypeId);
        }
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(command.entityId()).build();
    }

    /** Refuses an identity document whose number does not match its type's format. */
    public void requireFormat(final Long identifierId) {
        this.store.identifier(identifierId).ifPresent(identifier -> this.store.format(identifier.documentTypeId()).ifPresent(format -> {
            if (format.pattern() == null || identifier.documentKey() == null) {
                return;
            }
            final Pattern pattern = this.compiled.computeIfAbsent(format.pattern(), Pattern::compile);
            if (!pattern.matcher(identifier.documentKey().trim()).matches()) {
                throwIf(List.of(fail("clientIdentifier", "documentKey", "format",
                        "This is not a valid " + format.documentType() + " number"
                                + (format.description() != null ? ": " + format.description() : "")
                                + (format.example() != null ? " (for example " + format.example() + ")" : "") + ".",
                        null)));
            }
        }));
    }
}
