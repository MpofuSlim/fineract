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
package org.apache.fineract.organisation.teller.limit.service;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.exception.UnrecognizedQueryParamException;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.infrastructure.core.service.Page;
import org.apache.fineract.infrastructure.core.service.PaginationHelper;
import org.apache.fineract.infrastructure.core.service.database.DatabaseSpecificSQLGenerator;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.organisation.teller.exception.CashierNotFoundException;
import org.apache.fineract.organisation.teller.exception.TellerNotFoundException;
import org.apache.fineract.organisation.teller.limit.TellerLimitApprovalStatus;
import org.apache.fineract.organisation.teller.limit.data.TellerCashLimitData;
import org.apache.fineract.organisation.teller.limit.data.TellerCashPositionData;
import org.apache.fineract.organisation.teller.limit.data.TellerLimitApprovalData;
import org.apache.fineract.organisation.teller.limit.exception.TellerLimitApprovalNotFoundException;
import org.apache.fineract.organisation.teller.transfer.service.CashTransferStore;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class TellerLimitReadPlatformServiceImpl implements TellerLimitReadPlatformService {

    static final int DEFAULT_LIMIT = 50;
    static final int MAX_LIMIT = 200;

    private final PlatformSecurityContext context;
    private final TellerLimitStore store;
    private final TellerCashPositionReader positionReader;
    private final TellerLimitApprovalValidity validity;
    private final CashTransferStore transferStore;
    private final JdbcTemplate jdbcTemplate;
    private final PaginationHelper paginationHelper;
    private final DatabaseSpecificSQLGenerator sqlGenerator;

    @Override
    public List<TellerCashLimitData> retrieveLimits(final Long tellerId) {
        requireTeller(tellerId);
        return this.store.limits(tellerId);
    }

    @Override
    public List<TellerCashPositionData> retrievePosition(final Long tellerId, final Long cashierId) {
        requireTeller(tellerId);
        this.store.findCashier(tellerId, cashierId).orElseThrow(() -> new CashierNotFoundException(cashierId));

        final List<TellerCashLimitData> limits = this.store.limits(tellerId);
        // every currency the organisation works in, and any the till still has limits in
        final Set<String> currencies = new LinkedHashSet<>(this.store.organisationCurrencies());
        limits.forEach(limit -> currencies.add(limit.getCurrencyCode()));

        final List<TellerCashPositionData> position = new ArrayList<>(currencies.size());
        for (final String currencyCode : currencies) {
            final BigDecimal netCash = this.positionReader.netCash(cashierId, currencyCode);
            final TellerCashLimitData limit = limits.stream().filter(one -> one.getCurrencyCode().equals(currencyCode)).findFirst()
                    .orElse(null);
            final BigDecimal cashLimit = limit == null ? null : limit.getCashLimit();
            final BigDecimal over = cashLimit != null && netCash.compareTo(cashLimit) > 0 ? netCash.subtract(cashLimit) : BigDecimal.ZERO;
            position.add(new TellerCashPositionData(currencyCode, netCash, cashLimit, over,
                    limit == null ? null : limit.getTransactionLimit(), this.transferStore.inTransitToTill(cashierId, currencyCode),
                    this.transferStore.inTransitFromTill(cashierId, currencyCode)));
        }
        return position;
    }

    @Override
    public TellerLimitApprovalData retrieveApproval(final Long approvalId) {
        final String hierarchy = this.context.authenticatedUser().getOffice().getHierarchy();
        return this.store.findApproval(approvalId, hierarchy, this.validity.minutes(), now())
                .orElseThrow(() -> new TellerLimitApprovalNotFoundException(approvalId));
    }

    @Override
    public Page<TellerLimitApprovalData> retrieveApprovals(final String statusCode, final Long officeId, final Long tellerId,
            final Long cashierId, final Integer offset, final Integer limit) {
        final String hierarchy = this.context.authenticatedUser().getOffice().getHierarchy();
        final OffsetDateTime now = now();
        final long validMinutes = this.validity.minutes();

        final StringBuilder sql = new StringBuilder(this.store.approvalsListSql(this.sqlGenerator.calcFoundRows()));
        final List<Object> arguments = new ArrayList<>();
        arguments.add(hierarchy + "%");
        if (statusCode != null) {
            final TellerLimitApprovalStatus status = TellerLimitApprovalStatus.fromCode(statusCode);
            if (status == null) {
                throw new UnrecognizedQueryParamException("status", statusCode, "pending", "approved", "rejected", "used", "lapsed");
            }
            // lapsed is an approved request whose time has passed; it is told apart by when it was approved
            if (status == TellerLimitApprovalStatus.LAPSED) {
                sql.append(" and a.status = ? and a.decided_on_utc < ?");
                arguments.add(TellerLimitApprovalStatus.APPROVED.getValue());
                arguments.add(now.minusMinutes(validMinutes));
            } else if (status == TellerLimitApprovalStatus.APPROVED) {
                sql.append(" and a.status = ? and a.decided_on_utc >= ?");
                arguments.add(TellerLimitApprovalStatus.APPROVED.getValue());
                arguments.add(now.minusMinutes(validMinutes));
            } else {
                sql.append(" and a.status = ?");
                arguments.add(status.getValue());
            }
        }
        if (officeId != null) {
            sql.append(" and a.office_id = ?");
            arguments.add(officeId);
        }
        if (tellerId != null) {
            sql.append(" and a.teller_id = ?");
            arguments.add(tellerId);
        }
        if (cashierId != null) {
            sql.append(" and a.cashier_id = ?");
            arguments.add(cashierId);
        }
        sql.append(" order by a.id desc ").append(this.sqlGenerator.limit(pageSize(limit), offset == null || offset < 0 ? 0 : offset));
        return this.paginationHelper.fetchPage(this.jdbcTemplate, sql.toString(), arguments.toArray(),
                this.store.approvalMapper(validMinutes, now));
    }

    /** The time lapsed approvals are judged against. */
    OffsetDateTime now() {
        return DateUtils.getAuditOffsetDateTime();
    }

    private void requireTeller(final Long tellerId) {
        final String hierarchy = this.context.authenticatedUser().getOffice().getHierarchy();
        this.store.findTeller(tellerId, hierarchy).orElseThrow(() -> new TellerNotFoundException(tellerId));
    }

    /** Never unbounded: a missing or non-positive limit is the default, and nothing above the maximum is honoured. */
    static int pageSize(final Integer limit) {
        if (limit == null || limit <= 0) {
            return DEFAULT_LIMIT;
        }
        return Math.min(limit, MAX_LIMIT);
    }
}
