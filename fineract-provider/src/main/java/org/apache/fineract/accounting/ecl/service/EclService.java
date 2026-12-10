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
package org.apache.fineract.accounting.ecl.service;

import com.google.gson.reflect.TypeToken;
import java.lang.reflect.Type;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.accounting.ecl.exception.EclNotFoundException;
import org.apache.fineract.accounting.ecl.service.EclRules.Assessment;
import org.apache.fineract.accounting.ecl.service.EclRules.Previous;
import org.apache.fineract.accounting.ecl.service.EclStore.AllowanceBalance;
import org.apache.fineract.accounting.ecl.service.EclStore.LoanFacts;
import org.apache.fineract.accounting.ecl.service.EclStore.ModelData;
import org.apache.fineract.accounting.ecl.service.EclStore.PostingData;
import org.apache.fineract.accounting.ecl.service.EclStore.StageSummary;
import org.apache.fineract.accounting.glaccount.domain.GLAccount;
import org.apache.fineract.accounting.glaccount.domain.GLAccountRepositoryWrapper;
import org.apache.fineract.accounting.glaccount.domain.GLAccountType;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResultBuilder;
import org.apache.fineract.infrastructure.core.data.DataValidatorBuilder;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.infrastructure.security.service.OfficeScope;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.organisation.teller.transfer.service.CashTransferJournal;
import org.apache.fineract.organisation.teller.transfer.service.CashTransferJournal.Line;
import org.springframework.stereotype.Service;

/**
 * IFRS 9 expected credit loss (row 45): models, stage overrides, and the run that stages every active loan, works out
 * its expected credit loss and posts the change in the loss allowance.
 *
 * <p>
 * The allowance is kept per office and currency on the model's allowance account (an asset account with a credit
 * balance, shown against the loan portfolio). A run sets it to the sum of the expected credit loss of the office's
 * loans in that currency: it debits the model's expense account and credits the allowance for an increase, and the
 * reverse for a release. What is already there is read from the ledger, so a manual entry on the allowance account is
 * taken into account by the next run, and an office whose loans have all gone has its allowance released.
 */
@Service
@RequiredArgsConstructor
public class EclService {

    private static final Type MAP = new TypeToken<Map<String, Object>>() {}.getType();
    private static final Set<String> MODEL_PARAMS = Set.of("name", "stage2DaysPastDue", "stage3DaysPastDue", "probationDays", "pdStage1",
            "pdStage2", "pdStage3", "lgd", "allowanceAccountId", "expenseAccountId", "isDefault", "locale");
    private static final Set<String> LINK_PARAMS = Set.of("loanProductId");
    private static final Set<String> OVERRIDE_PARAMS = Set.of("loanId", "stage", "reason", "untilDate", "locale", "dateFormat");
    private static final Set<String> RUN_PARAMS = Set.of("asOfDate", "locale", "dateFormat");
    private static final BigDecimal DEFAULT_PD_STAGE3 = BigDecimal.valueOf(100);

    /** What a run on the date would post: its loans by stage and its allowance per office and currency. */
    public record PreviewData(LocalDate asOfDate, int loanCount, int skippedCount, List<StageSummary> stages, List<PostingData> postings) {
    }

    /** One loan's place in a run. */
    record LoanLine(LoanFacts loan, ModelData model, Assessment assessment, BigDecimal exposure) {
    }

    record Computation(List<LoanLine> lines, int skipped, List<PostingData> groups) {
    }

    /** A loan's stage memory, overrides and history. */
    public record LoanStageData(Long loanId, EclStore.StageMemory memory, List<EclStore.OverrideData> overrides,
            List<EclStore.RunLoanData> history) {
    }

    private final EclStore store;
    private final CashTransferJournal journal;
    private final GLAccountRepositoryWrapper glAccountRepositoryWrapper;
    private final OfficeScope officeScope;
    private final PlatformSecurityContext context;
    private final FromJsonHelper fromJsonHelper;

