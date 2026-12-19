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
package org.apache.fineract.infrastructure.security.seal;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResultBuilder;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.infrastructure.security.seal.AuditSealStore.Acknowledgement;
import org.apache.fineract.infrastructure.security.seal.AuditSealStore.Seal;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.useradministration.domain.AppUser;
import org.springframework.stereotype.Service;

/**
 * Records that a seal finding was investigated and explained. The acknowledgement covers one seal, one kind of finding
 * and the record exactly as it is now (its fingerprint): if the record changes again, the finding is back. It is sealed
 * with the audit key, so a database writer without the key cannot add one to hide a change.
 */
@Service
@RequiredArgsConstructor
public class AuditSealAcknowledgementService {

    static final int REASON_MIN = 10;
    static final int REASON_MAX = 1000;
    private static final Set<String> PARAMETERS = Set.of("kind", "reason");

    private final AuditSealStore store;
    private final AuditSealKey key;
    private final PlatformSecurityContext context;

    public record AcknowledgementData(Long id, long sealId, String kind, String source, long sourceId, String reason, String acknowledgedBy,
            LocalDateTime acknowledgedAt, boolean valid) {
    }

    public CommandProcessingResult acknowledge(final JsonCommand command) {
        if (!this.key.configured()) {
            throw new GeneralPlatformDomainRuleException("error.msg.audit.seal.not.configured",
                    "Audit sealing is not configured on this cell, so there is nothing to acknowledge.");
        }
        final JsonObject body = command.parsedJson() != null && command.parsedJson().isJsonObject() ? command.parsedJson().getAsJsonObject()
                : new JsonObject();
        final List<ApiParameterError> errors = new ArrayList<>();
        for (final String name : body.keySet()) {
            if (!PARAMETERS.contains(name)) {
                errors.add(error(name, "not.supported", "The parameter " + name + " is not supported.", null));
            }
        }
        final String kind = text(body, "kind") == null ? null : text(body, "kind").toUpperCase(Locale.ROOT);
        if (kind == null || !AuditSealRules.ACKNOWLEDGEABLE.contains(kind)) {
            errors.add(error("kind", "invalid", "kind: CHANGED or DELETED, the finding being acknowledged.", kind));
        }
        final String reason = text(body, "reason");
        if (reason == null || reason.length() < REASON_MIN || reason.length() > REASON_MAX) {
            errors.add(error("reason", "invalid",
                    "reason: what was found when this was investigated, " + REASON_MIN + " to " + REASON_MAX + " characters.", null));
        }
        if (!errors.isEmpty()) {
            throw new PlatformApiDataValidationException(errors);
        }

        final long sealId = command.entityId();
        final Seal seal = this.store.seal(sealId).orElseThrow(() -> new AuditSealNotFoundException(sealId));
        if (!this.key.knows(seal.keyId())) {
            throw new GeneralPlatformDomainRuleException("error.msg.audit.seal.unknown.key",
                    "Seal " + sealId + " names a key this cell does not hold; that is not a finding that can be acknowledged.", sealId);
        }
        // the finding as it is now, worked out here, never taken from the request
        final AuditSource source = AuditSource.named(seal.source());
        final List<String> values = this.store.current(source, List.of(seal.sourceId())).get(seal.sourceId());
        final String actual;
        final String fingerprint;
        if (values == null) {
            final Optional<Integer> purgeDays = this.store.purgeDays();
            final boolean purged = !AuditSealRules.ACCESS.equals(seal.source()) && purgeDays.isPresent() && seal.madeAt() != null
                    && seal.madeAt().isBefore(AuditSealService.now().minusDays(purgeDays.get()));
            if (purged) {
                throw nothingToAcknowledge(sealId, "its record was removed by the purge of processed commands");
            }
            actual = "DELETED";
            fingerprint = AuditSealRules.DELETED_FINGERPRINT;
        } else {
            fingerprint = this.key.hmac(seal.keyId(), AuditSealRules.canonical(seal.source(), values));
            if (fingerprint.equals(seal.rowHmac())) {
                throw nothingToAcknowledge(sealId, "its record verifies");
            }
            actual = "CHANGED";
        }
        if (!actual.equals(kind)) {
            throw new GeneralPlatformDomainRuleException("error.msg.audit.seal.finding.mismatch",
                    "Seal " + sealId + " finds its record " + actual + ", not " + kind + ".", sealId, actual);
        }

        final Map<String, Object> changes = new LinkedHashMap<>();
        final Optional<Acknowledgement> existing = this.store.acknowledgements().stream()
                .filter(a -> a.sealId() == sealId && kind.equals(a.kind()) && fingerprint.equals(a.fingerprint()) && valid(a)).findFirst();
        if (existing.isPresent()) {
            // this finding, in this state, is already acknowledged: nothing changes
            return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(existing.get().id()).build();
        }
        final AppUser by = this.context.authenticatedUser();
        // whole seconds: the sealed time must read back exactly as written, on every database
        final LocalDateTime at = AuditSealService.now().truncatedTo(ChronoUnit.SECONDS);
        final String keyId = this.key.keyId();
        final String hmac = this.key.hmac(AuditSealRules.acknowledgementInput(sealId, kind, seal.source(), seal.sourceId(), fingerprint,
                reason, by.getId(), by.getUsername(), at, keyId));
        final long id = this.store.insertAcknowledgement(new Acknowledgement(null, sealId, kind, seal.source(), seal.sourceId(),
                fingerprint, reason, by.getId(), by.getUsername(), at, keyId, hmac));
        changes.put("sealId", sealId);
        changes.put("kind", kind);
        changes.put("source", seal.source());
        changes.put("sourceId", seal.sourceId());
        changes.put("reason", reason);
        changes.put("acknowledgedBy", by.getUsername());
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(id).with(changes).build();
    }

