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
package org.apache.fineract.infrastructure.security.service;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Which offices a user may see: their own and every office under it, as in the core's own reads. A record of an office
 * outside that tree is answered as not found, so a read never says that it exists.
 *
 * <p>
 * Lists add {@link #within(String)} and bind {@link #pattern()}. A filter for one office takes that office and every
 * office under it: {@link #under(String)}.
 */
@Component
@RequiredArgsConstructor
public class OfficeScope {

    private final PlatformSecurityContext context;
    private final JdbcTemplate jdbcTemplate;

    /** A LIKE pattern on {@code m_office.hierarchy} matching the user's office and every office under it. */
    public String pattern() {
        return this.context.authenticatedUser().getOffice().getHierarchy() + "%";
    }

    /** Whether the office is the user's or under it. A null or unknown office is not. */
    public boolean sees(final Long officeId) {
        return officeId != null && !this.jdbcTemplate
                .queryForList("select id from m_office where id = ? and hierarchy like ?", Long.class, officeId, pattern()).isEmpty();
    }

    /**
     * A condition for a list query: the office {@code officeIdExpression} names is the user's or under it. Bind
     * {@link #pattern()} for it.
     */
    public static String within(final String officeIdExpression) {
        return " and exists (select 1 from m_office scope_o where scope_o.id = " + officeIdExpression + " and scope_o.hierarchy like ?)";
    }

    /**
     * A condition for a list filtered by one office: the office {@code officeIdExpression} names is that office or
     * under it. Bind the filter's office id for it.
     */
    public static String under(final String officeIdExpression) {
        return " and exists (select 1 from m_office scope_u join m_office scope_p on scope_u.hierarchy like concat(scope_p.hierarchy, '%') "
                + "where scope_u.id = " + officeIdExpression + " and scope_p.id = ?)";
    }
}
