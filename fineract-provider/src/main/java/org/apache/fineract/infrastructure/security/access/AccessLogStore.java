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
package org.apache.fineract.infrastructure.security.access;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.fineract.infrastructure.core.domain.JdbcSupport;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * The access log: sign-ins and failed sign-ins, refused and blocked addresses, rejected API keys, and who viewed which
 * client, account or loan, ran which report or searched for what. Writing to it never fails the request it describes.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AccessLogStore {

    public static final String LOGIN_SUCCESS = "LOGIN_SUCCESS";
    public static final String LOGIN_FAILURE = "LOGIN_FAILURE";
    public static final String IP_REFUSED = "IP_REFUSED";
    public static final String IP_BLOCKED = "IP_BLOCKED";
    public static final String APIKEY_REJECTED = "APIKEY_REJECTED";
    public static final String RECORD_VIEWED = "RECORD_VIEWED";
    public static final String LIST_VIEWED = "LIST_VIEWED";
    public static final String REPORT_RUN = "REPORT_RUN";
    public static final String SEARCH = "SEARCH";
    public static final String USER_DORMANT = "USER_DORMANT";
    public static final String USER_REACTIVATED = "USER_REACTIVATED";
    public static final List<String> EVENT_TYPES = List.of(LOGIN_SUCCESS, LOGIN_FAILURE, IP_REFUSED, IP_BLOCKED, APIKEY_REJECTED,
            RECORD_VIEWED, LIST_VIEWED, REPORT_RUN, SEARCH, USER_DORMANT, USER_REACTIVATED);

    private final JdbcTemplate jdbcTemplate;

    /** One entry of the log. */
    public record Entry(Long id, LocalDateTime occurredAt, String eventType, Long userId, String username, String ip, String userAgent,
            String entityType, String entityRef, String detail) {
    }

    /** A page of entries, newest first. */
    public record Page(long totalFilteredRecords, List<Entry> pageItems) {
    }

    /** What to look for; every field optional. Dates are UTC days, both inclusive. */
    public record Filter(String eventType, Long userId, String username, String ip, String entityType, String entityRef, LocalDate fromDate,
            LocalDate toDate) {
    }

    public void record(final String eventType, final Long userId, final String username, final String ip, final String userAgent,
            final String entityType, final String entityRef, final String detail) {
        try {
            this.jdbcTemplate.update(
                    "insert into m_access_log (occurred_at, event_type, appuser_id, username, ip, user_agent, "
                            + "entity_type, entity_ref, detail) values (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    IpAccessStore.now(), eventType, userId, cut(username, 100), cut(ip, 45), cut(userAgent, 200), cut(entityType, 40),
                    cut(entityRef, 100), cut(detail, 500));
        } catch (RuntimeException e) {
            log.warn("Access log: could not record {} for {}; the request is unaffected", eventType, username, e);
        }
    }

    public Page search(final Filter filter, final int offset, final int limit) {
        final StringBuilder where = new StringBuilder(" where 1 = 1");
        final List<Object> args = new ArrayList<>();
        if (filter.eventType() != null) {
            where.append(" and event_type = ?");
            args.add(filter.eventType());
        }
        if (filter.userId() != null) {
            where.append(" and appuser_id = ?");
            args.add(filter.userId());
        }
        if (filter.username() != null) {
            where.append(" and username = ?");
            args.add(filter.username());
        }
        if (filter.ip() != null) {
            where.append(" and ip = ?");
            args.add(filter.ip());
        }
        if (filter.entityType() != null) {
            where.append(" and entity_type = ?");
            args.add(filter.entityType());
        }
        if (filter.entityRef() != null) {
            where.append(" and entity_ref = ?");
            args.add(filter.entityRef());
        }
        if (filter.fromDate() != null) {
            where.append(" and occurred_at >= ?");
            args.add(filter.fromDate().atStartOfDay());
        }
        if (filter.toDate() != null) {
            where.append(" and occurred_at < ?");
            args.add(filter.toDate().plusDays(1).atStartOfDay());
        }
        final Long total = this.jdbcTemplate.queryForObject("select count(*) from m_access_log" + where, Long.class, args.toArray());
        final List<Entry> items = this.jdbcTemplate.query(
                "select id, occurred_at, event_type, appuser_id, username, ip, user_agent, "
                        + "entity_type, entity_ref, detail from m_access_log" + where + " order by occurred_at desc, id desc limit "
                        + Math.max(1, Math.min(limit, 500)) + " offset " + Math.max(0, offset),
                (rs, n) -> new Entry(rs.getLong("id"), rs.getObject("occurred_at", LocalDateTime.class), rs.getString("event_type"),
                        JdbcSupport.getLong(rs, "appuser_id"), rs.getString("username"), rs.getString("ip"), rs.getString("user_agent"),
                        rs.getString("entity_type"), rs.getString("entity_ref"), rs.getString("detail")),
                args.toArray());
        return new Page(total == null ? 0 : total, items);
    }

    static String cut(final String value, final int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }
}
