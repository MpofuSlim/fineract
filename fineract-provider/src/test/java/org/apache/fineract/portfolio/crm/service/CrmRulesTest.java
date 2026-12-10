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
package org.apache.fineract.portfolio.crm.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.math.BigDecimal;
import java.util.List;
import org.apache.fineract.portfolio.crm.service.CrmRules.Pipeline;
import org.apache.fineract.portfolio.crm.service.CrmRules.StageCount;
import org.junit.jupiter.api.Test;

class CrmRulesTest {

    @Test
    void openStagesMoveFreelyAndLostNeedsAReason() {
        assertNull(CrmRules.stageChangeProblem("NEW", "PROPOSAL", null));
        assertNull(CrmRules.stageChangeProblem("PROPOSAL", "CONTACTED", null));
        assertNotNull(CrmRules.stageChangeProblem("QUALIFIED", "LOST", " "));
        assertNull(CrmRules.stageChangeProblem("QUALIFIED", "LOST", "Went to another bank"));
        assertNull(CrmRules.stageChangeProblem("LOST", "LOST", null));
        assertNotNull(CrmRules.stageChangeProblem("NEW", "PENDING", null));
    }

    @Test
    void wonComesOnlyFromConversionAndIsFinal() {
        assertEquals("A lead is won by converting it to a client.", CrmRules.stageChangeProblem("PROPOSAL", "WON", null));
        assertNotNull(CrmRules.stageChangeProblem("WON", "NEW", null));
        assertNull(CrmRules.stageChangeProblem("LOST", "QUALIFIED", null));
        assertNull(CrmRules.conversionProblem("LOST", null));
        assertNotNull(CrmRules.conversionProblem("WON", 7L));
    }

    @Test
    void aClosedActivityIsFinalAndCancellingNeedsANote() {
        assertNull(CrmRules.activityChangeProblem("OPEN", "DONE", null));
        assertNotNull(CrmRules.activityChangeProblem("OPEN", "CANCELLED", null));
        assertNull(CrmRules.activityChangeProblem("OPEN", "CANCELLED", "Client travelled"));
        assertNotNull(CrmRules.activityChangeProblem("DONE", "OPEN", null));
        assertNotNull(CrmRules.activityChangeProblem("OPEN", "PARKED", null));
    }

    @Test
    void thePipelineHasEveryStageInOrderWithAmountsPerCurrency() {
        final Pipeline pipeline = CrmRules.pipeline(List.of(new StageCount("QUALIFIED", "USD", 2, new BigDecimal("5000")),
                new StageCount("QUALIFIED", "ZWG", 1, new BigDecimal("900")), new StageCount("QUALIFIED", null, 1, null),
                new StageCount("WON", "USD", 3, new BigDecimal("12000")), new StageCount("LOST", null, 1, null),
                new StageCount("NEW", null, 4, null)));
        assertEquals(List.of("NEW", "CONTACTED", "QUALIFIED", "PROPOSAL", "WON", "LOST"),
                pipeline.stages().stream().map(CrmRules.StageSummary::stage).toList());
        assertEquals(4, pipeline.stages().get(2).leads());
        assertEquals(new BigDecimal("5000"), pipeline.stages().get(2).expectedAmount().get("USD"));
        assertEquals(new BigDecimal("900"), pipeline.stages().get(2).expectedAmount().get("ZWG"));
        assertEquals(0, pipeline.stages().get(1).leads());
        assertEquals(8, pipeline.openLeads());
        assertEquals(new BigDecimal("75.00"), pipeline.winRatePercent());
    }

    @Test
    void noWinRateBeforeAnyLeadCloses() {
        assertNull(CrmRules.pipeline(List.of(new StageCount("NEW", null, 2, null))).winRatePercent());
        assertNull(CrmRules.pipeline(List.of()).winRatePercent());
    }
}
