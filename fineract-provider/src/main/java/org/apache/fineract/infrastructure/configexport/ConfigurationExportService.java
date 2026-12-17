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
package org.apache.fineract.infrastructure.configexport;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.ResultSetMetaData;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.TemporalAccessor;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.apache.fineract.infrastructure.core.service.database.DatabaseTypeResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Configuration as data: the products, charges, chart of accounts, codes, roles, settings and rules a cell is set up
 * with, exported as one document and compared with another cell's. Every id is replaced by the natural key of what it
 * points to (a product's short name, a GL code, a charge's name, a code value), found from the database's own foreign
 * keys, so the same setup reads the same in every cell. A reference to a table with no natural key is left out of the
 * row and listed. Never exported: users, passwords, external service credentials, hook URLs and secrets, or any client
 * or account data.
 *
 * The comparison says, for each section, what the other cell has that this one lacks, what this one has that the other
 * lacks, and, field by field, what differs. Applying a difference is left to the API, where maker-checker and posting
 * limits hold: a bulk import into a live core would bypass both.
 */
@Service
@RequiredArgsConstructor
public class ConfigurationExportService {

    static final int FORMAT_VERSION = 1;

    /** What a reference to each table is written as. */
    static final Map<String, String> NATURAL_KEYS = Map.ofEntries(Map.entry("m_office", "name"), Map.entry("m_code", "code_name"),
            Map.entry("m_code_value", "code_value"), Map.entry("acc_gl_account", "gl_code"), Map.entry("m_charge", "name"),
            Map.entry("m_product_loan", "short_name"), Map.entry("m_savings_product", "short_name"), Map.entry("m_payment_type", "value"),
            Map.entry("m_role", "name"), Map.entry("m_permission", "code"), Map.entry("m_fund", "name"), Map.entry("m_tax_group", "name"),
            Map.entry("m_appuser", "username"), Map.entry("m_delinquency_bucket", "name"), Map.entry("m_floating_rates", "name"),
            Map.entry("m_currency", "code"), Map.entry("m_organisation_currency", "code"), Map.entry("m_share_product", "short_name"));

    /** The product table an accounting mapping's product id names, by product type (loan, savings, shares). */
    private static final Map<Integer, String> PRODUCT_TABLES = Map.of(1, "m_product_loan", 2, "m_savings_product", 4, "m_share_product");

    /** Columns that say who or when, or are derived: they differ between cells by nature. */
    static final Set<String> SKIPPED = Set.of("id", "hierarchy", "created_by", "createdby_id", "created_date", "created_on_utc",
            "lastmodifiedby_id", "lastmodified_date", "last_modified_by", "last_modified_on_utc", "updated_by", "updated_at", "version");

    /** A section: its rows' table, the columns that identify a row, and, when not every column, the ones exported. */
    record Section(String name, String table, List<String> key, List<String> only) {

        Section(final String name, final String table, final List<String> key) {
            this(name, table, key, null);
        }
    }

    static final List<Section> SECTIONS = List.of(new Section("currencies", "m_organisation_currency", List.of("code")),
            new Section("offices", "m_office", List.of("name")), new Section("codes", "m_code", List.of("code_name")),
            new Section("codeValues", "m_code_value", List.of("code_id", "code_value")),
            new Section("paymentTypes", "m_payment_type", List.of("value")), new Section("funds", "m_fund", List.of("name")),
            new Section("glAccounts", "acc_gl_account", List.of("gl_code")), new Section("charges", "m_charge", List.of("name")),
            new Section("loanProducts", "m_product_loan", List.of("short_name")),
            new Section("loanProductCharges", "m_product_loan_charge", List.of("product_loan_id", "charge_id")),
            new Section("savingsProducts", "m_savings_product", List.of("short_name")),
            new Section("savingsProductCharges", "m_savings_product_charge", List.of("savings_product_id", "charge_id")),
            new Section("accountingMappings", "acc_product_mapping",
                    List.of("product_type", "product_id", "financial_account_type", "payment_type", "charge_id", "charge_off_reason_id",
                            "write_off_reason_id", "capitalized_income_classification_id", "buydown_fee_classification_id")),
            new Section("roles", "m_role", List.of("name")),
            new Section("rolePermissions", "m_role_permission", List.of("role_id", "permission_id")),
            new Section("globalConfiguration", "c_configuration", List.of("name")),
            new Section("holidays", "m_holiday", List.of("name", "from_date")),
            new Section("clientDuplicateRules", "m_client_duplicate_rule", List.of("field")),
            new Section("identifierFormats", "m_identifier_format", List.of("document_type_id")),
            new Section("loanSecurityCover", "m_loan_product_security_cover", List.of("product_id")),
            new Section("loanCostCaps", "m_loan_product_cost_cap", List.of("product_id")),
            new Section("dataTables", "x_registered_table", List.of("registered_table_name")),
            new Section("jobs", "job", List.of("name"), List.of("name", "display_name", "cron_expression", "is_active")));

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().serializeNulls().create();

