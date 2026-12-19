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

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.fineract.infrastructure.security.seal.AuditSealStore.Acknowledgement;
import org.apache.fineract.infrastructure.security.seal.AuditSealStore.Check;
import org.apache.fineract.infrastructure.security.seal.AuditSealStore.Head;
import org.apache.fineract.infrastructure.security.seal.AuditSealStore.Record;
import org.apache.fineract.infrastructure.security.seal.AuditSealStore.Seal;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Seals final audit records in one chain and checks the chain. A record's seal is an HMAC over its values; the chain
 * binds each seal to the one before. Changing a sealed record, deleting one or reordering seals shows up at the next
 * check; forging a seal needs the key, which the database does not hold.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AuditSealService {

    static final int BATCH = 500;
    static final Duration RUN_BUDGET = Duration.ofSeconds(50);
    static final int PAGE = 2000;

    private final AuditSealStore store;
    private final AuditSealKey key;
    private final PlatformTransactionManager transactionManager;
    private final PlatformSecurityContext context;

    public static LocalDateTime now() {
        return LocalDateTime.now(ZoneOffset.UTC);
    }

    // ----- sealing

    /**
     * Seal every final record not sealed yet, a batch per transaction, for at most the run budget. Returns how many.
     */
    public int sealPending(final LocalDateTime start) {
        if (!this.key.configured()) {
            return 0;
        }
        final TransactionTemplate tx = new TransactionTemplate(this.transactionManager);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        int sealed = 0;
        for (final AuditSource source : AuditSource.ALL) {
            while (true) {
                final Integer n = tx.execute(status -> sealBatch(source, now()));
                sealed += n == null ? 0 : n;
                if (n == null || n < BATCH || Duration.between(start, now()).compareTo(RUN_BUDGET) > 0) {
                    break;
                }
            }
        }
        return sealed;
    }

    /** One batch of one source, inside a transaction holding the chain's head. */
    int sealBatch(final AuditSource source, final LocalDateTime now) {
        final Head head = this.store.lockHead();
        final long from = this.store.watermark(source);
        final List<Record> records = this.store.unsealedFinal(source, from, now, BATCH);
        String chain = head.chain();
        long lastSealId = head.lastSealId();
        for (final Record r : records) {
            final String rowHmac = this.key.hmac(AuditSealRules.canonical(source.name(), r.values()));
            chain = this.key.hmac(AuditSealRules.chainInput(chain, rowHmac));
            lastSealId = this.store.insertSeal(source.name(), r.id(), r.madeAt(), this.key.keyId(), rowHmac, chain, now);
        }
        if (!records.isEmpty()) {
            this.store.updateHead(lastSealId, chain, head.sealedCount() + records.size(), now);
        }
        // the watermark moves past what was sealed, never past a record that is not final yet, never past one made in
        // the
        // last two minutes (a lower id may still be committing), and never to the table's newest id: a command that
        // became
        // final between the two reads would be skipped for good. Records above it are read again; sealed ones are
        // skipped.
        long next = records.isEmpty() ? from : records.get(records.size() - 1).id() + 1;
        for (final Optional<Long> cap : List.of(this.store.lowestPending(source, from, now), this.store.lowestRecent(source, from, now))) {
            if (cap.isPresent() && cap.get() < next) {
                next = cap.get();
            }
        }
        if (next != from) {
            this.store.setWatermark(source, next);
        }
        return records.size();
    }

    // ----- checking

    public record Problem(String kind, String source, Long sourceId, Long sealId) {
    }

    /** A finding a person investigated and explained, with who, when and why. */
    public record Finding(String kind, String source, Long sourceId, Long sealId, Long acknowledgementId, String reason,
            String acknowledgedBy, LocalDateTime acknowledgedAt) {
    }

    /**
     * tampered and deleted count only the findings nobody has acknowledged; acknowledged counts the others, which are
     * listed in acknowledgedFindings and do not fail the check. An acknowledgement whose own seal does not verify is an
     * ACK_INVALID problem and fails it.
     */
    public record Verification(LocalDateTime checkedAt, boolean configured, long sealsChecked, long chainBreaks, long tampered,
            long deleted, long purged, long previousKey, long unknownKey, long unsealed, boolean headOk, boolean ok, List<Problem> problems,
            long acknowledged, long invalidAcknowledgements, List<Finding> acknowledgedFindings) {
    }

    /**
     * Walk every seal from the first: recompute the chain, and each record's seal from its current row. A missing
     * COMMAND or FIELDCHANGE row older than the purge age (when Fineract's purge is on) counts as purged, not deleted.
     * Records the result. Never throws on a finding.
     */
    public Verification verify() {
        final LocalDateTime now = now();
        if (!this.key.configured()) {
            return new Verification(now, false, 0, 0, 0, 0, 0, 0, 0, 0, true, false, List.of(), 0, 0, List.of());
        }
        final Optional<Integer> purgeDays = this.store.purgeDays();
        final List<Problem> problems = new ArrayList<>();
        final List<Finding> findings = new ArrayList<>();
        long invalidAcks = 0;
        long acknowledged = 0;
        // only acknowledgements whose own seal verifies count; a forged or edited one is itself a finding
        final Map<Long, List<Acknowledgement>> acks = new HashMap<>();
        for (final Acknowledgement a : this.store.acknowledgements()) {
            if (AuditSealAcknowledgementService.verifies(this.key, a)) {
                acks.computeIfAbsent(a.sealId(), k -> new ArrayList<>()).add(a);
            } else {
                invalidAcks++;
                add(problems, new Problem("ACK_INVALID", "ACK", a.id(), a.sealId()));
            }
        }
        long checked = 0;
        long chainBreaks = 0;
        long tampered = 0;
        long deleted = 0;
        long purged = 0;
        long previousKey = 0;
        long unknownKey = 0;
        String previous = "";
        long afterId = 0;
        Seal last = null;
        while (true) {
            final List<Seal> page = this.store.seals(afterId, PAGE);
            if (page.isEmpty()) {
                break;
            }
            final Map<String, List<Long>> ids = new LinkedHashMap<>();
            for (final Seal s : page) {
                ids.computeIfAbsent(s.source(), k -> new ArrayList<>()).add(s.sourceId());
            }
            final Map<String, Map<Long, List<String>>> rows = new HashMap<>();
            for (final Map.Entry<String, List<Long>> e : ids.entrySet()) {
                rows.put(e.getKey(), this.store.current(AuditSource.named(e.getKey()), e.getValue()));
            }
            for (final Seal s : page) {
                checked++;
                last = s;
                if (!this.key.knows(s.keyId())) {
                    // never skipped: the key id is a column like any other, so an unknown one is either a missing
                    // FINERACT_AUDIT_SEAL_PREVIOUS_SECRETS entry or a relabelled seal hiding a change
                    unknownKey++;
                    add(problems, new Problem("UNKNOWN_KEY", s.source(), s.sourceId(), s.id()));
                    previous = s.chain();
                    continue;
                }
                if (!this.key.keyId().equals(s.keyId())) {
                    previousKey++;
                }
                if (!this.key.hmac(s.keyId(), AuditSealRules.chainInput(previous, s.rowHmac())).equals(s.chain())) {
                    chainBreaks++;
                    add(problems, new Problem("CHAIN_BROKEN", s.source(), s.sourceId(), s.id()));
                }
                previous = s.chain();
                final List<String> values = rows.getOrDefault(s.source(), Map.of()).get(s.sourceId());
                if (values == null) {
                    final boolean purgeable = !AuditSealRules.ACCESS.equals(s.source()) && purgeDays.isPresent() && s.madeAt() != null
                            && s.madeAt().isBefore(now.minusDays(purgeDays.get()));
                    if (purgeable) {
                        purged++;
                    } else {
                        final Optional<Acknowledgement> ack = matching(acks, s, "DELETED", AuditSealRules.DELETED_FINGERPRINT);
                        if (ack.isPresent()) {
                            acknowledged++;
                            addFinding(findings, "DELETED", s, ack.get());
                        } else {
                            deleted++;
                            add(problems, new Problem("DELETED", s.source(), s.sourceId(), s.id()));
                        }
                    }
                } else {
                    final String current = this.key.hmac(s.keyId(), AuditSealRules.canonical(s.source(), values));
                    if (!current.equals(s.rowHmac())) {
                        // acknowledged only in the state that was acknowledged: any further change is a new finding
                        final Optional<Acknowledgement> ack = matching(acks, s, "CHANGED", current);
                        if (ack.isPresent()) {
                            acknowledged++;
                            addFinding(findings, "CHANGED", s, ack.get());
                        } else {
                            tampered++;
                            add(problems, new Problem("CHANGED", s.source(), s.sourceId(), s.id()));
                        }
                    }
                }
            }
            afterId = page.get(page.size() - 1).id();
        }
        final Head head = this.store.head();
        final boolean headOk = last == null ? head.lastSealId() == 0 : head.lastSealId() == last.id() && last.chain().equals(head.chain());
        if (!headOk) {
            add(problems, new Problem("HEAD_MISMATCH", null, null, head.lastSealId()));
        }
        long unsealed = 0;
        for (final AuditSource source : AuditSource.ALL) {
            final long n = this.store.unsealedBelowWatermark(source, now);
            unsealed += n;
            if (n > 0) {
                add(problems, new Problem("UNSEALED", source.name(), n, null));
            }
        }
        final boolean ok = chainBreaks == 0 && tampered == 0 && deleted == 0 && unknownKey == 0 && headOk && unsealed == 0
                && invalidAcks == 0;
        final Verification result = new Verification(now, true, checked, chainBreaks, tampered, deleted, purged, previousKey, unknownKey,
                unsealed, headOk, ok, problems, acknowledged, invalidAcks, findings);
        this.store.insertCheck(new Check(null, now, checked, chainBreaks, tampered, deleted, purged, unknownKey, unsealed, headOk, ok,
                describe(problems), acknowledged));
        if (ok) {
            // the head is logged so a log kept off this box can show the tail was cut later
            log.info(
                    "Audit seals verified: {} seal(s), {} purged, {} under a previous key, {} acknowledged finding(s); head seal {} chain {}",
                    checked, purged, previousKey, acknowledged, head.lastSealId(),
                    head.chain() == null || head.chain().length() < 16 ? head.chain() : head.chain().substring(0, 16));
        } else {
            log.error(
                    "Audit seals FAILED verification: {} chain break(s), {} changed, {} deleted, {} under an unknown key, {} unsealed, {} invalid "
                            + "acknowledgement(s), head {}; first: {}",
                    chainBreaks, tampered, deleted, unknownKey, unsealed, invalidAcks, headOk ? "ok" : "MISMATCH", describe(problems));
        }
        return result;
    }

    /** Run a verification on request. Needs READ_AUDITSEAL. */
    public Verification verifyNow() {
        this.context.authenticatedUser().validateHasReadPermission("AUDITSEAL");
        return verify();
    }

    public record SourceStatus(String source, long sealed, long watermark) {
    }

    public record Status(boolean configured, String keyId, long sealedCount, long lastSealId, LocalDateTime lastSealedAt,
            List<SourceStatus> sources, Check lastCheck) {
    }

    public Status status() {
        this.context.authenticatedUser().validateHasReadPermission("AUDITSEAL");
        final Head head = this.store.head();
        final List<SourceStatus> sources = new ArrayList<>();
        for (final AuditSource source : AuditSource.ALL) {
            sources.add(new SourceStatus(source.name(), this.store.countSeals(source.name()), this.store.watermark(source)));
        }
        return new Status(this.key.configured(), this.key.keyId(), head.sealedCount(), head.lastSealId(), head.updatedAt(), sources,
                this.store.lastCheck().orElse(null));
    }

    private static Optional<Acknowledgement> matching(final Map<Long, List<Acknowledgement>> acks, final Seal s, final String kind,
            final String fingerprint) {
        return acks.getOrDefault(s.id(), List.of()).stream().filter(a -> kind.equals(a.kind()) && fingerprint.equals(a.fingerprint())
                && s.source().equals(a.source()) && s.sourceId() == a.sourceId()).reduce((first, second) -> second);
    }

    private static void addFinding(final List<Finding> findings, final String kind, final Seal s, final Acknowledgement a) {
        if (findings.size() < 50) {
            findings.add(new Finding(kind, s.source(), s.sourceId(), s.id(), a.id(), a.reason(), a.by(), a.at()));
        }
    }

    private static void add(final List<Problem> problems, final Problem problem) {
        if (problems.size() < 50) {
            problems.add(problem);
        }
    }

    static String describe(final List<Problem> problems) {
        if (problems.isEmpty()) {
            return null;
        }
        final Problem p = problems.get(0);
        final String text = switch (p.kind()) {
            case "UNSEALED" -> p.sourceId() + " final " + p.source() + " record(s) below the watermark have no seal";
            case "HEAD_MISMATCH" -> "the chain's head does not match its last seal";
            default ->
                p.source() + " " + p.sourceId() + " " + p.kind().toLowerCase(Locale.ROOT).replace('_', ' ') + " (seal " + p.sealId() + ")";
        };
        return text.length() > 500 ? text.substring(0, 500) : text;
    }
}
