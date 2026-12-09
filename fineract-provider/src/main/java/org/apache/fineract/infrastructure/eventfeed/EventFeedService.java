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
package org.apache.fineract.infrastructure.eventfeed;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.domain.JdbcSupport;
import org.apache.fineract.infrastructure.core.exception.UnrecognizedQueryParamException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * The event feed: every command that took effect, in the order it took effect, read with a cursor. It carries what
 * happened and to which records (ids and the API path to read them), never the command's body or result, so it hands
 * out nothing a reader of the records themselves would not see. The feed stops short of anything that could still
 * appear behind it: events younger than 30 seconds, and anything after a command still being processed (one that has
 * been running for more than 10 minutes no longer holds the feed back), so a consumer that keeps its cursor misses
 * nothing.
 */
@Service
@RequiredArgsConstructor
public class EventFeedService {

    static final int SETTLE_SECONDS = 30;
    static final int IN_FLIGHT_LIMIT_MINUTES = 10;
    private static final int PROCESSED = 1;
    private static final int UNDER_PROCESSING = 4;
    private static final Pattern ENTITY = Pattern.compile("[A-Z][A-Z_]{0,49}");
    private static final String AT = "coalesce(c.checked_on_date_utc, c.made_on_date_utc)";

    private final JdbcTemplate jdbcTemplate;

    public record Event(String cursor, Long commandId, String entityName, String actionName, Long resourceId, Long subResourceId,
            Long officeId, Long groupId, Long clientId, Long loanId, Long savingsId, Long productId, String transactionId,
            String resourceExternalId, String href, String madeBy, OffsetDateTime madeAt, String checkedBy, OffsetDateTime checkedAt,
            OffsetDateTime processedAt) {
    }

    /**
     * One page of the feed. A user sees the events of their own office and the offices under it, and events that belong
     * to no office (configuration, users, products).
     */
    public Map<String, Object> read(final String cursorValue, final Integer limitValue, final String entitiesValue,
            final String officeHierarchy) {
        final EventFeedCursor cursor = EventFeedCursor.decode(cursorValue);
        if (cursor == null) {
            throw new UnrecognizedQueryParamException("cursor", cursorValue);
        }
        final int limit = limitValue == null ? 100 : Math.max(1, Math.min(limitValue, 500));
        final Set<String> entities = entities(entitiesValue);
        final OffsetDateTime mark = settledBefore(OffsetDateTime.now(ZoneOffset.UTC));

        final List<Object> args = new ArrayList<>();
        args.add(PROCESSED);
        args.add(mark);
        args.add(cursor.at());
        args.add(cursor.at());
        args.add(cursor.id());
        String filter = "";
        if (officeHierarchy != null && !".".equals(officeHierarchy)) {
            filter += " and (c.office_id is null or o.hierarchy like ?)";
            args.add(officeHierarchy + "%");
        }
        if (!entities.isEmpty()) {
            filter += " and c.entity_name in (" + String.join(",", java.util.Collections.nCopies(entities.size(), "?")) + ")";
            args.addAll(entities);
        }
        args.add(limit + 1);
        final List<Event> rows = this.jdbcTemplate.query("select c.id, c.entity_name, c.action_name, c.resource_id, c.subresource_id, "
                + "c.office_id, c.group_id, c.client_id, c.loan_id, c.savings_account_id, c.product_id, c.transaction_id, "
                + "c.resource_external_id, c.api_get_url, mk.username as made_by, c.made_on_date_utc, ck.username as checked_by, "
                + "c.checked_on_date_utc, " + AT + " as processed_at from m_portfolio_command_source c left join m_appuser mk on mk.id = "
                + "c.maker_id left join m_appuser ck on ck.id = c.checker_id left join m_office o on o.id = c.office_id where c.status = ? and "
                + AT + " < ? and (" + AT + " > ? or (" + AT + " = ? and c.id > ?))" + filter + " order by " + AT + ", c.id limit ?",
                (rs, n) -> {
                    final OffsetDateTime processedAt = rs.getObject("processed_at", OffsetDateTime.class);
                    final long id = rs.getLong("id");
                    return new Event(EventFeedCursor.of(processedAt, id).encode(), id, rs.getString("entity_name"),
                            rs.getString("action_name"), JdbcSupport.getLong(rs, "resource_id"), JdbcSupport.getLong(rs, "subresource_id"),
                            JdbcSupport.getLong(rs, "office_id"), JdbcSupport.getLong(rs, "group_id"), JdbcSupport.getLong(rs, "client_id"),
                            JdbcSupport.getLong(rs, "loan_id"), JdbcSupport.getLong(rs, "savings_account_id"),
                            JdbcSupport.getLong(rs, "product_id"), rs.getString("transaction_id"), rs.getString("resource_external_id"),
                            rs.getString("api_get_url"), rs.getString("made_by"), rs.getObject("made_on_date_utc", OffsetDateTime.class),
                            rs.getString("checked_by"), rs.getObject("checked_on_date_utc", OffsetDateTime.class), processedAt);
                }, args.toArray());

        final boolean hasMore = rows.size() > limit;
        final List<Event> events = hasMore ? rows.subList(0, limit) : rows;
        final Map<String, Object> page = new LinkedHashMap<>();
        page.put("events", events);
        page.put("nextCursor", events.isEmpty() ? cursor.encode() : events.get(events.size() - 1).cursor());
        page.put("hasMore", hasMore);
        page.put("settledBefore", mark);
        return page;
    }

    /** The feed's horizon: 30 seconds ago, or earlier while a command is still being processed. */
    OffsetDateTime settledBefore(final OffsetDateTime now) {
        final OffsetDateTime settled = now.minusSeconds(SETTLE_SECONDS);
        final List<OffsetDateTime> inFlight = this.jdbcTemplate.query(
                "select min(made_on_date_utc) as oldest from " + "m_portfolio_command_source where status = ? and made_on_date_utc > ?",
                (rs, n) -> rs.getObject("oldest", OffsetDateTime.class), UNDER_PROCESSING, now.minusMinutes(IN_FLIGHT_LIMIT_MINUTES));
        final OffsetDateTime oldest = inFlight.isEmpty() ? null : inFlight.get(0);
        return oldest != null && oldest.isBefore(settled) ? oldest : settled;
    }

    static Set<String> entities(final String value) {
        final Set<String> entities = new LinkedHashSet<>();
        if (value == null || value.isBlank()) {
            return entities;
        }
        for (final String part : value.split(",")) {
            final String entity = part.trim().toUpperCase(Locale.ROOT);
            if (entity.isEmpty()) {
                continue;
            }
            if (!ENTITY.matcher(entity).matches() || entities.size() >= 20) {
                throw new UnrecognizedQueryParamException("entities", value);
            }
            entities.add(entity);
        }
        return entities;
    }
}
