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
package org.apache.fineract.accounting.profitability.service;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.reflect.TypeToken;
import java.lang.reflect.Type;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.accounting.profitability.exception.ProfitabilityNotFoundException;
import org.apache.fineract.accounting.profitability.service.ProfitabilityRules.Basis;
import org.apache.fineract.accounting.profitability.service.ProfitabilityRules.Dimension;
import org.apache.fineract.accounting.profitability.service.ProfitabilityRules.GroupBy;
import org.apache.fineract.accounting.profitability.service.ProfitabilityRules.MatchType;
import org.apache.fineract.accounting.profitability.service.ProfitabilityRules.Rule;
import org.apache.fineract.accounting.profitability.service.ProfitabilityStore.AccountFacts;
import org.apache.fineract.accounting.profitability.service.ProfitabilityStore.AllocationRow;
import org.apache.fineract.accounting.profitability.service.ProfitabilityStore.LedgerRow;
import org.apache.fineract.accounting.profitability.service.ProfitabilityStore.OfficeRow;
import org.apache.fineract.accounting.profitability.service.ProfitabilityStore.ProfitCentreData;
import org.apache.fineract.accounting.profitability.service.ProfitabilityStore.RuleRow;
import org.apache.fineract.accounting.profitability.service.ProfitabilityStore.TargetRow;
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
 * Profitability (row 42): profit centres beside offices, the rules that put income and expenses in a profit centre, the
 * rules that move shared costs, and the report that works them out from the ledger.
 */
@Service
@RequiredArgsConstructor
public class ProfitabilityService {

    private static final Type MAP = new TypeToken<Map<String, Object>>() {}.getType();
    private static final Set<String> CENTRE_PARAMS = Set.of("code", "name", "description");
    private static final Set<String> RULES_PARAMS = Set.of("rules");
    private static final Set<String> RULE_FIELDS = Set.of("matchType", "matchValue", "profitCentreId");
    private static final Set<String> ALLOCATION_FIELDS = Set.of("name", "dimension", "sourceId", "basis", "targets", "glAccountIds");
    private static final Set<String> TARGET_FIELDS = Set.of("id", "percent");
    private static final int MAX_RULES = 1000;
    private static final int MAX_ALLOCATIONS = 200;
    private static final int MAX_TARGETS = 500;
    private static final long MAX_DAYS = 3660;
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    private static final String UNASSIGNED = "UNASSIGNED";

    public record ProfitCentreView(Long id, String code, String name, String description, int ruleCount) {
    }

    public record RuleView(int priority, String matchType, long matchValue, String matchName, Long profitCentreId, String profitCentreCode,
            String profitCentreName) {
    }

    public record TargetView(Long id, String name, BigDecimal percent) {
    }

    public record AllocationRuleView(Long id, String name, String dimension, Long sourceId, String sourceName, String basis,
            List<TargetView> targets, List<Long> glAccountIds) {
    }

    public record AccountAmount(Long glAccountId, String glCode, String name, String accountType, BigDecimal amount) {
    }

    public record Group(Long officeId, String officeName, Long profitCentreId, String profitCentreCode, String profitCentreName,
            BigDecimal income, BigDecimal expense, BigDecimal allocatedIn, BigDecimal allocatedOut, BigDecimal netProfit,
            BigDecimal costToIncomePercent, List<AccountAmount> accounts) {
    }

    public record Allocation(String rule, String basis, Long sourceId, String sourceName, Long targetId, String targetName,
            BigDecimal amount) {
    }

    public record Totals(BigDecimal income, BigDecimal expense, BigDecimal netProfit, BigDecimal costToIncomePercent) {
    }

    public record Report(LocalDate fromDate, LocalDate toDate, String currencyCode, String groupBy, boolean allocationApplied,
            String allocationNote, List<Group> groups, List<Allocation> allocations, Totals totals) {
    }

    private final ProfitabilityStore store;
    private final OfficeScope officeScope;
    private final PlatformSecurityContext context;
    private final FromJsonHelper fromJsonHelper;

