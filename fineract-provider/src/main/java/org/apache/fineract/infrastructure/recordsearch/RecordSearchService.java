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
package org.apache.fineract.infrastructure.recordsearch;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.EnumSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.infrastructure.recordsearch.RecordSearchCatalog.Entity;
import org.apache.fineract.infrastructure.recordsearch.RecordSearchCatalog.Field;
import org.apache.fineract.infrastructure.recordsearch.RecordSearchCatalog.FieldType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * One typed search over clients, loans, savings and deposit accounts, their transactions and the journal. A request
 * names filters (field, operator, values), one sort, the fields to return and a page size of up to 1,000, and pages on
 * with a cursor: keyset paging on the sort field and the id, so a page costs the same however deep it is and rows
 * written meanwhile neither repeat nor go missing. Every field is typed: a value that is not a number, a date or one of
 * the operators the field's type takes is refused with what was wrong and where. A user sees rows of their own office
 * and the offices under it.
 */
@Service
@RequiredArgsConstructor
public class RecordSearchService {

    public static final int MAX_LIMIT = 1000;
    static final int DEFAULT_LIMIT = 50;
    static final int MAX_FILTERS = 20;
    static final int MAX_IN_VALUES = 100;
    private static final String RESOURCE = "recordsearch";
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().serializeNulls().create();

    public enum Operator {
        EQUALS, DIFFERENT_THAN, MORE_THAN, MORE_THAN_OR_EQUAL, LESS_THAN, LESS_THAN_OR_EQUAL, BETWEEN, IN, STARTS_WITH, CONTAINS, LAST_DAYS, EMPTY, NOT_EMPTY
    }

    private static final Set<Operator> COMPARABLE = EnumSet.of(Operator.EQUALS, Operator.DIFFERENT_THAN, Operator.MORE_THAN,
            Operator.MORE_THAN_OR_EQUAL, Operator.LESS_THAN, Operator.LESS_THAN_OR_EQUAL, Operator.BETWEEN, Operator.IN, Operator.EMPTY,
            Operator.NOT_EMPTY);

    /** The operators a field of each type takes. */
    public static Set<Operator> operators(final FieldType type) {
        return switch (type) {
            case TEXT -> EnumSet.of(Operator.EQUALS, Operator.DIFFERENT_THAN, Operator.STARTS_WITH, Operator.CONTAINS, Operator.IN,
                    Operator.EMPTY, Operator.NOT_EMPTY);
            case ID, INTEGER, NUMBER -> COMPARABLE;
            case DATE, DATETIME -> {
                final Set<Operator> dates = EnumSet.copyOf(COMPARABLE);
                dates.add(Operator.LAST_DAYS);
                yield dates;
            }
            case BOOLEAN -> EnumSet.of(Operator.EQUALS, Operator.EMPTY, Operator.NOT_EMPTY);
        };
    }

    /** A parsed request, ready to run: the page query, the count query, what to return and how to page on. */
    record Plan(Entity entity, String sql, List<Object> params, String countSql, List<Object> countParams, List<Field> projection,
            Field sort, boolean descending, int limit, boolean withTotal, String queryHash) {
    }

    private final JdbcTemplate jdbcTemplate;

    public Map<String, Object> search(final Entity entity, final String body, final String officeHierarchy, final LocalDate today) {
        final Plan plan = plan(entity, body, officeHierarchy, today);
        final List<Object[]> rows = new ArrayList<>();
        this.jdbcTemplate.query(plan.sql(), rs -> {
            rows.add(row(rs, plan));
        }, plan.params().toArray());
        final boolean hasMore = rows.size() > plan.limit();
        final List<Map<String, Object>> items = new ArrayList<>();
        for (int i = 0; i < Math.min(rows.size(), plan.limit()); i++) {
            final Object[] row = rows.get(i);
            final Map<String, Object> item = new LinkedHashMap<>();
            for (int f = 0; f < plan.projection().size(); f++) {
                item.put(plan.projection().get(f).name(), row[f]);
            }
            items.add(item);
        }
        final Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("entity", entity.name());
        answer.put("count", items.size());
        answer.put("hasMore", hasMore);
        if (hasMore) {
            final Object[] last = rows.get(plan.limit() - 1);
            final int n = plan.projection().size();
            answer.put("nextCursor", cursor(plan.queryHash(), (Long) last[n + 1], (String) last[n]));
        } else {
            answer.put("nextCursor", null);
        }
        if (plan.withTotal()) {
            answer.put("total", this.jdbcTemplate.queryForObject(plan.countSql(), Long.class, plan.countParams().toArray()));
        }
        answer.put("items", items);
        return answer;
    }

