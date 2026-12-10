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
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Lays out a report's rows the way a user saved it (row 280): which columns, in what order and under what headings,
 * sorted, grouped with a subtotal after each group, and a grand total. The report's SQL is untouched: the layout works
 * on what the report returns.
 */
public final class ReportLayoutRenderer {

    public static final String DATA = "DATA";
    public static final String SUBTOTAL = "SUBTOTAL";
    public static final String TOTAL = "TOTAL";

    public record Column(String name, String label) {
    }

    public record SortKey(String column, boolean descending) {
    }

    /** columns empty = every column of the report, in its order. */
    public record Layout(List<Column> columns, List<String> groupBy, List<String> subtotals, List<SortKey> sort, boolean grandTotal) {
    }

    /** level: 0 for data and the grand total, the group's depth (1 = outermost) for a subtotal. */
    public record Row(String type, int level, String label, List<Object> values) {
    }

    public record Rendered(List<String> columns, List<Row> rows) {
    }

    private ReportLayoutRenderer() {}

    /** The report columns a layout names that the report does not have, in the order named. */
    static List<String> unknownColumns(final List<String> reportColumns, final Layout layout) {
        final Set<String> named = new LinkedHashSet<>();
        layout.columns().forEach(column -> named.add(column.name()));
        named.addAll(layout.groupBy());
        named.addAll(layout.subtotals());
        layout.sort().forEach(key -> named.add(key.column()));
        return named.stream().filter(name -> !reportColumns.contains(name)).toList();
    }

    static Rendered render(final List<String> reportColumns, final List<List<Object>> reportRows, final Layout layout) {
        final List<String> unknown = unknownColumns(reportColumns, layout);
        if (!unknown.isEmpty()) {
            throw new IllegalArgumentException("The report has no column " + String.join(", ", unknown) + ".");
        }
        final List<Column> columns = layout.columns().isEmpty() ? reportColumns.stream().map(name -> new Column(name, null)).toList()
                : layout.columns();
        final int[] picked = columns.stream().mapToInt(column -> reportColumns.indexOf(column.name())).toArray();
        final List<String> labels = columns.stream().map(c -> c.label() == null || c.label().isBlank() ? c.name() : c.label()).toList();
        final int[] groups = layout.groupBy().stream().mapToInt(reportColumns::indexOf).toArray();
        final int[] sums = layout.subtotals().stream().mapToInt(reportColumns::indexOf).toArray();

        Comparator<List<Object>> order = (a, b) -> 0;
        for (final int g : groups) {
            order = order.thenComparing((a, b) -> compare(a.get(g), b.get(g)));
        }
        for (final SortKey key : layout.sort()) {
            final int i = reportColumns.indexOf(key.column());
            final Comparator<List<Object>> byKey = (a, b) -> compare(a.get(i), b.get(i));
            order = order.thenComparing(key.descending() ? byKey.reversed() : byKey);
        }
        final List<List<Object>> sorted = new ArrayList<>(reportRows);
        sorted.sort(order);

        final List<Row> out = new ArrayList<>();
        final List<Map<Integer, BigDecimal>> levelSums = new ArrayList<>();
        for (int level = 0; level < groups.length; level++) {
            levelSums.add(new HashMap<>());
        }
        final Map<Integer, BigDecimal> totals = new HashMap<>();
        List<Object> current = null;
        for (final List<Object> row : sorted) {
            if (current != null) {
                int changed = -1;
                for (int level = 0; level < groups.length; level++) {
                    if (!Objects.equals(text(current.get(groups[level])), text(row.get(groups[level])))) {
                        changed = level;
                        break;
                    }
                }
                if (changed >= 0) {
                    for (int level = groups.length - 1; level >= changed; level--) {
                        out.add(subtotal(level, current, groups, levelSums.get(level), picked));
                        levelSums.get(level).clear();
                    }
                }
            }
            out.add(new Row(DATA, 0, null, pick(row, picked)));
            for (final int s : sums) {
                final BigDecimal value = number(row.get(s));
                for (final Map<Integer, BigDecimal> level : levelSums) {
                    level.merge(s, value, BigDecimal::add);
                }
                totals.merge(s, value, BigDecimal::add);
            }
            current = row;
        }
        if (current != null) {
            for (int level = groups.length - 1; level >= 0; level--) {
                out.add(subtotal(level, current, groups, levelSums.get(level), picked));
            }
        }
        if (layout.grandTotal()) {
            final List<Object> values = new ArrayList<>();
            for (final int p : picked) {
                values.add(totals.containsKey(p) ? totals.get(p) : null);
            }
            for (int i = 0; i < picked.length; i++) {
                if (contains(sums, picked[i]) && values.get(i) == null) {
                    values.set(i, BigDecimal.ZERO);
                }
            }
            out.add(new Row(TOTAL, 0, "Total", values));
        }
        return new Rendered(labels, out);
    }

    private static Row subtotal(final int level, final List<Object> groupRow, final int[] groups, final Map<Integer, BigDecimal> sums,
            final int[] picked) {
        final List<Object> values = new ArrayList<>();
        for (final int p : picked) {
            boolean isGroupColumn = false;
            for (int l = 0; l <= level; l++) {
                if (groups[l] == p) {
                    isGroupColumn = true;
                }
            }
            if (isGroupColumn) {
                values.add(groupRow.get(p));
            } else if (sums.containsKey(p)) {
                values.add(sums.get(p));
            } else {
                values.add(null);
            }
        }
        return new Row(SUBTOTAL, level + 1, "Subtotal " + text(groupRow.get(groups[level])), values);
    }

    private static List<Object> pick(final List<Object> row, final int[] picked) {
        final List<Object> values = new ArrayList<>(picked.length);
        for (final int p : picked) {
            values.add(row.get(p));
        }
        return values;
    }

    private static boolean contains(final int[] values, final int value) {
        for (final int v : values) {
            if (v == value) {
                return true;
            }
        }
        return false;
    }

    /** Numbers compare as numbers, everything else as text ignoring case; empty first. */
    static int compare(final Object a, final Object b) {
        final String ta = text(a);
        final String tb = text(b);
        if (ta == null || tb == null) {
            return ta == null ? tb == null ? 0 : -1 : 1;
        }
        final BigDecimal na = parse(ta);
        final BigDecimal nb = parse(tb);
        if (na != null && nb != null) {
            return na.compareTo(nb);
        }
        return ta.toLowerCase(Locale.ROOT).compareTo(tb.toLowerCase(Locale.ROOT));
    }

    private static String text(final Object value) {
        if (value == null) {
            return null;
        }
        final String text = value.toString().trim();
        return text.isEmpty() ? null : text;
    }

    /** A subtotal column's value as a number; empty or not a number counts as nothing. */
    static BigDecimal number(final Object value) {
        if (value instanceof BigDecimal decimal) {
            return decimal;
        }
        if (value instanceof Number n) {
            return new BigDecimal(n.toString());
        }
        final BigDecimal parsed = parse(text(value));
        return parsed == null ? BigDecimal.ZERO : parsed;
    }

    private static BigDecimal parse(final String text) {
        if (text == null) {
            return null;
        }
        try {
            return new BigDecimal(text.replace(",", ""));
        } catch (final NumberFormatException e) {
            return null;
        }
    }
}
