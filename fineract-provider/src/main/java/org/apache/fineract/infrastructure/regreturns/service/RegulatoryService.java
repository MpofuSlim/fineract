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
package org.apache.fineract.infrastructure.regreturns.service;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.TypeAdapter;
import com.google.gson.reflect.TypeToken;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonWriter;
import jakarta.ws.rs.core.MultivaluedMap;
import java.io.IOException;
import java.lang.reflect.Type;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResultBuilder;
import org.apache.fineract.infrastructure.core.data.DataValidatorBuilder;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.infrastructure.dataqueries.data.GenericResultsetData;
import org.apache.fineract.infrastructure.dataqueries.data.ResultsetColumnHeaderData;
import org.apache.fineract.infrastructure.dataqueries.data.ResultsetRowData;
import org.apache.fineract.infrastructure.dataqueries.service.ReadReportingService;
import org.apache.fineract.infrastructure.regreturns.exception.RegulatoryNotFoundException;
import org.apache.fineract.infrastructure.regreturns.service.RegulatoryStore.LayoutRow;
import org.apache.fineract.infrastructure.regreturns.service.RegulatoryStore.OfficeRow;
import org.apache.fineract.infrastructure.regreturns.service.RegulatoryStore.ReturnRow;
import org.apache.fineract.infrastructure.regreturns.service.RegulatoryStore.SubmissionRow;
import org.apache.fineract.infrastructure.regreturns.service.ReportLayoutRenderer.Layout;
import org.apache.fineract.infrastructure.regreturns.service.ReportLayoutRenderer.Rendered;
import org.apache.fineract.infrastructure.regreturns.service.ReturnCalculator.Definition;
import org.apache.fineract.infrastructure.regreturns.service.ReturnCalculator.Result;
import org.apache.fineract.infrastructure.security.exception.NoAuthorizationException;
import org.apache.fineract.infrastructure.security.service.OfficeScope;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.infrastructure.security.service.SqlValidator;
import org.apache.fineract.useradministration.domain.AppUser;
import org.springframework.stereotype.Service;

/**
 * Report layouts (row 280) and regulatory returns (row 271).
 *
 * <p>
 * A layout is the bank's own arrangement of a table report: which of its columns to show and under what headings, rows
 * grouped with subtotals, sorted, with a grand total. It runs the report with the parameters given, as the runreports
 * API does, so whoever runs a layout also needs the report's own permission.
 *
 * <p>
 * A regulatory return is a statement the regulator asks for, defined as lines that each sum GL accounts (by code, a
 * trailing * for a range) as at a date or over a period, lines that add up other lines, and checks that two sums agree.
 * It is worked out from the ledger for an office and the offices under it in one currency. A submission freezes the
 * figures handed in, and is refused while a check fails.
 */
@Service
@RequiredArgsConstructor
public class RegulatoryService {