    public String searchJson(final Entity entity, final String body, final String officeHierarchy, final LocalDate today) {
        return GSON.toJson(search(entity, body, officeHierarchy, today));
    }

    /** The projected values, then the sort value as cursor text, then the id. */
    private static Object[] row(final ResultSet rs, final Plan plan) throws SQLException {
        final int n = plan.projection().size();
        final Object[] row = new Object[n + 2];
        for (int i = 0; i < n; i++) {
            row[i] = value(rs, "f" + i, plan.projection().get(i).type());
        }
        final Object sort = value(rs, "s_", plan.sort().type());
        row[n] = String.valueOf(sort);
        row[n + 1] = rs.getLong("i_");
        return row;
    }

    private static Object value(final ResultSet rs, final String column, final FieldType type) throws SQLException {
        final Object value = switch (type) {
            case ID, INTEGER -> {
                final long v = rs.getLong(column);
                yield rs.wasNull() ? null : v;
            }
            case NUMBER -> {
                final BigDecimal v = rs.getBigDecimal(column);
                yield v == null ? null : v.signum() == 0 ? "0" : v.stripTrailingZeros().toPlainString();
            }
            case DATE -> {
                final LocalDate v = rs.getObject(column, LocalDate.class);
                yield v == null ? null : v.toString();
            }
            case DATETIME -> {
                final Object v = rs.getObject(column);
                yield v == null ? null : utc(v);
            }
            case BOOLEAN -> {
                final boolean v = rs.getBoolean(column);
                yield rs.wasNull() ? null : v;
            }
            case TEXT -> rs.getString(column);
        };
        return value;
    }

    // ---- planning
    // -----------------------------------------------------------------------------------------------------

