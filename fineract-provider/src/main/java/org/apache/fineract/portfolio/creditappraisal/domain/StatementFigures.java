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
package org.apache.fineract.portfolio.creditappraisal.domain;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.EnumMap;
import java.util.Map;
import org.apache.fineract.portfolio.creditappraisal.domain.StatementHead.Group;

/**
 * The totals and ratios of one financial statement (rows 187, 234), worked out from its lines every time they are read.
 * A head that was not captured is unknown, not zero: a total is the sum of the heads captured in it (unknown when none
 * was), and a ratio is unknown when a figure it needs is unknown or its divisor is zero or less.
 */
public final class StatementFigures {

    public enum Total {

        CURRENT_ASSETS("Current assets"), NON_CURRENT_ASSETS("Non-current assets"), TOTAL_ASSETS("Total assets"), //
        CURRENT_LIABILITIES("Current liabilities"), NON_CURRENT_LIABILITIES("Non-current liabilities"), //
        TOTAL_LIABILITIES("Total liabilities"), TOTAL_DEBT("Total borrowings"), GROSS_PROFIT("Gross profit"), //
        EBITDA("Earnings before interest, tax, depreciation and amortisation"), EBIT("Earnings before interest and tax"), //
        PROFIT_BEFORE_TAX("Profit before tax"), NET_PROFIT("Net profit"), FREE_CASH_FLOW("Operating cash flow less capital expenditure"), //
        BALANCE_DIFFERENCE("Total assets less total liabilities and equity: zero when the balance sheet balances");

        private final String label;

        Total(final String label) {
            this.label = label;
        }

        public String label() {
            return this.label;
        }
    }

    public enum Unit {
        TIMES, PERCENT
    }

    public enum Ratio {

        CURRENT_RATIO("Current ratio", Unit.TIMES, "current assets / current liabilities"), //
        QUICK_RATIO("Quick ratio", Unit.TIMES, "(current assets - inventory) / current liabilities"), //
        CASH_RATIO("Cash ratio", Unit.TIMES, "cash / current liabilities"), //
        DEBT_TO_EQUITY("Debt to equity", Unit.TIMES, "total borrowings / equity; unknown when equity is zero or negative"), //
        DEBT_RATIO("Debt ratio", Unit.PERCENT, "total liabilities / total assets"), //
        GROSS_MARGIN("Gross margin", Unit.PERCENT, "gross profit / revenue"), //
        OPERATING_MARGIN("Operating margin", Unit.PERCENT, "EBIT / revenue"), //
        NET_MARGIN("Net margin", Unit.PERCENT, "net profit / revenue"), //
        RETURN_ON_ASSETS("Return on assets", Unit.PERCENT, "net profit for a year / total assets"), //
        RETURN_ON_EQUITY("Return on equity", Unit.PERCENT, "net profit for a year / equity"), //
        ASSET_TURNOVER("Asset turnover", Unit.TIMES, "revenue for a year / total assets"), //
        INTEREST_COVERAGE("Interest coverage", Unit.TIMES, "EBIT / interest expense"), //
        DEBT_SERVICE_COVERAGE("Debt service coverage", Unit.TIMES, "EBITDA / (interest expense + principal repaid)"), //
        OPERATING_CASH_FLOW_RATIO("Operating cash flow ratio", Unit.TIMES, "operating cash flow / current liabilities");

        private final String label;
        private final Unit unit;
        private final String formula;

        Ratio(final String label, final Unit unit, final String formula) {
            this.label = label;
            this.unit = unit;
            this.formula = formula;
        }

        public String label() {
            return this.label;
        }

        public Unit unit() {
            return this.unit;
        }

        public String formula() {
            return this.formula;
        }

        public static Ratio fromCode(final String code) {
            for (final Ratio ratio : values()) {
                if (ratio.name().equals(code)) {
                    return ratio;
                }
            }
            return null;
        }
    }

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    private static final BigDecimal TWELVE = BigDecimal.valueOf(12);

    private final Map<StatementHead, BigDecimal> lines;
    private final Map<Total, BigDecimal> totals = new EnumMap<>(Total.class);
    private final Map<Ratio, BigDecimal> ratios = new EnumMap<>(Ratio.class);

