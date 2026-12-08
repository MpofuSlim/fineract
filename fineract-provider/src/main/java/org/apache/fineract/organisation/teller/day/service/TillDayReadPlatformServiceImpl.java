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
package org.apache.fineract.organisation.teller.day.service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.exception.UnrecognizedQueryParamException;
import org.apache.fineract.infrastructure.core.service.Page;
import org.apache.fineract.infrastructure.core.service.PaginationHelper;
import org.apache.fineract.infrastructure.core.service.database.DatabaseSpecificSQLGenerator;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.organisation.teller.day.TillDayStatus;
import org.apache.fineract.organisation.teller.day.data.TillDayBalanceData;
import org.apache.fineract.organisation.teller.day.data.TillDayData;
import org.apache.fineract.organisation.teller.day.exception.TillDayNotFoundException;
import org.apache.fineract.organisation.teller.day.service.TillDayStore.BalanceFacts;
import org.apache.fineract.organisation.teller.limit.service.TellerCashPositionReader;
import org.apache.fineract.organisation.teller.limit.service.TellerLimitStore;
import org.apache.fineract.organisation.teller.transfer.service.CashTransferStore;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class TillDayReadPlatformServiceImpl implements TillDayReadPlatformService {

    static final int DEFAULT_LIMIT = 50;
    static final int MAX_LIMIT = 200;

    private final PlatformSecurityContext context;
    private final TillDayStore store;
    private final TellerLimitStore tellerStore;
    private final CashTransferStore transferStore;
    private final TellerCashPositionReader positionReader;
    private final JdbcTemplate jdbcTemplate;
    private final PaginationHelper paginationHelper;
    private final DatabaseSpecificSQLGenerator sqlGenerator;

    @Override
    public TillDayData retrieveDay(final Long dayId) {
        final String hierarchy = this.context.authenticatedUser().getOffice().getHierarchy();
        final TillDayData day = this.store.findDayData(dayId, hierarchy).orElseThrow(() -> new TillDayNotFoundException(dayId));
        final List<BalanceFacts> stored = this.store.balances(dayId);
        if (!TillDayStatus.OPEN.getCode().equals(day.getStatus().getCode())) {
            // counted: the figures the count was set against
            return day.toBuilder().balances(stored.stream().map(balance -> new TillDayBalanceData(balance.currencyCode(),
                    balance.openingCash(), balance.expectedCash(), balance.declaredCash(), balance.difference())).toList()).build();
        }

        // open: what the till should hold now, in every currency the organisation works in and any the day was opened
        // in
        final Map<String, BigDecimal> opening = new LinkedHashMap<>();
        this.transferStore.organisationCurrencies().forEach(currencyCode -> opening.put(currencyCode, BigDecimal.ZERO));
        stored.forEach(balance -> opening.put(balance.currencyCode(), balance.openingCash()));
        final List<TillDayBalanceData> balances = new ArrayList<>(opening.size());
        opening.forEach((currencyCode, openingCash) -> balances.add(new TillDayBalanceData(currencyCode, openingCash,
                this.positionReader.netCash(day.getCashierId(), currencyCode), null, null)));
        return day.toBuilder() //
                .balances(balances) //
                .transfersInTransit(this.transferStore.countInTransitOfTill(day.getCashierId())) //
                .pendingLimitApprovals(this.tellerStore.countWaitingApprovals(day.getCashierId())) //
                .commandsAwaitingApproval(this.store.countCommandsAwaitingApproval(day.getStaffId())) //
                .build();
    }

    @Override
    public Page<TillDayData> retrieveDays(final String statusCode, final Long officeId, final Long tellerId, final Long cashierId,
            final Integer offset, final Integer limit) {
        final String hierarchy = this.context.authenticatedUser().getOffice().getHierarchy();
        final StringBuilder sql = new StringBuilder(this.store.daysListSql(this.sqlGenerator.calcFoundRows()));
        final List<Object> arguments = new ArrayList<>();
        arguments.add(hierarchy + "%");
        if (statusCode != null) {
            final TillDayStatus status = TillDayStatus.fromCode(statusCode);
            if (status == null) {
                throw new UnrecognizedQueryParamException("status", statusCode, TillDayStatus.codes().toArray());
            }
            sql.append(" and d.status = ?");
            arguments.add(status.getValue());
        }
        if (officeId != null) {
            sql.append(" and d.office_id = ?");
            arguments.add(officeId);
        }
        if (tellerId != null) {
            sql.append(" and d.teller_id = ?");
            arguments.add(tellerId);
        }
        if (cashierId != null) {
            sql.append(" and d.cashier_id = ?");
            arguments.add(cashierId);
        }
        sql.append(" order by d.id desc ").append(this.sqlGenerator.limit(pageSize(limit), offset == null || offset < 0 ? 0 : offset));
        return this.paginationHelper.fetchPage(this.jdbcTemplate, sql.toString(), arguments.toArray(), this.store.dayMapper());
    }

    /** Never unbounded: a missing or non-positive limit is the default, and nothing above the maximum is honoured. */
    static int pageSize(final Integer limit) {
        if (limit == null || limit <= 0) {
            return DEFAULT_LIMIT;
        }
        return Math.min(limit, MAX_LIMIT);
    }
}
