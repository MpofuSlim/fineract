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
package org.apache.fineract.portfolio.aml;

import static org.assertj.core.api.Assertions.assertThat;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class AmlRulesTest {

    private static JsonObject json(final String s) {
        return JsonParser.parseString(s).getAsJsonObject();
    }

    private static List<AmlRules.Problem> merge(final String code, final Map<String, Object> current, final String changes,
            final boolean enabled, final Map<String, Object> out) {
        return AmlRules.merge(code, current, json(changes), enabled, out);
    }

    @Test
    void defaultsAreFilledAndARequiredAmountIsNeededOnlyToSwitchOn() {
        final Map<String, Object> out = new LinkedHashMap<>();
        assertThat(merge(AmlRules.STRUCTURING, null, "{}", false, out)).isEmpty();
        assertThat(out).containsEntry("bandPercent", 10).containsEntry("minCount", 3).containsEntry("windowDays", 7)
                .containsEntry("cashOnly", true).doesNotContainKey("threshold");

        final List<AmlRules.Problem> on = merge(AmlRules.STRUCTURING, null, "{}", true, new LinkedHashMap<>());
        assertThat(on).extracting(AmlRules.Problem::parameter).containsExactly("threshold");
    }

    @Test
    void unknownNamesWrongTypesAndOutOfRangeValuesAreRefusedEachByName() {
        final List<AmlRules.Problem> p = merge(AmlRules.STRUCTURING, null,
                "{\"threshhold\":1000,\"bandPercent\":75,\"minCount\":2.5,\"cashOnly\":\"yes\",\"windowDays\":[7]}", false,
                new LinkedHashMap<>());
        assertThat(p).extracting(AmlRules.Problem::parameter).containsExactlyInAnyOrder("threshhold", "bandPercent", "minCount", "cashOnly",
                "windowDays");
        assertThat(p.get(0).message()).contains("threshold");
    }

    @Test
    void aChangeIsMergedIntoTheCurrentSettingsAndNullGoesBackToTheDefault() {
        final Map<String, Object> current = new LinkedHashMap<>(
                Map.of("threshold", new BigDecimal("1000"), "bandPercent", 20, "minCount", 4, "windowDays", 14, "cashOnly", false));
        final Map<String, Object> out = new LinkedHashMap<>();
        assertThat(merge(AmlRules.STRUCTURING, current, "{\"minCount\":5,\"bandPercent\":null}", true, out)).isEmpty();
        assertThat(out).containsEntry("threshold", new BigDecimal("1000")).containsEntry("minCount", 5).containsEntry("bandPercent", 10)
                .containsEntry("windowDays", 14).containsEntry("cashOnly", false);
    }

    @Test
    void storedSettingsParseBackWithTheirTypes() {
        final Map<String, Object> s = AmlRules.parse(AmlRules.INCOME_MISMATCH, "{\"multiple\":2.5,\"windowDays\":60,\"minTotal\":100}");
        assertThat(s.get("multiple")).isEqualTo(new BigDecimal("2.5"));
        assertThat(s.get("windowDays")).isEqualTo(60);
        assertThat(AmlRules.parse(AmlRules.INCOME_MISMATCH, null)).isEmpty();
    }

    @Test
    void structuringCountsDepositsJustUnderTheThreshold() {
        final AmlRules.Structuring s = new AmlRules.Structuring(new BigDecimal("1000"), 10, 3, 7, true);
        assertThat(s.bandFloor()).isEqualByComparingTo("900");
        assertThat(s.inBand(new BigDecimal("899.99"))).isFalse();
        assertThat(s.inBand(new BigDecimal("900"))).isTrue();
        assertThat(s.inBand(new BigDecimal("999.99"))).isTrue();
        assertThat(s.inBand(new BigDecimal("1000"))).isFalse();
        assertThat(s.hit(2, new BigDecimal("1900"))).isFalse();
        assertThat(s.hit(3, new BigDecimal("2850"))).isTrue();
    }

    @Test
    void rapidMovementNeedsMostOfTheMoneyOutToEnoughDestinations() {
        final AmlRules.RapidMovement r = new AmlRules.RapidMovement(new BigDecimal("500"), 80, 60, 3);
        assertThat(r.hit(new BigDecimal("1000"), new BigDecimal("800"), 3)).isTrue();
        assertThat(r.hit(new BigDecimal("1000"), new BigDecimal("799.99"), 3)).isFalse();
        assertThat(r.hit(new BigDecimal("1000"), new BigDecimal("1000"), 2)).isFalse();
        assertThat(r.hit(BigDecimal.ZERO, new BigDecimal("1000"), 5)).isFalse();
        assertThat(r.percentOut(new BigDecimal("1000"), new BigDecimal("950"))).isEqualTo(95);
    }

    @Test
    void dormantReactivationNeedsTheQuietPeriodAndTheAmount() {
        final AmlRules.DormantReactivation d = new AmlRules.DormantReactivation(180, new BigDecimal("5000"));
        final LocalDate on = LocalDate.of(2026, 12, 11);
        assertThat(d.hit(on.minusDays(180), on, new BigDecimal("5000"))).isTrue();
        assertThat(d.hit(on.minusDays(179), on, new BigDecimal("50000"))).isFalse();
        assertThat(d.hit(on.minusDays(400), on, new BigDecimal("4999.99"))).isFalse();
        assertThat(d.hit(null, on, new BigDecimal("9000"))).isFalse();
    }

    @Test
    void incomeMismatchComparesWithTheDeclaredIncomeOverTheWindow() {
        final AmlRules.IncomeMismatch m = new AmlRules.IncomeMismatch(new BigDecimal("3"), 30, new BigDecimal("100"));
        assertThat(m.limit(new BigDecimal("500"))).isEqualByComparingTo("1500");
        assertThat(m.hit(new BigDecimal("500"), new BigDecimal("1500"))).isFalse();
        assertThat(m.hit(new BigDecimal("500"), new BigDecimal("1500.01"))).isTrue();
        assertThat(new AmlRules.IncomeMismatch(new BigDecimal("3"), 30, new BigDecimal("5000")).hit(new BigDecimal("500"),
                new BigDecimal("2000"))).isFalse();
        assertThat(new AmlRules.IncomeMismatch(BigDecimal.ONE, 15, BigDecimal.ZERO).limit(new BigDecimal("600")))
                .isEqualByComparingTo("300");
    }

    @Test
    void mobileAndIdNumbersMatchHoweverTheyWereTyped() {
        assertThat(AmlRules.normalMobile("+263 77 123 4567")).isEqualTo("771234567");
        assertThat(AmlRules.normalMobile("0771234567")).isEqualTo("771234567");
        assertThat(AmlRules.normalMobile("263771234567")).isEqualTo("771234567");
        assertThat(AmlRules.normalMobile("12345")).isNull();
        assertThat(AmlRules.normalMobile(null)).isNull();
        assertThat(AmlRules.normalIdNumber("63-123456 a 78")).isEqualTo("63123456A78");
        assertThat(AmlRules.normalIdNumber("A-1")).isNull();
        assertThat(AmlRules.tail("771234567")).isEqualTo("…4567");
    }
}