    private final JdbcTemplate jdbcTemplate;
    private final DatabaseTypeResolver databaseTypeResolver;

    // ---- export
    // ------------------------------------------------------------------------------------------------------

    /** The export as JSON, with empty values written as null so every row lists every column. */
    public String exportJson() {
        return GSON.toJson(export());
    }

    public String compareJson(final String otherJson) {
        return GSON.toJson(compare(otherJson));
    }

    public Map<String, Object> export() {
        final Map<String, List<Map<String, Object>>> sections = new LinkedHashMap<>();
        final Map<String, List<String>> unresolved = new TreeMap<>();
        final Map<String, Map<Long, String>> keyCache = new HashMap<>();
        for (final Section section : SECTIONS) {
            if (!tableExists(section.table())) {
                continue;
            }
            sections.put(section.name(), rows(section, unresolved, keyCache));
        }
        final Map<String, Object> document = new LinkedHashMap<>();
        document.put("formatVersion", FORMAT_VERSION);
        document.put("tenant",
                ThreadLocalContextUtil.getTenant() == null ? null : ThreadLocalContextUtil.getTenant().getTenantIdentifier());
        document.put("exportedAt", OffsetDateTime.now(ZoneOffset.UTC).toString());
        document.put("sha256", sha256(GSON.toJson(sections)));
        document.put("unresolvedReferences", unresolved);
        document.put("sections", sections);
        return document;
    }

    private List<Map<String, Object>> rows(final Section section, final Map<String, List<String>> unresolved,
            final Map<String, Map<Long, String>> keyCache) {
        final Map<String, String> references = foreignKeys(section.table());
        final List<Map<String, Object>> rows = new ArrayList<>();
        this.jdbcTemplate.query("select * from " + section.table(), rs -> {
            final ResultSetMetaData meta = rs.getMetaData();
            final Map<String, Object> row = new TreeMap<>();
            for (int i = 1; i <= meta.getColumnCount(); i++) {
                final String column = meta.getColumnLabel(i).toLowerCase(Locale.ROOT);
                if (SKIPPED.contains(column) || section.only() != null && !section.only().contains(column)) {
                    continue;
                }
                Object value = rs.getObject(i);
                String target = references.get(column);
                if ("acc_product_mapping".equals(section.table()) && "product_id".equals(column)) {
                    // not a foreign key: which product table it points to depends on the product type
                    target = PRODUCT_TABLES.get(rs.getInt("product_type"));
                }
                if (target != null && value != null) {
                    if (!NATURAL_KEYS.containsKey(target)) {
                        unresolved.computeIfAbsent(section.name(), k -> new ArrayList<>());
                        if (!unresolved.get(section.name()).contains(column)) {
                            unresolved.get(section.name()).add(column);
                        }
                        continue;
                    }
                    value = naturalKey(target, ((Number) value).longValue(), keyCache);
                }
                row.put(column, plain(value));
            }
            row.put("_key", key(section, row));
            rows.add(row);
        });
        rows.sort((a, b) -> String.valueOf(a.get("_key")).compareTo(String.valueOf(b.get("_key"))));
        return rows;
    }

