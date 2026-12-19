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

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.apache.fineract.infrastructure.security.seal.AuditSealStore.Head;
import org.apache.fineract.infrastructure.security.seal.AuditSealStore.Record;
import org.apache.fineract.infrastructure.security.seal.AuditSealStore.Seal;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;

class AuditSealServiceTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 11, 10, 0);

    private final AuditSealStore store = mock(AuditSealStore.class);
    private final AuditSealKey key = new AuditSealKey("s".repeat(48));
    private AuditSealService service;

    /** What the store would hold after sealing: the seals, and the records as they are now. */
    private final List<Seal> seals = new ArrayList<>();
    private final Map<Long, List<String>> commands = new HashMap<>();

    @BeforeEach
    void setUp() {
        this.service = new AuditSealService(this.store, this.key, mock(PlatformTransactionManager.class),
                mock(PlatformSecurityContext.class));
        when(this.store.purgeDays()).thenReturn(Optional.empty());
        when(this.store.seals(anyLong(), anyInt())).thenAnswer(inv -> {
            final long after = inv.getArgument(0);
            return this.seals.stream().filter(s -> s.id() > after).toList();
        });
        when(this.store.current(eq(AuditSource.COMMAND), any())).thenAnswer(inv -> {
            final Map<Long, List<String>> out = new HashMap<>();
            for (final Long id : inv.<java.util.Collection<Long>>getArgument(1)) {
                if (this.commands.containsKey(id)) {
                    out.put(id, this.commands.get(id));
                }
            }
            return out;
        });
        when(this.store.current(eq(AuditSource.ACCESS), any())).thenReturn(Map.of());
        when(this.store.current(eq(AuditSource.FIELDCHANGE), any())).thenReturn(Map.of());
    }

    /** Seal three commands the way sealBatch does and keep what it wrote, so verify can walk it. */
    private void sealThree() {
        when(this.store.lockHead()).thenReturn(new Head(0, "", 0, null));
        when(this.store.watermark(AuditSource.COMMAND)).thenReturn(0L);
        final List<Record> records = List.of(new Record(10, List.of("10", "CREATE", "CLIENT"), NOW.minusDays(3)),
                new Record(11, List.of("11", "DEPOSIT", "SAVINGSACCOUNT"), NOW.minusDays(2)),
                new Record(12, List.of("12", "DISBURSE", "LOAN"), NOW.minusDays(1)));
        records.forEach(r -> this.commands.put(r.id(), r.values()));
        when(this.store.unsealedFinal(eq(AuditSource.COMMAND), eq(0L), any(), anyInt())).thenReturn(records);
        when(this.store.lowestPending(eq(AuditSource.COMMAND), anyLong(), any())).thenReturn(Optional.empty());
        final long[] next = { 100 };
        when(this.store.insertSeal(any(), anyLong(), any(), any(), any(), any(), any())).thenAnswer(inv -> {
            final long id = next[0]++;
            this.seals.add(new Seal(id, inv.getArgument(0), inv.getArgument(1), inv.getArgument(2), inv.getArgument(3), inv.getArgument(4),
                    inv.getArgument(5)));
            return id;
        });

        assertThat(this.service.sealBatch(AuditSource.COMMAND, NOW)).isEqualTo(3);
        final Seal last = this.seals.get(2);
        verify(this.store).updateHead(102, last.chain(), 3, NOW);
        verify(this.store).setWatermark(AuditSource.COMMAND, 13);
        when(this.store.head()).thenReturn(new Head(102, last.chain(), 3, NOW));
    }

    @Test
    void untouchedRecordsVerifyClean() {
        sealThree();
        final AuditSealService.Verification v = this.service.verify();
        assertThat(v.ok()).isTrue();
        assertThat(v.sealsChecked()).isEqualTo(3);
        assertThat(v.problems()).isEmpty();
    }

    @Test
    void aChangedRecordIsCaught() {
        sealThree();
        this.commands.put(11L, List.of("11", "DEPOSIT", "LOAN"));
        final AuditSealService.Verification v = this.service.verify();
        assertThat(v.ok()).isFalse();
        assertThat(v.tampered()).isEqualTo(1);
        assertThat(v.problems()).containsExactly(new AuditSealService.Problem("CHANGED", "COMMAND", 11L, 101L));
        assertThat(v.chainBreaks()).isZero();
    }

    @Test
    void aDeletedRecordIsCaughtUnlessThePurgeTookIt() {
        sealThree();
        this.commands.remove(10L);
        assertThat(this.service.verify().deleted()).isEqualTo(1);
        when(this.store.purgeDays()).thenReturn(Optional.of(2));
        final AuditSealService.Verification v = this.service.verify();
        assertThat(v.deleted()).isZero();
        assertThat(v.purged()).isEqualTo(1);
        assertThat(v.ok()).isTrue();
    }

    @Test
    void aDeletedSealBreaksTheChainAtTheNextOne() {
        sealThree();
        this.seals.remove(1);
        final AuditSealService.Verification v = this.service.verify();
        assertThat(v.chainBreaks()).isEqualTo(1);
        assertThat(v.problems()).containsExactly(new AuditSealService.Problem("CHAIN_BROKEN", "COMMAND", 12L, 102L));
    }

    @Test
    void aSealRewrittenWithoutTheKeyIsCaught() {
        sealThree();
        final Seal s = this.seals.get(1);
        this.commands.put(11L, List.of("11", "WITHDRAW", "SAVINGSACCOUNT"));
        this.seals.set(1, new Seal(s.id(), s.source(), s.sourceId(), s.madeAt(), s.keyId(),
                AuditSealKey.sha256("forged".getBytes(java.nio.charset.StandardCharsets.UTF_8)), s.chain()));
        final AuditSealService.Verification v = this.service.verify();
        assertThat(v.ok()).isFalse();
        assertThat(v.tampered() + v.chainBreaks()).isGreaterThanOrEqualTo(2);
    }

    @Test
    void aSealRelabelledToAnUnknownKeyIsReportedNeverSkipped() {
        sealThree();
        final Seal s = this.seals.get(1);
        this.commands.put(11L, List.of("11", "WITHDRAW", "SAVINGSACCOUNT"));
        this.seals.set(1, new Seal(s.id(), s.source(), s.sourceId(), s.madeAt(), "deadbeef", s.rowHmac(), s.chain()));
        final AuditSealService.Verification v = this.service.verify();
        assertThat(v.ok()).isFalse();
        assertThat(v.unknownKey()).isEqualTo(1);
        assertThat(v.problems()).containsExactly(new AuditSealService.Problem("UNKNOWN_KEY", "COMMAND", 11L, 101L));
    }

    @Test
    void sealsUnderAPreviousKeyAreCheckedInFullOnceThatKeyIsListed() {
        sealThree();
        final AuditSealKey rotated = new AuditSealKey("t".repeat(48), "s".repeat(48));
        final AuditSealService after = new AuditSealService(this.store, rotated, mock(PlatformTransactionManager.class),
                mock(PlatformSecurityContext.class));
        final AuditSealService.Verification clean = after.verify();
        assertThat(clean.ok()).isTrue();
        assertThat(clean.previousKey()).isEqualTo(3);

        this.commands.put(12L, List.of("12", "DISBURSE", "SAVINGSACCOUNT"));
        final AuditSealService.Verification changed = after.verify();
        assertThat(changed.tampered()).isEqualTo(1);
        assertThat(changed.ok()).isFalse();

        final AuditSealService forgotten = new AuditSealService(this.store, new AuditSealKey("t".repeat(48)),
                mock(PlatformTransactionManager.class), mock(PlatformSecurityContext.class));
        final AuditSealService.Verification unlisted = forgotten.verify();
        assertThat(unlisted.unknownKey()).isEqualTo(3);
        assertThat(unlisted.ok()).isFalse();
    }

    @Test
    void cuttingTheLastSealOffShowsAtTheHead() {
        sealThree();
        this.seals.remove(2);
        final AuditSealService.Verification v = this.service.verify();
        assertThat(v.headOk()).isFalse();
        assertThat(v.ok()).isFalse();
    }

    @Test
    void aFinalRecordLeftUnsealedIsReported() {
        sealThree();
        when(this.store.unsealedBelowWatermark(AuditSource.ACCESS, NOW)).thenReturn(0L);
        when(this.store.unsealedBelowWatermark(eq(AuditSource.FIELDCHANGE), any())).thenReturn(2L);
        final AuditSealService.Verification v = this.service.verify();
        assertThat(v.unsealed()).isEqualTo(2);
        assertThat(v.ok()).isFalse();
    }

    @Test
    void theWatermarkNeverPassesARecordThatIsNotFinal() {
        when(this.store.lockHead()).thenReturn(new Head(0, "", 0, null));
        when(this.store.watermark(AuditSource.COMMAND)).thenReturn(5L);
        when(this.store.unsealedFinal(eq(AuditSource.COMMAND), eq(5L), any(), anyInt()))
                .thenReturn(List.of(new Record(9, List.of("9"), NOW), new Record(20, List.of("20"), NOW)));
        when(this.store.insertSeal(any(), anyLong(), any(), any(), any(), any(), any())).thenReturn(1L, 2L);
        when(this.store.lowestPending(AuditSource.COMMAND, 5L, NOW)).thenReturn(Optional.of(7L));

        this.service.sealBatch(AuditSource.COMMAND, NOW);

        verify(this.store).setWatermark(AuditSource.COMMAND, 7L);
    }

    @Test
    void theWatermarkNeverPassesARecordMadeInTheLastTwoMinutes() {
        when(this.store.lockHead()).thenReturn(new Head(0, "", 0, null));
        when(this.store.watermark(AuditSource.COMMAND)).thenReturn(5L);
        when(this.store.unsealedFinal(eq(AuditSource.COMMAND), eq(5L), any(), anyInt()))
                .thenReturn(List.of(new Record(9, List.of("9"), NOW), new Record(20, List.of("20"), NOW)));
        when(this.store.insertSeal(any(), anyLong(), any(), any(), any(), any(), any())).thenReturn(1L, 2L);
        when(this.store.lowestPending(AuditSource.COMMAND, 5L, NOW)).thenReturn(Optional.empty());
        when(this.store.lowestRecent(AuditSource.COMMAND, 5L, NOW)).thenReturn(Optional.of(12L));

        this.service.sealBatch(AuditSource.COMMAND, NOW);

        verify(this.store).setWatermark(AuditSource.COMMAND, 12L);
    }

    @Test
    void nothingToSealMovesNothing() {
        when(this.store.lockHead()).thenReturn(new Head(4, "abc", 4, null));
        when(this.store.watermark(AuditSource.ACCESS)).thenReturn(30L);
        when(this.store.unsealedFinal(eq(AuditSource.ACCESS), eq(30L), any(), anyInt())).thenReturn(List.of());
        when(this.store.lowestPending(eq(AuditSource.ACCESS), anyLong(), any())).thenReturn(Optional.empty());

        assertThat(this.service.sealBatch(AuditSource.ACCESS, NOW)).isZero();

        verify(this.store, never()).updateHead(anyLong(), any(), anyLong(), any());
        verify(this.store, never()).setWatermark(any(), anyLong());
    }

    @Test
    void withoutAKeyNothingIsSealedAndTheCheckSaysSo() {
        final AuditSealService off = new AuditSealService(this.store, new AuditSealKey(""), mock(PlatformTransactionManager.class),
                mock(PlatformSecurityContext.class));
        assertThat(off.sealPending(NOW)).isZero();
        assertThat(off.verify().configured()).isFalse();
        verify(this.store, never()).lockHead();
    }

    // ----- acknowledged findings

    /**
     * An acknowledgement of a seal's finding in the record's state now, sealed the way the acknowledging service does.
     */
    private AuditSealStore.Acknowledgement acknowledge(final Seal seal, final String kind, final String fingerprint, final String reason) {
        final LocalDateTime at = NOW.minusHours(1);
        final String hmac = this.key.hmac(AuditSealRules.acknowledgementInput(seal.id(), kind, seal.source(), seal.sourceId(), fingerprint,
                reason, 7L, "auditor", at, this.key.keyId()));
        return new AuditSealStore.Acknowledgement(1L, seal.id(), kind, seal.source(), seal.sourceId(), fingerprint, reason, 7L, "auditor",
                at, this.key.keyId(), hmac);
    }

    private String fingerprintNow(final long commandId) {
        return this.key.hmac(this.key.keyId(), AuditSealRules.canonical("COMMAND", this.commands.get(commandId)));
    }

    @Test
    void anAcknowledgedChangeIsListedButNoLongerFailsTheCheck() {
        sealThree();
        this.commands.put(11L, List.of("11", "DEPOSIT", "LOAN"));
        when(this.store.acknowledgements())
                .thenReturn(List.of(acknowledge(this.seals.get(1), "CHANGED", fingerprintNow(11L), "the response store, not a person")));
        final AuditSealService.Verification v = this.service.verify();
        assertThat(v.ok()).isTrue();
        assertThat(v.tampered()).isZero();
        assertThat(v.acknowledged()).isEqualTo(1);
        assertThat(v.problems()).isEmpty();
        assertThat(v.acknowledgedFindings()).hasSize(1);
        assertThat(v.acknowledgedFindings().get(0))
                .extracting(AuditSealService.Finding::kind, AuditSealService.Finding::sourceId, AuditSealService.Finding::sealId,
                        AuditSealService.Finding::reason, AuditSealService.Finding::acknowledgedBy)
                .containsExactly("CHANGED", 11L, 101L, "the response store, not a person", "auditor");
    }

    @Test
    void aRecordChangedAgainAfterItsAcknowledgementIsAFindingAgain() {
        sealThree();
        this.commands.put(11L, List.of("11", "DEPOSIT", "LOAN"));
        when(this.store.acknowledgements())
                .thenReturn(List.of(acknowledge(this.seals.get(1), "CHANGED", fingerprintNow(11L), "the response store, not a person")));
        this.commands.put(11L, List.of("11", "DEPOSIT", "SAVINGSACCOUNT-2"));
        final AuditSealService.Verification v = this.service.verify();
        assertThat(v.ok()).isFalse();
        assertThat(v.tampered()).isEqualTo(1);
        assertThat(v.acknowledged()).isZero();
        assertThat(v.problems()).containsExactly(new AuditSealService.Problem("CHANGED", "COMMAND", 11L, 101L));
    }

    @Test
    void anAcknowledgementForgedOrEditedWithoutTheKeyFailsTheCheckAndHidesNothing() {
        sealThree();
        this.commands.put(11L, List.of("11", "DEPOSIT", "LOAN"));
        final AuditSealStore.Acknowledgement real = acknowledge(this.seals.get(1), "CHANGED", fingerprintNow(11L), "explained");
        final AuditSealStore.Acknowledgement edited = new AuditSealStore.Acknowledgement(real.id(), real.sealId(), real.kind(),
                real.source(), real.sourceId(), real.fingerprint(), "explained, honestly", real.byId(), real.by(), real.at(), real.keyId(),
                real.ackHmac());
        when(this.store.acknowledgements()).thenReturn(List.of(edited));
        final AuditSealService.Verification v = this.service.verify();
        assertThat(v.ok()).isFalse();
        assertThat(v.invalidAcknowledgements()).isEqualTo(1);
        assertThat(v.tampered()).isEqualTo(1);
        assertThat(v.problems()).contains(new AuditSealService.Problem("ACK_INVALID", "ACK", 1L, 101L),
                new AuditSealService.Problem("CHANGED", "COMMAND", 11L, 101L));
    }

    @Test
    void anAcknowledgementCoversOnlyItsOwnSealAndKind() {
        sealThree();
        this.commands.put(11L, List.of("11", "DEPOSIT", "LOAN"));
        this.commands.remove(12L);
        // acknowledging seal 101's change says nothing about seal 102's deleted record
        when(this.store.acknowledgements())
                .thenReturn(List.of(acknowledge(this.seals.get(1), "CHANGED", fingerprintNow(11L), "the response store, not a person")));
        final AuditSealService.Verification v = this.service.verify();
        assertThat(v.ok()).isFalse();
        assertThat(v.deleted()).isEqualTo(1);
        assertThat(v.acknowledged()).isEqualTo(1);
    }

    @Test
    void anAcknowledgedDeletionIsListedButNoLongerFailsTheCheck() {
        sealThree();
        this.commands.remove(10L);
        when(this.store.acknowledgements()).thenReturn(List.of(
                acknowledge(this.seals.get(0), "DELETED", AuditSealRules.DELETED_FINGERPRINT, "removed by the data-protection request")));
        final AuditSealService.Verification v = this.service.verify();
        assertThat(v.ok()).isTrue();
        assertThat(v.deleted()).isZero();
        assertThat(v.acknowledged()).isEqualTo(1);
        verify(this.store).insertCheck(org.mockito.ArgumentMatchers.argThat(c -> c.ok() && c.acknowledged() == 1));
    }
}
