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
package org.apache.fineract.portfolio.account.bulk.service;

import java.util.ArrayList;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.service.Page;
import org.apache.fineract.infrastructure.core.service.PaginationHelper;
import org.apache.fineract.infrastructure.core.service.database.DatabaseSpecificSQLGenerator;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.account.bulk.data.BulkTransferData;
import org.apache.fineract.portfolio.account.bulk.exception.BulkTransferNotFoundException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class BulkTransferReadPlatformServiceImpl implements BulkTransferReadPlatformService {

    static final int DEFAULT_LIMIT = 50;
    static final int MAX_LIMIT = 200;

    private final PlatformSecurityContext context;
    private final BulkTransferStore store;
    private final JdbcTemplate jdbcTemplate;
    private final PaginationHelper paginationHelper;
    private final DatabaseSpecificSQLGenerator sqlGenerator;

    @Override
    public BulkTransferData retrieveOne(final Long bulkTransferId) {
        final String hierarchy = this.context.authenticatedUser().getOffice().getHierarchy();
        final BulkTransferData batch = this.store.findBatch(bulkTransferId, hierarchy)
                .orElseThrow(() -> new BulkTransferNotFoundException(bulkTransferId));
        return batch.toBuilder().transfers(this.store.items(bulkTransferId)).build();
    }

    @Override
    public Page<BulkTransferData> retrieveAll(final Long fromAccountId, final Integer offset, final Integer limit) {
        final String hierarchy = this.context.authenticatedUser().getOffice().getHierarchy();
        final StringBuilder sql = new StringBuilder(this.store.batchListSql(this.sqlGenerator.calcFoundRows()));
        final List<Object> arguments = new ArrayList<>();
        arguments.add(hierarchy + "%");
        if (fromAccountId != null) {
            sql.append(" and b.from_savings_account_id = ?");
            arguments.add(fromAccountId);
        }
        sql.append(" order by b.id desc ").append(this.sqlGenerator.limit(pageSize(limit), offset == null || offset < 0 ? 0 : offset));
        return this.paginationHelper.fetchPage(this.jdbcTemplate, sql.toString(), arguments.toArray(), this.store.batchMapper());
    }

    /** Never unbounded: a missing or non-positive limit is the default, and nothing above the maximum is honoured. */
    static int pageSize(final Integer limit) {
        if (limit == null || limit <= 0) {
            return DEFAULT_LIMIT;
        }
        return Math.min(limit, MAX_LIMIT);
    }
}
