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
package org.apache.fineract.accounting.budget.service;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.reflect.TypeToken;
import java.lang.reflect.Type;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.accounting.budget.exception.BudgetNotFoundException;
import org.apache.fineract.accounting.budget.service.BudgetRules.Variance;
import org.apache.fineract.accounting.budget.service.BudgetStore.AccountFacts;
import org.apache.fineract.accounting.budget.service.BudgetStore.ActualRow;
import org.apache.fineract.accounting.budget.service.BudgetStore.BudgetData;
import org.apache.fineract.accounting.budget.service.BudgetStore.LineData;
import org.apache.fineract.accounting.budget.service.BudgetStore.NewLine;
import org.apache.fineract.accounting.budget.service.BudgetStore.PeriodRow;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResultBuilder;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.infrastructure.security.service.OfficeScope;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.useradministration.domain.AppUser;
import org.springframework.stereotype.Service;

/**
 * Budgets (row 41): a budget per fiscal year and currency, with a line per GL account and office (or the whole bank)
 * and an amount for every period of the year; drafts are approved, approved budgets are revised into a new version, and
 * actuals are read from the ledger per period, against the budget.
 */
@Service
@RequiredArgsConstructor
public class BudgetService {

    private static final Type MAP = new TypeToken<Map<String, Object>>() {}.getType();
    private static final Set<String> CREATE_PARAMS = Set.of("name", "fiscalYearId", "currencyCode", "varianceThresholdPercent", "note",
            "locale");
    private static final Set<String> UPDATE_PARAMS = Set.of("varianceThresholdPercent", "note", "lines", "locale");
    private static final Set<String> LINE_FIELDS = Set.of("glAccountId", "officeId", "amounts", "annualAmount", "note");
    private static final BigDecimal MAX_THRESHOLD = BigDecimal.valueOf(1000);
    private static final BigDecimal MAX_AMOUNT = new BigDecimal("1E15");

    /** A budget with its lines, as the user may see them. */
    public record BudgetView(BudgetData budget, List<PeriodRow> periods, List<LineView> lines) {
    }

    public record LineView(Long lineId, Long glAccountId, String glCode, String glName, String accountType, Long officeId,
            String officeName, String note, List<BigDecimal> amounts, BigDecimal total) {
    }

    public record PeriodActual(int periodNumber, BigDecimal budget, BigDecimal actual, BigDecimal variance) {
    }

    public record LineActual(Long lineId, Long glAccountId, String glCode, String glName, String accountType, Long officeId,
            String officeName, List<PeriodActual> periods, BigDecimal budget, BigDecimal actual, BigDecimal variance,
            BigDecimal variancePercent, Boolean favourable, boolean attention) {
    }

    public record Totals(BigDecimal budget, BigDecimal actual, BigDecimal variance) {
    }

    public record Actuals(Long budgetId, String name, int version, String status, Long fiscalYearId, String fiscalYearName,
            String currencyCode, int fromPeriod, int toPeriod, BigDecimal varianceThresholdPercent, List<PeriodRow> periods,
            List<LineActual> lines, Totals income, Totals expenses, Totals netProfit, int linesNeedingAttention) {
    }

    private final BudgetStore store;
    private final OfficeScope officeScope;
    private final PlatformSecurityContext context;
    private final FromJsonHelper fromJsonHelper;

    // ---- reads

    public List<BudgetData> budgets(final Long fiscalYearId, final String status, final String name) {
        read();
        return this.store.budgets(fiscalYearId, upper(status), trimmed(name));
    }

    public BudgetView budget(final Long id) {
        read();
        final BudgetData b = this.store.budget(id).orElseThrow(() -> BudgetNotFoundException.budget(id));
        final int decimals = this.store.decimalPlaces(b.currencyCode());
        final List<LineView> lines = visibleLines(b.id()).stream().map(l -> {
            final List<BigDecimal> amounts = l.amounts().stream().map(a -> a.setScale(decimals, RoundingMode.HALF_UP)).toList();
            return new LineView(l.id(), l.glAccountId(), l.glCode(), l.glName(), BudgetRules.typeName(l.accountType()), l.officeId(),
                    l.officeName(), l.note(), amounts, amounts.stream().reduce(BigDecimal.ZERO, BigDecimal::add));
        }).toList();
        return new BudgetView(b, this.store.periods(b.fiscalYearId()), lines);
    }

