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

import static org.apache.fineract.accounting.fx.FxJson.fail;
import static org.apache.fineract.accounting.fx.FxJson.has;
import static org.apache.fineract.accounting.fx.FxJson.text;
import static org.apache.fineract.accounting.fx.FxJson.throwIf;
import static org.apache.fineract.accounting.fx.FxJson.upper;
import static org.apache.fineract.accounting.fx.FxJson.whole;

import com.google.gson.JsonElement;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.accounting.glaccount.domain.GLAccount;
import org.apache.fineract.accounting.glaccount.domain.GLAccountRepository;
import org.apache.fineract.accounting.journalentry.domain.JournalEntry;
import org.apache.fineract.accounting.journalentry.domain.JournalEntryRepository;
import org.apache.fineract.accounting.journalentry.domain.JournalEntryType;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResultBuilder;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.organisation.office.domain.Office;
import org.apache.fineract.organisation.office.domain.OfficeRepositoryWrapper;
import org.springframework.stereotype.Service;

/**
 * Revaluing foreign-currency assets and liabilities at the closing accounting rate. For each office, balance-sheet
 * asset or liability account and foreign currency, the difference between the balance at the closing rate and what the
 * books hold for it in the base currency (its entries at their historical rates, plus earlier revaluations) is posted
 * in the base currency against the unrealised gain or loss account. Runs move forward in time; only the latest live run
 * can be reversed, and nothing is posted into a closed period.
 */
@Service
@RequiredArgsConstructor
public class RevaluationService {

    private static final String RESOURCE = "revaluation";
    private static final Set<String> PARAMS = Set.of("asOfDate", "gainGlAccountId", "lossGlAccountId", "currencyCode", "note", "locale",
            "dateFormat");
    static final List<Integer> REVALUED = List.of(1, 2);

    private final FxStore store;
    private final FxSettings settings;
    private final FromJsonHelper fromJsonHelper;
    private final PlatformSecurityContext context;
    private final OfficeRepositoryWrapper officeRepository;
    private final GLAccountRepository glAccountRepository;
    private final JournalEntryRepository journalEntryRepository;

    /** What a run as of a date would post, without posting it. */
    public record Preview(LocalDate asOfDate, String baseCurrency, List<FxStore.RevaluationLine> lines, BigDecimal totalGain,
            BigDecimal totalLoss, Map<String, BigDecimal> closingRates, List<String> currenciesWithoutRate,
            List<String> translatedAtFirstRate) {
    }

    public Preview preview(final LocalDate asOfDate, final String currencyCode) {
        final String base = baseCurrency();
        final LocalDate today = DateUtils.getBusinessLocalDate();
        if (asOfDate == null || asOfDate.isAfter(today)) {
            throw new GeneralPlatformDomainRuleException("error.msg.revaluation.as.of.date",
                    "Revalue as of today (" + today + ") or earlier.", asOfDate);
        }
        final int decimals = this.store.currencyDecimals(base).orElse(2);
        final List<FxStore.DailyNet> nets = this.store.dailyNets(base, asOfDate, REVALUED, currencyCode, null);
        final Map<Translation.Key, Translation.Historical> historical = Translation.historical(nets, this.store::accountingRateHistory,
                decimals);
        final Map<Translation.Key, BigDecimal> prior = this.store.priorAdjustments();
        final Map<String, Optional<BigDecimal>> closing = new LinkedHashMap<>();
        final Set<String> withoutRate = new TreeSet<>();
        final Set<String> atFirstRate = new TreeSet<>();
        final Map<Long, String> offices = this.store.officeNames();
        final Map<Long, FxStore.GlFacts> gls = new HashMap<>();
        final List<FxStore.RevaluationLine> lines = new ArrayList<>();
        BigDecimal gain = BigDecimal.ZERO;
        BigDecimal loss = BigDecimal.ZERO;
        for (final Map.Entry<Translation.Key, Translation.Historical> entry : historical.entrySet()) {
            final Translation.Key key = entry.getKey();
            final Optional<BigDecimal> rate = closing.computeIfAbsent(key.currencyCode(), c -> this.store.accountingRate(c, asOfDate));
            if (rate.isEmpty() || entry.getValue().base() == null) {
                withoutRate.add(key.currencyCode());
                continue;
            }
            if (entry.getValue().atFirstRate()) {
                atFirstRate.add(key.currencyCode());
            }
            final BigDecimal foreign = entry.getValue().foreign();
            final BigDecimal historicalBase = entry.getValue().base();
            final BigDecimal before = prior.getOrDefault(key, BigDecimal.ZERO);
            final BigDecimal target = foreign.multiply(rate.get()).setScale(decimals, RoundingMode.HALF_EVEN);
            final BigDecimal difference = target.subtract(historicalBase).subtract(before);
            if (foreign.signum() == 0 && difference.signum() == 0) {
                continue;
            }
            final FxStore.GlFacts gl = gls.computeIfAbsent(key.glAccountId(), id -> this.store.gl(id).orElseThrow());
            lines.add(new FxStore.RevaluationLine(key.officeId(), offices.get(key.officeId()), key.glAccountId(), gl.glCode(), gl.name(),
                    key.currencyCode(), foreign, rate.get(), historicalBase, before, target, difference));
            if (difference.signum() > 0) {
                gain = gain.add(difference);
            } else {
                loss = loss.add(difference.negate());
            }
        }
        if (currencyCode != null && withoutRate.contains(currencyCode)) {
            throw new GeneralPlatformDomainRuleException("error.msg.revaluation.no.rate",
                    currencyCode + " has no accounting rate on " + asOfDate + ".", currencyCode, asOfDate);
        }
        final Map<String, BigDecimal> rates = new LinkedHashMap<>();
        closing.forEach((currency, rate) -> rate.ifPresent(r -> rates.put(currency, r)));
        return new Preview(asOfDate, base, lines, gain, loss, rates, List.copyOf(withoutRate), List.copyOf(atFirstRate));
    }

