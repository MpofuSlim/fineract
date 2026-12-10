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
package org.apache.fineract.infrastructure.regreturns.service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Works out a regulatory return from the ledger (row 271). A return is a list of lines, each a heading, a ledger line
 * (the balance or the movement of the GL accounts whose codes it names) or a sum of earlier lines, and a list of checks
 * that two sums of lines agree (total assets equal liabilities plus equity, for example). The regulator's layout lives
 * in the template; the figures come from the books.
 */
public final class ReturnCalculator {

    public static final String HEADING = "HEADING";
    public static final String GL = "GL";
    public static final String SUM = "SUM";
    public static final String DEBIT = "DEBIT";
    public static final String CREDIT = "CREDIT";
    public static final String BALANCE = "BALANCE";
    public static final String MOVEMENT = "MOVEMENT";

    private static final Pattern LINE_CODE = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,29}");
    private static final Pattern GL_PATTERN = Pattern.compile("[A-Za-z0-9._-]{1,45}\\*?");
    private static final BigDecimal TOLERANCE = new BigDecimal("0.005");

    /**
     * A line. glCodes: GL codes, a trailing * for every code that starts with it. side: DEBIT for accounts that carry a
     * debit balance (assets, expenses), CREDIT for the others, so that each shows positive. basis: BALANCE (as at the
     * date) or MOVEMENT (between the from date and the date, for income and expenses). sumOf: earlier line codes, a
     * leading - to subtract.
     */
    public record Line(String code, String label, String type, List<String> glCodes, String side, String basis, List<String> sumOf) {
    }

    /** Two sums of lines that must agree, each a list of line codes with an optional leading -. */
    public record Check(String name, List<String> left, List<String> right) {
    }

    public record Definition(List<Line> lines, List<Check> checks) {
    }

    public record LineValue(String code, String label, String type, BigDecimal value) {
    }

    public record CheckResult(String name, BigDecimal left, BigDecimal right, BigDecimal difference, boolean passed) {
    }

    public record Result(List<LineValue> lines, List<CheckResult> checks, boolean passed) {
    }

    private ReturnCalculator() {}

    /** What is wrong with a definition: one message per problem, empty when it can be used. */
    static List<String> problems(final Definition definition) {
        final List<String> problems = new ArrayList<>();
        if (definition.lines() == null || definition.lines().isEmpty()) {
            problems.add("lines: a return has at least one line");
            return problems;
        }
        final Set<String> seen = new HashSet<>();
        int index = 0;
        for (final Line line : definition.lines()) {
            final String where = "lines[" + index++ + "]";
            if (line.code() == null || !LINE_CODE.matcher(line.code()).matches()) {
                problems.add(where + ".code: letters, digits, . _ - only, at most 30, starting with a letter or digit");
                continue;
            }
            if (!seen.add(line.code())) {
                problems.add(where + ".code: " + line.code() + " is used twice");
            }
            if (line.label() == null || line.label().isBlank() || line.label().length() > 200) {
                problems.add(where + ".label: required, at most 200");
            }
            if (GL.equals(line.type())) {
                if (line.glCodes() == null || line.glCodes().isEmpty()
                        || !line.glCodes().stream().allMatch(code -> code != null && GL_PATTERN.matcher(code).matches())) {
                    problems.add(where + ".glCodes: GL codes, each optionally ending in *");
                }
                if (!DEBIT.equals(line.side()) && !CREDIT.equals(line.side())) {
                    problems.add(where + ".side: DEBIT or CREDIT");
                }
                if (!BALANCE.equals(line.basis()) && !MOVEMENT.equals(line.basis())) {
                    problems.add(where + ".basis: BALANCE or MOVEMENT");
                }
            } else if (SUM.equals(line.type())) {
                if (line.sumOf() == null || line.sumOf().isEmpty()) {
                    problems.add(where + ".sumOf: the codes of earlier lines to add");
                } else {
                    for (final String term : line.sumOf()) {
                        if (term == null || !seen.contains(code(term)) || code(term).equals(line.code())) {
                            problems.add(where + ".sumOf: " + term + " is not an earlier line");
                        }
                    }
                }
            } else if (!HEADING.equals(line.type())) {
                problems.add(where + ".type: HEADING, GL or SUM");
            }
        }
        index = 0;
        for (final Check check : definition.checks() == null ? List.<Check>of() : definition.checks()) {
            final String where = "checks[" + index++ + "]";
            if (check.name() == null || check.name().isBlank()) {
                problems.add(where + ".name: required");
            }
            for (final List<String> side : List.of(check.left() == null ? List.<String>of() : check.left(),
                    check.right() == null ? List.<String>of() : check.right())) {
                if (side.isEmpty()) {
                    problems.add(where + ": both sides name lines");
                }
                for (final String term : side) {
                    if (term == null || !seen.contains(code(term))) {
                        problems.add(where + ": " + term + " is not a line");
                    }
                }
            }
        }
        return problems;
    }

    /**
     * Works the return out. balances and movements: each GL code's debits less credits, as at the date and over the
     * period.
     */
    static Result compute(final Definition definition, final Map<String, BigDecimal> balances, final Map<String, BigDecimal> movements) {
        final Map<String, BigDecimal> values = new HashMap<>();
        final List<LineValue> lines = new ArrayList<>();
        for (final Line line : definition.lines()) {
            BigDecimal value = null;
            if (GL.equals(line.type())) {
                final Map<String, BigDecimal> source = MOVEMENT.equals(line.basis()) ? movements : balances;
                BigDecimal debitLessCredit = BigDecimal.ZERO;
                for (final Map.Entry<String, BigDecimal> account : source.entrySet()) {
                    if (matches(line.glCodes(), account.getKey())) {
                        debitLessCredit = debitLessCredit.add(account.getValue());
                    }
                }
                value = CREDIT.equals(line.side()) ? debitLessCredit.negate() : debitLessCredit;
            } else if (SUM.equals(line.type())) {
                value = sum(line.sumOf(), values);
            }
            if (value != null) {
                values.put(line.code(), value);
            }
            lines.add(new LineValue(line.code(), line.label(), line.type(), value));
        }
        final List<CheckResult> checks = new ArrayList<>();
        boolean passed = true;
        for (final Check check : definition.checks() == null ? List.<Check>of() : definition.checks()) {
            final BigDecimal left = sum(check.left(), values);
            final BigDecimal right = sum(check.right(), values);
            final BigDecimal difference = left.subtract(right);
            final boolean ok = difference.abs().compareTo(TOLERANCE) < 0;
            passed &= ok;
            checks.add(new CheckResult(check.name(), left, right, difference, ok));
        }
        return new Result(lines, checks, passed);
    }

    static boolean matches(final List<String> patterns, final String glCode) {
        for (final String pattern : patterns) {
            if (pattern.endsWith("*") ? glCode.startsWith(pattern.substring(0, pattern.length() - 1)) : glCode.equals(pattern)) {
                return true;
            }
        }
        return false;
    }

    private static BigDecimal sum(final List<String> terms, final Map<String, BigDecimal> values) {
        BigDecimal total = BigDecimal.ZERO;
        for (final String term : terms) {
            final BigDecimal value = values.getOrDefault(code(term), BigDecimal.ZERO);
            total = term.startsWith("-") ? total.subtract(value) : total.add(value);
        }
        return total;
    }

    private static String code(final String term) {
        return term.startsWith("-") ? term.substring(1) : term;
    }
}
