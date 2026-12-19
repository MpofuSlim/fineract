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

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class AuditSourceTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 18, 9, 17, 0);

    @Test
    void aCommandIsSealedOnlyOnceItHasNotBeenWrittenForTwoMinutes() {
        // the idempotency filter writes the response into a processed command's row a few milliseconds after it is
        // processed; a seal taken in between reported a changed record nobody changed (staging, command 2154)
        assertThat(AuditSource.COMMAND.sealableSql())
                .isEqualTo("(" + AuditSource.COMMAND.finalSql() + " and coalesce(t.last_written_on_utc, t.made_on_date_utc) < ?)");
        assertThat(AuditSource.COMMAND.sealableParams(NOW)).containsExactly(NOW.minusDays(1).atOffset(ZoneOffset.UTC),
                NOW.minusMinutes(2).atOffset(ZoneOffset.UTC));
        assertThat(AuditSource.SETTLE).hasMinutes(2);
    }

    @Test
    void aProcessedCommandStillSettlingHoldsTheWatermark() {
        // otherwise the watermark could move past it and it would never be sealed
        assertThat(AuditSource.COMMAND.waitingSql())
                .isEqualTo("(" + AuditSource.COMMAND.pendingSql() + " or not coalesce(t.last_written_on_utc, t.made_on_date_utc) < ?)");
    }

    @Test
    void theOtherSourcesAreSealedOnceFinalAsBefore() {
        for (final AuditSource source : new AuditSource[] { AuditSource.ACCESS, AuditSource.FIELDCHANGE }) {
            assertThat(source.sealableSql()).isEqualTo(source.finalSql());
            assertThat(source.waitingSql()).isEqualTo(source.pendingSql());
            assertThat(source.sealableParams(NOW)).containsExactly(source.finalCutoff(NOW));
        }
    }

    @Test
    void securityAlertsKeepReadingCommandsAsSoonAsTheyAreFinal() {
        // the alert rules read the action, maker and resource, which never change after processing
        assertThat(AuditSource.COMMAND.finalSql()).doesNotContain("last_written_on_utc");
        assertThat(AuditSource.COMMAND.pendingSql()).doesNotContain("last_written_on_utc");
    }

    @Test
    void queryArgumentsKeepTheirOrder() {
        assertThat(AuditSealStore.args(7L, new Object[] { "a", "b" }, "COMMAND")).containsExactly(7L, "a", "b", "COMMAND");
        assertThat(AuditSealStore.args(7L, new Object[] { "a" })).containsExactly(7L, "a");
    }
}
