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
package org.apache.fineract.accounting.fiscal.service;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.reflect.TypeToken;
import java.lang.reflect.Type;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.accounting.closure.domain.GLClosure;
import org.apache.fineract.accounting.closure.domain.GLClosureRepository;
import org.apache.fineract.accounting.closure.domain.GLClosureType;
import org.apache.fineract.accounting.fiscal.exception.FiscalNotFoundException;
import org.apache.fineract.accounting.fiscal.service.FiscalRules.AccountNet;
import org.apache.fineract.accounting.fiscal.service.FiscalRules.Closing;
import org.apache.fineract.accounting.fiscal.service.FiscalRules.ClosingLine;
import org.apache.fineract.accounting.fiscal.service.FiscalRules.CustomPeriod;
import org.apache.fineract.accounting.fiscal.service.FiscalRules.Plan;
import org.apache.fineract.accounting.fiscal.service.FiscalStore.EntryData;
import org.apache.fineract.accounting.fiscal.service.FiscalStore.FiscalClosureRow;
import org.apache.fineract.accounting.fiscal.service.FiscalStore.NetRow;
import org.apache.fineract.accounting.fiscal.service.FiscalStore.OfficeRow;
import org.apache.fineract.accounting.fiscal.service.FiscalStore.PeriodData;
import org.apache.fineract.accounting.fiscal.service.FiscalStore.YearData;
import org.apache.fineract.accounting.glaccount.domain.GLAccount;
import org.apache.fineract.accounting.glaccount.domain.GLAccountRepositoryWrapper;
import org.apache.fineract.accounting.glaccount.domain.GLAccountType;
import org.apache.fineract.accounting.journalentry.domain.JournalEntry;
import org.apache.fineract.accounting.journalentry.domain.JournalEntryRepository;
import org.apache.fineract.accounting.journalentry.domain.JournalEntryType;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResultBuilder;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.organisation.office.domain.Office;
import org.apache.fineract.organisation.office.domain.OfficeRepositoryWrapper;
import org.apache.fineract.useradministration.domain.AppUser;
import org.springframework.stereotype.Service;

/**
 * Fiscal years and periods (row 30). A year is split into contiguous periods. Closing a period closes the books of
 * every office up to its last day with an interim GL closure, the same closure every posting already checks, so nothing
 * posts into a closed period by any route. Closing the year posts each office's income and expenses for the year to
 * retained earnings, per currency, dated the year's last day, and closes every office at the year end: preliminary
 * (adjusting entries can still be posted by a user allowed to) or final. A preliminary year is made final later, which
 * first closes whatever the adjustments added.
 */
@Service
@RequiredArgsConstructor
public class FiscalService {

    private static final Type MAP = new TypeToken<Map<String, Object>>() {}.getType();
    private static final Set<String> CREATE_PARAMS = Set.of("name", "startDate", "endDate", "periodScheme", "periods", "locale",
            "dateFormat");
    private static final Set<String> UPDATE_PARAMS = Set.of("name", "endDate", "periodScheme", "periods", "locale", "dateFormat");
    private static final Set<String> PERIOD_PARAMS = Set.of("comments");
    private static final Set<String> CLOSE_PARAMS = Set.of("closureType", "retainedEarningsAccountId", "retainedEarningsAccounts",
            "comments");
    private static final int COMMENTS_LENGTH = 400;

    /** A year with its periods and the closing entries posted for it. */
    public record YearView(YearData year, List<PeriodData> periods, List<EntryData> closingEntries) {
    }

    /** The period a date falls in, with its year. */
    public record PeriodAt(Long fiscalYearId, String fiscalYearName, String fiscalYearStatus, PeriodData period) {
    }

    private final FiscalStore store;
    private final GLClosureRepository glClosureRepository;
    private final OfficeRepositoryWrapper officeRepositoryWrapper;
    private final GLAccountRepositoryWrapper glAccountRepositoryWrapper;
    private final JournalEntryRepository journalEntryRepository;
    private final PlatformSecurityContext context;
    private final FromJsonHelper fromJsonHelper;