    static String key(final Section section, final Map<String, Object> row) {
        final List<String> parts = new ArrayList<>();
        for (final String column : section.key()) {
            parts.add(String.valueOf(row.get(column)));
        }
        return String.join("|", parts);
    }

    /** A value as it is written in the document: numbers without trailing zeros, dates and times as ISO text. */
    static Object plain(final Object value) {
        if (value instanceof BigDecimal decimal) {
            return decimal.signum() == 0 ? "0" : decimal.stripTrailingZeros().toPlainString();
        }
        if (value instanceof Number || value instanceof Boolean || value instanceof String || value == null) {
            return value;
        }
        if (value instanceof java.sql.Date date) {
            return date.toLocalDate().toString();
        }
        if (value instanceof java.sql.Timestamp timestamp) {
            return timestamp.toLocalDateTime().toString();
        }
        if (value instanceof TemporalAccessor) {
            return value.toString();
        }
        return value.toString();
    }

    private String naturalKey(final String table, final long id, final Map<String, Map<Long, String>> keyCache) {
        final Map<Long, String> keys = keyCache.computeIfAbsent(table, t -> {
            final Map<Long, String> all = new HashMap<>();
            // a code value's text is unique only within its code, so it is written with the code's name
            final String sql = "m_code_value".equals(t)
                    ? "select cv.id, concat(c.code_name, '/', cv.code_value) as k from m_code_value cv join m_code c on c.id = cv.code_id"
                    : "select id, " + NATURAL_KEYS.get(t) + " as k from " + t;
            this.jdbcTemplate.query(sql, rs -> {
                all.put(rs.getLong("id"), rs.getString("k"));
            });
            return all;
        });
        return keys.getOrDefault(id, "#" + id);
    }

    private boolean tableExists(final String table) {
        // pg_catalog rather than information_schema: the views cost tens of milliseconds a call on PostgreSQL.
        final String sql = this.databaseTypeResolver.isMySQL()
                ? "select count(*) from information_schema.tables where table_name = ? and table_schema = database()"
                : "select count(*) from pg_catalog.pg_tables where tablename = ? and schemaname = current_schema()";
        final Integer n = this.jdbcTemplate.queryForObject(sql, Integer.class, table);
        return n != null && n > 0;
    }

    /** column -> referenced table, from the database's own foreign keys to an id. */
    private Map<String, String> foreignKeys(final String table) {
        final Map<String, String> references = new HashMap<>();
        final String sql = this.databaseTypeResolver.isMySQL()
                ? "select column_name, referenced_table_name as ref from information_schema.key_column_usage where table_schema = "
                        + "database() and table_name = ? and referenced_table_name is not null and referenced_column_name = 'id'"
                : "select a.attname, rc.relname from pg_catalog.pg_constraint c join pg_catalog.pg_class tc on tc.oid = c.conrelid "
                        + "join pg_catalog.pg_namespace n on n.oid = tc.relnamespace join pg_catalog.pg_class rc on rc.oid = c.confrelid "
                        + "join pg_catalog.pg_attribute a on a.attrelid = c.conrelid and a.attnum = c.conkey[1] "
                        + "join pg_catalog.pg_attribute ra on ra.attrelid = c.confrelid and ra.attnum = c.confkey[1] "
                        + "where c.contype = 'f' and cardinality(c.conkey) = 1 and tc.relname = ? and n.nspname = current_schema() "
                        + "and ra.attname = 'id'";
        this.jdbcTemplate.query(sql, rs -> {
            references.put(rs.getString(1).toLowerCase(Locale.ROOT), rs.getString(2).toLowerCase(Locale.ROOT));
        }, table);
        return references;
    }

