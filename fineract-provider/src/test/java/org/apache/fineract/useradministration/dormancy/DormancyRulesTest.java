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
package org.apache.fineract.useradministration.dormancy;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;

class DormancyRulesTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 11, 9, 0);
    private static final LocalDateTime CUTOFF = NOW.minusDays(90);

    @Test
    void theSettingIsOffUnlessEnabledAndAnOutOfRangeValueReadsAsTheDefault() {
        assertThat(DormancyRules.setting(null, null)).isEqualTo(new DormancyRules.Setting(false, 90));
        assertThat(DormancyRules.setting(true, 45L)).isEqualTo(new DormancyRules.Setting(true, 45));
        assertThat(DormancyRules.setting(true, 5L)).isEqualTo(new DormancyRules.Setting(true, 90));
        assertThat(DormancyRules.setting(true, 99_999L)).isEqualTo(new DormancyRules.Setting(true, 90));
        assertThat(DormancyRules.valueProblem(29L)).isNotNull();
        assertThat(DormancyRules.valueProblem(null)).isNotNull();
        assertThat(DormancyRules.valueProblem(30L)).isNull();
        assertThat(DormancyRules.valueProblem(3650L)).isNull();
        assertThat(DormancyRules.valueProblem(3651L)).isNotNull();
    }

    @Test
    void anAccountIsUnusedOnlyWhenBothItsLastUseAndItsCountStartAreBeforeTheCutoff() {
        assertThat(DormancyRules.unused(NOW.minusDays(91), NOW.minusDays(200), CUTOFF)).isTrue();
        assertThat(DormancyRules.unused(null, NOW.minusDays(91), CUTOFF)).isTrue();
        // counting started recently (first seen, reactivated, exemption ended): not unused yet, whatever the last use
        assertThat(DormancyRules.unused(null, NOW.minusDays(10), CUTOFF)).isFalse();
        assertThat(DormancyRules.unused(NOW.minusDays(500), NOW.minusDays(10), CUTOFF)).isFalse();
        // used recently
        assertThat(DormancyRules.unused(NOW.minusDays(1), NOW.minusDays(200), CUTOFF)).isFalse();
        assertThat(DormancyRules.unused(null, null, CUTOFF)).isFalse();
    }

    @Test
    void onlyAnAdministratorWithNoOtherWorkingAdministratorIsTheLast() {
        assertThat(DormancyRules.lastAdministrator(true, 0)).isTrue();
        assertThat(DormancyRules.lastAdministrator(true, 1)).isFalse();
        assertThat(DormancyRules.lastAdministrator(false, 0)).isFalse();
    }

    @Test
    void attentionListsWhatAReviewerShouldLookAtInAStableOrder() {
        final DormancyRules.Facts all = new DormancyRules.Facts(false, true, true, true, true,
                List.of("ALL_FUNCTIONS", "CHECKER_SUPER_USER", "BYPASS_TWOFACTOR"), 120L, true);
        assertThat(DormancyRules.attention(all, 90)).containsExactly(DormancyRules.DISABLED, DormancyRules.DORMANT, DormancyRules.LOCKED,
                DormancyRules.SUPERUSER, DormancyRules.CHECKER_SUPERUSER, DormancyRules.TWO_FACTOR_BYPASS, DormancyRules.UNUSED,
                DormancyRules.PASSWORD_NEVER_EXPIRES, DormancyRules.DORMANCY_EXEMPT);
        final DormancyRules.Facts plain = new DormancyRules.Facts(true, false, false, false, false, List.of(), 3L, true);
        assertThat(DormancyRules.attention(plain, 90)).isEmpty();
        final DormancyRules.Facts neverUsed = new DormancyRules.Facts(true, false, false, false, false, List.of(), null, false);
        assertThat(DormancyRules.attention(neverUsed, 90)).containsExactly(DormancyRules.NO_RECORDED_USE);
    }

    @Test
    void theFingerprintFollowsTheLinesAndNothingElse() {
        final String a = DormancyRules.fingerprint(List.of("1|admin|1", "2|teller|1"));
        assertThat(a).hasSize(64).isEqualTo(DormancyRules.fingerprint(List.of("1|admin|1", "2|teller|1")));
        assertThat(a).isNotEqualTo(DormancyRules.fingerprint(List.of("1|admin|1", "2|teller|2")));
        assertThat(a).isNotEqualTo(DormancyRules.fingerprint(List.of("2|teller|1", "1|admin|1")));
    }

    @Test
    void daysSinceIsWholeDaysAndNullWithoutAStart() {
        assertThat(DormancyRules.daysSince(NOW.minusDays(3).minusHours(5), NOW)).isEqualTo(3L);
        assertThat(DormancyRules.daysSince(null, NOW)).isNull();
    }
}
