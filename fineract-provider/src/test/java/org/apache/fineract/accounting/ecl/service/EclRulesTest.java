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
package org.apache.fineract.accounting.ecl.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.math.BigDecimal;
import java.time.LocalDate;
import org.apache.fineract.accounting.ecl.service.EclRules.Assessment;
import org.apache.fineract.accounting.ecl.service.EclRules.Model;
import org.apache.fineract.accounting.ecl.service.EclRules.Previous;
import org.junit.jupiter.api.Test;

class EclRulesTest {

    private static final Model MODEL = new Model(1L, 30, 90, 90, new BigDecimal("2"), new BigDecimal("15"), new BigDecimal("100"),
            new BigDecimal("45"));
    private static final LocalDate AS_OF = LocalDate.of(2026, 12, 31);
    private static final BigDecimal THOUSAND = new BigDecimal("1000");

    @Test
    void daysPastDueCountFromTheOldestUnpaidInstalment() {
        assertEquals(0, EclRules.daysPastDue(null, AS_OF), "nothing unpaid");
        assertEquals(0, EclRules.daysPastDue(AS_OF, AS_OF), "due today is not past due");
        assertEquals(31, EclRules.daysPastDue(AS_OF.minusDays(31), AS_OF));
    }

    @Test
    void stagesFollowIfrs9sPresumptionsOfMoreThan30And90DaysPastDue() {
        assertEquals(1, EclRules.criteriaStage(30, false, MODEL));
        assertEquals(2, EclRules.criteriaStage(31, false, MODEL));
        assertEquals(2, EclRules.criteriaStage(90, false, MODEL));
        assertEquals(3, EclRules.criteriaStage(91, false, MODEL));
        assertEquals(3, EclRules.criteriaStage(0, true, MODEL), "a charged-off loan is credit-impaired");
    }

    @Test
    void theLossIsExposureTimesProbabilityOfDefaultTimesLossGivenDefault() {
        assertEquals(0, new BigDecimal("9.00").compareTo(assess(0, null, null, THOUSAND).ecl()), "1000 x 2% x 45%");
        assertEquals(0, new BigDecimal("67.50").compareTo(assess(45, null, null, THOUSAND).ecl()), "1000 x 15% x 45%");
        final Assessment impaired = assess(120, null, null, THOUSAND);
        assertEquals(0, new BigDecimal("450.00").compareTo(impaired.ecl()), "1000 x 100% x 45%");
        assertEquals(EclRules.DAYS_PAST_DUE, impaired.reason());
        assertEquals(0, new BigDecimal("3.00").compareTo(assess(0, null, null, new BigDecimal("333.33")).ecl()), "2.99997 rounds half up");
    }

    @Test
    void aLoanThatImprovesWaitsOutItsProbation() {
        Assessment a = assess(0, new Previous(2, AS_OF.minusDays(30)), null, THOUSAND);
        assertEquals(2, a.stage(), "cured 30 days ago with 90 days' probation");
        assertEquals(EclRules.PROBATION, a.reason());
        assertEquals(AS_OF.minusDays(30), a.lastBreachDate(), "probation runs from the last breach");
        assertEquals(1, assess(0, new Previous(2, AS_OF.minusDays(90)), null, THOUSAND).stage(), "probation over");
        assertEquals(3, assess(45, new Previous(3, AS_OF.minusDays(10)), null, THOUSAND).stage(), "from 3 to 2 waits too");
        final Model noProbation = new Model(1L, 30, 90, 0, MODEL.pdStage1(), MODEL.pdStage2(), MODEL.pdStage3(), MODEL.lgd());
        assertEquals(1, EclRules.assess(noProbation, AS_OF, 0, false, new Previous(3, AS_OF.minusDays(1)), null, THOUSAND, 2).stage());
    }

    @Test
    void aLoanThatWorsensMovesAtOnce() {
        final Assessment a = assess(100, new Previous(2, AS_OF.minusDays(200)), null, THOUSAND);
        assertEquals(3, a.stage());
        assertEquals(AS_OF, a.lastBreachDate());
    }

    @Test
    void anOverrideOnlyMakesTheStageWorse() {
        final Assessment raised = assess(0, null, 2, THOUSAND);
        assertEquals(2, raised.stage());
        assertEquals(EclRules.OVERRIDE, raised.reason());
        assertEquals(1, raised.baseStage(), "the override is not remembered as a breach");
        assertEquals(3, assess(120, null, 2, THOUSAND).stage(), "an override never improves a stage");
    }

    @Test
    void aModelsParametersAreChecked() {
        assertNull(
                EclRules.modelProblem(30, 90, 90, new BigDecimal("2"), new BigDecimal("15"), new BigDecimal("100"), new BigDecimal("45")));
        assertNotNull(EclRules.modelProblem(90, 90, 0, BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE));
        assertNotNull(EclRules.modelProblem(0, 90, 0, BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE));
        assertNotNull(EclRules.modelProblem(30, 90, -1, BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE));
        assertNotNull(EclRules.modelProblem(30, 90, 0, new BigDecimal("20"), BigDecimal.TEN, new BigDecimal("100"), BigDecimal.TEN));
        assertNotNull(EclRules.modelProblem(30, 90, 0, BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE, new BigDecimal("101")));
    }

    private static Assessment assess(final int daysPastDue, final Previous previous, final Integer override, final BigDecimal exposure) {
        return EclRules.assess(MODEL, AS_OF, daysPastDue, false, previous, override, exposure, 2);
    }
}