    /** Every acknowledgement, with whether its own seal verifies. Needs READ_AUDITSEAL. */
    public List<AcknowledgementData> list() {
        this.context.authenticatedUser().validateHasReadPermission("AUDITSEAL");
        return this.store.acknowledgements().stream().map(
                a -> new AcknowledgementData(a.id(), a.sealId(), a.kind(), a.source(), a.sourceId(), a.reason(), a.by(), a.at(), valid(a)))
                .toList();
    }

    boolean valid(final Acknowledgement a) {
        return verifies(this.key, a);
    }

    /** Whether an acknowledgement's own seal verifies under a key this cell knows. The check uses this too. */
    static boolean verifies(final AuditSealKey key, final Acknowledgement a) {
        return a.keyId() != null && key.knows(a.keyId()) && a.ackHmac() != null
                && key.hmac(a.keyId(), AuditSealRules.acknowledgementInput(a.sealId(), a.kind(), a.source(), a.sourceId(), a.fingerprint(),
                        a.reason(), a.byId(), a.by(), a.at(), a.keyId())).equals(a.ackHmac());
    }

    private static GeneralPlatformDomainRuleException nothingToAcknowledge(final long sealId, final String why) {
        return new GeneralPlatformDomainRuleException("error.msg.audit.seal.nothing.to.acknowledge",
                "Seal " + sealId + " has no finding to acknowledge: " + why + ".", sealId);
    }

    private static String text(final JsonObject body, final String name) {
        final JsonElement e = body.get(name);
        if (e == null || e.isJsonNull() || !e.isJsonPrimitive()) {
            return null;
        }
        final String v = e.getAsString().trim();
        return v.isEmpty() ? null : v;
    }

    private static ApiParameterError error(final String parameter, final String code, final String message, final String value) {
        return ApiParameterError.parameterErrorWithValue("validation.msg.auditseal." + parameter + "." + code, message, parameter, value);
    }
}
