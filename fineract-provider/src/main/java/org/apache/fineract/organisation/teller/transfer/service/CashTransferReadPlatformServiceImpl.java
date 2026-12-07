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
package org.apache.fineract.organisation.teller.transfer.service;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.accounting.common.AccountingConstants.FinancialActivity;
import org.apache.fineract.infrastructure.core.exception.UnrecognizedQueryParamException;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.infrastructure.core.service.Page;
import org.apache.fineract.infrastructure.core.service.PaginationHelper;
import org.apache.fineract.infrastructure.core.service.database.DatabaseSpecificSQLGenerator;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.organisation.office.exception.OfficeNotFoundException;
import org.apache.fineract.organisation.teller.transfer.CashTransferKind;
import org.apache.fineract.organisation.teller.transfer.CashTransferStatus;
import org.apache.fineract.organisation.teller.transfer.data.CashTransferData;
import org.apache.fineract.organisation.teller.transfer.data.VaultPositionData;
import org.apache.fineract.organisation.teller.transfer.exception.CashTransferNotFoundException;
import org.apache.fineract.organisation.teller.transfer.service.CashTransferStore.OfficeCurrencyAmount;
import org.apache.fineract.organisation.teller.transfer.service.CashTransferStore.OfficeFacts;
import org.apache.fineract.organisation.teller.transfer.service.CashTransferStore.TransferFacts;
import org.apache.fineract.organisation.teller.transfer.service.CashTransferStore.VaultLimit;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class CashTransferReadPlatformServiceImpl implements CashTransferReadPlatformService {

    static final int DEFAULT_LIMIT = 50;
    static final int MAX_LIMIT = 200;

    private final PlatformSecurityContext context;
    private final CashTransferStore store;
    private final CashTransferSettings settings;
    private final JdbcTemplate jdbcTemplate;
    private final PaginationHelper paginationHelper;
    private final DatabaseSpecificSQLGenerator sqlGenerator;

    @Override
    public CashTransferData retrieveTransfer(final Long transferId) {
        return this.store.findTransfer(transferId, hierarchy(), this.settings.overdueAfterHours(), now())
                .orElseThrow(() -> new CashTransferNotFoundException(transferId));
    }

    @Override
    public CashTransferKind kindOf(final Long transferId) {
        final String hierarchy = hierarchy();
        return this.store.findFacts(transferId).filter(transfer -> transfer.visibleTo(hierarchy)).map(TransferFacts::kind)
                .orElseThrow(() -> new CashTransferNotFoundException(transferId));
    }

    @Override
    public Page<CashTransferData> retrieveTransfers(final String statusCode, final String kindCode, final Long officeId,
            final Long cashierId, final Boolean overdue, final Integer offset, final Integer limit) {
        final String hierarchy = hierarchy();
        final OffsetDateTime now = now();
        final Long overdueAfterHours = this.settings.overdueAfterHours();

        final StringBuilder sql = new StringBuilder(this.store.transfersListSql(this.sqlGenerator.calcFoundRows()));
        final List<Object> arguments = new ArrayList<>();
        arguments.add(hierarchy + "%");
        arguments.add(hierarchy + "%");
        if (statusCode != null) {
            final CashTransferStatus status = CashTransferStatus.fromCode(statusCode);
            if (status == null) {
                throw new UnrecognizedQueryParamException("status", statusCode, (Object[]) CashTransferStatus.codes());
            }
            sql.append(" and t.status = ?");
            arguments.add(status.getValue());
        }
        if (kindCode != null) {
            final CashTransferKind kind = CashTransferKind.fromCode(kindCode);
            if (kind == null) {
                throw new UnrecognizedQueryParamException("kind", kindCode, (Object[]) CashTransferKind.codes());
            }
            sql.append(" and t.transfer_kind = ?");
            arguments.add(kind.getValue());
        }
        if (officeId != null) {
            sql.append(" and (t.from_office_id = ? or t.to_office_id = ?)");
            arguments.add(officeId);
            arguments.add(officeId);
        }
        if (cashierId != null) {
            sql.append(" and (t.from_cashier_id = ? or t.to_cashier_id = ?)");
            arguments.add(cashierId);
            arguments.add(cashierId);
        }
        if (Boolean.TRUE.equals(overdue)) {
            if (overdueAfterHours == null) {
                // the setting is off: nothing is overdue
                sql.append(" and 1 = 0");
            } else {
                sql.append(" and t.status = ? and t.sent_on_utc < ?");
                arguments.add(CashTransferStatus.IN_TRANSIT.getValue());
                arguments.add(now.minusHours(overdueAfterHours));
            }
        }
        sql.append(" order by t.id desc ").append(this.sqlGenerator.limit(pageSize(limit), offset == null || offset < 0 ? 0 : offset));
        return this.paginationHelper.fetchPage(this.jdbcTemplate, sql.toString(), arguments.toArray(),
                this.store.transferMapper(overdueAfterHours, now));
    }

    @Override
    public List<VaultPositionData> retrieveVaults(final Long officeId) {
        final String hierarchy = hierarchy();
        List<OfficeFacts> offices = this.store.officesWithin(hierarchy);
        if (officeId != null) {
            offices = offices.stream().filter(office -> office.officeId().equals(officeId)).toList();
            if (offices.isEmpty()) {
                throw new OfficeNotFoundException(officeId);
            }
        }

        // a vault's cash is the balance of the ledger account mapped to "cash at main vault"; with none mapped it is
        // not known, and is shown as such and never as zero
        final Long vaultAccount = this.store.financialActivityAccount(FinancialActivity.CASH_AT_MAINVAULT.getValue()).orElse(null);
        final Map<String, BigDecimal> cash = vaultAccount == null ? new HashMap<>()
                : byVault(this.store.ledgerBalancesWithin(vaultAccount, hierarchy));
        final Map<String, BigDecimal> arriving = byVault(this.store.inTransitToVaultsWithin(hierarchy));
        final Map<String, BigDecimal> leaving = byVault(this.store.inTransitFromVaultsWithin(hierarchy));
        final Map<String, VaultLimit> limits = new HashMap<>();
        this.store.vaultLimitsWithin(hierarchy).forEach(limit -> limits.put(key(limit.officeId(), limit.currencyCode()), limit));
        final List<String> organisationCurrencies = this.store.organisationCurrencies();
        // every office and currency with a balance, a limit or cash on its way, in a steady order
        final Set<String> known = new TreeSet<>();
        known.addAll(cash.keySet());
        known.addAll(arriving.keySet());
        known.addAll(leaving.keySet());
        known.addAll(limits.keySet());

        final List<VaultPositionData> vaults = new ArrayList<>();
        for (final OfficeFacts office : offices) {
            // every currency the organisation works in, and any other this vault has something in
            final Set<String> currencies = new LinkedHashSet<>(organisationCurrencies);
            final String prefix = office.officeId() + ":";
            known.stream().filter(one -> one.startsWith(prefix)).map(one -> one.substring(prefix.length())).forEach(currencies::add);
            for (final String currencyCode : currencies) {
                final String key = key(office.officeId(), currencyCode);
                final BigDecimal held = vaultAccount == null ? null : cash.getOrDefault(key, BigDecimal.ZERO);
                final VaultLimit limit = limits.get(key);
                final BigDecimal cashLimit = limit == null ? null : limit.cashLimit();
                final BigDecimal over = held != null && cashLimit != null && held.compareTo(cashLimit) > 0 ? held.subtract(cashLimit)
                        : BigDecimal.ZERO;
                vaults.add(new VaultPositionData(office.officeId(), office.name(), currencyCode, held, cashLimit, over,
                        arriving.getOrDefault(key, BigDecimal.ZERO), leaving.getOrDefault(key, BigDecimal.ZERO),
                        limit == null ? null : limit.updatedAt(), limit == null ? null : limit.updatedByUsername()));
            }
        }
        return vaults;
    }

    private static Map<String, BigDecimal> byVault(final List<OfficeCurrencyAmount> amounts) {
        final Map<String, BigDecimal> byVault = new HashMap<>();
        amounts.forEach(one -> byVault.put(key(one.officeId(), one.currencyCode()), one.amount()));
        return byVault;
    }

    private static String key(final Long officeId, final String currencyCode) {
        return officeId + ":" + currencyCode;
    }

    private String hierarchy() {
        return this.context.authenticatedUser().getOffice().getHierarchy();
    }

    /** The time overdue transfers are judged against. */
    OffsetDateTime now() {
        return DateUtils.getAuditOffsetDateTime();
    }

    /** Never unbounded: a missing or non-positive limit is the default, and nothing above the maximum is honoured. */
    static int pageSize(final Integer limit) {
        if (limit == null || limit <= 0) {
            return DEFAULT_LIMIT;
        }
        return Math.min(limit, MAX_LIMIT);
    }
}
