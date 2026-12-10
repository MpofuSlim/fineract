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
package org.apache.fineract.accounting.fiscal.service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** The rules of fiscal years and periods (row 30) that need no database. */
public final class FiscalRules {

    public static final String MONTHLY = "MONTHLY";
    public static final String QUARTERLY = "QUARTERLY";
    public static final String CUSTOM = "CUSTOM";
    public static final List<String> SCHEMES = List.of(MONTHLY, QUARTERLY, CUSTOM);

    public static final String OPEN = "OPEN";
    public static final String CLOSED = "CLOSED";
    public static final String PRELIMINARY_CLOSED = "PRELIMINARY_CLOSED";

    public static final String PRELIMINARY = "PRELIMINARY";
    public static final String FINAL = "FINAL";

    public static final int MAX_PERIODS = 53;
    public static final int MAX_MONTHS = 24;
    public static final int NAME_LENGTH = 50;

    static final int INCOME = 4;
    static final int EXPENSE = 5;

    private static final DateTimeFormatter MONTH_NAME = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.ENGLISH);

    private FiscalRules() {}

    /** A period as planned: its number from 1, its name and its first and last day. */
    public record PeriodSpec(int number, String name, LocalDate startDate, LocalDate endDate) {
    }

    /** A period of a CUSTOM year as given: its last day and, optionally, its name. */
    public record CustomPeriod(String name, LocalDate endDate) {
    }

    /** The periods of a year, or what is wrong with it and which field it is about. */
    public record Plan(List<PeriodSpec> periods, String parameter, String problem) {

        static Plan of(final List<PeriodSpec> periods) {
            return new Plan(periods, null, null);
        }

        static Plan refused(final String parameter, final String problem) {
            return new Plan(List.of(), parameter, problem);
        }

        public boolean ok() {
            return this.problem == null;
        }
    }

    /** A year runs a year unless its end is given. */
    public static LocalDate defaultEnd(final LocalDate start) {
        return start.plusYears(1).minusDays(1);
    }

    /**
     * The periods of a year. MONTHLY and QUARTERLY years start on the first of a month and end on the last day of one,
     * a whole number of months or quarters apart; their periods are calendar months or three-month spans. A CUSTOM year
     * gives each period's last day, in order, the last one being the year's end. A year is at most 24 months long, and
     * has at most 53 periods.
     */
    public static Plan plan(final String yearName, final String scheme, final LocalDate start, final LocalDate end,
            final List<CustomPeriod> custom) {
        if (end.isBefore(start)) {
            return Plan.refused("endDate", "The year ends before it starts.");
        }
        if (end.isAfter(start.plusMonths(MAX_MONTHS).minusDays(1))) {
            return Plan.refused("endDate", "A fiscal year is at most " + MAX_MONTHS + " months long.");
        }
        if (CUSTOM.equals(scheme)) {
            return customPlan(yearName, start, end, custom);
        }
        if (custom != null && !custom.isEmpty()) {
            return Plan.refused("periods", "periods are given only for a CUSTOM year.");
        }
        final int step = MONTHLY.equals(scheme) ? 1 : 3;
        if (start.getDayOfMonth() != 1) {
            return Plan.refused("startDate", "A " + scheme + " year starts on the first day of a month; use CUSTOM periods otherwise.");
        }
        if (!end.equals(end.with(TemporalAdjusters.lastDayOfMonth()))) {
            return Plan.refused("endDate", "A " + scheme + " year ends on the last day of a month.");
        }
        final long months = ChronoUnit.MONTHS.between(start.withDayOfMonth(1), end.withDayOfMonth(1)) + 1;
        if (months % step != 0) {
            return Plan.refused("endDate", "A QUARTERLY year is a whole number of quarters long.");
        }
        final List<PeriodSpec> periods = new ArrayList<>();
        for (int k = 0; k < months / step; k++) {
            final LocalDate from = start.plusMonths((long) k * step);
            final LocalDate to = from.plusMonths(step).minusDays(1);
            final String name = step == 1 ? MONTH_NAME.format(from) : truncate(yearName + " Q" + (k + 1));
            periods.add(new PeriodSpec(k + 1, name, from, to));
        }
        return Plan.of(periods);
    }

    private static Plan customPlan(final String yearName, final LocalDate start, final LocalDate end, final List<CustomPeriod> custom) {
        if (custom == null || custom.isEmpty()) {
            return Plan.refused("periods", "A CUSTOM year lists its periods, each with its endDate.");
        }
        if (custom.size() > MAX_PERIODS) {
            return Plan.refused("periods", "A year has at most " + MAX_PERIODS + " periods.");
        }
        final List<PeriodSpec> periods = new ArrayList<>();
        LocalDate from = start;
        for (int i = 0; i < custom.size(); i++) {
            final CustomPeriod p = custom.get(i);
            if (p.endDate() == null) {
                return Plan.refused("periods[" + i + "].endDate", "Each period has an endDate.");
            }
            if (p.endDate().isBefore(from)) {
                return Plan.refused("periods[" + i + "].endDate",
                        "Periods are in order: period " + (i + 1) + " ends before it starts (" + from + ").");
            }
            final String name = p.name() == null || p.name().isBlank() ? truncate(yearName + " P" + (i + 1)) : p.name().trim();
            if (name.length() > NAME_LENGTH) {
                return Plan.refused("periods[" + i + "].name", "A period name is at most " + NAME_LENGTH + " characters.");
            }
            periods.add(new PeriodSpec(i + 1, name, from, p.endDate()));
            from = p.endDate().plusDays(1);
        }
        if (!periods.get(periods.size() - 1).endDate().equals(end)) {
            return Plan.refused("periods", "The last period ends on the year's last day, " + end + ".");
        }
        return Plan.of(periods);
    }

    private static String truncate(final String name) {
        return name.length() <= NAME_LENGTH ? name : name.substring(0, NAME_LENGTH);
    }

    /** One income or expense account's net for the year in one office and currency: credits less debits. */
    public record AccountNet(Long accountId, int type, BigDecimal net) {
    }

    /** One line of a closing entry. */
    public record ClosingLine(Long accountId, boolean debit, BigDecimal amount) {
    }

    /**
     * The closing entry of one office and currency: every income and expense account brought to nothing, against
     * retained earnings. income and expenses are the year's totals as positive amounts (unless an account runs the
     * other way), and netProfit is income less expenses, which retained earnings is credited with (debited when it is a
     * loss).
     */
    public record Closing(List<ClosingLine> lines, BigDecimal income, BigDecimal expenses, BigDecimal netProfit) {

        public boolean isEmpty() {
            return this.lines.isEmpty();
        }
    }

    public static Closing closing(final List<AccountNet> nets, final Long retainedEarningsAccountId) {
        final List<ClosingLine> lines = new ArrayList<>();
        BigDecimal income = BigDecimal.ZERO;
        BigDecimal expenses = BigDecimal.ZERO;
        for (final AccountNet n : nets) {
            if (n.net().signum() == 0) {
                continue;
            }
            // a credit balance is closed by a debit, a debit balance by a credit
            lines.add(new ClosingLine(n.accountId(), n.net().signum() > 0, n.net().abs()));
            if (n.type() == INCOME) {
                income = income.add(n.net());
            } else {
                expenses = expenses.subtract(n.net());
            }
        }
        final BigDecimal net = income.subtract(expenses);
        if (!lines.isEmpty() && net.signum() != 0) {
            lines.add(new ClosingLine(retainedEarningsAccountId, net.signum() < 0, net.abs()));
        }
        return new Closing(lines, income, expenses, net);
    }

    /** Whether period number can be closed: every period before it is closed. Returns the first open one, or 0. */
    public static int firstOpenBefore(final List<String> statusesInOrder, final int number) {
        for (int i = 1; i < number; i++) {
            if (!CLOSED.equals(statusesInOrder.get(i - 1))) {
                return i;
            }
        }
        return 0;
    }

    /** The highest closed period, or 0 when none is. Only it can be reopened. */
    public static int lastClosed(final List<String> statusesInOrder) {
        for (int i = statusesInOrder.size(); i >= 1; i--) {
            if (CLOSED.equals(statusesInOrder.get(i - 1))) {
                return i;
            }
        }
        return 0;
    }
}