    // ---- profit centres

    public List<ProfitCentreView> profitCentres() {
        read();
        return this.store.profitCentres().stream().map(ProfitabilityService::view).toList();
    }

    public ProfitCentreView profitCentre(final Long id) {
        read();
        return view(this.store.profitCentre(id).orElseThrow(() -> ProfitabilityNotFoundException.profitCentre(id)));
    }

    private static ProfitCentreView view(final ProfitCentreData c) {
        return new ProfitCentreView(c.id(), c.code(), c.name(), c.description(), c.ruleCount());
    }

    public CommandProcessingResult createProfitCentre(final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), CENTRE_PARAMS);
        final AppUser user = this.context.authenticatedUser();
        final String code = upper(command.stringValueOfParameterNamedAllowingNull("code"));
        final String name = trimmed(command.stringValueOfParameterNamedAllowingNull("name"));
        final String description = trimmed(command.stringValueOfParameterNamedAllowingNull("description"));
        checkCentre(code, name, description, null);
        final Long id = this.store.insertProfitCentre(code, name, description, user.getId(), DateUtils.getLocalDateTimeOfTenant());
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(id).build();
    }

    public CommandProcessingResult updateProfitCentre(final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), CENTRE_PARAMS);
        final ProfitCentreData c = this.store.profitCentre(command.entityId())
                .orElseThrow(() -> ProfitabilityNotFoundException.profitCentre(command.entityId()));
        final String code = command.parameterExists("code") ? upper(command.stringValueOfParameterNamedAllowingNull("code")) : c.code();
        final String name = command.parameterExists("name") ? trimmed(command.stringValueOfParameterNamedAllowingNull("name")) : c.name();
        final String description = command.parameterExists("description")
                ? trimmed(command.stringValueOfParameterNamedAllowingNull("description"))
                : c.description();
        checkCentre(code, name, description, c.id());
        this.store.updateProfitCentre(c.id(), code, name, description, DateUtils.getLocalDateTimeOfTenant());
        final Map<String, Object> changes = new LinkedHashMap<>();
        if (!Objects.equals(code, c.code())) {
            changes.put("code", code);
        }
        if (!Objects.equals(name, c.name())) {
            changes.put("name", name);
        }
        if (!Objects.equals(description, c.description())) {
            changes.put("description", description);
        }
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(c.id()).with(changes).build();
    }

    public CommandProcessingResult deleteProfitCentre(final JsonCommand command) {
        final ProfitCentreData c = this.store.profitCentre(command.entityId())
                .orElseThrow(() -> ProfitabilityNotFoundException.profitCentre(command.entityId()));
        if (this.store.uses(c.id()) > 0) {
            throw new GeneralPlatformDomainRuleException("error.msg.profitcentre.in.use",
                    "Profit centre " + c.code() + " is named by profit centre or cost allocation rules: change them first.", c.id());
        }
        this.store.deleteProfitCentre(c.id());
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(c.id()).build();
    }

    private void checkCentre(final String code, final String name, final String description, final Long exceptId) {
        final List<ApiParameterError> errors = new ArrayList<>();
        if (code == null || code.length() > 20 || !code.matches("[A-Z0-9_\\-]+")) {
            errors.add(error("code", "invalid", "code: required, at most 20 letters, digits, '-' or '_'.", code));
        } else if (UNASSIGNED.equals(code)) {
            errors.add(error("code", "reserved", "code: UNASSIGNED names what no rule matches.", code));
        }
        if (name == null || name.length() > 100) {
            errors.add(error("name", "invalid", "name: required, at most 100 characters.", name));
        }
        if (description != null && description.length() > 500) {
            errors.add(error("description", "too.long", "description: at most 500 characters.", null));
        }
        throwIf(errors);
        if (this.store.codeTaken(code, exceptId)) {
            throw new GeneralPlatformDomainRuleException("error.msg.profitcentre.code.taken", "A profit centre has code " + code + ".",
                    code);
        }
        if (this.store.nameTaken(name, exceptId)) {
            throw new GeneralPlatformDomainRuleException("error.msg.profitcentre.name.taken", "A profit centre is named " + name + ".",
                    name);
        }
    }

    // ---- profit centre rules

    public List<RuleView> rules() {
        read();
        final Map<Long, ProfitCentreData> centres = centres();
        return this.store.rules().stream().map(r -> {
            final ProfitCentreData c = centres.get(r.profitCentreId());
            return new RuleView(r.priority(), r.matchType().name(), r.matchValue(),
                    this.store.matchName(r.matchType(), r.matchValue()).orElse(null), r.profitCentreId(), c == null ? null : c.code(),
                    c == null ? null : c.name());
        }).toList();
    }

    /** Replaces every rule; the order of the list is the order they are tried in. */
    public CommandProcessingResult replaceRules(final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), RULES_PARAMS);
        final JsonArray array = list(command, "rules", MAX_RULES);
        final Map<Long, ProfitCentreData> centres = centres();
        final List<ApiParameterError> errors = new ArrayList<>();
        final List<RuleRow> rules = new ArrayList<>();
        final Set<String> seen = new HashSet<>();
        for (int i = 0; i < array.size(); i++) {
            final String at = "rules[" + i + "]";
            final JsonObject o = object(array.get(i), at, RULE_FIELDS, errors);
            if (o == null) {
                continue;
            }
            final MatchType type = enumValue(MatchType.class, string(o, "matchType"));
            final Long value = longValue(o, "matchValue");
            final Long centreId = longValue(o, "profitCentreId");
            if (type == null) {
                errors.add(error(at + ".matchType", "invalid", "matchType: one of LOAN_PRODUCT, SAVINGS_PRODUCT, CLIENT_LEGAL_FORM, "
                        + "CLIENT_CLASSIFICATION, CLIENT_TYPE, GL_ACCOUNT, OFFICE.", string(o, "matchType")));
                continue;
            }
            if (value == null || this.store.matchName(type, value).isEmpty()) {
                errors.add(error(at + ".matchValue", "invalid",
                        "matchValue: the id of a " + type.name().toLowerCase(Locale.ROOT).replace('_', ' ') + " that exists"
                                + (type == MatchType.CLIENT_LEGAL_FORM ? " (1 person, 2 entity)." : "."),
                        value));
                continue;
            }
            if (centreId == null || !centres.containsKey(centreId)) {
                errors.add(error(at + ".profitCentreId", "invalid", "profitCentreId: a profit centre that exists.", centreId));
                continue;
            }
            if (!seen.add(type + "/" + value)) {
                errors.add(error(at, "duplicate", "A rule for this " + type + " exists already in the list.", value));
                continue;
            }
            rules.add(new RuleRow(i + 1, type, value, centreId));
        }
        throwIf(errors);
        this.store.replaceRules(rules);
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("rules", rules.size());
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).with(changes).build();
    }

    // ---- cost allocation rules

    public List<AllocationRuleView> allocationRules() {
        read();
        final Map<Long, ProfitCentreData> centres = centres();
        final Map<Long, OfficeRow> offices = this.store.offices();
        return this.store.allocationRules().stream()
                .map(r -> new AllocationRuleView(r.id(), r.name(), r.dimension().name(), r.sourceId(),
                        nameOf(r.dimension(), r.sourceId(), offices, centres), r.basis().name(), r.targets().stream()
                                .map(t -> new TargetView(t.id(), nameOf(r.dimension(), t.id(), offices, centres), t.percent())).toList(),
                        r.glAccountIds()))
                .toList();
    }

    /** Replaces every cost allocation rule, in the order given. */
    public CommandProcessingResult replaceAllocationRules(final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), RULES_PARAMS);
        final JsonArray array = list(command, "rules", MAX_ALLOCATIONS);
        final Map<Long, ProfitCentreData> centres = centres();
        final Map<Long, OfficeRow> offices = this.store.offices();
        final List<ApiParameterError> errors = new ArrayList<>();
        final List<AllocationRow> rules = new ArrayList<>();
        final Map<String, Set<Long>> accountsBySource = new HashMap<>();
        final Set<String> allCostSources = new HashSet<>();
        for (int i = 0; i < array.size(); i++) {
            final String at = "rules[" + i + "]";
            final JsonObject o = object(array.get(i), at, ALLOCATION_FIELDS, errors);
            if (o == null) {
                continue;
            }
            final int before = errors.size();
            final String name = trimmed(string(o, "name"));
            final Dimension dimension = enumValue(Dimension.class, string(o, "dimension"));
            final Long sourceId = longValue(o, "sourceId");
            final Basis basis = enumValue(Basis.class, string(o, "basis"));
            if (name == null || name.length() > 100) {
                errors.add(error(at + ".name", "invalid", "name: required, at most 100 characters.", name));
            }
            if (dimension == null) {
                errors.add(error(at + ".dimension", "invalid", "dimension: OFFICE or PROFIT_CENTRE.", string(o, "dimension")));
            }
            if (basis == null) {
                errors.add(error(at + ".basis", "invalid", "basis: EQUAL, INCOME or FIXED.", string(o, "basis")));
            }
            if (errors.size() > before) {
                continue;
            }
            if (!exists(dimension, sourceId, offices, centres)) {
                errors.add(error(at + ".sourceId", "invalid",
                        "sourceId: an " + dimension.name().toLowerCase(Locale.ROOT).replace('_', ' ') + " that exists.", sourceId));
                continue;
            }
            final List<TargetRow> targets = targets(o, at, dimension, sourceId, basis, offices, centres, errors);
            final List<Long> accounts = accounts(o, at, errors);
            if (targets == null || accounts == null) {
                continue;
            }
            final String source = dimension + "/" + sourceId;
            final Set<Long> taken = accountsBySource.computeIfAbsent(source, k -> new HashSet<>());
            final boolean overlaps = allCostSources.contains(source) || accounts.isEmpty() && !taken.isEmpty()
                    || accounts.stream().anyMatch(taken::contains);
            if (overlaps) {
                errors.add(error(at, "overlap", "Another rule already moves some of these costs of this source: a source's costs are "
                        + "moved by one rule for all its expenses, or by rules naming different accounts.", sourceId));
                continue;
            }
            if (accounts.isEmpty()) {
                allCostSources.add(source);
            }
            taken.addAll(accounts);
            rules.add(new AllocationRow(null, name, dimension, sourceId, basis, targets, accounts));
        }
        throwIf(errors);
        this.store.replaceAllocationRules(rules);
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("rules", rules.size());
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).with(changes).build();
    }

    private List<TargetRow> targets(final JsonObject o, final String at, final Dimension dimension, final Long sourceId, final Basis basis,
            final Map<Long, OfficeRow> offices, final Map<Long, ProfitCentreData> centres, final List<ApiParameterError> errors) {
        final JsonArray array = o.has("targets") && o.get("targets").isJsonArray() ? o.getAsJsonArray("targets") : null;
        if (array == null || array.isEmpty() || array.size() > MAX_TARGETS) {
            errors.add(error(at + ".targets", "invalid", "targets: 1 to " + MAX_TARGETS + " of {id, percent}.", null));
            return null;
        }
        final List<TargetRow> targets = new ArrayList<>();
        final Set<Long> seen = new HashSet<>();
        BigDecimal total = BigDecimal.ZERO;
        for (int t = 0; t < array.size(); t++) {
            final String tat = at + ".targets[" + t + "]";
            final JsonObject target = object(array.get(t), tat, TARGET_FIELDS, errors);
            if (target == null) {
                return null;
            }
            final Long id = longValue(target, "id");
            if (!exists(dimension, id, offices, centres) || id.equals(sourceId) || !seen.add(id)) {
                errors.add(error(tat + ".id", "invalid",
                        "id: an existing " + dimension.name().toLowerCase(Locale.ROOT).replace('_', ' ') + ", not the source, once.", id));
                return null;
            }
            final int before = errors.size();
            final BigDecimal percent = decimal(target.get("percent"), tat + ".percent", errors);
            if (errors.size() > before) {
                return null;
            }
            if (basis == Basis.FIXED) {
                if (percent == null || percent.signum() <= 0 || percent.compareTo(HUNDRED) > 0
                        || percent.stripTrailingZeros().scale() > 4) {
                    errors.add(error(tat + ".percent", "invalid", "percent: more than 0, at most 100, at most 4 decimals.", percent));
                    return null;
                }
                total = total.add(percent);
            } else if (percent != null) {
                errors.add(error(tat + ".percent", "not.allowed", "percent: only for the FIXED basis.", percent));
                return null;
            }
            targets.add(new TargetRow(id, percent));
        }
        if (basis == Basis.FIXED && total.compareTo(HUNDRED) != 0) {
            errors.add(error(at + ".targets", "total",
                    "The FIXED percents add up to " + total.stripTrailingZeros().toPlainString() + ", not 100.", total));
            return null;
        }
        return targets;
    }

    private List<Long> accounts(final JsonObject o, final String at, final List<ApiParameterError> errors) {
        if (!o.has("glAccountIds") || o.get("glAccountIds").isJsonNull()) {
            return List.of();
        }
        if (!o.get("glAccountIds").isJsonArray()) {
            errors.add(error(at + ".glAccountIds", "invalid", "glAccountIds: a list of expense account ids, or none for every expense.",
                    null));
            return null;
        }
        final List<Long> accounts = new ArrayList<>();
        final JsonArray array = o.getAsJsonArray("glAccountIds");
        for (int a = 0; a < array.size(); a++) {
            final Long id = array.get(a).isJsonPrimitive() && array.get(a).getAsJsonPrimitive().isNumber() ? array.get(a).getAsLong()
                    : null;
            final AccountFacts account = id == null ? null : this.store.account(id).orElse(null);
            if (account == null || account.type() != ProfitabilityRules.EXPENSE || accounts.contains(id)) {
                errors.add(error(at + ".glAccountIds[" + a + "]", "invalid", "An expense account that exists, once.", id));
                return null;
            }
            accounts.add(id);
        }
        return accounts;
    }

    // ---- the report

    public Report report(final LocalDate from, final LocalDate to, final String currencyCode, final String groupBy, final boolean detail,
            final boolean allocate) {
        final AppUser user = this.context.authenticatedUser();
        user.validateHasReadPermission("PROFITABILITY");
        final String currency = upper(currencyCode);
        final GroupBy by = groupBy == null || groupBy.isBlank() ? GroupBy.OFFICE : enumValue(GroupBy.class, groupBy);
        final List<ApiParameterError> errors = new ArrayList<>();
        if (from == null || to == null || from.isAfter(to) || from.plusDays(MAX_DAYS).isBefore(to)) {
            errors.add(error("fromDate", "invalid", "fromDate and toDate: yyyy-MM-dd, fromDate not after toDate, at most ten years apart.",
                    from));
        }
        if (currency == null) {
            errors.add(error("currencyCode", "required", "currencyCode: the currency to report.", null));
        }
        if (by == null) {
            errors.add(error("groupBy", "invalid", "groupBy: OFFICE, PROFIT_CENTRE or OFFICE_AND_PROFIT_CENTRE.", groupBy));
        }
        throwIf(errors);
        if (!this.store.currencyExists(currency)) {
            throw new GeneralPlatformDomainRuleException("error.msg.profitability.currency.unknown",
                    "The bank does not use " + currency + ".", currency);
        }
        final int decimals = this.store.decimalPlaces(currency);
        final Map<Long, OfficeRow> offices = this.store.offices();
        final Map<Long, ProfitCentreData> centres = centres();
        final List<Rule> rules = this.store.rules().stream().map(r -> new Rule(r.matchType(), r.matchValue(), r.profitCentreId())).toList();

        final Map<String, Acc> groups = new LinkedHashMap<>();
        for (final LedgerRow row : this.store.ledger(currency, from, to, this.officeScope.pattern())) {
            final Long centre = by == GroupBy.OFFICE ? null : ProfitabilityRules.profitCentre(rules, row.facts());
            final Long office = by == GroupBy.PROFIT_CENTRE ? null : row.facts().officeId();
            final Acc acc = groups.computeIfAbsent(key(office, centre), k -> new Acc(office, centre));
            final BigDecimal natural = row.accountType() == ProfitabilityRules.EXPENSE ? row.debitsLessCredits()
                    : row.debitsLessCredits().negate();
            if (row.accountType() == ProfitabilityRules.EXPENSE) {
                acc.expense = acc.expense.add(natural);
            } else {
                acc.income = acc.income.add(natural);
            }
            acc.accounts.merge(row.facts().accountId(),
                    new AccountAmount(row.facts().accountId(), row.glCode(), row.glName(),
                            row.accountType() == ProfitabilityRules.EXPENSE ? "EXPENSE" : "INCOME", natural),
                    (a, b) -> new AccountAmount(a.glAccountId(), a.glCode(), a.name(), a.accountType(), a.amount().add(b.amount())));
        }

        final List<Allocation> allocations = new ArrayList<>();
        final boolean headOffice = user.getOffice().getParent() == null;
        String note = null;
        if (!allocate) {
            note = "Cost allocation was not asked for.";
        } else if (by == GroupBy.OFFICE_AND_PROFIT_CENTRE) {
            note = "Costs are allocated by office or by profit centre, not by both at once.";
        } else if (!headOffice) {
            note = "Cost allocation moves costs between offices, so only a head office user sees it.";
        } else {
            allocate(by == GroupBy.OFFICE ? Dimension.OFFICE : Dimension.PROFIT_CENTRE, groups, decimals, offices, centres, allocations);
        }

        final List<Group> out = new ArrayList<>();
        BigDecimal income = BigDecimal.ZERO;
        BigDecimal expense = BigDecimal.ZERO;
        for (final Acc acc : sorted(groups.values(), offices, centres)) {
            final OfficeRow o = acc.office == null ? null : offices.get(acc.office);
            final ProfitCentreData c = acc.centre == null ? null : centres.get(acc.centre);
            final BigDecimal costs = acc.expense.add(acc.allocatedIn).subtract(acc.allocatedOut);
            final List<AccountAmount> accounts = detail
                    ? acc.accounts.values().stream().sorted(Comparator.comparing(AccountAmount::glCode))
                            .map(a -> new AccountAmount(a.glAccountId(), a.glCode(), a.name(), a.accountType(),
                                    money(a.amount(), decimals)))
                            .toList()
                    : null;
            out.add(new Group(acc.office, o == null ? null : o.name(), by == GroupBy.OFFICE ? null : acc.centre,
                    by == GroupBy.OFFICE ? null : c == null ? UNASSIGNED : c.code(),
                    by == GroupBy.OFFICE ? null : c == null ? "Unassigned" : c.name(), money(acc.income, decimals),
                    money(acc.expense, decimals), money(acc.allocatedIn, decimals), money(acc.allocatedOut, decimals),
                    money(acc.income.subtract(costs), decimals), ProfitabilityRules.costToIncomePercent(costs, acc.income), accounts));
            income = income.add(acc.income);
            expense = expense.add(acc.expense);
        }
        final Totals totals = new Totals(money(income, decimals), money(expense, decimals), money(income.subtract(expense), decimals),
                ProfitabilityRules.costToIncomePercent(expense, income));
        return new Report(from, to, currency, by.name(), note == null, note, out, allocations, totals);
    }

    /**
     * Moves each rule's source costs to its targets, each from the source's own direct costs, never what was moved in.
     */
    private void allocate(final Dimension dimension, final Map<String, Acc> groups, final int decimals, final Map<Long, OfficeRow> offices,
            final Map<Long, ProfitCentreData> centres, final List<Allocation> allocations) {
        final Map<String, BigDecimal> directIncome = new HashMap<>();
        groups.forEach((k, acc) -> directIncome.put(k, acc.income));
        for (final AllocationRow rule : this.store.allocationRules()) {
            if (rule.dimension() != dimension) {
                continue;
            }
            final String sourceKey = dimension == Dimension.OFFICE ? key(rule.sourceId(), null) : key(null, rule.sourceId());
            final Acc source = groups.get(sourceKey);
            if (source == null) {
                continue;
            }
            BigDecimal pool = BigDecimal.ZERO;
            for (final AccountAmount a : source.accounts.values()) {
                if ("EXPENSE".equals(a.accountType()) && (rule.glAccountIds().isEmpty() || rule.glAccountIds().contains(a.glAccountId()))) {
                    pool = pool.add(a.amount());
                }
            }
            pool = pool.setScale(decimals, RoundingMode.HALF_UP);
            if (pool.signum() <= 0) {
                continue;
            }
            final List<String> targetKeys = rule.targets().stream()
                    .map(t -> dimension == Dimension.OFFICE ? key(t.id(), null) : key(null, t.id())).toList();
            final List<BigDecimal> weights = switch (rule.basis()) {
                case EQUAL -> ProfitabilityRules.equalWeights(targetKeys.size());
                case FIXED -> rule.targets().stream().map(TargetRow::percent).toList();
                case INCOME -> ProfitabilityRules.incomeWeights(targetKeys.stream().map(directIncome::get).toList());
            };
            final List<BigDecimal> shares = ProfitabilityRules.spread(pool, weights, decimals);
            if (shares == null) {
                continue;
            }
            source.allocatedOut = source.allocatedOut.add(pool);
            for (int i = 0; i < targetKeys.size(); i++) {
                final TargetRow t = rule.targets().get(i);
                final Acc target = groups.computeIfAbsent(targetKeys.get(i),
                        k -> dimension == Dimension.OFFICE ? new Acc(t.id(), null) : new Acc(null, t.id()));
                target.allocatedIn = target.allocatedIn.add(shares.get(i));
                allocations.add(new Allocation(rule.name(), rule.basis().name(), rule.sourceId(),
                        nameOf(dimension, rule.sourceId(), offices, centres), t.id(), nameOf(dimension, t.id(), offices, centres),
                        shares.get(i)));
            }
        }
    }

    /** A group as it adds up. */
    private static final class Acc {

        private final Long office;
        private final Long centre;
        private BigDecimal income = BigDecimal.ZERO;
        private BigDecimal expense = BigDecimal.ZERO;
        private BigDecimal allocatedIn = BigDecimal.ZERO;
        private BigDecimal allocatedOut = BigDecimal.ZERO;
        private final Map<Long, AccountAmount> accounts = new LinkedHashMap<>();

        private Acc(final Long office, final Long centre) {
            this.office = office;
            this.centre = centre;
        }
    }

    private static List<Acc> sorted(final Collection<Acc> groups, final Map<Long, OfficeRow> offices,
            final Map<Long, ProfitCentreData> centres) {
        final Comparator<Acc> byOffice = Comparator
                .comparing(a -> a.office == null || offices.get(a.office) == null ? "" : offices.get(a.office).hierarchy());
        final Comparator<Acc> byCentre = Comparator
                .comparing(a -> a.centre == null || centres.get(a.centre) == null ? "￿" : centres.get(a.centre).code());
        return groups.stream().sorted(byOffice.thenComparing(byCentre)).toList();
    }

    private static String key(final Long office, final Long centre) {
        return office + "/" + centre;
    }

    // ---- helpers

    private void read() {
        this.context.authenticatedUser().validateHasReadPermission("PROFITABILITY");
    }

    private Map<Long, ProfitCentreData> centres() {
        final Map<Long, ProfitCentreData> centres = new LinkedHashMap<>();
        this.store.profitCentres().forEach(c -> centres.put(c.id(), c));
        return centres;
    }

    private static boolean exists(final Dimension dimension, final Long id, final Map<Long, OfficeRow> offices,
            final Map<Long, ProfitCentreData> centres) {
        return id != null && (dimension == Dimension.OFFICE ? offices.containsKey(id) : centres.containsKey(id));
    }

    private static String nameOf(final Dimension dimension, final Long id, final Map<Long, OfficeRow> offices,
            final Map<Long, ProfitCentreData> centres) {
        if (dimension == Dimension.OFFICE) {
            final OfficeRow o = offices.get(id);
            return o == null ? null : o.name();
        }
        final ProfitCentreData c = centres.get(id);
        return c == null ? null : c.name();
    }

    private JsonArray list(final JsonCommand command, final String name, final int max) {
        final JsonArray array = this.fromJsonHelper.extractJsonArrayNamed(name, command.parsedJson());
        if (array == null) {
            throw new PlatformApiDataValidationException(List.of(error(name, "required", name + ": the whole list, [] for none.", null)));
        }
        if (array.size() > max) {
            throw new PlatformApiDataValidationException(
                    List.of(error(name, "too.many", "At most " + max + " " + name + ".", array.size())));
        }
        return array;
    }

    private static JsonObject object(final JsonElement element, final String at, final Set<String> fields,
            final List<ApiParameterError> errors) {
        if (element == null || !element.isJsonObject()) {
            errors.add(error(at, "invalid", "Each entry is an object with " + String.join(", ", fields) + ".", null));
            return null;
        }
        final Set<String> unknown = new HashSet<>(element.getAsJsonObject().keySet());
        unknown.removeAll(fields);
        if (!unknown.isEmpty()) {
            errors.add(error(at, "unsupported", "Unknown fields: " + String.join(", ", unknown) + ".", null));
            return null;
        }
        return element.getAsJsonObject();
    }

    private static String string(final JsonObject o, final String name) {
        final JsonElement e = o.get(name);
        return e == null || e.isJsonNull() || !e.isJsonPrimitive() ? null : e.getAsString();
    }

    private static Long longValue(final JsonObject o, final String name) {
        final JsonElement e = o.get(name);
        if (e == null || e.isJsonNull() || !e.isJsonPrimitive()) {
            return null;
        }
        try {
            return Long.valueOf(e.getAsString().trim());
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    static <E extends Enum<E>> E enumValue(final Class<E> type, final String value) {
        if (value == null) {
            return null;
        }
        for (final E e : type.getEnumConstants()) {
            if (e.name().equalsIgnoreCase(value.trim())) {
                return e;
            }
        }
        return null;
    }

    /** A number as plain JSON, 25 or 33.5; no locale. Absent or null: null. */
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
            errors.add(error(parameter, "not.a.number", parameter + ": a number such as 25.5.", null));
        }
        return number;
    }

    private static BigDecimal money(final BigDecimal amount, final int decimals) {
        return amount.setScale(decimals, RoundingMode.HALF_UP);
    }

    private static void throwIf(final List<ApiParameterError> errors) {
        if (!errors.isEmpty()) {
            throw new PlatformApiDataValidationException(errors);
        }
    }

    private static ApiParameterError error(final String parameter, final String code, final String message, final Object value) {
        return ApiParameterError.parameterErrorWithValue("validation.msg.profitability." + parameter + "." + code, message, parameter,
                value == null ? null : Objects.toString(value));
    }

    private static String trimmed(final String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static String upper(final String s) {
        return s == null || s.isBlank() ? null : s.trim().toUpperCase(Locale.ROOT);
    }
}
