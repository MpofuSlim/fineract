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
package org.apache.fineract.portfolio.creditappraisal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonParser;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.portfolio.creditappraisal.domain.ScoreEngine;
import org.apache.fineract.portfolio.creditappraisal.domain.ScoreEngine.Band;
import org.apache.fineract.portfolio.creditappraisal.domain.ScoreEngine.Card;
import org.apache.fineract.portfolio.creditappraisal.domain.ScoreEngine.Factor;
import org.apache.fineract.portfolio.creditappraisal.domain.ScoreEngine.Grade;
import org.apache.fineract.portfolio.creditappraisal.domain.ScoreEngine.Result;
import org.apache.fineract.portfolio.creditappraisal.domain.StatementFigures;
import org.apache.fineract.portfolio.creditappraisal.domain.StatementFigures.Ratio;
import org.apache.fineract.portfolio.creditappraisal.domain.StatementFigures.Total;
import org.apache.fineract.portfolio.creditappraisal.domain.StatementHead;
import org.apache.fineract.portfolio.creditappraisal.service.ScorecardServiceTestAccess;
import org.junit.jupiter.api.Test;

class CreditAppraisalTest {

    private static BigDecimal d(final String value) {
        return new BigDecimal(value);
    }

    private static StatementFigures figures(final int months, final Object... headsAndAmounts) {
        final Map<StatementHead, BigDecimal> lines = new EnumMap<>(StatementHead.class);
        for (int i = 0; i < headsAndAmounts.length; i += 2) {
            lines.put((StatementHead) headsAndAmounts[i], d(String.valueOf(headsAndAmounts[i + 1])));
        }
        return new StatementFigures(lines, months);
    }

    @Test
    void totalsAndRatiosComeFromTheLines() {
        final StatementFigures f = figures(12, StatementHead.CASH, 20000, StatementHead.RECEIVABLES, 30000, StatementHead.INVENTORY, 10000,
                StatementHead.FIXED_ASSETS, 140000, StatementHead.PAYABLES, 25000, StatementHead.SHORT_TERM_DEBT, 15000,
                StatementHead.LONG_TERM_DEBT, 60000, StatementHead.EQUITY, 100000, StatementHead.REVENUE, 240000,
                StatementHead.COST_OF_SALES, 144000, StatementHead.OPERATING_EXPENSES, 48000, StatementHead.DEPRECIATION, 8000,
                StatementHead.INTEREST_EXPENSE, 8000, StatementHead.TAX, 8000, StatementHead.DEBT_REPAYMENTS, 12000,
                StatementHead.OPERATING_CASH_FLOW, 30000);
        assertEquals(0, d("60000").compareTo(f.totals().get(Total.CURRENT_ASSETS)));
        assertEquals(0, d("200000").compareTo(f.totals().get(Total.TOTAL_ASSETS)));
        assertEquals(0, BigDecimal.ZERO.compareTo(f.totals().get(Total.BALANCE_DIFFERENCE)));
        assertEquals(0, d("48000").compareTo(f.totals().get(Total.EBITDA)));
        assertEquals(0, d("24000").compareTo(f.totals().get(Total.NET_PROFIT)));
        assertEquals(d("1.5000"), f.ratio(Ratio.CURRENT_RATIO));
        assertEquals(d("1.2500"), f.ratio(Ratio.QUICK_RATIO));
        assertEquals(d("0.7500"), f.ratio(Ratio.DEBT_TO_EQUITY));
        assertEquals(d("40.00"), f.ratio(Ratio.GROSS_MARGIN));
        assertEquals(d("10.00"), f.ratio(Ratio.NET_MARGIN));
        assertEquals(d("5.0000"), f.ratio(Ratio.INTEREST_COVERAGE));
        assertEquals(d("2.4000"), f.ratio(Ratio.DEBT_SERVICE_COVERAGE));
        assertEquals(d("12.00"), f.ratio(Ratio.RETURN_ON_ASSETS));
    }

    @Test
    void aShorterPeriodIsScaledToAYear() {
        final StatementFigures f = figures(6, StatementHead.FIXED_ASSETS, 100000, StatementHead.REVENUE, 50000);
        assertEquals(d("1.0000"), f.ratio(Ratio.ASSET_TURNOVER));
    }

    @Test
    void anUnknownFigureLeavesItsRatioUnknown() {
        final StatementFigures f = figures(12, StatementHead.CASH, 100, StatementHead.EQUITY, -50, StatementHead.SHORT_TERM_DEBT, 80);
        assertNull(f.ratio(Ratio.GROSS_MARGIN), "no revenue");
        assertNull(f.ratio(Ratio.DEBT_TO_EQUITY), "negative equity");
        assertEquals(d("1.2500"), f.ratio(Ratio.CASH_RATIO));
        assertFalse(f.totals().containsKey(Total.NET_PROFIT));
    }

    private static Card card() {
        final Factor liquidity = new Factor("CURRENT_RATIO", "Liquidity", d("0"), List.of(new Band(null, d("1"), d("0"), "weak"),
                new Band(d("1"), d("1.5"), d("10"), null), new Band(d("1.5"), null, d("20"), "strong")));
        final Factor arrears = new Factor("MAX_DAYS_IN_ARREARS", "Arrears", d("5"), List.of(new Band(null, d("1"), d("30"), "none"),
                new Band(d("1"), d("30"), d("10"), null), new Band(d("30"), null, d("-20"), null)));
        return new Card(1L, "SME", true, List.of(liquidity, arrears),
                List.of(new Grade("A", d("40"), "low risk"), new Grade("B", d("20"), null), new Grade("C", d("0"), null)));
    }

    @Test
    void theScoreIsTheSumOfTheBandsAndTheGradeTheHighestReached() {
        final Result result = ScoreEngine.score(card(), code -> code.equals("CURRENT_RATIO") ? d("1.5") : d("0"));
        assertEquals(0, d("50").compareTo(result.score()));
        assertEquals(0, d("50").compareTo(result.maxScore()));
        assertEquals("A", result.grade());
        assertEquals("strong", result.factors().get(0).band());
        final Result edge = ScoreEngine.score(card(), code -> code.equals("CURRENT_RATIO") ? d("1.4999") : d("30"));
        assertEquals(0, d("-10").compareTo(edge.score()));
        assertNull(edge.grade(), "below every grade");
        assertEquals("1 to under 1.5", edge.factors().get(0).band());
    }

    @Test
    void anUnknownValueGetsTheMissingPoints() {
        final Result result = ScoreEngine.score(card(), code -> null);
        assertEquals(0, d("5").compareTo(result.score()));
        assertTrue(result.factors().get(1).missing());
        assertEquals("C", result.grade());
    }

    @Test
    void bandsMustNotOverlap() {
        final List<ApiParameterError> errors = new ArrayList<>();
        ScorecardServiceTestAccess.bands("[{\"max\": 2, \"points\": 1}, {\"min\": 1, \"points\": 2}]", errors);
        assertEquals("validation.msg.creditscorecard.factors.bands.overlap", errors.get(0).getUserMessageGlobalisationCode());
        errors.clear();
        ScorecardServiceTestAccess.bands("[{\"min\": 2, \"points\": 1}, {\"max\": 2, \"points\": 2}]", errors);
        assertTrue(errors.isEmpty(), "touching bands, given in any order");
        ScorecardServiceTestAccess.bands("[{\"min\": 3, \"max\": 2, \"points\": 1}]", errors);
        assertEquals("validation.msg.creditscorecard.factors.band.empty", errors.get(0).getUserMessageGlobalisationCode());
        assertTrue(JsonParser.parseString("[]").isJsonArray());
    }
}