    // ---- models

    public CommandProcessingResult createModel(final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), MODEL_PARAMS);
        final String name = trimmed(command.stringValueOfParameterNamedAllowingNull("name"));
        final Integer stage2 = orDefault(command.integerValueSansLocaleOfParameterNamed("stage2DaysPastDue"), 30);
        final Integer stage3 = orDefault(command.integerValueSansLocaleOfParameterNamed("stage3DaysPastDue"), 90);
        final Integer probation = orDefault(command.integerValueSansLocaleOfParameterNamed("probationDays"), 0);
        final BigDecimal pd1 = command.bigDecimalValueOfParameterNamed("pdStage1");
        final BigDecimal pd2 = command.bigDecimalValueOfParameterNamed("pdStage2");
        final BigDecimal pd3 = command.parameterExists("pdStage3") ? command.bigDecimalValueOfParameterNamed("pdStage3")
                : DEFAULT_PD_STAGE3;
        final BigDecimal lgd = command.bigDecimalValueOfParameterNamed("lgd");
        final Long allowanceId = command.longValueOfParameterNamed("allowanceAccountId");
        final Long expenseId = command.longValueOfParameterNamed("expenseAccountId");
        final boolean isDefault = Boolean.TRUE.equals(command.booleanObjectValueOfParameterNamed("isDefault"));
        validateModel(name, pd1, pd2, pd3, lgd, allowanceId, expenseId);
        checkModel(null, name, stage2, stage3, probation, pd1, pd2, pd3, lgd, allowanceId, expenseId);
        final Long id = this.store.insertModel(name, stage2, stage3, probation, pd1, pd2, pd3, lgd, allowanceId, expenseId, isDefault,
                this.context.authenticatedUser().getId());
        if (isDefault) {
            this.store.clearDefaultExcept(id);
        }
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(id).build();
    }

    public CommandProcessingResult updateModel(final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), MODEL_PARAMS);
        final ModelData m = this.store.model(command.entityId()).orElseThrow(() -> EclNotFoundException.model(command.entityId()));
        final Map<String, Object> changes = new LinkedHashMap<>();
        final String name = command.parameterExists("name") ? trimmed(command.stringValueOfParameterNamedAllowingNull("name")) : m.name();
        final Integer stage2 = command.parameterExists("stage2DaysPastDue")
                ? command.integerValueSansLocaleOfParameterNamed("stage2DaysPastDue")
                : Integer.valueOf(m.stage2DaysPastDue());
        final Integer stage3 = command.parameterExists("stage3DaysPastDue")
                ? command.integerValueSansLocaleOfParameterNamed("stage3DaysPastDue")
                : Integer.valueOf(m.stage3DaysPastDue());
        final Integer probation = command.parameterExists("probationDays") ? command.integerValueSansLocaleOfParameterNamed("probationDays")
                : Integer.valueOf(m.probationDays());
        final BigDecimal pd1 = command.parameterExists("pdStage1") ? command.bigDecimalValueOfParameterNamed("pdStage1") : m.pdStage1();
        final BigDecimal pd2 = command.parameterExists("pdStage2") ? command.bigDecimalValueOfParameterNamed("pdStage2") : m.pdStage2();
        final BigDecimal pd3 = command.parameterExists("pdStage3") ? command.bigDecimalValueOfParameterNamed("pdStage3") : m.pdStage3();
        final BigDecimal lgd = command.parameterExists("lgd") ? command.bigDecimalValueOfParameterNamed("lgd") : m.lgd();
        final Long allowanceId = command.parameterExists("allowanceAccountId") ? command.longValueOfParameterNamed("allowanceAccountId")
                : m.allowanceAccountId();
        final Long expenseId = command.parameterExists("expenseAccountId") ? command.longValueOfParameterNamed("expenseAccountId")
                : m.expenseAccountId();
        final boolean isDefault = command.parameterExists("isDefault")
                ? Boolean.TRUE.equals(command.booleanObjectValueOfParameterNamed("isDefault"))
                : m.isDefault();
        for (final String param : MODEL_PARAMS) {
            if (!"locale".equals(param) && command.parameterExists(param)) {
                changes.put(param, command.jsonFragment(param));
            }
        }
        validateModel(name, pd1, pd2, pd3, lgd, allowanceId, expenseId);
        checkModel(m.id(), name, stage2, stage3, probation, pd1, pd2, pd3, lgd, allowanceId, expenseId);
        this.store.updateModel(m.id(), name, stage2, stage3, probation, pd1, pd2, pd3, lgd, allowanceId, expenseId, isDefault);
        if (isDefault) {
            this.store.clearDefaultExcept(m.id());
        }
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(m.id()).with(changes).build();
    }

    public CommandProcessingResult link(final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), LINK_PARAMS);
        final ModelData m = this.store.model(command.entityId()).orElseThrow(() -> EclNotFoundException.model(command.entityId()));
        final Long loanProductId = command.longValueOfParameterNamed("loanProductId");
        final List<ApiParameterError> errors = new ArrayList<>();
        new DataValidatorBuilder(errors).resource("eclmodel").parameter("loanProductId").value(loanProductId).notNull();
        if (!errors.isEmpty()) {
            throw new PlatformApiDataValidationException(errors);
        }
        if (!this.store.loanProductExists(loanProductId)) {
            throw EclNotFoundException.loanProduct(loanProductId);
        }
        this.store.link(loanProductId, m.id());
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(m.id()).withSubEntityId(loanProductId)
                .build();
    }

    public CommandProcessingResult unlink(final JsonCommand command) {
        if (this.store.unlink(command.subentityId(), command.entityId()) == 0) {
            throw EclNotFoundException.notOnModel(command.entityId(), command.subentityId());
        }
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(command.entityId())
                .withSubEntityId(command.subentityId()).build();
    }

    // ---- overrides

    public CommandProcessingResult createOverride(final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), OVERRIDE_PARAMS);
        final Long loanId = command.longValueOfParameterNamed("loanId");
        final Integer stage = command.integerValueSansLocaleOfParameterNamed("stage");
        final String reason = trimmed(command.stringValueOfParameterNamedAllowingNull("reason"));
        final LocalDate until = command.parameterExists("untilDate") ? command.localDateValueOfParameterNamed("untilDate") : null;
        final List<ApiParameterError> errors = new ArrayList<>();
        final DataValidatorBuilder validator = new DataValidatorBuilder(errors).resource("ecloverride");
        validator.reset().parameter("loanId").value(loanId).notNull();
        validator.reset().parameter("stage").value(stage).notNull().inMinMaxRange(2, 3);
        validator.reset().parameter("reason").value(reason).notBlank().notExceedingLengthOf(500);
        validator.reset().parameter("untilDate").value(until).ignoreIfNull()
                .validateDateAfter(DateUtils.getBusinessLocalDate().minusDays(1));
        validator.throwValidationErrors();
        final Long officeId = this.store.loanOffice(loanId).orElseThrow(() -> EclNotFoundException.loan(loanId));
        if (!this.officeScope.sees(officeId)) {
            throw EclNotFoundException.loan(loanId);
        }
        final Long id = this.store.insertOverride(loanId, stage, reason, until, this.context.authenticatedUser().getId());
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(id).withLoanId(loanId).build();
    }

    public CommandProcessingResult removeOverride(final JsonCommand command) {
        final Long id = command.entityId();
        this.store.override(id, this.officeScope.pattern()).orElseThrow(() -> EclNotFoundException.override(id));
        if (!this.store.removeOverride(id, this.context.authenticatedUser().getId())) {
            throw new GeneralPlatformDomainRuleException("error.msg.ecl.override.already.removed", "The override was already removed.", id);
        }
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(id).build();
    }

    // ---- runs

    public PreviewData preview(final LocalDate asOf) {
        this.context.authenticatedUser().validateHasReadPermission("ECL");
        final LocalDate date = asOf == null ? DateUtils.getBusinessLocalDate() : asOf;
        final Computation computation = compute(date);
        return new PreviewData(date, computation.lines().size(), computation.skipped(), summarise(computation.lines()),
                computation.groups());
    }

    public LoanStageData loanStage(final Long loanId) {
        this.context.authenticatedUser().validateHasReadPermission("ECL");
        final Long officeId = this.store.loanOffice(loanId).orElseThrow(() -> EclNotFoundException.loan(loanId));
        if (!this.officeScope.sees(officeId)) {
            throw EclNotFoundException.loan(loanId);
        }
        return new LoanStageData(loanId, this.store.stageMemory(loanId).orElse(null),
                this.store.overrides(this.officeScope.pattern(), loanId, false, DateUtils.getBusinessLocalDate()),
                this.store.loanHistory(loanId, this.officeScope.pattern()));
    }

    public CommandProcessingResult run(final JsonCommand command) {
        LocalDate asOf = DateUtils.getBusinessLocalDate();
        if (command.json() != null && !command.json().isBlank()) {
            this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), RUN_PARAMS);
            if (command.parameterExists("asOfDate")) {
                asOf = command.localDateValueOfParameterNamed("asOfDate");
            }
        }
        final LocalDate businessDate = DateUtils.getBusinessLocalDate();
        final List<ApiParameterError> errors = new ArrayList<>();
        new DataValidatorBuilder(errors).resource("eclrun").parameter("asOfDate").value(asOf).notNull()
                .validateDateBeforeOrEqual(businessDate);
        if (!errors.isEmpty()) {
            throw new PlatformApiDataValidationException(errors);
        }
        this.store.lockModels();
        final LocalDate date = asOf;
        this.store.latestRunDate().filter(date::isBefore).ifPresent(latest -> {
            throw new GeneralPlatformDomainRuleException("error.msg.ecl.run.before.last",
                    "A run as of " + latest + " has already posted: a run cannot be dated before it.", latest);
        });
        final Computation computation = compute(date);
        final Long runId = this.store.insertRun(date, computation.lines().size(), computation.skipped(),
                this.context.authenticatedUser().getId());
        int posted = 0;
        for (final PostingData group : computation.groups()) {
            String transactionId = null;
            final BigDecimal movement = group.movement();
            if (movement.signum() != 0) {
                posted++;
                transactionId = "ECL" + runId + "-" + posted;
                final GLAccount allowance = this.glAccountRepositoryWrapper.findOneWithNotFoundDetection(group.allowanceAccountId());
                final GLAccount expense = this.glAccountRepositoryWrapper.findOneWithNotFoundDetection(group.expenseAccountId());
                final BigDecimal amount = movement.abs();
                this.journal.post(transactionId, group.officeId(), date, group.currencyCode(),
                        "Expected credit loss as of " + date + ": allowance " + (movement.signum() > 0 ? "raised" : "released"),
                        "ECL" + runId, movement.signum() > 0 ? List.of(Line.debit(expense, amount), Line.credit(allowance, amount))
                                : List.of(Line.debit(allowance, amount), Line.credit(expense, amount)));
            }
            this.store.insertPosting(runId,
                    new PostingData(group.officeId(), group.officeName(), group.currencyCode(), group.allowanceAccountId(),
                            group.expenseAccountId(), group.previousAllowance(), group.targetAllowance(), movement, transactionId));
        }
        final List<Object[]> rows = new ArrayList<>();
        for (final LoanLine line : computation.lines()) {
            final Assessment a = line.assessment();
            rows.add(new Object[] { line.loan().loanId(), line.loan().officeId(), line.loan().currencyCode(), line.loan().productId(),
                    line.model().id(), a.daysPastDue(), a.criteriaStage(), a.stage(), a.reason(), line.exposure(), a.pd(),
                    line.model().lgd(), a.ecl() });
            this.store.rememberStage(line.loan().loanId(), a.baseStage(), a.lastBreachDate(), runId);
        }
        if (!rows.isEmpty()) {
            this.store.insertRunLoans(runId, rows);
        }
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("asOfDate", date.toString());
        changes.put("loans", computation.lines().size());
        changes.put("skipped", computation.skipped());
        changes.put("postings", posted);
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(runId).with(changes).build();
    }

    /** Stages and values every active loan in the user's offices, and works out the allowance each office needs. */
    Computation compute(final LocalDate asOf) {
        final List<ModelData> models = this.store.models();
        if (models.isEmpty()) {
            throw new GeneralPlatformDomainRuleException("error.msg.ecl.no.model",
                    "No expected credit loss model exists: create one (POST /eclmodels) and make it the default or put loan products on it.");
        }
        final Map<Long, ModelData> byId = new HashMap<>();
        ModelData fallback = null;
        for (final ModelData model : models) {
            byId.put(model.id(), model);
            if (model.isDefault()) {
                fallback = model;
            }
        }
        final String pattern = this.officeScope.pattern();
        final Map<Long, Integer> overrides = this.store.overridesInForce(asOf);
        final List<LoanLine> lines = new ArrayList<>();
        int skipped = 0;
        final Map<String, BigDecimal> targets = new TreeMap<>();
        for (final LoanFacts loan : this.store.activeLoans(pattern, asOf)) {
            final ModelData model = loan.modelId() != null ? byId.get(loan.modelId()) : fallback;
            if (model == null) {
                skipped++;
                continue;
            }
            final Previous previous = loan.previousStage() == null ? null : new Previous(loan.previousStage(), loan.previousBreachDate());
            final BigDecimal exposure = loan.principalOutstanding().add(loan.interestOutstanding());
            final Assessment assessment = EclRules.assess(model.rules(), asOf, EclRules.daysPastDue(loan.oldestUnpaidDueDate(), asOf),
                    loan.chargedOff(), previous, overrides.get(loan.loanId()), exposure, loan.decimals());
            lines.add(new LoanLine(loan, model, assessment, exposure));
            targets.merge(key(loan.officeId(), loan.currencyCode(), model.allowanceAccountId(), model.expenseAccountId()), assessment.ecl(),
                    BigDecimal::add);
        }
        // what each office already holds; an office with an allowance and no loans left gets it released
        final Map<Long, Long> expenseOfAllowance = new HashMap<>();
        for (final ModelData model : models) {
            expenseOfAllowance.putIfAbsent(model.allowanceAccountId(), model.expenseAccountId());
        }
        final Map<String, BigDecimal> held = new HashMap<>();
        for (final AllowanceBalance balance : this.store.allowanceBalances(List.copyOf(expenseOfAllowance.keySet()), pattern, asOf)) {
            final String key = key(balance.officeId(), balance.currencyCode(), balance.accountId(),
                    expenseOfAllowance.get(balance.accountId()));
            held.put(key, balance.balance());
            targets.putIfAbsent(key, BigDecimal.ZERO);
        }
        final Map<Long, String> officeNames = this.store.officeNames(pattern);
        final List<PostingData> groups = new ArrayList<>();
        for (final Map.Entry<String, BigDecimal> target : targets.entrySet()) {
            final String[] parts = target.getKey().split("\\|");
            final Long officeId = Long.valueOf(parts[0]);
            final BigDecimal previous = held.getOrDefault(target.getKey(), BigDecimal.ZERO);
            groups.add(new PostingData(officeId, officeNames.get(officeId), parts[1], Long.valueOf(parts[2]), Long.valueOf(parts[3]),
                    previous, target.getValue(), target.getValue().subtract(previous), null));
        }
        return new Computation(lines, skipped, groups);
    }

    private static List<StageSummary> summarise(final List<LoanLine> lines) {
        final Map<String, StageSummary> summary = new TreeMap<>();
        for (final LoanLine line : lines) {
            final String key = line.loan().currencyCode() + "|" + line.assessment().stage();
            final StageSummary s = summary.get(key);
            summary.put(key,
                    new StageSummary(line.loan().currencyCode(), line.assessment().stage(), s == null ? 1 : s.loans() + 1,
                            s == null ? line.exposure() : s.exposure().add(line.exposure()),
                            s == null ? line.assessment().ecl() : s.ecl().add(line.assessment().ecl())));
        }
        return List.copyOf(summary.values());
    }

    private static String key(final Long officeId, final String currencyCode, final Long allowanceId, final Long expenseId) {
        return officeId + "|" + currencyCode + "|" + allowanceId + "|" + expenseId;
    }

    private void validateModel(final String name, final BigDecimal pd1, final BigDecimal pd2, final BigDecimal pd3, final BigDecimal lgd,
            final Long allowanceId, final Long expenseId) {
        final List<ApiParameterError> errors = new ArrayList<>();
        final DataValidatorBuilder validator = new DataValidatorBuilder(errors).resource("eclmodel");
        validator.reset().parameter("name").value(name).notBlank().notExceedingLengthOf(100);
        validator.reset().parameter("pdStage1").value(pd1).notNull();
        validator.reset().parameter("pdStage2").value(pd2).notNull();
        validator.reset().parameter("pdStage3").value(pd3).notNull();
        validator.reset().parameter("lgd").value(lgd).notNull();
        validator.reset().parameter("allowanceAccountId").value(allowanceId).notNull();
        validator.reset().parameter("expenseAccountId").value(expenseId).notNull();
        validator.throwValidationErrors();
    }

    private void checkModel(final Long id, final String name, final Integer stage2, final Integer stage3, final Integer probation,
            final BigDecimal pd1, final BigDecimal pd2, final BigDecimal pd3, final BigDecimal lgd, final Long allowanceId,
            final Long expenseId) {
        if (stage2 == null || stage3 == null || probation == null) {
            throw invalid("stage2DaysPastDue", null, "stage2DaysPastDue, stage3DaysPastDue and probationDays cannot be empty");
        }
        final String problem = EclRules.modelProblem(stage2, stage3, probation, pd1, pd2, pd3, lgd);
        if (problem != null) {
            throw invalid("model", null, problem);
        }
        if (this.store.nameTaken(name, id)) {
            throw new GeneralPlatformDomainRuleException("error.msg.ecl.model.name.taken", "A model named '" + name + "' already exists.",
                    name);
        }
        account(allowanceId, GLAccountType.ASSET, "allowanceAccountId", "an asset account (the allowance is shown against the loans)");
        account(expenseId, GLAccountType.EXPENSE, "expenseAccountId", "an expense account");
        this.store.allowanceConflict(allowanceId, expenseId, id).ifPresent(other -> {
            throw new GeneralPlatformDomainRuleException("error.msg.ecl.allowance.account.shared",
                    "The model '" + other + "' keeps its allowance on the same account but charges it to another expense account: models "
                            + "that share an allowance account share the expense account too.",
                    allowanceId);
        });
    }

    private void account(final Long accountId, final GLAccountType type, final String parameter, final String what) {
        final GLAccount account = this.glAccountRepositoryWrapper.findOneWithNotFoundDetection(accountId);
        if (!type.getValue().equals(account.getType()) || account.isDisabled() || !account.isDetailAccount()) {
            throw invalid(parameter, accountId, "must be an enabled detail account, " + what);
        }
    }

    private static PlatformApiDataValidationException invalid(final String parameter, final Object value, final String why) {
        return new PlatformApiDataValidationException(List.of(ApiParameterError
                .parameterError("validation.msg.ecl." + parameter + ".invalid", parameter + ": " + why + ".", parameter, value)));
    }

    private static Integer orDefault(final Integer value, final int fallback) {
        return value == null ? fallback : value;
    }

    private static String trimmed(final String value) {
        if (value == null) {
            return null;
        }
        final String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
