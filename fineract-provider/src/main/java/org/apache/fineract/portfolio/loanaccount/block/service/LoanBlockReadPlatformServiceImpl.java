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
package org.apache.fineract.portfolio.loanaccount.block.service;

import java.util.ArrayList;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.service.Page;
import org.apache.fineract.infrastructure.core.service.PaginationHelper;
import org.apache.fineract.infrastructure.core.service.database.DatabaseSpecificSQLGenerator;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.loanaccount.block.LoanBlockSide;
import org.apache.fineract.portfolio.loanaccount.block.LoanBlockStatus;
import org.apache.fineract.portfolio.loanaccount.block.data.LoanBlockData;
import org.apache.fineract.portfolio.loanaccount.block.data.LoanBlockSummaryData;
import org.apache.fineract.portfolio.loanaccount.block.exception.LoanBlockLoanNotFoundException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class LoanBlockReadPlatformServiceImpl implements LoanBlockReadPlatformService {

    static final int DEFAULT_LIMIT = 50;
    static final int MAX_LIMIT = 200;

    private final PlatformSecurityContext context;
    private final LoanBlockStore store;
    private final JdbcTemplate jdbcTemplate;
    private final PaginationHelper paginationHelper;
    private final DatabaseSpecificSQLGenerator sqlGenerator;

    @Override
    public LoanBlockSummaryData retrieveForLoan(final Long loanId) {
        final String hierarchy = this.context.authenticatedUser().getOffice().getHierarchy();
        this.store.findLoan(loanId, hierarchy).orElseThrow(() -> new LoanBlockLoanNotFoundException(loanId));

        final List<LoanBlockData> blocks = this.store.history(loanId);
        final boolean debitBlocked = isStanding(blocks, LoanBlockSide.DEBIT);
        final boolean creditBlocked = isStanding(blocks, LoanBlockSide.CREDIT);
        return new LoanBlockSummaryData(loanId, LoanBlockStatus.of(debitBlocked, creditBlocked).toData(), debitBlocked, creditBlocked,
                blocks);
    }

    @Override
    public Page<LoanBlockData> retrieveStandingBlocks(final LoanBlockSide side, final Boolean automatic, final Integer offset,
            final Integer limit) {
        final String hierarchy = this.context.authenticatedUser().getOffice().getHierarchy();

        final StringBuilder sql = new StringBuilder(this.store.standingBlocksListSql(this.sqlGenerator.calcFoundRows()));
        final List<Object> args = new ArrayList<>();
        args.add(hierarchy + "%");
        if (side != null) {
            sql.append(" and b.block_side = ?");
            args.add(side.getValue());
        }
        if (automatic != null) {
            sql.append(" and b.is_automatic = ?");
            args.add(automatic);
        }
        sql.append(" order by b.id desc ");
        sql.append(this.sqlGenerator.limit(pageSize(limit), offset == null || offset < 0 ? 0 : offset));

        return this.paginationHelper.fetchPage(this.jdbcTemplate, sql.toString(), args.toArray(), this.store.listMapper());
    }

    /** Never unbounded: a missing or non-positive limit is the default, and nothing above the maximum is honoured. */
    static int pageSize(final Integer limit) {
        if (limit == null || limit <= 0) {
            return DEFAULT_LIMIT;
        }
        return Math.min(limit, MAX_LIMIT);
    }

    private static boolean isStanding(final List<LoanBlockData> blocks, final LoanBlockSide side) {
        return blocks.stream().anyMatch(block -> block.isActive() && block.getSide().getId() == side.getValue());
    }
}
