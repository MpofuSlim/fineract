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
package org.apache.fineract.accounting.reconciliation.service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** The pure rules of bank reconciliation (row 8): reading a CSV statement and matching lines to ledger entries. */
public final class ReconRules {

    public static final String BY_REFERENCE = "REFERENCE";
    public static final String BY_AMOUNT_AND_DATE = "AMOUNT_AND_DATE";
    public static final int MAX_LINES = 10_000;

    /**
     * A statement line as read: its value date, signed amount (positive: money into the account), reference,
     * description.
     */
    public record RawLine(LocalDate valueDate, BigDecimal amount, String reference, String description) {
    }

    /** A problem in a CSV statement, by line number (1 is the header). */
    public record CsvProblem(int lineNumber, String message) {
    }

    public record Csv(List<RawLine> lines, List<CsvProblem> problems) {
    }

    /** An unmatched statement line. */
    public record Line(Long id, LocalDate valueDate, BigDecimal amount, String reference) {
    }

    /**
     * An unmatched journal entry on the account, signed the way the bank sees it: a debit to the account is positive.
     */
    public record Entry(Long id, LocalDate date, BigDecimal amount, String reference, String transactionId) {
    }

    public record Pair(Long lineId, Long entryId, String by) {
    }

    private ReconRules() {}

    /**
     * A CSV statement: a header naming valueDate and amount (reference and description are optional, in any order),
     * then a line per transaction: valueDate as yyyy-MM-dd, amount as a plain number, negative for money out. Fields
     * may be quoted; a quote inside a quoted field is doubled.
     */
    public static Csv parseCsv(final String text) {
        final List<RawLine> lines = new ArrayList<>();
        final List<CsvProblem> problems = new ArrayList<>();
        final String[] rows = text == null ? new String[0] : text.replace("\r\n", "\n").replace('\r', '\n').split("\n");
        if (rows.length == 0 || rows[0].isBlank()) {
            problems.add(new CsvProblem(1, "The first line names the columns: valueDate,amount,reference,description."));
            return new Csv(lines, problems);
        }
        final List<String> header = fields(stripBom(rows[0]));
        final Map<String, Integer> at = new HashMap<>();
        for (int i = 0; i < header.size(); i++) {
            at.put(header.get(i).trim().toLowerCase(Locale.ROOT), i);
        }
        if (!at.containsKey("valuedate") || !at.containsKey("amount")) {
            problems.add(new CsvProblem(1, "The header must name valueDate and amount (reference and description are optional)."));
            return new Csv(lines, problems);
        }
        for (int r = 1; r < rows.length; r++) {
            if (rows[r].isBlank()) {
                continue;
            }
            if (lines.size() >= MAX_LINES) {
                problems.add(new CsvProblem(r + 1, "A statement has at most " + MAX_LINES + " lines."));
                break;
            }
            final List<String> f = fields(rows[r]);
            final LocalDate date;
            final BigDecimal amount;
            try {
                date = LocalDate.parse(field(f, at.get("valuedate")).trim());
            } catch (DateTimeParseException e) {
                problems.add(new CsvProblem(r + 1, "valueDate: yyyy-MM-dd."));
                continue;
            }
            try {
                amount = new BigDecimal(field(f, at.get("amount")).trim());
            } catch (NumberFormatException e) {
                problems.add(new CsvProblem(r + 1, "amount: a plain number such as -125.50, no thousands separators."));
                continue;
            }
            lines.add(new RawLine(date, amount, blankToNull(field(f, at.get("reference"))), blankToNull(field(f, at.get("description")))));
        }
        return new Csv(lines, problems);
    }

    private static String stripBom(final String s) {
        return s.startsWith("﻿") ? s.substring(1) : s;
    }

    private static String field(final List<String> fields, final Integer index) {
        return index == null || index >= fields.size() ? "" : fields.get(index);
    }

    private static String blankToNull(final String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    static List<String> fields(final String row) {
        final List<String> out = new ArrayList<>();
        final StringBuilder cur = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < row.length(); i++) {
            final char c = row.charAt(i);
            if (quoted) {
                if (c == '"' && i + 1 < row.length() && row.charAt(i + 1) == '"') {
                    cur.append('"');
                    i++;
                } else if (c == '"') {
                    quoted = false;
                } else {
                    cur.append(c);
                }
            } else if (c == '"') {
                quoted = true;
            } else if (c == ',') {
                out.add(cur.toString());
                cur.setLength(0);
            } else {
                cur.append(c);
            }
        }
        out.add(cur.toString());
        return out;
    }

    /**
     * Pairs lines with entries, one to one, only where the pairing is certain: first by reference (the line's reference
     * is the entry's reference or transaction id, and the amounts are equal), then by amount within a number of days. A
     * pair is made only when the line has exactly one candidate and the entry is a candidate of that line alone;
     * pairing frees the others, so the pass repeats until nothing changes. Ties are left to a person.
     */
    public static List<Pair> autoMatch(final List<Line> lines, final List<Entry> entries, final int toleranceDays) {
        final List<Pair> pairs = new ArrayList<>();
        final Set<Long> usedLines = new HashSet<>();
        final Set<Long> usedEntries = new HashSet<>();
        pass(lines, entries, usedLines, usedEntries, pairs, BY_REFERENCE,
                (l, e) -> l.reference() != null
                        && (l.reference().equalsIgnoreCase(trim(e.reference())) || l.reference().equalsIgnoreCase(trim(e.transactionId())))
                        && l.amount().compareTo(e.amount()) == 0);
        pass(lines, entries, usedLines, usedEntries, pairs, BY_AMOUNT_AND_DATE, (l, e) -> l.amount().compareTo(e.amount()) == 0
                && Math.abs(ChronoUnit.DAYS.between(l.valueDate(), e.date())) <= toleranceDays);
        return pairs;
    }

    private interface Candidate {

        boolean test(Line line, Entry entry);
    }

    private static void pass(final List<Line> lines, final List<Entry> entries, final Set<Long> usedLines, final Set<Long> usedEntries,
            final List<Pair> pairs, final String by, final Candidate candidate) {
        boolean changed = true;
        while (changed) {
            changed = false;
            final Map<Long, List<Long>> byLine = new HashMap<>();
            final Map<Long, Integer> lineCountByEntry = new HashMap<>();
            for (final Line l : lines) {
                if (usedLines.contains(l.id())) {
                    continue;
                }
                final List<Long> found = new ArrayList<>();
                for (final Entry e : entries) {
                    if (!usedEntries.contains(e.id()) && candidate.test(l, e)) {
                        found.add(e.id());
                        lineCountByEntry.merge(e.id(), 1, Integer::sum);
                    }
                }
                byLine.put(l.id(), found);
            }
            for (final Line l : lines) {
                final List<Long> found = byLine.get(l.id());
                if (found != null && found.size() == 1 && lineCountByEntry.get(found.get(0)) == 1 && !usedEntries.contains(found.get(0))) {
                    pairs.add(new Pair(l.id(), found.get(0), by));
                    usedLines.add(l.id());
                    usedEntries.add(found.get(0));
                    changed = true;
                }
            }
        }
    }

    private static String trim(final String s) {
        return s == null ? null : s.trim();
    }
}