    /** Budget against actual for periods from to (default every period), optionally for one office's lines. */
    public Actuals actuals(final Long id, final Integer fromPeriod, final Integer toPeriod, final Long officeId) {
        read();
        final BudgetData b = this.store.budget(id).orElseThrow(() -> BudgetNotFoundException.budget(id));
        final List<PeriodRow> periods = this.store.periods(b.fiscalYearId());
        final int from = fromPeriod == null ? 1 : fromPeriod;
        final int to = toPeriod == null ? periods.size() : toPeriod;
        if (from < 1 || to > periods.size() || from > to) {
            throw new PlatformApiDataValidationException(List.of(error("fromPeriod", "invalid",
                    "fromPeriod and toPeriod: period numbers from 1 to " + periods.size() + ", fromPeriod not after toPeriod.", from)));
        }
        final int decimals = this.store.decimalPlaces(b.currencyCode());
        final List<LineData> lines = visibleLines(b.id()).stream().filter(l -> officeId == null || officeId.equals(l.officeId())).toList();
        final Map<String, BigDecimal> byOffice = new HashMap<>();
        final Map<String, BigDecimal> byBank = new HashMap<>();
        for (final ActualRow r : this.store.actuals(b.id(), b.fiscalYearId(), b.currencyCode(), from, to)) {
            byOffice.merge(r.accountId() + "/" + r.officeId() + "/" + r.periodNumber(), r.debitsLessCredits(), BigDecimal::add);
            byBank.merge(r.accountId() + "/" + r.periodNumber(), r.debitsLessCredits(), BigDecimal::add);
        }
        final List<LineActual> result = new ArrayList<>();
        BigDecimal incomeBudget = BigDecimal.ZERO;
        BigDecimal incomeActual = BigDecimal.ZERO;
        BigDecimal expenseBudget = BigDecimal.ZERO;
        BigDecimal expenseActual = BigDecimal.ZERO;
        int attention = 0;
        for (final LineData l : lines) {
            final List<PeriodActual> perPeriod = new ArrayList<>();
            BigDecimal budget = BigDecimal.ZERO;
            BigDecimal actual = BigDecimal.ZERO;
            for (int p = from; p <= to; p++) {
                final BigDecimal planned = p <= l.amounts().size() ? l.amounts().get(p - 1) : BigDecimal.ZERO;
                final BigDecimal dlc = l.officeId() == null ? byBank.getOrDefault(l.glAccountId() + "/" + p, BigDecimal.ZERO)
                        : byOffice.getOrDefault(l.glAccountId() + "/" + l.officeId() + "/" + p, BigDecimal.ZERO);
                final BigDecimal done = BudgetRules.natural(l.accountType(), dlc);
                final Variance v = BudgetRules.variance(l.accountType(), planned, done, null, decimals);
                perPeriod.add(new PeriodActual(p, v.budget(), v.actual(), v.variance()));
                budget = budget.add(planned);
                actual = actual.add(done);
            }
            final Variance v = BudgetRules.variance(l.accountType(), budget, actual, b.varianceThresholdPercent(), decimals);
            if (v.attention()) {
                attention++;
            }
            if (l.accountType() == BudgetRules.INCOME) {
                incomeBudget = incomeBudget.add(v.budget());
                incomeActual = incomeActual.add(v.actual());
            } else if (l.accountType() == BudgetRules.EXPENSE) {
                expenseBudget = expenseBudget.add(v.budget());
                expenseActual = expenseActual.add(v.actual());
            }
            result.add(new LineActual(l.id(), l.glAccountId(), l.glCode(), l.glName(), BudgetRules.typeName(l.accountType()), l.officeId(),
                    l.officeName(), perPeriod, v.budget(), v.actual(), v.variance(), v.variancePercent(), v.favourable(), v.attention()));
        }
        final Totals income = new Totals(incomeBudget, incomeActual, incomeActual.subtract(incomeBudget));
        final Totals expenses = new Totals(expenseBudget, expenseActual, expenseActual.subtract(expenseBudget));
        final BigDecimal netBudget = incomeBudget.subtract(expenseBudget);
        final BigDecimal netActual = incomeActual.subtract(expenseActual);
        return new Actuals(b.id(), b.name(), b.version(), b.status(), b.fiscalYearId(), b.fiscalYearName(), b.currencyCode(), from, to,
                b.varianceThresholdPercent(), periods.subList(from - 1, to), result, income, expenses,
                new Totals(netBudget, netActual, netActual.subtract(netBudget)), attention);
    }