    static final int MAX_REPORT_ROWS = 100_000;
    private static final Type MAP = new TypeToken<Map<String, Object>>() {}.getType();
    /** Stores definitions and frozen results; dates as ISO strings, since Gson cannot reflect into java.time. */
    private static final Gson GSON = new GsonBuilder().serializeNulls().registerTypeAdapter(LocalDate.class, new TypeAdapter<LocalDate>() {

        @Override
        public void write(final JsonWriter out, final LocalDate value) throws IOException {
            out.value(value.toString());
        }

        @Override
        public LocalDate read(final JsonReader in) throws IOException {
            return LocalDate.parse(in.nextString());
        }
    }.nullSafe()).create();
    private static final Set<String> LAYOUT_PARAMS = Set.of("name", "reportName", "columns", "groupBy", "subtotals", "sort", "grandTotal");
    private static final Set<String> RETURN_PARAMS = Set.of("code", "name", "description", "frequency", "lines", "checks");
    private static final Set<String> SUBMISSION_PARAMS = Set.of("officeId", "currencyCode", "asOfDate", "fromDate", "reference", "note",
            "locale", "dateFormat");
    private static final Set<String> FREQUENCIES = Set.of("DAILY", "WEEKLY", "MONTHLY", "QUARTERLY", "SEMI_ANNUAL", "ANNUAL", "AD_HOC");
    private static final Pattern RETURN_CODE = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,29}");
    private static final Pattern CURRENCY = Pattern.compile("[A-Z]{3}");

    /** A layout as stored. */
    public record LayoutData(Long id, String name, String reportName, Layout layout, String createdBy, java.time.LocalDateTime createdAt,
            java.time.LocalDateTime updatedAt) {
    }

    /** A layout run: the report, the parameters it ran with, the headings and the rows. */
    public record LayoutRun(Long layoutId, String layoutName, String reportName, Map<String, String> parameters, int reportRowCount,
            List<String> columns, List<ReportLayoutRenderer.Row> rows) {
    }

    /** A return as stored. */
    public record ReturnData(Long id, String code, String name, String description, String frequency, Definition definition,
            String createdBy, java.time.LocalDateTime createdAt, java.time.LocalDateTime updatedAt) {
    }

    /** A return worked out for an office and currency. */
    public record Generated(Long returnId, String returnCode, String returnName, Long officeId, String officeName, String currencyCode,
            LocalDate fromDate, LocalDate asOfDate, List<ReturnCalculator.LineValue> lines, List<ReturnCalculator.CheckResult> checks,
            boolean passed) {
    }

    /** A submission: what was handed in, frozen. */
    public record SubmissionData(Long id, Long returnId, String returnCode, Long officeId, String officeName, String currencyCode,
            LocalDate fromDate, LocalDate asOfDate, String reference, String note, String submittedBy, java.time.LocalDateTime submittedAt,
            Generated result) {
    }

    private final RegulatoryStore store;
    private final ReadReportingService readReportingService;
    private final SqlValidator sqlValidator;
    private final OfficeScope officeScope;
    private final PlatformSecurityContext context;
    private final FromJsonHelper fromJsonHelper;

    // ---- report layouts

    public CommandProcessingResult createLayout(final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), LAYOUT_PARAMS);
        final String name = trimmed(command.stringValueOfParameterNamedAllowingNull("name"));
        final String reportName = trimmed(command.stringValueOfParameterNamedAllowingNull("reportName"));
        final List<ApiParameterError> errors = new ArrayList<>();
        final DataValidatorBuilder validator = new DataValidatorBuilder(errors).resource("reportlayout");
        validator.reset().parameter("name").value(name).notBlank().notExceedingLengthOf(100);
        validator.reset().parameter("reportName").value(reportName).notBlank().notExceedingLengthOf(100);
        validator.throwValidationErrors();
        final Layout layout = layoutOf(this.fromJsonHelper.parse(command.json()).getAsJsonObject(), null);
        checkLayout(null, name, reportName);
        final Long id = this.store.insertLayout(name, reportName, GSON.toJson(layout), this.context.authenticatedUser().getId());
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(id).build();
    }

    public CommandProcessingResult updateLayout(final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), LAYOUT_PARAMS);
        final LayoutRow row = this.store.layout(command.entityId())
                .orElseThrow(() -> RegulatoryNotFoundException.layout(command.entityId()));
        final String name = command.parameterExists("name") ? trimmed(command.stringValueOfParameterNamedAllowingNull("name")) : row.name();
        final String reportName = command.parameterExists("reportName")
                ? trimmed(command.stringValueOfParameterNamedAllowingNull("reportName"))
                : row.reportName();
        final List<ApiParameterError> errors = new ArrayList<>();
        final DataValidatorBuilder validator = new DataValidatorBuilder(errors).resource("reportlayout");
        validator.reset().parameter("name").value(name).notBlank().notExceedingLengthOf(100);
        validator.reset().parameter("reportName").value(reportName).notBlank().notExceedingLengthOf(100);
        validator.throwValidationErrors();
        final Layout layout = layoutOf(this.fromJsonHelper.parse(command.json()).getAsJsonObject(), readLayout(row.definition()));
        checkLayout(row.id(), name, reportName);
        this.store.updateLayout(row.id(), name, reportName, GSON.toJson(layout));
        final Map<String, Object> changes = new LinkedHashMap<>();
        if (!name.equals(row.name())) {
            changes.put("name", name);
        }
        if (!reportName.equals(row.reportName())) {
            changes.put("reportName", reportName);
        }
        if (!GSON.toJson(layout).equals(row.definition())) {
            changes.put("layout", layout);
        }
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(row.id()).with(changes).build();
    }

    public CommandProcessingResult deleteLayout(final JsonCommand command) {
        if (this.store.deleteLayout(command.entityId()) == 0) {
            throw RegulatoryNotFoundException.layout(command.entityId());
        }
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(command.entityId()).build();
    }

    public List<LayoutData> layouts() {
        this.context.authenticatedUser().validateHasReadPermission("REPORTLAYOUT");
        return this.store.layouts().stream().map(RegulatoryService::layoutData).toList();
    }

    public LayoutData layout(final Long id) {
        this.context.authenticatedUser().validateHasReadPermission("REPORTLAYOUT");
        return layoutData(this.store.layout(id).orElseThrow(() -> RegulatoryNotFoundException.layout(id)));
    }

    /** Runs the layout's report with the R_ parameters given and arranges what it returns. */
    public LayoutRun runLayout(final Long id, final MultivaluedMap<String, String> queryParams) {
        final AppUser user = this.context.authenticatedUser();
        user.validateHasReadPermission("REPORTLAYOUT");
        final LayoutRow row = this.store.layout(id).orElseThrow(() -> RegulatoryNotFoundException.layout(id));
        if (user.hasNotPermissionForReport(row.reportName())) {
            throw new NoAuthorizationException("Not authorised to run report: " + row.reportName());
        }
        final Map<String, String> shown = new LinkedHashMap<>();
        final Map<String, String> reportParams = new HashMap<>();
        for (final Map.Entry<String, List<String>> entry : queryParams.entrySet()) {
            if (entry.getKey().startsWith("R_") && entry.getValue() != null && !entry.getValue().isEmpty()) {
                final String value = entry.getValue().get(0);
                this.sqlValidator.validate(value);
                reportParams.put("${" + entry.getKey().substring(2) + "}", value);
                shown.put(entry.getKey(), value);
            }
        }
        if (!this.store.tableReportExists(row.reportName())) {
            throw RegulatoryNotFoundException.report(row.reportName());
        }
        final GenericResultsetData result = this.readReportingService.retrieveGenericResultset(row.reportName(), "report", reportParams);
        if (result.getData().size() > MAX_REPORT_ROWS) {
            throw new GeneralPlatformDomainRuleException(
                    "error.msg.reportlayout.too.many.rows", "The report returned " + result.getData().size()
                            + " rows; a layout arranges at most " + MAX_REPORT_ROWS + ". Narrow it with the report's parameters.",
                    result.getData().size());
        }
        final List<String> reportColumns = result.getColumnHeaders().stream().map(ResultsetColumnHeaderData::getColumnName).toList();
        final List<List<Object>> reportRows = result.getData().stream().map(ResultsetRowData::getRow).toList();
        final Layout layout = readLayout(row.definition());
        final List<String> unknown = ReportLayoutRenderer.unknownColumns(reportColumns, layout);
        if (!unknown.isEmpty()) {
            throw new GeneralPlatformDomainRuleException("error.msg.reportlayout.column.unknown", "Report '" + row.reportName()
                    + "' has no column " + String.join(", ", unknown) + ". Its columns are " + String.join(", ", reportColumns) + ".",
                    unknown);
        }
        final Rendered rendered = ReportLayoutRenderer.render(reportColumns, reportRows, layout);
        return new LayoutRun(row.id(), row.name(), row.reportName(), shown, reportRows.size(), rendered.columns(), rendered.rows());
    }

    private void checkLayout(final Long id, final String name, final String reportName) {
        if (this.store.layoutNameTaken(name, id)) {
            throw new GeneralPlatformDomainRuleException("error.msg.reportlayout.name.taken",
                    "A layout named '" + name + "' already exists.", name);
        }
        if (!this.store.tableReportExists(reportName)) {
            throw RegulatoryNotFoundException.report(reportName);
        }
    }

    /** The layout in the command, each part taken from the command when given and from what is stored otherwise. */
    static Layout layoutOf(final JsonObject json, final Layout stored) {
        final Layout base = stored == null ? new Layout(List.of(), List.of(), List.of(), List.of(), false) : stored;
        try {
            final List<ReportLayoutRenderer.Column> columns = json.has("columns")
                    ? listOf(json.get("columns"), new TypeToken<List<ReportLayoutRenderer.Column>>() {}.getType())
                    : base.columns();
            final List<String> groupBy = json.has("groupBy") ? listOf(json.get("groupBy"), new TypeToken<List<String>>() {}.getType())
                    : base.groupBy();
            final List<String> subtotals = json.has("subtotals") ? listOf(json.get("subtotals"), new TypeToken<List<String>>() {}.getType())
                    : base.subtotals();
            final List<ReportLayoutRenderer.SortKey> sort = json.has("sort")
                    ? listOf(json.get("sort"), new TypeToken<List<ReportLayoutRenderer.SortKey>>() {}.getType())
                    : base.sort();
            final boolean grandTotal = json.has("grandTotal") && !json.get("grandTotal").isJsonNull()
                    ? json.get("grandTotal").getAsBoolean()
                    : base.grandTotal();
            final Layout layout = new Layout(columns, groupBy, subtotals, sort, grandTotal);
            final List<String> problems = layoutProblems(layout);
            if (!problems.isEmpty()) {
                throw invalid("layout", problems);
            }
            return layout;
        } catch (JsonParseException | IllegalStateException | UnsupportedOperationException e) {
            throw invalid("layout", List.of("columns: [{name, label}], groupBy and subtotals: [column], sort: [{column, descending}], "
                    + "grandTotal: true or false"), e);
        }
    }

    static List<String> layoutProblems(final Layout layout) {
        final List<String> problems = new ArrayList<>();
        if (layout.columns().size() > 200) {
            problems.add("columns: at most 200");
        }
        for (int i = 0; i < layout.columns().size(); i++) {
            final ReportLayoutRenderer.Column column = layout.columns().get(i);
            if (column == null || column.name() == null || column.name().isBlank()) {
                problems.add("columns[" + i + "].name: the report column to show");
            } else if (column.label() != null && column.label().length() > 100) {
                problems.add("columns[" + i + "].label: at most 100");
            }
        }
        named(problems, "groupBy", layout.groupBy());
        named(problems, "subtotals", layout.subtotals());
        if (layout.groupBy().size() > 5) {
            problems.add("groupBy: at most 5 levels");
        }
        for (int i = 0; i < layout.sort().size(); i++) {
            final ReportLayoutRenderer.SortKey key = layout.sort().get(i);
            if (key == null || key.column() == null || key.column().isBlank()) {
                problems.add("sort[" + i + "].column: the report column to sort on");
            }
        }
        if (!layout.subtotals().isEmpty() && layout.groupBy().isEmpty() && !layout.grandTotal()) {
            problems.add("subtotals: name groupBy columns or set grandTotal, or nothing is added up");
        }
        return problems;
    }

    private static void named(final List<String> problems, final String part, final List<String> names) {
        for (int i = 0; i < names.size(); i++) {
            if (names.get(i) == null || names.get(i).isBlank()) {
                problems.add(part + "[" + i + "]: a report column");
            }
        }
        if (names.stream().distinct().count() != names.size()) {
            problems.add(part + ": a column is named twice");
        }
    }

    private static <T> List<T> listOf(final JsonElement element, final Type type) {
        if (element == null || element.isJsonNull()) {
            return List.of();
        }
        if (!element.isJsonArray()) {
            throw new JsonParseException("not an array");
        }
        final List<T> list = GSON.fromJson(element, type);
        return list == null ? List.of() : list;
    }

    static Layout readLayout(final String definition) {
        final Layout layout = GSON.fromJson(definition, Layout.class);
        return new Layout(orEmpty(layout.columns()), orEmpty(layout.groupBy()), orEmpty(layout.subtotals()), orEmpty(layout.sort()),
                layout.grandTotal());
    }

    private static LayoutData layoutData(final LayoutRow row) {
        return new LayoutData(row.id(), row.name(), row.reportName(), readLayout(row.definition()), row.createdBy(), row.createdAt(),
                row.updatedAt());
    }

    // ---- regulatory returns

    public CommandProcessingResult createReturn(final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), RETURN_PARAMS);
        final String code = trimmed(command.stringValueOfParameterNamedAllowingNull("code"));
        final String name = trimmed(command.stringValueOfParameterNamedAllowingNull("name"));
        final String description = trimmed(command.stringValueOfParameterNamedAllowingNull("description"));
        final String frequency = upper(command.stringValueOfParameterNamedAllowingNull("frequency"));
        validateReturn(code, name, description, frequency);
        final Definition definition = definitionOf(this.fromJsonHelper.parse(command.json()).getAsJsonObject(), null);
        if (this.store.returnCodeTaken(code, null)) {
            throw new GeneralPlatformDomainRuleException("error.msg.regulatoryreturn.code.taken",
                    "A return coded '" + code + "' already exists.", code);
        }
        final Long id = this.store.insertReturn(code, name, description, frequency, GSON.toJson(definition),
                this.context.authenticatedUser().getId());
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(id).build();
    }

    public CommandProcessingResult updateReturn(final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), RETURN_PARAMS);
        final ReturnRow row = this.store.regulatoryReturn(command.entityId())
                .orElseThrow(() -> RegulatoryNotFoundException.regulatoryReturn(command.entityId()));
        final String code = command.parameterExists("code") ? trimmed(command.stringValueOfParameterNamedAllowingNull("code")) : row.code();
        final String name = command.parameterExists("name") ? trimmed(command.stringValueOfParameterNamedAllowingNull("name")) : row.name();
        final String description = command.parameterExists("description")
                ? trimmed(command.stringValueOfParameterNamedAllowingNull("description"))
                : row.description();
        final String frequency = command.parameterExists("frequency") ? upper(command.stringValueOfParameterNamedAllowingNull("frequency"))
                : row.frequency();
        validateReturn(code, name, description, frequency);
        final Definition definition = definitionOf(this.fromJsonHelper.parse(command.json()).getAsJsonObject(),
                readDefinition(row.definition()));
        if (this.store.returnCodeTaken(code, row.id())) {
            throw new GeneralPlatformDomainRuleException("error.msg.regulatoryreturn.code.taken",
                    "A return coded '" + code + "' already exists.", code);
        }
        this.store.updateReturn(row.id(), code, name, description, frequency, GSON.toJson(definition));
        final Map<String, Object> changes = new LinkedHashMap<>();
        changeIfDifferent(changes, "code", row.code(), code);
        changeIfDifferent(changes, "name", row.name(), name);
        changeIfDifferent(changes, "description", row.description(), description);
        changeIfDifferent(changes, "frequency", row.frequency(), frequency);
        if (!GSON.toJson(definition).equals(row.definition())) {
            changes.put("definition", definition);
        }
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(row.id()).with(changes).build();
    }

    public List<ReturnData> returns() {
        this.context.authenticatedUser().validateHasReadPermission("REGULATORYRETURN");
        return this.store.returns().stream().map(RegulatoryService::returnData).toList();
    }

    public ReturnData regulatoryReturn(final Long id) {
        this.context.authenticatedUser().validateHasReadPermission("REGULATORYRETURN");
        return returnData(this.store.regulatoryReturn(id).orElseThrow(() -> RegulatoryNotFoundException.regulatoryReturn(id)));
    }

    /** Works the return out for the office (default the user's) and the offices under it, in the currency. */
    public Generated generate(final Long returnId, final Long officeId, final String currencyCode, final LocalDate asOfDate,
            final LocalDate fromDate) {
        final AppUser user = this.context.authenticatedUser();
        user.validateHasReadPermission("REGULATORYRETURN");
        final ReturnRow row = this.store.regulatoryReturn(returnId)
                .orElseThrow(() -> RegulatoryNotFoundException.regulatoryReturn(returnId));
        final Long office = officeId == null ? user.getOffice().getId() : officeId;
        final OfficeRow officeRow = this.store.office(office).filter(o -> this.officeScope.sees(o.id()))
                .orElseThrow(() -> RegulatoryNotFoundException.office(office));
        final String currency = currencyCode == null ? null : currencyCode.trim().toUpperCase(java.util.Locale.ROOT);
        final LocalDate businessDate = DateUtils.getBusinessLocalDate();
        final LocalDate asOf = asOfDate == null ? businessDate : asOfDate;
        final LocalDate from = fromDate == null ? asOf.withDayOfYear(1) : fromDate;
        final List<ApiParameterError> errors = new ArrayList<>();
        final DataValidatorBuilder validator = new DataValidatorBuilder(errors).resource("regulatoryreturn");
        validator.reset().parameter("currencyCode").value(currency).notBlank();
        if (currency != null && !CURRENCY.matcher(currency).matches()) {
            validator.reset().parameter("currencyCode").failWithCode("invalid", "currencyCode: a three-letter ISO code");
        }
        validator.reset().parameter("asOfDate").value(asOf).validateDateBeforeOrEqual(businessDate);
        validator.reset().parameter("fromDate").value(from).validateDateBeforeOrEqual(asOf);
        validator.throwValidationErrors();
        final Definition definition = readDefinition(row.definition());
        final Map<String, BigDecimal> balances = this.store.debitsLessCredits(officeRow.hierarchy(), currency, null, asOf);
        final Map<String, BigDecimal> movements = this.store.debitsLessCredits(officeRow.hierarchy(), currency, from, asOf);
        final Result result = ReturnCalculator.compute(definition, balances, movements);
        final int places = this.store.decimalPlaces(currency);
        final List<ReturnCalculator.LineValue> lines = result.lines().stream()
                .map(line -> new ReturnCalculator.LineValue(line.code(), line.label(), line.type(), rounded(line.value(), places)))
                .toList();
        final List<ReturnCalculator.CheckResult> checks = result.checks().stream()
                .map(check -> new ReturnCalculator.CheckResult(check.name(), rounded(check.left(), places), rounded(check.right(), places),
                        rounded(check.difference(), places), check.passed()))
                .toList();
        return new Generated(row.id(), row.code(), row.name(), officeRow.id(), officeRow.name(), currency, from, asOf, lines, checks,
                result.passed());
    }

    /** Figures to the currency's decimal places; the checks are decided on the unrounded sums. */
    private static BigDecimal rounded(final BigDecimal value, final int places) {
        return value == null ? null : value.setScale(places, RoundingMode.HALF_UP);
    }

    /** Freezes the return as handed in. Refused while a check fails. */
    public CommandProcessingResult submit(final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), SUBMISSION_PARAMS);
        final Long returnId = command.entityId();
        final String reference = trimmed(command.stringValueOfParameterNamedAllowingNull("reference"));
        final String note = trimmed(command.stringValueOfParameterNamedAllowingNull("note"));
        final List<ApiParameterError> errors = new ArrayList<>();
        final DataValidatorBuilder validator = new DataValidatorBuilder(errors).resource("regulatoryreturnsubmission");
        validator.reset().parameter("reference").value(reference).ignoreIfNull().notExceedingLengthOf(100);
        validator.reset().parameter("note").value(note).ignoreIfNull().notExceedingLengthOf(1000);
        validator.throwValidationErrors();
        final Generated generated = generate(returnId, command.longValueOfParameterNamed("officeId"),
                command.stringValueOfParameterNamedAllowingNull("currencyCode"), command.localDateValueOfParameterNamed("asOfDate"),
                command.localDateValueOfParameterNamed("fromDate"));
        if (!generated.passed()) {
            final List<String> failed = generated.checks().stream().filter(check -> !check.passed())
                    .map(check -> check.name() + " (" + check.left().toPlainString() + " against " + check.right().toPlainString() + ")")
                    .toList();
            throw new GeneralPlatformDomainRuleException("error.msg.regulatoryreturn.checks.failed",
                    "The return does not balance: " + String.join("; ", failed) + ". It cannot be submitted until every check passes.",
                    failed);
        }
        final Long id = this.store.insertSubmission(returnId, generated.officeId(), generated.currencyCode(), generated.asOfDate(),
                generated.fromDate(), reference, note, GSON.toJson(generated), this.context.authenticatedUser().getId());
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(id).withSubEntityId(returnId)
                .withOfficeId(generated.officeId()).build();
    }

    public List<SubmissionData> submissions(final Long returnId, final int limit, final int offset) {
        this.context.authenticatedUser().validateHasReadPermission("REGULATORYRETURN");
        this.store.regulatoryReturn(returnId).orElseThrow(() -> RegulatoryNotFoundException.regulatoryReturn(returnId));
        return this.store.submissions(returnId, this.officeScope.pattern(), limit, offset).stream().map(RegulatoryService::submissionData)
                .toList();
    }

    public SubmissionData submission(final Long id) {
        this.context.authenticatedUser().validateHasReadPermission("REGULATORYRETURN");
        return submissionData(
                this.store.submission(id, this.officeScope.pattern()).orElseThrow(() -> RegulatoryNotFoundException.submission(id)));
    }

    private static void validateReturn(final String code, final String name, final String description, final String frequency) {
        final List<ApiParameterError> errors = new ArrayList<>();
        final DataValidatorBuilder validator = new DataValidatorBuilder(errors).resource("regulatoryreturn");
        validator.reset().parameter("code").value(code).notBlank();
        if (code != null && !code.isBlank() && !RETURN_CODE.matcher(code).matches()) {
            validator.reset().parameter("code").failWithCode("invalid", "code: letters, digits, . _ - only, at most 30");
        }
        validator.reset().parameter("name").value(name).notBlank().notExceedingLengthOf(150);
        validator.reset().parameter("description").value(description).ignoreIfNull().notExceedingLengthOf(500);
        validator.reset().parameter("frequency").value(frequency).notBlank();
        if (frequency != null && !FREQUENCIES.contains(frequency)) {
            validator.reset().parameter("frequency").failWithCode("invalid", "frequency: one of " + String.join(", ", FREQUENCIES));
        }
        validator.throwValidationErrors();
    }

    /**
     * The definition in the command, lines and checks each taken from the command when given and from what is stored.
     */
    static Definition definitionOf(final JsonObject json, final Definition stored) {
        try {
            final List<ReturnCalculator.Line> lines = json.has("lines")
                    ? listOf(json.get("lines"), new TypeToken<List<ReturnCalculator.Line>>() {}.getType())
                    : stored == null ? List.of() : stored.lines();
            final List<ReturnCalculator.Check> checks = json.has("checks")
                    ? listOf(json.get("checks"), new TypeToken<List<ReturnCalculator.Check>>() {}.getType())
                    : stored == null ? List.of() : stored.checks();
            final Definition definition = normalise(new Definition(lines, checks));
            final List<String> problems = ReturnCalculator.problems(definition);
            if (!problems.isEmpty()) {
                throw invalid("definition", problems);
            }
            return definition;
        } catch (JsonParseException | IllegalStateException | UnsupportedOperationException e) {
            throw invalid("definition", List.of("lines: [{code, label, type HEADING|GL|SUM, glCodes, side DEBIT|CREDIT, "
                    + "basis BALANCE|MOVEMENT, sumOf}], checks: [{name, left, right}]"), e);
        }
    }

    private static Definition normalise(final Definition definition) {
        final List<ReturnCalculator.Line> lines = orEmpty(definition.lines()).stream()
                .map(line -> line == null ? null
                        : new ReturnCalculator.Line(line.code(), line.label(), upper(line.type()), orEmpty(line.glCodes()),
                                upper(line.side()), upper(line.basis()), orEmpty(line.sumOf())))
                .toList();
        final List<ReturnCalculator.Check> checks = orEmpty(definition.checks()).stream().map(
                check -> check == null ? null : new ReturnCalculator.Check(check.name(), orEmpty(check.left()), orEmpty(check.right())))
                .toList();
        if (lines.contains(null) || checks.contains(null)) {
            throw new JsonParseException("null entry");
        }
        return new Definition(lines, checks);
    }

    static Definition readDefinition(final String definition) {
        return normalise(GSON.fromJson(definition, Definition.class));
    }

    private static ReturnData returnData(final ReturnRow row) {
        return new ReturnData(row.id(), row.code(), row.name(), row.description(), row.frequency(), readDefinition(row.definition()),
                row.createdBy(), row.createdAt(), row.updatedAt());
    }

    private static SubmissionData submissionData(final SubmissionRow row) {
        return new SubmissionData(row.id(), row.returnId(), row.returnCode(), row.officeId(), row.officeName(), row.currencyCode(),
                row.fromDate(), row.asOfDate(), row.reference(), row.note(), row.createdBy(), row.createdAt(),
                row.result() == null ? null : GSON.fromJson(row.result(), Generated.class));
    }

    // ---- helpers

    private static PlatformApiDataValidationException invalid(final String parameter, final List<String> problems) {
        return invalid(parameter, problems, null);
    }

    private static PlatformApiDataValidationException invalid(final String parameter, final List<String> problems, final Throwable cause) {
        final List<ApiParameterError> errors = new ArrayList<>();
        for (final String problem : problems) {
            // A problem reads "lines[0].glCodes: what is wrong"; the part before ": " is the field it belongs to.
            final int colon = problem.indexOf(": ");
            final String field = colon > 0 ? problem.substring(0, colon) : parameter;
            errors.add(ApiParameterError.parameterError("validation.msg." + parameter + ".invalid", problem, problem, field));
        }
        return cause == null ? new PlatformApiDataValidationException(errors) : new PlatformApiDataValidationException(errors, cause);
    }

    private static void changeIfDifferent(final Map<String, Object> changes, final String key, final String before, final String after) {
        if (before == null ? after != null : !before.equals(after)) {
            changes.put(key, after);
        }
    }

    private static <T> List<T> orEmpty(final List<T> list) {
        return list == null ? List.of() : list;
    }

    private static String upper(final String value) {
        return value == null || value.isBlank() ? null : value.trim().toUpperCase(java.util.Locale.ROOT);
    }

    private static String trimmed(final String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
