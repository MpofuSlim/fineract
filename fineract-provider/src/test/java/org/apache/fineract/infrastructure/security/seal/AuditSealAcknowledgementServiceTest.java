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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.google.gson.JsonParser;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.infrastructure.security.seal.AuditSealStore.Acknowledgement;
import org.apache.fineract.infrastructure.security.seal.AuditSealStore.Seal;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.useradministration.domain.AppUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class AuditSealAcknowledgementServiceTest {

    private static final String REASON = "Written by the response store after sealing; nobody changed it (staging, 2154).";

    private final AuditSealStore store = mock(AuditSealStore.class);
    private final AuditSealKey key = new AuditSealKey("s".repeat(48));
    private final PlatformSecurityContext context = mock(PlatformSecurityContext.class);
    private final List<Acknowledgement> stored = new ArrayList<>();
    private final Map<Long, List<String>> rows = new HashMap<>();
    private AuditSealAcknowledgementService service;
    private Seal seal;

    @BeforeEach
    void setUp() {
        this.service = new AuditSealAcknowledgementService(this.store, this.key, this.context);
        final AppUser auditor = mock(AppUser.class);
        when(auditor.getId()).thenReturn(7L);
        when(auditor.getUsername()).thenReturn("auditor");
        when(this.context.authenticatedUser()).thenReturn(auditor);
        final List<String> sealed = List.of("2154", "CREATE", "GLACCOUNT", "{\"commandId\":null,\"resourceId\":57}");
        this.seal = new Seal(2798, "COMMAND", 2154, LocalDateTime.now().minusDays(1), this.key.keyId(),
                this.key.hmac(AuditSealRules.canonical("COMMAND", sealed)), "chain");
        when(this.store.seal(2798)).thenReturn(Optional.of(this.seal));
        when(this.store.seal(9999)).thenReturn(Optional.empty());
        when(this.store.purgeDays()).thenReturn(Optional.empty());
        when(this.store.acknowledgements()).thenReturn(this.stored);
        when(this.store.current(eq(AuditSource.COMMAND), any())).thenAnswer(inv -> {
            final Map<Long, List<String>> out = new HashMap<>();
            if (this.rows.containsKey(2154L)) {
                out.put(2154L, this.rows.get(2154L));
            }
            return out;
        });
        when(this.store.insertAcknowledgement(any())).thenAnswer(inv -> {
            final Acknowledgement a = inv.getArgument(0);
            final long id = this.stored.size() + 1L;
            this.stored.add(new Acknowledgement(id, a.sealId(), a.kind(), a.source(), a.sourceId(), a.fingerprint(), a.reason(), a.byId(),
                    a.by(), a.at(), a.keyId(), a.ackHmac()));
            return id;
        });
        // the record as it is now: the filter's later write
        this.rows.put(2154L, List.of("2154", "CREATE", "GLACCOUNT", "{\"resourceId\":57}"));
    }

    private static JsonCommand body(final long sealId, final String json) {
        return new JsonCommand(sealId, JsonParser.parseString(json));
    }

    private CommandProcessingResult acknowledge(final String kind) {
        return this.service.acknowledge(body(2798, "{\"kind\":\"" + kind + "\",\"reason\":\"" + REASON + "\"}"));
    }

    @Test
    void aChangedRecordIsAcknowledgedInItsStateNowAndSealed() {
        final CommandProcessingResult result = acknowledge("changed");
        assertThat(result.getResourceId()).isEqualTo(1L);
        final Acknowledgement a = this.stored.get(0);
        assertThat(a)
                .extracting(Acknowledgement::sealId, Acknowledgement::kind, Acknowledgement::source, Acknowledgement::sourceId,
                        Acknowledgement::reason, Acknowledgement::by)
                .containsExactly(2798L, "CHANGED", "COMMAND", 2154L, REASON, "auditor");
        // the fingerprint is worked out here, from the record now, under the seal's key
        assertThat(a.fingerprint()).isEqualTo(this.key.hmac(this.seal.keyId(), AuditSealRules.canonical("COMMAND", this.rows.get(2154L))));
        assertThat(AuditSealAcknowledgementService.verifies(this.key, a)).isTrue();
        assertThat(a.at().getNano()).isZero();
        assertThat(result.getChanges()).containsEntry("kind", "CHANGED").containsEntry("acknowledgedBy", "auditor");
    }

    @Test
    void aSecondAcknowledgementOfTheSameStateChangesNothing() {
        acknowledge("CHANGED");
        final CommandProcessingResult again = acknowledge("CHANGED");
        assertThat(again.getResourceId()).isEqualTo(1L);
        assertThat(this.stored).hasSize(1);
    }

    @Test
    void aSealThatVerifiesHasNothingToAcknowledge() {
        this.rows.put(2154L, List.of("2154", "CREATE", "GLACCOUNT", "{\"commandId\":null,\"resourceId\":57}"));
        assertThatThrownBy(() -> acknowledge("CHANGED")).isInstanceOf(GeneralPlatformDomainRuleException.class)
                .hasFieldOrPropertyWithValue("globalisationMessageCode", "error.msg.audit.seal.nothing.to.acknowledge");
        verify(this.store, never()).insertAcknowledgement(any());
    }

    @Test
    void theKindMustBeWhatTheSealFindsNow() {
        assertThatThrownBy(() -> acknowledge("DELETED")).isInstanceOf(GeneralPlatformDomainRuleException.class)
                .hasFieldOrPropertyWithValue("globalisationMessageCode", "error.msg.audit.seal.finding.mismatch");
        this.rows.remove(2154L);
        assertThat(acknowledge("DELETED").getResourceId()).isEqualTo(1L);
        assertThat(this.stored.get(0).fingerprint()).isEqualTo(AuditSealRules.DELETED_FINGERPRINT);
    }

    @Test
    void aRecordTheCommandPurgeRemovedIsNotAFinding() {
        this.rows.remove(2154L);
        when(this.store.purgeDays()).thenReturn(Optional.of(0));
        assertThatThrownBy(() -> acknowledge("DELETED")).isInstanceOf(GeneralPlatformDomainRuleException.class)
                .hasFieldOrPropertyWithValue("globalisationMessageCode", "error.msg.audit.seal.nothing.to.acknowledge");
    }

    @Test
    void aBrokenChainOrAnUnknownKindCanNeverBeAcknowledged() {
        for (final String kind : List.of("CHAIN_BROKEN", "HEAD_MISMATCH", "UNKNOWN_KEY", "ACK_INVALID", "")) {
            assertThatThrownBy(() -> acknowledge(kind)).isInstanceOf(PlatformApiDataValidationException.class);
        }
        verify(this.store, never()).insertAcknowledgement(any());
    }

    @Test
    void aReasonIsRequiredAndUnknownParametersAreRefused() {
        assertThatThrownBy(() -> this.service.acknowledge(body(2798, "{\"kind\":\"CHANGED\"}")))
                .isInstanceOf(PlatformApiDataValidationException.class);
        assertThatThrownBy(() -> this.service.acknowledge(body(2798, "{\"kind\":\"CHANGED\",\"reason\":\"too short\"}")))
                .isInstanceOf(PlatformApiDataValidationException.class);
        assertThatThrownBy(() -> this.service.acknowledge(body(2798, "{\"kind\":\"CHANGED\",\"reason\":\"" + "x".repeat(1001) + "\"}")))
                .isInstanceOf(PlatformApiDataValidationException.class);
        assertThatThrownBy(
                () -> this.service.acknowledge(body(2798, "{\"kind\":\"CHANGED\",\"reason\":\"" + REASON + "\",\"fingerprint\":\"0000\"}")))
                .isInstanceOf(PlatformApiDataValidationException.class);
        verify(this.store, never()).insertAcknowledgement(any());
    }

    @Test
    void anUnknownSealIsNotFound() {
        assertThatThrownBy(() -> this.service.acknowledge(body(9999, "{\"kind\":\"CHANGED\",\"reason\":\"" + REASON + "\"}")))
                .isInstanceOf(AuditSealNotFoundException.class);
    }

    @Test
    void withoutAKeyThereIsNothingToAcknowledge() {
        final AuditSealAcknowledgementService off = new AuditSealAcknowledgementService(this.store, new AuditSealKey(""), this.context);
        assertThatThrownBy(() -> off.acknowledge(body(2798, "{\"kind\":\"CHANGED\",\"reason\":\"" + REASON + "\"}")))
                .isInstanceOf(GeneralPlatformDomainRuleException.class)
                .hasFieldOrPropertyWithValue("globalisationMessageCode", "error.msg.audit.seal.not.configured");
    }

    @Test
    void theListSaysWhetherEachAcknowledgementsOwnSealVerifies() {
        acknowledge("CHANGED");
        final Acknowledgement a = this.stored.get(0);
        this.stored.add(new Acknowledgement(2L, a.sealId(), a.kind(), a.source(), a.sourceId(), a.fingerprint(), "edited reason text",
                a.byId(), a.by(), a.at(), a.keyId(), a.ackHmac()));
        final ArgumentCaptor<String> unused = ArgumentCaptor.forClass(String.class);
        assertThat(unused).isNotNull();
        assertThat(this.service.list()).extracting(AuditSealAcknowledgementService.AcknowledgementData::valid).containsExactly(true, false);
    }
}