    // ---- reads

    public List<YearView> years() {
        read();
        return this.store.years().stream().map(this::view).toList();
    }

    public YearView year(final Long id) {
        read();
        return view(this.store.year(id).orElseThrow(() -> FiscalNotFoundException.year(id)));
    }

    public PeriodAt periodAt(final LocalDate date) {
        read();
        final PeriodData p = this.store.periodContaining(date).orElseThrow(() -> FiscalNotFoundException.periodAt(date));
        final YearData y = this.store.year(p.fiscalYearId()).orElseThrow(() -> FiscalNotFoundException.year(p.fiscalYearId()));
        return new PeriodAt(y.id(), y.name(), y.status(), p);
    }

    private void read() {
        this.context.authenticatedUser().validateHasReadPermission("FISCALYEAR");
    }

    private YearView view(final YearData y) {
        return new YearView(y, this.store.periods(y.id()), this.store.yearEntries(y.id()));
    }

    // ---- years

    public CommandProcessingResult createYear(final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), CREATE_PARAMS);
        final AppUser user = this.context.authenticatedUser();
        final String name = trimmed(command.stringValueOfParameterNamedAllowingNull("name"));
        final LocalDate start = command.localDateValueOfParameterNamed("startDate");
        final LocalDate end = command.parameterExists("endDate") ? command.localDateValueOfParameterNamed("endDate")
                : start == null ? null : FiscalRules.defaultEnd(start);
        final String scheme = upper(command.stringValueOfParameterNamedAllowingNull("periodScheme"));
        final List<ApiParameterError> errors = new ArrayList<>();
        checkName(name, errors);
        if (start == null) {
            errors.add(error("startDate", "required", "startDate: the year's first day.", null));
        }
        if (end == null && command.parameterExists("endDate")) {
            errors.add(error("endDate", "invalid", "endDate: the year's last day.", null));
        }
        checkScheme(scheme, errors);
        throwIf(errors);
        final Plan plan = FiscalRules.plan(name, scheme, start, end, customPeriods(command));
        throwIf(plan);
        if (this.store.nameTaken(name, null)) {
            throw new GeneralPlatformDomainRuleException("error.msg.fiscalyear.name.taken", "A fiscal year named '" + name + "' exists.",
                    name);
        }
        if (this.store.overlaps(start, end, null)) {
            throw new GeneralPlatformDomainRuleException("error.msg.fiscalyear.overlap",
                    "Fiscal year " + start + " to " + end + " overlaps another year.", start, end);
        }
        final LocalDate latestEnd = this.store.latestEnd().orElse(null);
        final LocalDate earliestStart = this.store.earliestStart().orElse(null);
        if (latestEnd != null && !start.equals(latestEnd.plusDays(1)) && !end.equals(earliestStart.minusDays(1))) {
            throw new GeneralPlatformDomainRuleException(
                    "error.msg.fiscalyear.not.contiguous", "Fiscal years follow one another: the next one starts on "
                            + latestEnd.plusDays(1) + ", or the one before ends on " + earliestStart.minusDays(1) + ".",
                    latestEnd.plusDays(1), earliestStart.minusDays(1));
        }
        final Long id = this.store.insertYear(name, start, end, scheme, user.getId(), DateUtils.getLocalDateTimeOfTenant());
        this.store.replacePeriods(id, plan.periods());
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("startDate", start.toString());
        changes.put("endDate", end.toString());
        changes.put("periods", plan.periods().size());
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(id).with(changes).build();
    }

    public CommandProcessingResult updateYear(final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), UPDATE_PARAMS);
        final YearData y = this.store.lockYear(command.entityId()).orElseThrow(() -> FiscalNotFoundException.year(command.entityId()));
        final String name = command.parameterExists("name") ? trimmed(command.stringValueOfParameterNamedAllowingNull("name")) : y.name();
        final boolean reshape = command.parameterExists("endDate") || command.parameterExists("periodScheme")
                || command.parameterExists("periods");
        final LocalDate end = command.parameterExists("endDate") ? command.localDateValueOfParameterNamed("endDate") : y.endDate();
        final String scheme = command.parameterExists("periodScheme")
                ? upper(command.stringValueOfParameterNamedAllowingNull("periodScheme"))
                : y.periodScheme();
        final List<ApiParameterError> errors = new ArrayList<>();
        checkName(name, errors);
        if (end == null) {
            errors.add(error("endDate", "invalid", "endDate: the year's last day.", null));
        }
        checkScheme(scheme, errors);
        throwIf(errors);
        if (this.store.nameTaken(name, y.id())) {
            throw new GeneralPlatformDomainRuleException("error.msg.fiscalyear.name.taken", "A fiscal year named '" + name + "' exists.",
                    name);
        }
        final Map<String, Object> changes = new LinkedHashMap<>();
        if (!name.equals(y.name())) {
            changes.put("name", name);
        }
        if (reshape) {
            requireNothingClosed(y, "Its periods");
            if (!end.equals(y.endDate()) && this.store.yearStartingOn(y.endDate().plusDays(1)).isPresent()) {
                throw new GeneralPlatformDomainRuleException("error.msg.fiscalyear.has.next",
                        "The next fiscal year starts on " + y.endDate().plusDays(1) + ": this year's end cannot move.", y.endDate());
            }
            if (this.store.overlaps(y.startDate(), end, y.id())) {
                throw new GeneralPlatformDomainRuleException("error.msg.fiscalyear.overlap",
                        "Fiscal year " + y.startDate() + " to " + end + " overlaps another year.", y.startDate(), end);
            }
            final Plan plan = FiscalRules.plan(name, scheme, y.startDate(), end, customPeriods(command));
            throwIf(plan);
            this.store.updateYear(y.id(), name, end, scheme, DateUtils.getLocalDateTimeOfTenant());
            this.store.replacePeriods(y.id(), plan.periods());
            if (!end.equals(y.endDate())) {
                changes.put("endDate", end.toString());
            }
            if (!scheme.equals(y.periodScheme())) {
                changes.put("periodScheme", scheme);
            }
            changes.put("periods", plan.periods().size());
        } else {
            this.store.updateYear(y.id(), name, y.endDate(), y.periodScheme(), DateUtils.getLocalDateTimeOfTenant());
        }
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(y.id()).with(changes).build();
    }

    public CommandProcessingResult deleteYear(final JsonCommand command) {
        final YearData y = this.store.lockYear(command.entityId()).orElseThrow(() -> FiscalNotFoundException.year(command.entityId()));
        requireNothingClosed(y, "The year");
        if (this.store.yearEndingOn(y.startDate().minusDays(1)).isPresent()
                && this.store.yearStartingOn(y.endDate().plusDays(1)).isPresent()) {
            throw new GeneralPlatformDomainRuleException("error.msg.fiscalyear.middle",
                    "Only the first or the last fiscal year can be deleted, so the years stay one after another.", y.id());
        }
        this.store.deleteYear(y.id());
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(y.id()).build();
    }

    private void requireNothingClosed(final YearData y, final String what) {
        if (!FiscalRules.OPEN.equals(y.status()) || this.store.closedPeriodCount(y.id()) > 0 || this.store.hasFiscalClosures(y.id())
                || this.store.hasYearEntries(y.id())) {
            throw new GeneralPlatformDomainRuleException("error.msg.fiscalyear.in.use",
                    what + " can change only while none of fiscal year " + y.name() + "'s periods is closed.", y.id());
        }
    }

    private List<CustomPeriod> customPeriods(final JsonCommand command) {
        if (!command.parameterExists("periods")) {
            return List.of();
        }
        final JsonArray array = this.fromJsonHelper.extractJsonArrayNamed("periods", command.parsedJson());
        if (array == null) {
            throw new PlatformApiDataValidationException(List.of(error("periods", "invalid", "periods: a list of {name, endDate}.", null)));
        }
        final Locale locale = command.extractLocale();
        final List<CustomPeriod> periods = new ArrayList<>();
        for (int i = 0; i < array.size(); i++) {
            final JsonElement element = array.get(i);
            if (!element.isJsonObject()) {
                throw new PlatformApiDataValidationException(
                        List.of(error("periods[" + i + "]", "invalid", "Each period is {name, endDate}.", null)));
            }
            final LocalDate endDate = this.fromJsonHelper.extractLocalDateNamed("endDate", element, command.dateFormat(), locale);
            periods.add(new CustomPeriod(this.fromJsonHelper.extractStringNamed("name", element), endDate));
        }
        return periods;
    }

    // ---- periods

    public CommandProcessingResult closePeriod(final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), PERIOD_PARAMS);
        final AppUser user = headOfficeUser("close a fiscal period");
        final YearData y = this.store.lockYear(command.entityId()).orElseThrow(() -> FiscalNotFoundException.year(command.entityId()));
        final List<PeriodData> periods = this.store.periods(y.id());
        final PeriodData p = period(y, periods, command.subentityId());
        if (!FiscalRules.OPEN.equals(y.status())) {
            throw new GeneralPlatformDomainRuleException("error.msg.fiscalperiod.year.closed", "Fiscal year " + y.name() + " is closed.",
                    y.id());
        }
        if (p.periodNumber() == periods.size()) {
            throw new GeneralPlatformDomainRuleException("error.msg.fiscalperiod.last",
                    "Period " + p.name() + " is the year's last: it closes when fiscal year " + y.name() + " is closed.", y.id());
        }
        final int open = FiscalRules.firstOpenBefore(statuses(periods), p.periodNumber());
        if (open > 0) {
            throw new GeneralPlatformDomainRuleException("error.msg.fiscalperiod.out.of.order",
                    "Close period " + open + " (" + periods.get(open - 1).name() + ") first: periods close in order.", open);
        }
        this.store.yearEndingOn(y.startDate().minusDays(1)).filter(prev -> FiscalRules.OPEN.equals(prev.status())).ifPresent(prev -> {
            throw new GeneralPlatformDomainRuleException("error.msg.fiscalperiod.previous.year.open",
                    "Close fiscal year " + prev.name() + " first, at least preliminarily.", prev.id());
        });
        if (p.endDate().isAfter(DateUtils.getBusinessLocalDate())) {
            throw new GeneralPlatformDomainRuleException("error.msg.fiscalperiod.not.ended",
                    "Period " + p.name() + " ends on " + p.endDate() + ": it can be closed from that day.", p.endDate());
        }
        final String comments = comments(command, "Fiscal period " + p.name() + " of " + y.name());
        int closedNow = 0;
        int alreadyClosed = 0;
        for (final OfficeRow office : this.store.offices()) {
            final LocalDate latest = this.store.latestClosure(office.id()).orElse(null);
            if (latest != null && !latest.isBefore(p.endDate())) {
                alreadyClosed++;
                continue;
            }
            final GLClosure closure = this.glClosureRepository
                    .saveAndFlush(new GLClosure(office(office.id()), p.endDate(), comments, GLClosureType.INTERIM));
            this.store.insertFiscalClosure(y.id(), p.id(), office.id(), closure.getId());
            closedNow++;
        }
        if (!FiscalRules.CLOSED.equals(p.status())) {
            this.store.setPeriodStatus(p.id(), FiscalRules.CLOSED, user.getId(), DateUtils.getLocalDateTimeOfTenant());
        }
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("status", FiscalRules.CLOSED);
        changes.put("closedUpTo", p.endDate().toString());
        changes.put("officesClosed", closedNow);
        changes.put("officesAlreadyClosed", alreadyClosed);
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(y.id()).withSubEntityId(p.id())
                .with(changes).build();
    }

    public CommandProcessingResult reopenPeriod(final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), PERIOD_PARAMS);
        headOfficeUser("reopen a fiscal period");
        final YearData y = this.store.lockYear(command.entityId()).orElseThrow(() -> FiscalNotFoundException.year(command.entityId()));
        final List<PeriodData> periods = this.store.periods(y.id());
        final PeriodData p = period(y, periods, command.subentityId());
        if (!FiscalRules.OPEN.equals(y.status())) {
            throw new GeneralPlatformDomainRuleException("error.msg.fiscalperiod.year.closed", "Fiscal year " + y.name() + " is closed.",
                    y.id());
        }
        if (!FiscalRules.CLOSED.equals(p.status())) {
            throw new GeneralPlatformDomainRuleException("error.msg.fiscalperiod.not.closed", "Period " + p.name() + " is not closed.",
                    p.id());
        }
        final int last = FiscalRules.lastClosed(statuses(periods));
        if (last != p.periodNumber()) {
            throw new GeneralPlatformDomainRuleException("error.msg.fiscalperiod.not.last.closed",
                    "Reopen period " + last + " (" + periods.get(last - 1).name() + ") first: periods reopen from the latest.", last);
        }
        final List<FiscalClosureRow> rows = this.store.periodClosures(p.id());
        for (final FiscalClosureRow row : rows) {
            final GLClosure closure = this.glClosureRepository.findById(row.glClosureId()).orElse(null);
            if (closure == null) {
                continue;
            }
            final GLClosure latest = this.glClosureRepository.getLatestGLClosureByBranch(row.officeId());
            if (latest != null && latest.getClosingDate().isAfter(closure.getClosingDate())) {
                throw new GeneralPlatformDomainRuleException(
                        "error.msg.fiscalperiod.closed.later", row.officeName() + "'s books are closed up to " + latest.getClosingDate()
                                + " by a later closure (" + latest.getId() + "): delete it first.",
                        row.officeId(), latest.getClosingDate());
            }
        }
        for (final FiscalClosureRow row : rows) {
            this.store.deleteFiscalClosure(row.id());
            this.glClosureRepository.deleteById(row.glClosureId());
        }
        this.glClosureRepository.flush();
        this.store.setPeriodStatus(p.id(), FiscalRules.OPEN, null, null);
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("status", FiscalRules.OPEN);
        changes.put("officesReopened", rows.size());
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(y.id()).withSubEntityId(p.id())
                .with(changes).build();
    }

    private PeriodData period(final YearData y, final List<PeriodData> periods, final Long number) {
        return periods.stream().filter(p -> number != null && p.periodNumber() == number).findFirst()
                .orElseThrow(() -> FiscalNotFoundException.period(y.id(), number));
    }

    private static List<String> statuses(final List<PeriodData> periods) {
        return periods.stream().map(PeriodData::status).toList();
    }

    // ---- year end

    public CommandProcessingResult closeYear(final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), CLOSE_PARAMS);
        final AppUser user = headOfficeUser("close a fiscal year");
        final YearData y = this.store.lockYear(command.entityId()).orElseThrow(() -> FiscalNotFoundException.year(command.entityId()));
        final String stage = upper(command.stringValueOfParameterNamedAllowingNull("closureType"));
        if (!FiscalRules.PRELIMINARY.equals(stage) && !FiscalRules.FINAL.equals(stage)) {
            throw new PlatformApiDataValidationException(
                    List.of(error("closureType", "invalid", "closureType: PRELIMINARY or FINAL.", stage)));
        }
        final boolean first = FiscalRules.OPEN.equals(y.status());
        if (FiscalRules.CLOSED.equals(y.status())) {
            throw new GeneralPlatformDomainRuleException("error.msg.fiscalyear.closed", "Fiscal year " + y.name() + " is closed.", y.id());
        }
        if (!first && FiscalRules.PRELIMINARY.equals(stage)) {
            throw new GeneralPlatformDomainRuleException("error.msg.fiscalyear.already.preliminary",
                    "Fiscal year " + y.name() + " is closed preliminarily: close it FINAL.", y.id());
        }
        this.store.yearEndingOn(y.startDate().minusDays(1)).ifPresent(prev -> {
            final boolean ready = FiscalRules.FINAL.equals(stage) ? FiscalRules.CLOSED.equals(prev.status())
                    : !FiscalRules.OPEN.equals(prev.status());
            if (!ready) {
                throw new GeneralPlatformDomainRuleException("error.msg.fiscalyear.previous.not.closed", "Close fiscal year " + prev.name()
                        + (FiscalRules.FINAL.equals(stage) ? " FINAL" : "") + " first: years close in order.", prev.id());
            }
        });
        if (y.endDate().isAfter(DateUtils.getBusinessLocalDate())) {
            throw new GeneralPlatformDomainRuleException("error.msg.fiscalyear.not.ended",
                    "Fiscal year " + y.name() + " ends on " + y.endDate() + ": it can be closed from that day.", y.endDate());
        }
        final List<PeriodData> periods = this.store.periods(y.id());
        final PeriodData last = periods.get(periods.size() - 1);
        if (first) {
            final int open = FiscalRules.firstOpenBefore(statuses(periods), periods.size());
            if (open > 0) {
                throw new GeneralPlatformDomainRuleException("error.msg.fiscalyear.period.open",
                        "Close period " + open + " (" + periods.get(open - 1).name() + ") first.", open);
            }
        }
        final LocalDate end = y.endDate();
        final List<OfficeRow> offices = this.store.offices();
        // every office must be able to take the closing entry, before anything is posted
        for (final OfficeRow office : offices) {
            final GLClosure covering = this.glClosureRepository.getClosureCovering(office.id(), end);
            if (covering == null) {
                continue;
            }
            final boolean ours = covering.getType() == GLClosureType.PRELIMINARY && covering.getClosingDate().equals(end)
                    && this.glClosureRepository.isFiscalOwned(covering.getId());
            if (first || !ours || this.glClosureRepository.existsFinalOnOrAfter(office.id(), end)) {
                throw new GeneralPlatformDomainRuleException("error.msg.fiscalyear.office.closed",
                        office.name() + "'s books are already closed up to " + covering.getClosingDate() + " (closure " + covering.getId()
                                + "), on or after the year's last day " + end + ".",
                        office.id(), covering.getClosingDate());
            }
        }
        final Map<String, Long> accounts = retainedEarningsAccounts(command, y, first);
        final String comments = comments(command, "Fiscal year " + y.name() + " (" + stage.toLowerCase(Locale.ROOT) + ")");
        final LocalDateTime now = DateUtils.getLocalDateTimeOfTenant();
        final Map<String, BigDecimal> netByCurrency = new LinkedHashMap<>();
        int posted = 0;
        for (final Map.Entry<String, List<NetRow>> group : groupByOfficeAndCurrency(this.store.incomeAndExpenseNets(y.startDate(), end))
                .entrySet()) {
            final NetRow head = group.getValue().get(0);
            final String currency = head.currencyCode();
            final Long accountId = accounts.containsKey(currency) ? accounts.get(currency) : accounts.get(null);
            if (accountId == null) {
                throw new GeneralPlatformDomainRuleException("error.msg.fiscalyear.retained.earnings.required",
                        "Name the retained earnings account for " + currency + " (retainedEarningsAccountId, or retainedEarningsAccounts).",
                        currency);
            }
            final GLAccount retained = retainedEarnings(accountId, currency);
            final Closing closing = FiscalRules.closing(
                    group.getValue().stream().map(r -> new AccountNet(r.accountId(), r.type(), r.net())).toList(), retained.getId());
            if (closing.isEmpty()) {
                continue;
            }
            final String transactionId = "FY" + y.id() + "-" + head.officeId() + "-" + currency + "-" + stage.charAt(0);
            final Office office = office(head.officeId());
            final String description = "Year-end close of " + y.name() + ": income and expenses to retained earnings";
            for (final ClosingLine line : closing.lines()) {
                final GLAccount account = line.accountId().equals(retained.getId()) ? retained
                        : this.glAccountRepositoryWrapper.findOneWithNotFoundDetection(line.accountId());
                this.journalEntryRepository.saveAndFlush(JournalEntry.createNew(office, null, account, currency, transactionId, false, end,
                        line.debit() ? JournalEntryType.DEBIT : JournalEntryType.CREDIT, line.amount(), description, null, null, y.name(),
                        null, null, null, null));
            }
            this.store.insertYearEntry(y.id(), head.officeId(), currency, stage, transactionId, retained.getId(), closing.income(),
                    closing.expenses(), closing.netProfit(), user.getId(), now);
            netByCurrency.merge(currency, closing.netProfit().setScale(this.store.decimalPlaces(currency), RoundingMode.HALF_UP),
                    BigDecimal::add);
            posted++;
        }
        final GLClosureType type = FiscalRules.FINAL.equals(stage) ? GLClosureType.FINAL : GLClosureType.PRELIMINARY;
        for (final OfficeRow office : offices) {
            final GLClosure covering = this.glClosureRepository.getClosureCovering(office.id(), end);
            if (covering == null) {
                final GLClosure closure = this.glClosureRepository.saveAndFlush(new GLClosure(office(office.id()), end, comments, type));
                this.store.insertFiscalClosure(y.id(), last.id(), office.id(), closure.getId());
            } else {
                covering.makeFinal();
                this.glClosureRepository.saveAndFlush(covering);
            }
        }
        if (!FiscalRules.CLOSED.equals(last.status())) {
            this.store.setPeriodStatus(last.id(), FiscalRules.CLOSED, user.getId(), now);
        }
        final String status = type == GLClosureType.FINAL ? FiscalRules.CLOSED : FiscalRules.PRELIMINARY_CLOSED;
        this.store.setYearStatus(y.id(), status, user.getId(), now);
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("status", status);
        changes.put("closingEntries", posted);
        changes.put("netProfit", netByCurrency);
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(y.id()).with(changes).build();
    }

    /**
     * The retained earnings account per currency (key null: any currency). A preliminary year made final reuses the
     * accounts its preliminary close used, unless others are named.
     */
    private Map<String, Long> retainedEarningsAccounts(final JsonCommand command, final YearData y, final boolean first) {
        final Map<String, Long> accounts = new HashMap<>();
        if (!first) {
            for (final EntryData e : this.store.yearEntries(y.id())) {
                accounts.putIfAbsent(e.currencyCode(), e.retainedEarningsAccountId());
            }
        }
        if (command.parameterExists("retainedEarningsAccountId")) {
            final Long id = command.longValueOfParameterNamed("retainedEarningsAccountId");
            if (id == null) {
                throw new PlatformApiDataValidationException(List.of(error("retainedEarningsAccountId", "invalid",
                        "retainedEarningsAccountId: the equity account income and expenses close to.", null)));
            }
            accounts.put(null, id);
        }
        if (command.parameterExists("retainedEarningsAccounts")) {
            final JsonArray array = this.fromJsonHelper.extractJsonArrayNamed("retainedEarningsAccounts", command.parsedJson());
            for (int i = 0; array != null && i < array.size(); i++) {
                final JsonElement element = array.get(i);
                final String currency = element.isJsonObject() ? upper(this.fromJsonHelper.extractStringNamed("currencyCode", element))
                        : null;
                final Long id = element.isJsonObject() ? this.fromJsonHelper.extractLongNamed("accountId", element) : null;
                if (currency == null || id == null) {
                    throw new PlatformApiDataValidationException(List
                            .of(error("retainedEarningsAccounts[" + i + "]", "invalid", "Each entry is {currencyCode, accountId}.", null)));
                }
                accounts.put(currency, id);
            }
        }
        return accounts;
    }

    private GLAccount retainedEarnings(final Long id, final String currency) {
        final GLAccount account = this.glAccountRepositoryWrapper.findOneWithNotFoundDetection(id);
        if (!GLAccountType.EQUITY.getValue().equals(account.getType()) || account.isDisabled() || !account.isDetailAccount()) {
            throw new GeneralPlatformDomainRuleException("error.msg.fiscalyear.retained.earnings.invalid",
                    "Retained earnings account " + account.getGlCode() + " must be an enabled equity detail account.", id);
        }
        account.requireOnBalanceSheet("retained earnings");
        if (account.getCurrencyCode() != null && !account.getCurrencyCode().equals(currency)) {
            throw new GeneralPlatformDomainRuleException("error.msg.fiscalyear.retained.earnings.currency",
                    "Retained earnings account " + account.getGlCode() + " is kept in " + account.getCurrencyCode() + ": name another for "
                            + currency + " in retainedEarningsAccounts.",
                    id, currency);
        }
        return account;
    }

    private static Map<String, List<NetRow>> groupByOfficeAndCurrency(final List<NetRow> rows) {
        final Map<String, List<NetRow>> groups = new LinkedHashMap<>();
        for (final NetRow r : rows) {
            groups.computeIfAbsent(r.officeId() + "/" + r.currencyCode(), k -> new ArrayList<>()).add(r);
        }
        return groups;
    }

    // ---- helpers

    private AppUser headOfficeUser(final String what) {
        final AppUser user = this.context.authenticatedUser();
        if (user.getOffice() == null || user.getOffice().getParent() != null) {
            throw new GeneralPlatformDomainRuleException("error.msg.fiscal.head.office.only",
                    "Only a head office user can " + what + ": it closes the books of every office.");
        }
        return user;
    }

    private Office office(final Long id) {
        return this.officeRepositoryWrapper.findOneWithNotFoundDetection(id);
    }

    private static String comments(final JsonCommand command, final String fallback) {
        final String given = trimmed(command.stringValueOfParameterNamedAllowingNull("comments"));
        if (given != null && given.length() > COMMENTS_LENGTH) {
            throw new PlatformApiDataValidationException(
                    List.of(error("comments", "too.long", "comments: at most " + COMMENTS_LENGTH + " characters.", null)));
        }
        return given == null ? fallback : given;
    }

    private static void checkName(final String name, final List<ApiParameterError> errors) {
        if (name == null) {
            errors.add(error("name", "required", "name: e.g. FY2026.", null));
        } else if (name.length() > FiscalRules.NAME_LENGTH) {
            errors.add(error("name", "too.long", "name: at most " + FiscalRules.NAME_LENGTH + " characters.", name));
        }
    }

    private static void checkScheme(final String scheme, final List<ApiParameterError> errors) {
        if (scheme == null || !FiscalRules.SCHEMES.contains(scheme)) {
            errors.add(error("periodScheme", "invalid", "periodScheme: one of " + String.join(", ", FiscalRules.SCHEMES) + ".", scheme));
        }
    }

    private static void throwIf(final List<ApiParameterError> errors) {
        if (!errors.isEmpty()) {
            throw new PlatformApiDataValidationException(errors);
        }
    }

    private static void throwIf(final Plan plan) {
        if (!plan.ok()) {
            throw new PlatformApiDataValidationException(List.of(error(plan.parameter(), "invalid", plan.problem(), null)));
        }
    }

    private static ApiParameterError error(final String parameter, final String code, final String message, final Object value) {
        return ApiParameterError.parameterErrorWithValue("validation.msg.fiscalyear." + parameter + "." + code, message, parameter,
                value == null ? null : Objects.toString(value));
    }

    private static String trimmed(final String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static String upper(final String s) {
        return s == null || s.isBlank() ? null : s.trim().toUpperCase(Locale.ROOT);
    }
}