    static String sha256(final String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    // ---- compare
    // -----------------------------------------------------------------------------------------------------

    public Map<String, Object> compare(final String otherJson) {
        final Map<String, Object> other;
        try {
            other = GSON.fromJson(otherJson, new TypeToken<Map<String, Object>>() {}.getType());
        } catch (RuntimeException e) {
            throw notAnExport();
        }
        if (other == null || !(other.get("sections") instanceof Map<?, ?> theirSections)) {
            throw notAnExport();
        }
        // our own export, through the same JSON round trip, so both sides are written alike
        final Map<String, Object> ours = GSON.fromJson(GSON.toJson(export()), new TypeToken<Map<String, Object>>() {}.getType());
        final Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("theirTenant", other.get("tenant"));
        answer.put("theirExportedAt", other.get("exportedAt"));
        answer.putAll(diff((Map<?, ?>) ours.get("sections"), theirSections));
        return answer;
    }

    /** What differs between two exports' sections, here (ours) against there (theirs). */
    static Map<String, Object> diff(final Map<?, ?> ourSections, final Map<?, ?> theirSections) {
        final List<Map<String, Object>> report = new ArrayList<>();
        int added = 0;
        int missing = 0;
        int changed = 0;
        final Set<Object> names = new LinkedHashSet<>(ourSections.keySet());
        names.addAll(theirSections.keySet());
        for (final Object name : names) {
            final Map<String, Map<?, ?>> theirs = index(theirSections.get(name));
            final Map<String, Map<?, ?>> mine = index(ourSections.get(name));
            final List<String> onlyHere = new ArrayList<>();
            final List<String> onlyThere = new ArrayList<>();
            final List<Map<String, Object>> differences = new ArrayList<>();
            for (final Map.Entry<String, Map<?, ?>> entry : mine.entrySet()) {
                if (!theirs.containsKey(entry.getKey())) {
                    onlyHere.add(entry.getKey());
                }
            }
            for (final Map.Entry<String, Map<?, ?>> entry : theirs.entrySet()) {
                final Map<?, ?> here = mine.get(entry.getKey());
                if (here == null) {
                    onlyThere.add(entry.getKey());
                    continue;
                }
                final List<Map<String, Object>> fields = new ArrayList<>();
                final Set<Object> columns = new LinkedHashSet<>(entry.getValue().keySet());
                columns.addAll(here.keySet());
                for (final Object column : columns) {
                    if ("_key".equals(column)) {
                        continue;
                    }
                    final Object there = entry.getValue().get(column);
                    final Object mineValue = here.get(column);
                    if (!Objects.equals(there, mineValue)) {
                        final Map<String, Object> field = new LinkedHashMap<>();
                        field.put("field", column);
                        field.put("theirs", there);
                        field.put("ours", mineValue);
                        fields.add(field);
                    }
                }
                if (!fields.isEmpty()) {
                    final Map<String, Object> difference = new LinkedHashMap<>();
                    difference.put("key", entry.getKey());
                    difference.put("fields", fields);
                    differences.add(difference);
                }
            }
            if (onlyHere.isEmpty() && onlyThere.isEmpty() && differences.isEmpty()) {
                continue;
            }
            final Map<String, Object> section = new LinkedHashMap<>();
            section.put("section", name);
            section.put("onlyHere", onlyHere);
            section.put("onlyThere", onlyThere);
            section.put("changed", differences);
            report.add(section);
            added += onlyHere.size();
            missing += onlyThere.size();
            changed += differences.size();
        }
        final Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("identical", report.isEmpty());
        answer.put("onlyHere", added);
        answer.put("onlyThere", missing);
        answer.put("changed", changed);
        answer.put("sections", report);
        return answer;
    }

    private static PlatformApiDataValidationException notAnExport() {
        return new PlatformApiDataValidationException("validation.msg.configuration.compare.not.an.export",
                "The body must be a configuration export from GET /configuration/export: a JSON object with its sections.", "sections");
    }

    private static Map<String, Map<?, ?>> index(final Object rows) {
        final Map<String, Map<?, ?>> byKey = new LinkedHashMap<>();
        if (rows instanceof List<?> list) {
            for (final Object row : list) {
                if (row instanceof Map<?, ?> map && map.get("_key") != null) {
                    byKey.put(String.valueOf(map.get("_key")), map);
                }
            }
        }
        return byKey;
    }
}