    private void read() {
        this.context.authenticatedUser().validateHasReadPermission("BUDGET");
    }

    /** The lines of offices the user sees; whole-bank lines only for a head office user. */
    private List<LineData> visibleLines(final Long budgetId) {
        final String pattern = this.officeScope.pattern();
        final String own = pattern.substring(0, pattern.length() - 1);
        final boolean headOffice = ".".equals(own);
        return this.store.lines(budgetId).stream()
                .filter(l -> l.officeId() == null ? headOffice : l.officeHierarchy() != null && l.officeHierarchy().startsWith(own))
                .toList();
    }

    // ---- writes

    public CommandProcessingResult create(final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), CREATE_PARAMS);
        final AppUser user = this.context.authenticatedUser();
        final String name = trimmed(command.stringValueOfParameterNamedAllowingNull("name"));
        final Long fiscalYearId = command.longValueOfParameterNamed("fiscalYearId");
        final String currency = upper(command.stringValueOfParameterNamedAllowingNull("currencyCode"));
        final List<ApiParameterError> errors = new ArrayList<>();
        final BigDecimal threshold = decimal(member(command, "varianceThresholdPercent"), "varianceThresholdPercent", errors);
        final String note = trimmed(command.stringValueOfParameterNamedAllowingNull("note"));
        if (name == null || name.length() > 100) {
            errors.add(error("name", "invalid", "name: required, at most 100 characters.", name));
        }
        if (fiscalYearId == null) {
            errors.add(error("fiscalYearId", "required", "fiscalYearId: the fiscal year the budget is for.", null));
        }
        if (currency == null) {
            errors.add(error("currencyCode", "required", "currencyCode: the currency of the budget.", null));
        }
        checkThreshold(threshold, errors);
        if (note != null && note.length() > 500) {
            errors.add(error("note", "too.long", "note: at most 500 characters.", null));
        }
        throwIf(errors);
        if (this.store.fiscalYearName(fiscalYearId).isEmpty()) {
            throw BudgetNotFoundException.fiscalYear(fiscalYearId);
        }
        if (!this.store.currencyExists(currency)) {
            throw new GeneralPlatformDomainRuleException("error.msg.budget.currency.unknown", "The bank does not use " + currency + ".",
                    currency);
        }
        if (this.store.nameTaken(name)) {
            throw new GeneralPlatformDomainRuleException("error.msg.budget.name.taken",
                    "A budget named '" + name + "' exists: revise it to change it.", name);
        }
        final Long id = this.store.insertBudget(name, 1, null, fiscalYearId, currency, threshold, note, user.getId(),
                DateUtils.getLocalDateTimeOfTenant());
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(id).build();
    }

    public CommandProcessingResult update(final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), UPDATE_PARAMS);
        final BudgetData b = draft(command.entityId());
        final List<ApiParameterError> errors = new ArrayList<>();
        final BigDecimal threshold = command.parameterExists("varianceThresholdPercent")
                ? decimal(member(command, "varianceThresholdPercent"), "varianceThresholdPercent", errors)
                : b.varianceThresholdPercent();
        final String note = command.parameterExists("note") ? trimmed(command.stringValueOfParameterNamedAllowingNull("note")) : b.note();
        checkThreshold(threshold, errors);
        if (note != null && note.length() > 500) {
            errors.add(error("note", "too.long", "note: at most 500 characters.", null));
        }
        throwIf(errors);
        final List<NewLine> lines = command.parameterExists("lines") ? lines(b, command) : null;
        if (lines != null) {
            this.store.replaceLines(b.id(), lines);
        }
        this.store.updateBudget(b.id(), threshold, note, DateUtils.getLocalDateTimeOfTenant());
        final Map<String, Object> changes = new LinkedHashMap<>();
        if (!Objects.equals(threshold, b.varianceThresholdPercent())) {
            changes.put("varianceThresholdPercent", threshold);
        }
        if (!Objects.equals(note, b.note())) {
            changes.put("note", note);
        }
        if (lines != null) {
            changes.put("lines", lines.size());
        }
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(b.id()).with(changes).build();
    }

    /**
     * The new lines of a draft, all of them: they replace every line it has. The user must see every office of the
     * lines it has and of the lines it gets.
     */
    private List<NewLine> lines(final BudgetData b, final JsonCommand command) {
        final List<PeriodRow> periods = this.store.periods(b.fiscalYearId());
        final int decimals = this.store.decimalPlaces(b.currencyCode());
        final String pattern = this.officeScope.pattern();
        final String own = pattern.substring(0, pattern.length() - 1);
        final boolean headOffice = ".".equals(own);
        for (final LineData existing : this.store.lines(b.id())) {
            final boolean sees = existing.officeId() == null ? headOffice
                    : existing.officeHierarchy() != null && existing.officeHierarchy().startsWith(own);
            if (!sees) {
                throw new GeneralPlatformDomainRuleException("error.msg.budget.lines.outside.scope",
                        "This budget has lines for offices outside yours: only a user who sees them all can replace them.", b.id());
            }
        }
        final JsonArray array = this.fromJsonHelper.extractJsonArrayNamed("lines", command.parsedJson());
        if (array == null) {
            throw new PlatformApiDataValidationException(
                    List.of(error("lines", "required", "lines: the budget's lines, [] for none.", null)));
        }
        if (array.size() > BudgetRules.MAX_LINES) {
            throw new PlatformApiDataValidationException(
                    List.of(error("lines", "too.many", "A budget has at most " + BudgetRules.MAX_LINES + " lines.", array.size())));
        }
        final List<ApiParameterError> errors = new ArrayList<>();
        final List<NewLine> lines = new ArrayList<>();
        final Set<String> seen = new HashSet<>();
        final Set<Long> wholeBank = new HashSet<>();
        final Set<Long> byOffice = new HashSet<>();
        for (int i = 0; i < array.size(); i++) {
            final String at = "lines[" + i + "]";
            final JsonElement element = array.get(i);
            if (!element.isJsonObject()) {
                errors.add(error(at, "invalid", "Each line is {glAccountId, officeId, amounts or annualAmount, note}.", null));
                continue;
            }
            final JsonObject o = element.getAsJsonObject();
            final Set<String> unknown = new HashSet<>(o.keySet());
            unknown.removeAll(LINE_FIELDS);
            if (!unknown.isEmpty()) {
                errors.add(error(at, "unsupported", "Unknown fields: " + String.join(", ", unknown) + ".", null));
                continue;
            }
            final Long accountId = this.fromJsonHelper.extractLongNamed("glAccountId", element);
            final Long officeId = this.fromJsonHelper.extractLongNamed("officeId", element);
            final String note = trimmed(this.fromJsonHelper.extractStringNamed("note", element));
            final AccountFacts account = accountId == null ? null : this.store.account(accountId).orElse(null);
            if (account == null) {
                errors.add(error(at + ".glAccountId", "invalid", "A GL account that exists.", accountId));
                continue;
            }
            if (!account.detail() || account.offBalanceSheet()) {
                errors.add(error(at + ".glAccountId", "invalid",
                        "Account " + account.glCode() + " must be an on-balance-sheet detail account.", accountId));
                continue;
            }
            if (account.currencyCode() != null && !account.currencyCode().equals(b.currencyCode())) {
                errors.add(error(at + ".glAccountId", "currency", "Account " + account.glCode() + " is kept in " + account.currencyCode()
                        + ", the budget in " + b.currencyCode() + ".", accountId));
                continue;
            }
            if (officeId == null) {
                if (!headOffice) {
                    errors.add(error(at + ".officeId", "required", "officeId: only a head office user budgets for the whole bank.", null));
                    continue;
                }
            } else {
                final String hierarchy = this.store.officeHierarchy(officeId).orElse(null);
                if (hierarchy == null || !hierarchy.startsWith(own)) {
                    errors.add(error(at + ".officeId", "invalid", "An office that is yours or under yours.", officeId));
                    continue;
                }
            }
            if (!seen.add(accountId + "/" + officeId)) {
                errors.add(error(at, "duplicate", "Account " + account.glCode() + " has a line for this office already.", accountId));
                continue;
            }
            (officeId == null ? wholeBank : byOffice).add(accountId);
            if (wholeBank.contains(accountId) && byOffice.contains(accountId)) {
                errors.add(error(at, "mixed",
                        "Account " + account.glCode() + " is budgeted either for the whole bank or per office, not both.", accountId));
                continue;
            }
            final List<BigDecimal> amounts = amounts(o, at, periods.size(), decimals, errors);
            if (amounts != null) {
                if (note != null && note.length() > 200) {
                    errors.add(error(at + ".note", "too.long", "At most 200 characters.", null));
                    continue;
                }
                lines.add(new NewLine(accountId, officeId, note, amounts));
            }
        }
        throwIf(errors);
        return lines;
    }

    private static List<BigDecimal> amounts(final JsonObject o, final String at, final int periods, final int decimals,
            final List<ApiParameterError> errors) {
        final boolean list = o.has("amounts");
        final boolean annual = o.has("annualAmount");
        if (list == annual) {
            errors.add(error(at, "amounts", "Give amounts (one per period, " + periods + ") or annualAmount (spread evenly), not both.",
                    null));
            return null;
        }
        final List<BigDecimal> amounts;
        if (annual) {
            final int before = errors.size();
            final BigDecimal total = decimal(o.get("annualAmount"), at + ".annualAmount", errors);
            if (errors.size() > before) {
                return null;
            }
            if (!valid(total, decimals)) {
                errors.add(error(at + ".annualAmount", "invalid", "An amount of 0 or more with at most " + decimals + " decimals.", total));
                return null;
            }
            amounts = BudgetRules.spreadEvenly(total, periods, decimals);
        } else {
            final JsonArray given = o.get("amounts").isJsonArray() ? o.getAsJsonArray("amounts") : null;
            if (given == null || given.size() != periods) {
                errors.add(error(at + ".amounts", "count", "One amount per period of the fiscal year: " + periods + ".", null));
                return null;
            }
            amounts = new ArrayList<>();
            for (int p = 0; p < given.size(); p++) {
                final int before = errors.size();
                final BigDecimal amount = decimal(given.get(p), at + ".amounts[" + p + "]", errors);
                if (errors.size() > before) {
                    return null;
                }
                if (!valid(amount, decimals)) {
                    errors.add(error(at + ".amounts[" + p + "]", "invalid",
                            "An amount of 0 or more with at most " + decimals + " decimals.", null));
                    return null;
                }
                amounts.add(amount);
            }
        }
        return amounts;
    }

    private static boolean valid(final BigDecimal amount, final int decimals) {
        return amount != null && amount.signum() >= 0 && amount.compareTo(MAX_AMOUNT) < 0
                && amount.stripTrailingZeros().scale() <= decimals;
    }

    public CommandProcessingResult approve(final JsonCommand command) {
        final BudgetData b = draft(command.entityId());
        if (b.lineCount() == 0) {
            throw new GeneralPlatformDomainRuleException("error.msg.budget.no.lines", "Budget " + b.name() + " has no lines to approve.",
                    b.id());
        }
        final AppUser user = this.context.authenticatedUser();
        if (b.revisionOf() != null) {
            this.store.lockBudget(b.revisionOf()).filter(prev -> BudgetRules.APPROVED.equals(prev.status()))
                    .ifPresent(prev -> this.store.setStatus(prev.id(), BudgetRules.SUPERSEDED));
        }
        this.store.approve(b.id(), user.getId(), DateUtils.getLocalDateTimeOfTenant());
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("status", BudgetRules.APPROVED);
        if (b.revisionOf() != null) {
            changes.put("supersedes", b.revisionOf());
        }
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(b.id()).with(changes).build();
    }

    /** A new draft version copied from an approved budget; approving it supersedes the one it revises. */
    public CommandProcessingResult revise(final JsonCommand command) {
        final BudgetData b = this.store.lockBudget(command.entityId())
                .orElseThrow(() -> BudgetNotFoundException.budget(command.entityId()));
        if (!BudgetRules.APPROVED.equals(b.status())) {
            throw new GeneralPlatformDomainRuleException("error.msg.budget.not.approved",
                    "Only the approved version of a budget is revised; version " + b.version() + " is " + b.status() + ".", b.id());
        }
        if (this.store.hasDraftVersion(b.name())) {
            throw new GeneralPlatformDomainRuleException("error.msg.budget.draft.exists",
                    "Budget " + b.name() + " has a draft version already: change that one.", b.id());
        }
        final Long id = this.store.insertBudget(b.name(), this.store.latestVersion(b.name()) + 1, b.id(), b.fiscalYearId(),
                b.currencyCode(), b.varianceThresholdPercent(), b.note(), this.context.authenticatedUser().getId(),
                DateUtils.getLocalDateTimeOfTenant());
        this.store.replaceLines(id,
                this.store.lines(b.id()).stream().map(l -> new NewLine(l.glAccountId(), l.officeId(), l.note(), l.amounts())).toList());
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("revises", b.id());
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(id).with(changes).build();
    }

    public CommandProcessingResult delete(final JsonCommand command) {
        final BudgetData b = draft(command.entityId());
        this.store.deleteBudget(b.id());
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(b.id()).build();
    }

    private BudgetData draft(final Long id) {
        final BudgetData b = this.store.lockBudget(id).orElseThrow(() -> BudgetNotFoundException.budget(id));
        if (!BudgetRules.DRAFT.equals(b.status())) {
            throw new GeneralPlatformDomainRuleException("error.msg.budget.not.draft",
                    "Budget " + b.name() + " version " + b.version() + " is " + b.status() + ": revise it to change it.", b.id());
        }
        return b;
    }

    // ---- helpers

    private static void checkThreshold(final BigDecimal threshold, final List<ApiParameterError> errors) {
        if (threshold != null && (threshold.signum() < 0 || threshold.compareTo(MAX_THRESHOLD) > 0)) {
            errors.add(error("varianceThresholdPercent", "invalid", "varianceThresholdPercent: from 0 to 1000.", threshold));
        }
    }

    private static void throwIf(final List<ApiParameterError> errors) {
        if (!errors.isEmpty()) {
            throw new PlatformApiDataValidationException(errors);
        }
    }

    private static ApiParameterError error(final String parameter, final String code, final String message, final Object value) {
        return ApiParameterError.parameterErrorWithValue("validation.msg.budget." + parameter + "." + code, message, parameter,
                value == null ? null : Objects.toString(value));
    }

    private static String trimmed(final String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static String upper(final String s) {
        return s == null || s.isBlank() ? null : s.trim().toUpperCase(Locale.ROOT);
    }

    private static JsonElement member(final JsonCommand command, final String name) {
        return command.parsedJson().getAsJsonObject().get(name);
    }

    /** A number as plain JSON, 1500 or 1500.25 (a numeric string is taken too); no locale. Absent or null: null. */
    static BigDecimal decimal(final JsonElement value, final String parameter, final List<ApiParameterError> errors) {
        if (value == null || value.isJsonNull()) {
            return null;
        }
        BigDecimal number = null;
        if (value.isJsonPrimitive() && !value.getAsJsonPrimitive().isBoolean()) {
            try {
                number = new BigDecimal(value.getAsString().trim());
            } catch (NumberFormatException e) {
                number = null;
            }
        }
        if (number == null) {
            errors.add(error(parameter, "not.a.number", parameter + ": a number such as 1500.00.", null));
        }
        return number;
    }
}
