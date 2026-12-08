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
package org.apache.fineract.accounting.fx;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.springframework.stereotype.Service;

/**
 * The trial balance in the base currency: every foreign-currency entry at the accounting rate of the day it was booked,
 * base-currency entries (revaluations among them) as they are. Since each entry balances in its own currency and every
 * entry of a day takes that day's rate, the translated books balance up to rounding. Assets and liabilities also show
 * what they would be worth at the closing rate: what a revaluation would bring them to.
 */
@Service
@RequiredArgsConstructor
public class TranslatedTrialBalanceService {

    private final FxStore store;
    private final FxSettings settings;

    /** One office's GL account in one currency. */
    public record Row(Long officeId, Long glAccountId, String glCode, String glName, int classification, String currencyCode,
            BigDecimal debits, BigDecimal credits, BigDecimal balance, BigDecimal baseBalance, String basis, BigDecimal closingRate,
            BigDecimal baseAtClosingRate) {
    }

    /** A GL account across offices and currencies, in the base currency. */
    public record Account(Long glAccountId, String glCode, String glName, int classification, BigDecimal baseDebit, BigDecimal baseCredit) {
    }

    public record TrialBalance(LocalDate asOfDate, Long officeId, String baseCurrency, List<Account> accounts, List<Row> rows,
            BigDecimal totalDebit, BigDecimal totalCredit, BigDecimal difference, List<String> untranslatedCurrencies,
            List<String> translatedAtFirstRate) {
    }

    public TrialBalance trialBalance(final LocalDate asOf, final Long officeId) {
        final String base = this.settings.baseCurrency()
                .orElseThrow(() -> new GeneralPlatformDomainRuleException("error.msg.translatedtrialbalance.no.base.currency",
                        "Set the accounting base currency (global configuration " + FxSettings.BASE_CURRENCY + ") first."));
        final LocalDate asOfDate = asOf == null ? DateUtils.getBusinessLocalDate() : asOf;
        final int decimals = this.store.currencyDecimals(base).orElse(2);
        final Map<Translation.Key, Translation.Historical> historical = Translation
                .historical(this.store.dailyNets(base, asOfDate, null, null, officeId), this.store::accountingRateHistory, decimals);
        final Map<String, Optional<BigDecimal>> closing = new LinkedHashMap<>();
        final Set<String> untranslated = new TreeSet<>();
        final Set<String> atFirstRate = new TreeSet<>();
        final List<Row> rows = new ArrayList<>();
        final Map<Long, Account> accounts = new LinkedHashMap<>();
        for (final FxStore.Balance balance : this.store.balances(asOfDate, officeId)) {
            final BigDecimal net = balance.debits().subtract(balance.credits());
            BigDecimal baseBalance;
            String basis;
            BigDecimal closingRate = null;
            BigDecimal atClosing = null;
            if (base.equals(balance.currencyCode())) {
                baseBalance = net;
                basis = "BASE";
            } else {
                final Translation.Historical h = historical
                        .get(new Translation.Key(balance.officeId(), balance.glAccountId(), balance.currencyCode()));
                if (h == null || h.base() == null) {
                    untranslated.add(balance.currencyCode());
                    rows.add(
                            new Row(balance.officeId(), balance.glAccountId(), balance.glCode(), balance.glName(), balance.classification(),
                                    balance.currencyCode(), balance.debits(), balance.credits(), net, null, "NO_RATE", null, null));
                    continue;
                }
                baseBalance = h.base();
                basis = h.atFirstRate() ? "HISTORICAL_FROM_FIRST_RATE" : "HISTORICAL";
                if (h.atFirstRate()) {
                    atFirstRate.add(balance.currencyCode());
                }
                if (RevaluationService.REVALUED.contains(balance.classification())) {
                    final Optional<BigDecimal> rate = closing.computeIfAbsent(balance.currencyCode(),
                            c -> this.store.accountingRate(c, asOfDate));
                    if (rate.isPresent()) {
                        closingRate = rate.get();
                        atClosing = net.multiply(rate.get()).setScale(decimals, RoundingMode.HALF_EVEN);
                    }
                }
            }
            rows.add(new Row(balance.officeId(), balance.glAccountId(), balance.glCode(), balance.glName(), balance.classification(),
                    balance.currencyCode(), balance.debits(), balance.credits(), net, baseBalance, basis, closingRate, atClosing));
            accounts.merge(balance.glAccountId(), side(balance, baseBalance), (a, b) -> new Account(a.glAccountId(), a.glCode(), a.glName(),
                    a.classification(), a.baseDebit().add(b.baseDebit()), a.baseCredit().add(b.baseCredit())));
        }
        final List<Account> netted = accounts.values().stream().map(a -> {
            final BigDecimal net = a.baseDebit().subtract(a.baseCredit());
            return new Account(a.glAccountId(), a.glCode(), a.glName(), a.classification(), net.max(BigDecimal.ZERO),
                    net.negate().max(BigDecimal.ZERO));
        }).toList();
        final BigDecimal debit = netted.stream().map(Account::baseDebit).reduce(BigDecimal.ZERO, BigDecimal::add);
        final BigDecimal credit = netted.stream().map(Account::baseCredit).reduce(BigDecimal.ZERO, BigDecimal::add);
        return new TrialBalance(asOfDate, officeId, base, netted, rows, debit, credit, debit.subtract(credit), List.copyOf(untranslated),
                List.copyOf(atFirstRate));
    }

    private static Account side(final FxStore.Balance balance, final BigDecimal baseBalance) {
        return new Account(balance.glAccountId(), balance.glCode(), balance.glName(), balance.classification(),
                baseBalance.max(BigDecimal.ZERO), baseBalance.negate().max(BigDecimal.ZERO));
    }
}