    public CommandProcessingResult create(final JsonCommand command) {
        final JsonElement element = FxJson.parse(this.fromJsonHelper, command.json(), PARAMS);
        final List<ApiParameterError> errors = new ArrayList<>();
        final LocalDate asOfDate = FxJson.date(element, "asOfDate");
        if (asOfDate == null) {
            errors.add(fail(RESOURCE, "asOfDate", "invalid", "The date to revalue as of, yyyy-MM-dd (or in dateFormat).",
                    text(element, "asOfDate")));
        }
        final Long gainId = whole(element, "gainGlAccountId");
        final Long lossId = whole(element, "lossGlAccountId");
        if (gainId == null) {
            errors.add(fail(RESOURCE, "gainGlAccountId", "required", "The income account unrealised FX gains go to.", null));
        }
        if (lossId == null) {
            errors.add(fail(RESOURCE, "lossGlAccountId", "required", "The expense account unrealised FX losses go to.", null));
        }
        final String currencyCode = upper(element, "currencyCode");
        if (has(element, "currencyCode") && (currencyCode == null || this.store.currencyDecimals(currencyCode).isEmpty())) {
            errors.add(fail(RESOURCE, "currencyCode", "not.in.use", "A currency the organisation uses; leave it out for every currency.",
                    text(element, "currencyCode")));
        }
        final String note = text(element, "note");
        if (note != null && note.length() > 500) {
            errors.add(fail(RESOURCE, "note", "too.long", "At most 500 characters.", null));
        }
        throwIf(errors);
        final FxStore.GlFacts gainGl = postable(gainId, 4, "unrealised FX gains", "an income");
        final FxStore.GlFacts lossGl = postable(lossId, 5, "unrealised FX losses", "an expense");
        final Optional<FxStore.RevaluationRun> latest = this.store.latestLiveRun();
        if (latest.isPresent() && asOfDate.isBefore(latest.get().asOfDate())) {
            throw new GeneralPlatformDomainRuleException("error.msg.revaluation.before.latest",
                    "Run " + latest.get().id() + " revalued as of " + latest.get().asOfDate() + ": a new run is as of that date or later.",
                    latest.get().id());
        }
        final Preview preview = preview(asOfDate, currencyCode);
        final List<FxStore.RevaluationLine> posted = preview.lines().stream().filter(l -> l.difference().signum() != 0).toList();
        if (posted.isEmpty()) {
            throw new GeneralPlatformDomainRuleException("error.msg.revaluation.nothing.to.post",
                    "Nothing to post: every balance is " + "already at the closing rate.");
        }
        requireOpen(posted, asOfDate);
        final Long runId = this.store.insertRun(asOfDate, preview.baseCurrency(), gainGl.id(), lossGl.id(), posted.size(),
                preview.totalGain(), preview.totalLoss(), note, this.context.authenticatedUser().getId());
        final String transactionId = "REVAL" + runId;
        this.store.setRunTransaction(runId, transactionId);
        final Map<Long, Office> offices = new HashMap<>();
        final Map<Long, GLAccount> accounts = new HashMap<>();
        for (final FxStore.RevaluationLine line : posted) {
            this.store.insertLine(runId, line);
            final Office office = offices.computeIfAbsent(line.officeId(), this.officeRepository::findOneWithNotFoundDetection);
            final GLAccount revalued = account(accounts, line.glAccountId());
            final String description = "Revaluation " + runId + " of " + line.currencyCode() + " at " + line.closingRate().toPlainString();
            final BigDecimal amount = line.difference().abs();
            if (line.difference().signum() > 0) {
                adjust(office, revalued, preview.baseCurrency(), transactionId, asOfDate, JournalEntryType.DEBIT, amount, description);
                entry(office, account(accounts, gainGl.id()), preview.baseCurrency(), transactionId, asOfDate, JournalEntryType.CREDIT,
                        amount, description);
            } else {
                entry(office, account(accounts, lossGl.id()), preview.baseCurrency(), transactionId, asOfDate, JournalEntryType.DEBIT,
                        amount, description);
                adjust(office, revalued, preview.baseCurrency(), transactionId, asOfDate, JournalEntryType.CREDIT, amount, description);
            }
        }
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("asOfDate", asOfDate.toString());
        changes.put("baseCurrency", preview.baseCurrency());
        changes.put("lineCount", posted.size());
        changes.put("totalGain", preview.totalGain());
        changes.put("totalLoss", preview.totalLoss());
        changes.put("transactionId", transactionId);
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(runId).with(changes).build();
    }

