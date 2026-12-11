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

import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

class AuditSealRulesTest {

    @Test
    void noValueCanBeShiftedIntoItsNeighbour() {
        assertThat(AuditSealRules.canonical("COMMAND", List.of("ab", "c")))
                .isNotEqualTo(AuditSealRules.canonical("COMMAND", List.of("a", "bc")));
        assertThat(AuditSealRules.canonical("COMMAND", List.of("a|", "b")))
                .isNotEqualTo(AuditSealRules.canonical("COMMAND", List.of("a", "|b")));
    }

    @Test
    void nullIsNotTheEmptyStringOrTheWordNull() {
        final String withNull = AuditSealRules.canonical("ACCESS", Arrays.asList("1", null));
        assertThat(withNull).isNotEqualTo(AuditSealRules.canonical("ACCESS", List.of("1", "")));
        assertThat(withNull).isNotEqualTo(AuditSealRules.canonical("ACCESS", List.of("1", "null")));
    }

    @Test
    void aRecordCannotBePassedOffAsAnotherSources() {
        assertThat(AuditSealRules.canonical("COMMAND", List.of("1"))).isNotEqualTo(AuditSealRules.canonical("ACCESS", List.of("1")));
    }

    @Test
    void lengthsCountBytesSoMultiByteTextCannotCollide() {
        assertThat(AuditSealRules.canonical("ACCESS", List.of("é"))).isEqualTo("ACCESS|2:é|");
    }

    @Test
    void theKeyIsOffBelow32CharactersAndNamedByAHashOtherwise() {
        assertThat(new AuditSealKey("").configured()).isFalse();
        assertThat(new AuditSealKey("x".repeat(31)).configured()).isFalse();
        final AuditSealKey key = new AuditSealKey("k".repeat(40));
        assertThat(key.configured()).isTrue();
        assertThat(key.keyId()).hasSize(8).isEqualTo(new AuditSealKey("k".repeat(40)).keyId())
                .isNotEqualTo(new AuditSealKey("j".repeat(40)).keyId());
        assertThat(key.hmac("a")).hasSize(64).isEqualTo(new AuditSealKey("k".repeat(40)).hmac("a"))
                .isNotEqualTo(new AuditSealKey("j".repeat(40)).hmac("a"));
        assertThatThrownBy(() -> new AuditSealKey("").hmac("a")).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void previousKeysAreKnownForCheckingButNeverSealWith() {
        final AuditSealKey old = new AuditSealKey("k".repeat(40));
        final AuditSealKey rotated = new AuditSealKey("j".repeat(40), " " + "k".repeat(40) + " ,, " + "short");
        assertThat(rotated.keyId()).isNotEqualTo(old.keyId());
        assertThat(rotated.knows(old.keyId())).isTrue();
        assertThat(rotated.knows(rotated.keyId())).isTrue();
        assertThat(rotated.knows("deadbeef")).isFalse();
        assertThat(rotated.knows(null)).isFalse();
        assertThat(rotated.hmac(old.keyId(), "a")).isEqualTo(old.hmac("a"));
        assertThat(rotated.hmac("a")).isNotEqualTo(old.hmac("a"));
        assertThatThrownBy(() -> rotated.hmac("deadbeef", "a")).isInstanceOf(IllegalStateException.class);
    }
}