    public StatementFigures(final Map<StatementHead, BigDecimal> lines, final int periodMonths) {
        this.lines = new EnumMap<>(StatementHead.class);
        this.lines.putAll(lines);
        final BigDecimal currentAssets = sum(Group.CURRENT_ASSETS);
        final BigDecimal nonCurrentAssets = sum(Group.NON_CURRENT_ASSETS);
        final BigDecimal totalAssets = add(currentAssets, nonCurrentAssets);
        final BigDecimal currentLiabilities = sum(Group.CURRENT_LIABILITIES);
        final BigDecimal nonCurrentLiabilities = sum(Group.NON_CURRENT_LIABILITIES);
        final BigDecimal totalLiabilities = add(currentLiabilities, nonCurrentLiabilities);
        final BigDecimal totalDebt = add(line(StatementHead.SHORT_TERM_DEBT), line(StatementHead.LONG_TERM_DEBT));
        final BigDecimal equity = line(StatementHead.EQUITY);
        final BigDecimal revenue = line(StatementHead.REVENUE);
        final BigDecimal grossProfit = revenue == null ? null : revenue.subtract(orZero(StatementHead.COST_OF_SALES));
        final BigDecimal ebitda = grossProfit == null ? null
                : grossProfit.subtract(orZero(StatementHead.OPERATING_EXPENSES)).add(orZero(StatementHead.OTHER_INCOME));
        final BigDecimal ebit = ebitda == null ? null : ebitda.subtract(orZero(StatementHead.DEPRECIATION));
        final BigDecimal profitBeforeTax = ebit == null ? null : ebit.subtract(orZero(StatementHead.INTEREST_EXPENSE));
        final BigDecimal netProfit = profitBeforeTax == null ? null : profitBeforeTax.subtract(orZero(StatementHead.TAX));
        final BigDecimal operatingCash = line(StatementHead.OPERATING_CASH_FLOW);
        final BigDecimal freeCashFlow = operatingCash == null ? null : operatingCash.subtract(orZero(StatementHead.CAPITAL_EXPENDITURE));

        put(Total.CURRENT_ASSETS, currentAssets);
        put(Total.NON_CURRENT_ASSETS, nonCurrentAssets);
        put(Total.TOTAL_ASSETS, totalAssets);
        put(Total.CURRENT_LIABILITIES, currentLiabilities);
        put(Total.NON_CURRENT_LIABILITIES, nonCurrentLiabilities);
        put(Total.TOTAL_LIABILITIES, totalLiabilities);
        put(Total.TOTAL_DEBT, totalDebt);
        put(Total.GROSS_PROFIT, grossProfit);
        put(Total.EBITDA, ebitda);
        put(Total.EBIT, ebit);
        put(Total.PROFIT_BEFORE_TAX, profitBeforeTax);
        put(Total.NET_PROFIT, netProfit);
        put(Total.FREE_CASH_FLOW, freeCashFlow);
        if (totalAssets != null && totalLiabilities != null && equity != null) {
            put(Total.BALANCE_DIFFERENCE, totalAssets.subtract(totalLiabilities).subtract(equity));
        }

        // a ratio over a period that is not a year is scaled to a year
        final BigDecimal toYear = TWELVE.divide(BigDecimal.valueOf(periodMonths), MathContext.DECIMAL64);
        final BigDecimal quickAssets = currentAssets == null ? null : currentAssets.subtract(orZero(StatementHead.INVENTORY));
        final BigDecimal interest = line(StatementHead.INTEREST_EXPENSE);
        final BigDecimal debtService = interest == null && line(StatementHead.DEBT_REPAYMENTS) == null ? null
                : orZero(StatementHead.INTEREST_EXPENSE).add(orZero(StatementHead.DEBT_REPAYMENTS));
        ratio(Ratio.CURRENT_RATIO, currentAssets, currentLiabilities);
        ratio(Ratio.QUICK_RATIO, quickAssets, currentLiabilities);
        ratio(Ratio.CASH_RATIO, line(StatementHead.CASH), currentLiabilities);
        ratio(Ratio.DEBT_TO_EQUITY, totalDebt, equity);
        ratio(Ratio.DEBT_RATIO, totalLiabilities, totalAssets);
        ratio(Ratio.GROSS_MARGIN, grossProfit, revenue);
        ratio(Ratio.OPERATING_MARGIN, ebit, revenue);
        ratio(Ratio.NET_MARGIN, netProfit, revenue);
        ratio(Ratio.RETURN_ON_ASSETS, times(netProfit, toYear), totalAssets);
        ratio(Ratio.RETURN_ON_EQUITY, times(netProfit, toYear), equity);
        ratio(Ratio.ASSET_TURNOVER, times(revenue, toYear), totalAssets);
        ratio(Ratio.INTEREST_COVERAGE, ebit, interest);
        ratio(Ratio.DEBT_SERVICE_COVERAGE, ebitda, debtService);
        ratio(Ratio.OPERATING_CASH_FLOW_RATIO, operatingCash, currentLiabilities);
    }

    public Map<StatementHead, BigDecimal> lines() {
        return this.lines;
    }

    public Map<Total, BigDecimal> totals() {
        return this.totals;
    }

    public Map<Ratio, BigDecimal> ratios() {
        return this.ratios;
    }

    public BigDecimal ratio(final Ratio ratio) {
        return this.ratios.get(ratio);
    }

    private void ratio(final Ratio ratio, final BigDecimal numerator, final BigDecimal divisor) {
        if (numerator == null || divisor == null || divisor.signum() <= 0) {
            return;
        }
        final BigDecimal value = numerator.divide(divisor, MathContext.DECIMAL64);
        this.ratios.put(ratio, ratio.unit() == Unit.PERCENT ? value.multiply(HUNDRED).setScale(2, RoundingMode.HALF_UP)
                : value.setScale(4, RoundingMode.HALF_UP));
    }

    private void put(final Total total, final BigDecimal value) {
        if (value != null) {
            this.totals.put(total, value);
        }
    }

    private BigDecimal sum(final Group group) {
        BigDecimal total = null;
        for (final Map.Entry<StatementHead, BigDecimal> entry : this.lines.entrySet()) {
            if (entry.getKey().group() == group) {
                total = total == null ? entry.getValue() : total.add(entry.getValue());
            }
        }
        return total;
    }

    private BigDecimal line(final StatementHead head) {
        return this.lines.get(head);
    }

    private BigDecimal orZero(final StatementHead head) {
        final BigDecimal value = this.lines.get(head);
        return value == null ? BigDecimal.ZERO : value;
    }

    private static BigDecimal add(final BigDecimal a, final BigDecimal b) {
        if (a == null) {
            return b;
        }
        return b == null ? a : a.add(b);
    }

    private static BigDecimal times(final BigDecimal a, final BigDecimal b) {
        return a == null ? null : a.multiply(b, MathContext.DECIMAL64);
    }
}