    public CommandProcessingResult reverse(final JsonCommand command) {
        final FxStore.RevaluationRun run = this.store.run(command.entityId())
                .orElseThrow(() -> new FxNotFoundException("revaluation", command.entityId()));
        if (run.reversedAt() != null) {
            throw new GeneralPlatformDomainRuleException("error.msg.revaluation.already.reversed",
                    "Run " + run.id() + " is already reversed.", run.id());
        }
        final FxStore.RevaluationRun latest = this.store.latestLiveRun().orElseThrow();
        if (!latest.id().equals(run.id())) {
            throw new GeneralPlatformDomainRuleException("error.msg.revaluation.not.latest",
                    "Reverse the later run " + latest.id() + " first: each run builds on the ones before it.", latest.id());
        }
        final List<FxStore.RevaluationLine> lines = this.store.lines(run.id());
        requireOpen(lines, run.asOfDate());
        final String transactionId = "REVAL" + run.id() + "R";
        final Map<Long, Office> offices = new HashMap<>();
        final Map<Long, GLAccount> accounts = new HashMap<>();
        for (final FxStore.RevaluationLine line : lines) {
            final Office office = offices.computeIfAbsent(line.officeId(), this.officeRepository::findOneWithNotFoundDetection);
            final GLAccount revalued = account(accounts, line.glAccountId());
            final String description = "Reversal of revaluation " + run.id();
            final BigDecimal amount = line.difference().abs();
            if (line.difference().signum() > 0) {
                entry(office, account(accounts, run.gainGlAccountId()), run.baseCurrency(), transactionId, run.asOfDate(),
                        JournalEntryType.DEBIT, amount, description);
                adjust(office, revalued, run.baseCurrency(), transactionId, run.asOfDate(), JournalEntryType.CREDIT, amount, description);
            } else {
                adjust(office, revalued, run.baseCurrency(), transactionId, run.asOfDate(), JournalEntryType.DEBIT, amount, description);
                entry(office, account(accounts, run.lossGlAccountId()), run.baseCurrency(), transactionId, run.asOfDate(),
                        JournalEntryType.CREDIT, amount, description);
            }
        }
        this.store.markRunReversed(run.id(), this.context.authenticatedUser().getId());
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(run.id())
                .with(Map.of("transactionId", transactionId, "reversed", true)).build();
    }

    private void requireOpen(final List<FxStore.RevaluationLine> lines, final LocalDate date) {
        final Set<Long> offices = new LinkedHashSet<>();
        lines.forEach(l -> offices.add(l.officeId()));
        for (final Long officeId : offices) {
            if (this.store.closed(officeId, date)) {
                throw new GeneralPlatformDomainRuleException("error.msg.revaluation.period.closed",
                        "Office " + officeId + " has closed its books on or after " + date + ".", officeId, date);
            }
        }
    }

    private void adjust(final Office office, final GLAccount account, final String base, final String transactionId, final LocalDate date,
            final JournalEntryType type, final BigDecimal amount, final String description) {
        this.journalEntryRepository.saveAndFlush(
                JournalEntry.createTranslationAdjustment(office, account, base, transactionId, date, type, amount, description));
    }

    private void entry(final Office office, final GLAccount account, final String base, final String transactionId, final LocalDate date,
            final JournalEntryType type, final BigDecimal amount, final String description) {
        this.journalEntryRepository.saveAndFlush(JournalEntry.createNew(office, null, account, base, transactionId, false, date, type,
                amount, description, null, null, null, null, null, null, null));
    }

    private GLAccount account(final Map<Long, GLAccount> cache, final Long id) {
        return cache.computeIfAbsent(id, key -> this.glAccountRepository.findById(key)
                .orElseThrow(() -> new GeneralPlatformDomainRuleException("error.msg.glaccount.id.invalid", "No GL account " + key, key)));
    }

    private FxStore.GlFacts postable(final Long id, final int classification, final String use, final String kind) {
        final FxStore.GlFacts gl = this.store.gl(id)
                .orElseThrow(() -> new GeneralPlatformDomainRuleException("error.msg.glaccount.id.invalid", "No GL account " + id, id));
        FxRateService.requirePostable(gl, use);
        if (gl.classification() != classification) {
            throw new GeneralPlatformDomainRuleException("error.msg.revaluation.gl.classification",
                    use + " go to " + kind + " account; " + gl.glCode() + " isn't one.", gl.id());
        }
        return gl;
    }

    private String baseCurrency() {
        return this.settings.baseCurrency()
                .orElseThrow(() -> new GeneralPlatformDomainRuleException("error.msg.revaluation.no.base.currency",
                        "Set the accounting base currency (global configuration " + FxSettings.BASE_CURRENCY + ") first."));
    }
}