    static Plan plan(final Entity entity, final String body, final String officeHierarchy, final LocalDate today) {
        final List<ApiParameterError> errors = new ArrayList<>();
        final JsonObject request = parse(body, errors);
        final StringBuilder where = new StringBuilder(" where o.hierarchy like ?");
        final List<Object> params = new ArrayList<>();
        params.add(officeHierarchy + "%");
        final List<Object> canonical = new ArrayList<>();

        final JsonArray filters = request.has("filters") && request.get("filters").isJsonArray() ? request.getAsJsonArray("filters")
                : new JsonArray();
        if (request.has("filters") && !request.get("filters").isJsonArray()) {
            errors.add(error("filters", "not.a.list", "filters must be a list."));
        }
        if (filters.size() > MAX_FILTERS) {
            errors.add(error("filters", "too.many", "At most " + MAX_FILTERS + " filters."));
        }
        for (int i = 0; i < filters.size() && i < MAX_FILTERS; i++) {
            filter(entity, filters.get(i), "filters[" + i + "]", today, where, params, canonical, errors);
        }

        Field sort = entity.field("id").orElseThrow();
        boolean descending = false;
        if (request.has("sort") && !request.get("sort").isJsonNull()) {
            final JsonElement sortElement = request.get("sort");
            if (!sortElement.isJsonObject()) {
                errors.add(error("sort", "invalid", "sort must be an object: {\"field\": ..., \"order\": \"ASC\" or \"DESC\"}."));
            } else {
                final String sortName = text(sortElement.getAsJsonObject(), "field");
                final Field named = sortName == null ? null : entity.field(sortName).orElse(null);
                if (named == null) {
                    errors.add(error("sort.field", "unknown", "Sort by one of the sortable fields of " + entity.name() + ".", sortName));
                } else if (!named.sortable()) {
                    errors.add(error("sort.field", "not.sortable", sortName + " cannot be sorted by.", sortName));
                } else {
                    sort = named;
                }
                final String order = text(sortElement.getAsJsonObject(), "order");
                if (order != null && !order.equalsIgnoreCase("ASC") && !order.equalsIgnoreCase("DESC")) {
                    errors.add(error("sort.order", "invalid", "order is ASC or DESC.", order));
                }
                descending = "DESC".equalsIgnoreCase(order);
            }
        }

        final List<Field> projection = new ArrayList<>();
        if (request.has("fields") && !request.get("fields").isJsonNull()) {
            if (!request.get("fields").isJsonArray() || request.getAsJsonArray("fields").isEmpty()) {
                errors.add(error("fields", "invalid", "fields must be a non-empty list of field names."));
            } else {
                for (final JsonElement name : request.getAsJsonArray("fields")) {
                    final String fieldName = name.isJsonPrimitive() ? name.getAsString() : null;
                    final Field field = fieldName == null ? null : entity.field(fieldName).orElse(null);
                    if (field == null) {
                        errors.add(error("fields", "unknown", "No field " + fieldName + " on " + entity.name() + ".", fieldName));
                    } else if (!projection.contains(field)) {
                        projection.add(field);
                    }
                }
            }
        } else {
            projection.addAll(entity.fields());
        }

        int limit = DEFAULT_LIMIT;
        if (request.has("limit") && !request.get("limit").isJsonNull()) {
            final Long asked = whole(request.get("limit"));
            if (asked == null || asked < 1 || asked > MAX_LIMIT) {
                errors.add(
                        error("limit", "invalid", "limit is a whole number from 1 to " + MAX_LIMIT + ".", request.get("limit").toString()));
            } else {
                limit = asked.intValue();
            }
        }
        final boolean withTotal = request.has("withTotal") && request.get("withTotal").isJsonPrimitive()
                && request.get("withTotal").getAsBoolean();

        final Map<String, Object> shape = new LinkedHashMap<>();
        shape.put("entity", entity.name());
        shape.put("filters", canonical);
        shape.put("sort", sort.name());
        shape.put("descending", descending);
        final String queryHash = sha256(GSON.toJson(shape)).substring(0, 16);

        final String sortExpr = sortExpression(sort);
        final List<Object> pageParams = new ArrayList<>(params);
        final StringBuilder page = new StringBuilder(where);
        if (request.has("cursor") && !request.get("cursor").isJsonNull()) {
            final String cursor = request.get("cursor").isJsonPrimitive() ? request.get("cursor").getAsString() : null;
            final String[] parts = cursor == null ? null : decodeCursor(cursor);
            if (parts == null) {
                errors.add(error("cursor", "invalid", "The cursor is not one this search gave."));
            } else if (!parts[0].equals(queryHash)) {
                errors.add(error("cursor", "other.search",
                        "The cursor belongs to a search with other filters or another sort: start again without it."));
            } else {
                try {
                    final Object after = bind(sort.type(), parts[2]);
                    final long afterId = Long.parseLong(parts[1]);
                    final String cmp = descending ? "<" : ">";
                    if (sort.name().equals("id")) {
                        page.append(" and ").append(entity.id()).append(' ').append(cmp).append(" ?");
                        pageParams.add(afterId);
                    } else {
                        page.append(" and (").append(sortExpr).append(' ').append(cmp).append(" ? or (").append(sortExpr)
                                .append(" = ? and ").append(entity.id()).append(' ').append(cmp).append(" ?))");
                        pageParams.add(after);
                        pageParams.add(after);
                        pageParams.add(afterId);
                    }
                } catch (RuntimeException e) {
                    errors.add(error("cursor", "invalid", "The cursor is not one this search gave."));
                }
            }
        }

        if (!errors.isEmpty()) {
            throw new PlatformApiDataValidationException("validation.msg.validation.errors.exist", "Validation errors exist.", errors);
        }

        final StringBuilder select = new StringBuilder("select ");
        for (int i = 0; i < projection.size(); i++) {
            select.append(projection.get(i).sql()).append(" as f").append(i).append(", ");
        }
        select.append(sortExpr).append(" as s_, ").append(entity.id()).append(" as i_ from ").append(entity.from());
        final String direction = descending ? " desc" : " asc";
        final String sql = select + page.toString() + " order by " + sortExpr + direction + ", " + entity.id() + direction + " limit ?";
        pageParams.add(limit + 1);
        final String countSql = "select count(*) from " + entity.from() + where;
        return new Plan(entity, sql, pageParams, countSql, params, projection, sort, descending, limit, withTotal, queryHash);
    }

