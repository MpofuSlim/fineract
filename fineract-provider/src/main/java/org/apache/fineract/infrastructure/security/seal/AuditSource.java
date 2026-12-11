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
package org.apache.fineract.infrastructure.security.seal;

import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

/**
 * One kind of audit record that is sealed: its table, the columns that are sealed and how each is read, and when a
 * record is final (will never change again) and so may be sealed.
 */
public record AuditSource(String name, String table, List<Col> columns, String madeAtSql, boolean madeAtWithZone, String finalSql,
        String pendingSql) {

    /**
     * How a column is read: S as text, T a timestamp with zone (as its instant), L a UTC timestamp, H the SHA-256 of
     * long text, B a boolean.
     */
    public record Col(String name, char kind) {
    }

    /**
     * Final: COMMAND rows once processed or rejected (an ERROR row a day later: a retry may still take it over); ACCESS
     * rows two minutes after they were written (an insert's transaction has committed by then); FIELDCHANGE rows once
     * their command is final.
     */
    public static final AuditSource COMMAND = new AuditSource(AuditSealRules.COMMAND, "m_portfolio_command_source",
            List.of(new Col("id", 'S'), new Col("action_name", 'S'), new Col("entity_name", 'S'), new Col("office_id", 'S'),
                    new Col("group_id", 'S'), new Col("client_id", 'S'), new Col("loan_id", 'S'), new Col("savings_account_id", 'S'),
                    new Col("api_get_url", 'S'), new Col("resource_id", 'S'), new Col("subresource_id", 'S'),
                    new Col("command_as_json", 'H'), new Col("maker_id", 'S'), new Col("made_on_date_utc", 'T'), new Col("checker_id", 'S'),
                    new Col("checked_on_date_utc", 'T'), new Col("status", 'S'), new Col("product_id", 'S'), new Col("transaction_id", 'S'),
                    new Col("job_name", 'S'), new Col("idempotency_key", 'S'), new Col("resource_external_id", 'S'),
                    new Col("subresource_external_id", 'S'), new Col("result", 'H'), new Col("result_status_code", 'S'),
                    new Col("loan_external_id", 'S'), new Col("is_sanitized", 'B'), new Col("client_ip", 'S')),
            "t.made_on_date_utc", true, "(t.status in (0, 1, 3) or (t.status = 5 and t.made_on_date_utc < ?))",
            "(t.status in (2, 4) or (t.status = 5 and t.made_on_date_utc >= ?))");

    public static final AuditSource ACCESS = new AuditSource(AuditSealRules.ACCESS, "m_access_log",
            List.of(new Col("id", 'S'), new Col("occurred_at", 'L'), new Col("event_type", 'S'), new Col("appuser_id", 'S'),
                    new Col("username", 'S'), new Col("ip", 'S'), new Col("user_agent", 'S'), new Col("entity_type", 'S'),
                    new Col("entity_ref", 'S'), new Col("detail", 'S')),
            "t.occurred_at", false, "(t.occurred_at < ?)", "(t.occurred_at >= ?)");

    public static final AuditSource FIELDCHANGE = new AuditSource(AuditSealRules.FIELDCHANGE, "m_command_field_change",
            List.of(new Col("id", 'S'), new Col("command_source_id", 'S'), new Col("entity_name", 'S'), new Col("entity_id", 'S'),
                    new Col("field_name", 'S'), new Col("old_value", 'S'), new Col("new_value", 'S')),
            "(select c.made_on_date_utc from m_portfolio_command_source c where c.id = t.command_source_id)", true,
            "not exists (select 1 from m_portfolio_command_source c where c.id = t.command_source_id and (c.status in (2, 4) "
                    + "or (c.status = 5 and c.made_on_date_utc >= ?)))",
            "exists (select 1 from m_portfolio_command_source c where c.id = t.command_source_id and (c.status in (2, 4) "
                    + "or (c.status = 5 and c.made_on_date_utc >= ?)))");

    public static final List<AuditSource> ALL = List.of(COMMAND, ACCESS, FIELDCHANGE);

    public static AuditSource named(final String name) {
        return ALL.stream().filter(s -> s.name().equals(name)).findFirst().orElseThrow(() -> new IllegalArgumentException(name));
    }

    /**
     * The point before which a record's id order can be trusted: a row made in the last two minutes may sit above one
     * whose transaction has not committed yet, so no watermark moves past it.
     */
    public Object recentCutoff(final LocalDateTime now) {
        final LocalDateTime cutoff = now.minusMinutes(2);
        return this.madeAtWithZone ? cutoff.atOffset(ZoneOffset.UTC) : cutoff;
    }

    /** The point a record must be older than to be final: ACCESS two minutes, the others (ERROR commands) a day. */
    public Object finalCutoff(final LocalDateTime now) {
        return AuditSealRules.ACCESS.equals(this.name) ? now.minusMinutes(2) : now.minusDays(1).atOffset(ZoneOffset.UTC);
    }

    String selectList() {
        final StringBuilder out = new StringBuilder();
        for (final Col c : this.columns) {
            out.append("t.").append(c.name()).append(", ");
        }
        return out.append(this.madeAtSql).append(" as sealed_made_at").toString();
    }

    /** The values a seal covers, read from the current row. */
    List<String> values(final ResultSet rs) throws SQLException {
        final List<String> out = new ArrayList<>(this.columns.size());
        for (final Col c : this.columns) {
            out.add(switch (c.kind()) {
                case 'T' -> {
                    final OffsetDateTime v = rs.getObject(c.name(), OffsetDateTime.class);
                    yield v == null ? null : v.toInstant().toString();
                }
                case 'L' -> {
                    final LocalDateTime v = rs.getObject(c.name(), LocalDateTime.class);
                    yield v == null ? null : v.toString();
                }
                case 'H' -> {
                    final String v = rs.getString(c.name());
                    yield v == null ? null : AuditSealKey.sha256(v.getBytes(StandardCharsets.UTF_8));
                }
                case 'B' -> {
                    final boolean v = rs.getBoolean(c.name());
                    yield rs.wasNull() ? null : Boolean.toString(v);
                }
                default -> rs.getString(c.name());
            });
        }
        return out;
    }

    LocalDateTime madeAt(final ResultSet rs) throws SQLException {
        if (this.madeAtWithZone) {
            final OffsetDateTime v = rs.getObject("sealed_made_at", OffsetDateTime.class);
            return v == null ? null : v.withOffsetSameInstant(ZoneOffset.UTC).toLocalDateTime();
        }
        return rs.getObject("sealed_made_at", LocalDateTime.class);
    }
}