    private static void filter(final Entity entity, final JsonElement element, final String at, final LocalDate today,
            final StringBuilder where, final List<Object> params, final List<Object> canonical, final List<ApiParameterError> errors) {
        if (!element.isJsonObject()) {
            errors.add(error(at, "invalid", "A filter is an object: {\"field\": ..., \"operator\": ..., \"value\": ...}."));
            return;
        }
        final JsonObject filter = element.getAsJsonObject();
        final String name = text(filter, "field");
        final Field field = name == null ? null : entity.field(name).orElse(null);
        if (field == null) {
            errors.add(error(at + ".field", "unknown", "No field " + name + " on " + entity.name() + ".", name));
            return;
        }
        final String operatorName = text(filter, "operator");
        final Operator operator;
        try {
            operator = Operator.valueOf(operatorName == null ? "" : operatorName.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            errors.add(error(at + ".operator", "unknown", "operator is one of " + operators(field.type()) + ".", operatorName));
            return;
        }
        if (!operators(field.type()).contains(operator)) {
            errors.add(error(at + ".operator", "not.for.type", name + " is " + field.type() + " and takes " + operators(field.type()) + ".",
                    operatorName));
            return;
        }
        final String expr = field.sql();
        final List<String> raw = new ArrayList<>();
        try {
            switch (operator) {
                case EMPTY -> where.append(
                        field.type() == FieldType.TEXT ? " and (" + expr + " is null or " + expr + " = '')" : " and " + expr + " is null");
                case NOT_EMPTY -> where.append(field.type() == FieldType.TEXT ? " and (" + expr + " is not null and " + expr + " <> '')"
                        : " and " + expr + " is not null");
                case IN -> {
                    final JsonElement values = filter.get("values");
                    if (values == null || !values.isJsonArray() || values.getAsJsonArray().isEmpty()
                            || values.getAsJsonArray().size() > MAX_IN_VALUES) {
                        errors.add(error(at + ".values", "invalid", "IN takes values: a list of 1 to " + MAX_IN_VALUES + "."));
                        return;
                    }
                    final List<String> marks = new ArrayList<>();
                    for (final JsonElement value : values.getAsJsonArray()) {
                        final String text = scalar(value);
                        raw.add(text);
                        params.add(field.type() == FieldType.TEXT ? lower(text) : bind(field.type(), text));
                        marks.add("?");
                    }
                    where.append(" and ").append(field.type() == FieldType.TEXT ? "lower(" + expr + ")" : expr).append(" in (")
                            .append(String.join(", ", marks)).append(')');
                }
                case LAST_DAYS -> {
                    final String text = required(filter, "value", at, errors);
                    if (text == null) {
                        return;
                    }
                    raw.add(text);
                    final Long days = whole(new JsonPrimitive(text));
                    if (days == null || days < 0 || days > 36_600) {
                        errors.add(error(at + ".value", "invalid", "LAST_DAYS takes a whole number of days.", text));
                        return;
                    }
                    final LocalDate from = today.minusDays(days);
                    if (field.type() == FieldType.DATE) {
                        where.append(" and ").append(expr).append(" >= ? and ").append(expr).append(" <= ?");
                        params.add(from);
                        params.add(today);
                    } else {
                        where.append(" and ").append(expr).append(" >= ? and ").append(expr).append(" < ?");
                        params.add(at(from.atStartOfDay()));
                        params.add(at(today.plusDays(1).atStartOfDay()));
                    }
                }
                case BETWEEN -> {
                    final String low = required(filter, "value", at, errors);
                    final String high = required(filter, "secondValue", at, errors);
                    if (low == null || high == null) {
                        return;
                    }
                    raw.add(low);
                    raw.add(high);
                    if (field.type() == FieldType.DATETIME) {
                        where.append(" and ").append(expr).append(" >= ? and ").append(expr).append(isDateOnly(high) ? " < ?" : " <= ?");
                        params.add(at(startOf(low)));
                        params.add(at(isDateOnly(high) ? startOf(high).plusDays(1) : startOf(high)));
                    } else {
                        where.append(" and ").append(expr).append(" between ? and ?");
                        params.add(bind(field.type(), low));
                        params.add(bind(field.type(), high));
                    }
                }
                default -> {
                    final String text = required(filter, "value", at, errors);
                    if (text == null) {
                        return;
                    }
                    raw.add(text);
                    compare(field, operator, text, where, params);
                }
            }
        } catch (IllegalArgumentException | DateTimeParseException | ArithmeticException e) {
            errors.add(error(at + ".value", "invalid", name + " is " + field.type() + ": " + expected(field.type()) + ".",
                    String.join(", ", raw)));
            return;
        }
        final Map<String, Object> shape = new LinkedHashMap<>();
        shape.put("field", name);
        shape.put("operator", operator.name());
        shape.put("values", raw);
        canonical.add(shape);
    }

    private static void compare(final Field field, final Operator operator, final String text, final StringBuilder where,
            final List<Object> params) {
        final String expr = field.sql();
        if (field.type() == FieldType.TEXT) {
            switch (operator) {
                case EQUALS -> {
                    where.append(" and lower(").append(expr).append(") = ?");
                    params.add(lower(text));
                }
                case DIFFERENT_THAN -> {
                    where.append(" and (").append(expr).append(" is null or lower(").append(expr).append(") <> ?)");
                    params.add(lower(text));
                }
                case STARTS_WITH -> {
                    where.append(" and lower(").append(expr).append(") like ? escape '!'");
                    params.add(likeEscape(lower(text)) + "%");
                }
                case CONTAINS -> {
                    where.append(" and lower(").append(expr).append(") like ? escape '!'");
                    params.add("%" + likeEscape(lower(text)) + "%");
                }
                default -> throw new IllegalArgumentException(operator.name());
            }
            return;
        }
        if (field.type() == FieldType.DATETIME && isDateOnly(text)) {
            // a day, against a time: the whole day
            final OffsetDateTime start = at(startOf(text));
            final OffsetDateTime next = start.plusDays(1);
            switch (operator) {
                case EQUALS -> range(where, params, expr, " >= ?", start, " < ?", next);
                case DIFFERENT_THAN -> {
                    where.append(" and (").append(expr).append(" is null or ").append(expr).append(" < ? or ").append(expr)
                            .append(" >= ?)");
                    params.add(start);
                    params.add(next);
                }
                case MORE_THAN -> one(where, params, expr, " >= ?", next);
                case MORE_THAN_OR_EQUAL -> one(where, params, expr, " >= ?", start);
                case LESS_THAN -> one(where, params, expr, " < ?", start);
                case LESS_THAN_OR_EQUAL -> one(where, params, expr, " < ?", next);
                default -> throw new IllegalArgumentException(operator.name());
            }
            return;
        }
        final Object value = bind(field.type(), text);
        switch (operator) {
            case EQUALS -> one(where, params, expr, " = ?", value);
            case DIFFERENT_THAN -> {
                where.append(" and (").append(expr).append(" is null or ").append(expr).append(" <> ?)");
                params.add(value);
            }
            case MORE_THAN -> one(where, params, expr, " > ?", value);
            case MORE_THAN_OR_EQUAL -> one(where, params, expr, " >= ?", value);
            case LESS_THAN -> one(where, params, expr, " < ?", value);
            case LESS_THAN_OR_EQUAL -> one(where, params, expr, " <= ?", value);
            default -> throw new IllegalArgumentException(operator.name());
        }
    }

    private static void one(final StringBuilder where, final List<Object> params, final String expr, final String test,
            final Object value) {
        where.append(" and ").append(expr).append(test);
        params.add(value);
    }

    private static void range(final StringBuilder where, final List<Object> params, final String expr, final String low, final Object from,
            final String high, final Object to) {
        where.append(" and ").append(expr).append(low).append(" and ").append(expr).append(high);
        params.add(from);
        params.add(to);
    }

    /** A sort that never meets a null: a missing value sorts first, the same on every page. */
    static String sortExpression(final Field field) {
        return switch (field.type()) {
            case TEXT -> "coalesce(" + field.sql() + ", '')";
            case ID, INTEGER, NUMBER -> "coalesce(" + field.sql() + ", -999999999999999)";
            case DATE -> "coalesce(" + field.sql() + ", date '1900-01-01')";
            case DATETIME -> "coalesce(" + field.sql() + ", timestamp '1900-01-01 00:00:00')";
            case BOOLEAN -> field.sql();
        };
    }

    /** A value as the database is asked for it. Throws IllegalArgumentException or DateTimeParseException. */
    static Object bind(final FieldType type, final String text) {
        return switch (type) {
            case TEXT -> text;
            case ID, INTEGER -> new BigDecimal(text.trim()).longValueExact();
            case NUMBER -> new BigDecimal(text.trim());
            case DATE -> LocalDate.parse(text.trim());
            case DATETIME -> at(startOf(text));
            case BOOLEAN -> {
                final String b = text.trim().toLowerCase(Locale.ROOT);
                if (!b.equals("true") && !b.equals("false")) {
                    throw new IllegalArgumentException(text);
                }
                yield Boolean.valueOf(b);
            }
        };
    }

    private static String expected(final FieldType type) {
        return switch (type) {
            case TEXT -> "any text";
            case ID, INTEGER -> "a whole number";
            case NUMBER -> "a number, such as 1500.50";
            case DATE -> "a date, yyyy-MM-dd";
            case DATETIME -> "a date (yyyy-MM-dd) or a UTC date and time (yyyy-MM-ddTHH:mm:ss)";
            case BOOLEAN -> "true or false";
        };
    }

    private static boolean isDateOnly(final String text) {
        return text.trim().length() == 10;
    }

    /** A UTC time from yyyy-MM-dd (its start), yyyy-MM-ddTHH:mm[:ss[.fraction]], or the same with Z or an offset. */
    private static LocalDateTime startOf(final String text) {
        final String t = text.trim();
        if (isDateOnly(t)) {
            return LocalDate.parse(t).atStartOfDay();
        }
        if (t.endsWith("Z") || t.lastIndexOf('+') > 10 || t.lastIndexOf('-') > 10) {
            return OffsetDateTime.parse(t).withOffsetSameInstant(ZoneOffset.UTC).toLocalDateTime();
        }
        return LocalDateTime.parse(t);
    }

    private static OffsetDateTime at(final LocalDateTime utc) {
        return utc.atOffset(ZoneOffset.UTC);
    }

    /** A stored time as an ISO instant in UTC, e.g. 2026-12-09T09:04:44.123456Z. */
    static String utc(final Object value) {
        if (value instanceof OffsetDateTime time) {
            return time.withOffsetSameInstant(ZoneOffset.UTC).toString();
        }
        if (value instanceof java.sql.Timestamp time) {
            return time.toInstant().atOffset(ZoneOffset.UTC).toString();
        }
        if (value instanceof LocalDateTime time) {
            return time.atOffset(ZoneOffset.UTC).toString();
        }
        return value.toString();
    }

    static String likeEscape(final String text) {
        return text.replace("!", "!!").replace("%", "!%").replace("_", "!_");
    }

    private static String lower(final String text) {
        return text.toLowerCase(Locale.ROOT);
    }

    // ---- cursors
    // ------------------------------------------------------------------------------------------------------

    static String cursor(final String queryHash, final long lastId, final String lastSort) {
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(("v1|" + queryHash + "|" + lastId + "|" + lastSort).getBytes(StandardCharsets.UTF_8));
    }

    /** [queryHash, lastId, lastSort], or null when it is not a cursor. */
    static String[] decodeCursor(final String cursor) {
        try {
            final String text = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
            final String[] parts = text.split("\\|", 4);
            if (parts.length != 4 || !parts[0].equals("v1")) {
                return null;
            }
            Long.parseLong(parts[2]);
            return new String[] { parts[1], parts[2], parts[3] };
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    // ---- JSON helpers
    // -------------------------------------------------------------------------------------------------

    private static JsonObject parse(final String body, final List<ApiParameterError> errors) {
        if (body == null || body.isBlank()) {
            return new JsonObject();
        }
        try {
            final JsonElement element = JsonParser.parseString(body);
            if (element.isJsonObject()) {
                for (final String key : element.getAsJsonObject().keySet()) {
                    if (!Set.of("filters", "sort", "fields", "limit", "cursor", "withTotal").contains(key)) {
                        errors.add(error(key, "unsupported", "Unknown parameter " + key + ".", key));
                    }
                }
                return element.getAsJsonObject();
            }
        } catch (RuntimeException e) {
            // reported below
        }
        errors.add(error("body", "invalid", "The body is a JSON object: filters, sort, fields, limit, cursor, withTotal."));
        return new JsonObject();
    }

    private static String text(final JsonObject object, final String name) {
        final JsonElement element = object.get(name);
        return element == null || element.isJsonNull() || !element.isJsonPrimitive() ? null : element.getAsString();
    }

    private static String required(final JsonObject filter, final String name, final String at, final List<ApiParameterError> errors) {
        final JsonElement element = filter.get(name);
        if (element == null || element.isJsonNull() || !element.isJsonPrimitive()) {
            errors.add(error(at + "." + name, "required", "This operator needs " + name + "."));
            return null;
        }
        return element.getAsString();
    }

    private static String scalar(final JsonElement element) {
        if (element == null || element.isJsonNull() || !element.isJsonPrimitive()) {
            throw new IllegalArgumentException("not a value");
        }
        return element.getAsString();
    }

    private static Long whole(final JsonElement element) {
        try {
            return element != null && element.isJsonPrimitive() ? new BigDecimal(element.getAsString().trim()).longValueExact() : null;
        } catch (NumberFormatException | ArithmeticException e) {
            return null;
        }
    }

    private static ApiParameterError error(final String parameter, final String reason, final String message, final Object... args) {
        return ApiParameterError.parameterError("validation.msg." + RESOURCE + "." + parameter.replaceAll("\\[\\d+]", "") + "." + reason,
                message, parameter, args);
    }

    static String sha256(final String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
