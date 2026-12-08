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
package org.apache.fineract.portfolio.creditappraisal.service;

import static org.apache.fineract.portfolio.creditappraisal.service.AppraisalJson.fail;
import static org.apache.fineract.portfolio.creditappraisal.service.AppraisalJson.has;
import static org.apache.fineract.portfolio.creditappraisal.service.AppraisalJson.number;
import static org.apache.fineract.portfolio.creditappraisal.service.AppraisalJson.text;
import static org.apache.fineract.portfolio.creditappraisal.service.AppraisalJson.throwIf;

import com.google.gson.JsonElement;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResultBuilder;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.client.exception.ClientNotFoundException;
import org.apache.fineract.portfolio.creditappraisal.data.FinancialStatementData;
import org.apache.fineract.portfolio.creditappraisal.domain.StatementFigures;
import org.apache.fineract.portfolio.creditappraisal.domain.StatementFigures.Ratio;
import org.apache.fineract.portfolio.creditappraisal.domain.StatementFigures.Total;
import org.apache.fineract.portfolio.creditappraisal.domain.StatementHead;
import org.apache.fineract.portfolio.creditappraisal.exception.FinancialStatementNotFoundException;
import org.apache.fineract.portfolio.creditappraisal.service.CreditAppraisalStore.ClientFacts;
import org.apache.fineract.portfolio.creditappraisal.service.CreditAppraisalStore.NewStatement;
import org.springframework.stereotype.Service;

/**
 * Captures a client's financial statements (row 233), and works out each statement's totals and ratios when it is read
 * (rows 187, 234). A statement is changed while active and voided, never deleted, so a score that used it can always be
 * traced back to its figures.
 */
@Service
@RequiredArgsConstructor
public class FinancialStatementService {

    public enum Basis {
        AUDITED, MANAGEMENT, PROJECTED, TAX_RETURN
    }

    static final String PERIOD_END = "periodEnd";
    static final String PERIOD_MONTHS = "periodMonths";
    static final String BASIS = "basis";
    static final String CURRENCY_CODE = "currencyCode";
    static final String LOAN_ID = "loanId";
    static final String NOTES = "notes";
    static final String LINES = "lines";
    static final String VOID_REASON = "voidReason";
    private static final String RESOURCE = "financialstatement";
    private static final Set<String> PARAMS = Set.of(PERIOD_END, PERIOD_MONTHS, BASIS, CURRENCY_CODE, LOAN_ID, NOTES, LINES, "locale",
            "dateFormat");
    private static final Set<String> VOID_PARAMS = Set.of(VOID_REASON);
    private static final BigDecimal BALANCE_TOLERANCE = new BigDecimal("0.01");

    private final CreditAppraisalStore store;
    private final FromJsonHelper fromJsonHelper;
    private final PlatformSecurityContext context;

    public CommandProcessingResult create(final Long clientId, final JsonCommand command) {
        final ClientFacts client = visibleClient(clientId);
        final JsonElement element = AppraisalJson.parse(this.fromJsonHelper, command.json(), PARAMS);
        final Terms terms = terms(element, clientId, null, null);
        this.store.lockClient(clientId);
        refuseDuplicate(clientId, terms, null);
        final Long id = this.store.insertStatement(new NewStatement(clientId, terms.loanId(), terms.periodEnd(), terms.periodMonths(),
                terms.basis().name(), terms.currencyCode(), terms.notes(), userId(), DateUtils.getBusinessLocalDate()));
        this.store.replaceLines(id, terms.lines());
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put(PERIOD_END, terms.periodEnd());
        changes.put(BASIS, terms.basis().name());
        changes.put("lineCount", terms.lines().size());
        return result(command, id, client, changes);
    }

    public CommandProcessingResult update(final Long clientId, final Long statementId, final JsonCommand command) {
        final ClientFacts client = visibleClient(clientId);
        final JsonElement element = AppraisalJson.parse(this.fromJsonHelper, command.json(), PARAMS);
        this.store.lockClient(clientId);
        final FinancialStatementData current = this.store.statement(clientId, statementId)
                .orElseThrow(() -> new FinancialStatementNotFoundException(clientId, statementId));
        if (!current.active()) {
            throw new GeneralPlatformDomainRuleException("error.msg.financialstatement.voided",
                    "Financial statement " + statementId + " was voided and can no longer change.", statementId);
        }
        final Terms terms = terms(element, clientId, current, this.store.lines(statementId));
        refuseDuplicate(clientId, terms, statementId);
        this.store.updateStatement(statementId, terms.loanId(), terms.periodEnd(), terms.periodMonths(), terms.basis().name(),
                terms.currencyCode(), terms.notes());
        final Map<String, Object> changes = new LinkedHashMap<>();
        if (has(element, LINES)) {
            this.store.replaceLines(statementId, terms.lines());
            changes.put("lineCount", terms.lines().size());
        }
        putIfChanged(changes, PERIOD_END, current.periodEnd(), terms.periodEnd());
        putIfChanged(changes, PERIOD_MONTHS, current.periodMonths(), terms.periodMonths());
        putIfChanged(changes, BASIS, current.basis(), terms.basis().name());
        putIfChanged(changes, CURRENCY_CODE, current.currencyCode(), terms.currencyCode());
        putIfChanged(changes, LOAN_ID, current.loanId(), terms.loanId());
        putIfChanged(changes, NOTES, current.notes(), terms.notes());
        return result(command, statementId, client, changes);
    }

    public CommandProcessingResult voidStatement(final Long clientId, final Long statementId, final JsonCommand command) {
        final ClientFacts client = visibleClient(clientId);
        final JsonElement element = AppraisalJson.parse(this.fromJsonHelper, command.json(), VOID_PARAMS);
        final String reason = text(element, VOID_REASON);
        final List<ApiParameterError> errors = new ArrayList<>();
        if (reason == null) {
            errors.add(fail(RESOURCE, VOID_REASON, "cannot.be.blank", "voidReason is required.", null));
        } else if (reason.length() > 500) {
            errors.add(fail(RESOURCE, VOID_REASON, "exceeds.max.length", "voidReason is at most 500 characters.", reason));
        }
        throwIf(errors);
        this.store.statement(clientId, statementId).orElseThrow(() -> new FinancialStatementNotFoundException(clientId, statementId));
        if (!this.store.voidStatement(statementId, userId(), DateUtils.getBusinessLocalDate(), reason)) {
            throw new GeneralPlatformDomainRuleException("error.msg.financialstatement.already.voided",
                    "Financial statement " + statementId + " is already voided.", statementId);
        }
        return result(command, statementId, client, Map.of("active", false, VOID_REASON, reason));
    }

    // ----- reads

    public List<FinancialStatementData> list(final Long clientId) {
        visibleClient(clientId);
        return this.store.statements(clientId);
    }

    public FinancialStatementData one(final Long clientId, final Long statementId) {
        visibleClient(clientId);
        final FinancialStatementData statement = this.store.statement(clientId, statementId)
                .orElseThrow(() -> new FinancialStatementNotFoundException(clientId, statementId));
        return withFigures(statement);
    }

    /** The statement with its lines, totals and ratios. */
    FinancialStatementData withFigures(final FinancialStatementData statement) {
        final StatementFigures figures = figures(statement);
        final Map<String, BigDecimal> lines = new LinkedHashMap<>();
        figures.lines().forEach((head, value) -> lines.put(head.name(), CreditAppraisalStore.plain(value)));
        final Map<String, BigDecimal> totals = new LinkedHashMap<>();
        figures.totals().forEach((total, value) -> totals.put(total.name(), CreditAppraisalStore.plain(value)));
        final Map<String, BigDecimal> ratios = new LinkedHashMap<>();
        figures.ratios().forEach((ratio, value) -> ratios.put(ratio.name(), CreditAppraisalStore.plain(value)));
        final BigDecimal difference = figures.totals().get(Total.BALANCE_DIFFERENCE);
        return statement.withFigures(lines, totals, ratios, difference == null ? null : difference.abs().compareTo(BALANCE_TOLERANCE) <= 0);
    }

    StatementFigures figures(final FinancialStatementData statement) {
        return new StatementFigures(this.store.lines(statement.id()), statement.periodMonths());
    }

    /** The ratio values a scorecard reads from a statement. */
    Map<Ratio, BigDecimal> ratios(final FinancialStatementData statement) {
        return figures(statement).ratios();
    }

    public ClientFacts visibleClient(final Long clientId) {
        final ClientFacts client = this.store.client(clientId).orElseThrow(() -> new ClientNotFoundException(clientId));
        if (!this.store.officeWithin(client.officeId(), this.context.authenticatedUser().getOffice().getHierarchy())) {
            throw new ClientNotFoundException(clientId);
        }
        return client;
    }

    // ----- validation

    private record Terms(LocalDate periodEnd, int periodMonths, Basis basis, String currencyCode, Long loanId, String notes,
            Map<StatementHead, BigDecimal> lines) {
    }

    /** The statement's terms: from the request, else (on a change) as they are. */
    private Terms terms(final JsonElement element, final Long clientId, final FinancialStatementData current,
            final Map<StatementHead, BigDecimal> currentLines) {
        final List<ApiParameterError> errors = new ArrayList<>();
        final LocalDate periodEnd = has(element, PERIOD_END) ? this.fromJsonHelper.extractLocalDateNamed(PERIOD_END, element)
                : current == null ? null : current.periodEnd();
        final Integer periodMonths = has(element, PERIOD_MONTHS) ? this.fromJsonHelper.extractIntegerWithLocaleNamed(PERIOD_MONTHS, element)
                : current == null ? Integer.valueOf(12) : Integer.valueOf(current.periodMonths());
        final String basisText = has(element, BASIS) ? text(element, BASIS) : current == null ? null : current.basis();
        final String currencyCode = has(element, CURRENCY_CODE) ? text(element, CURRENCY_CODE)
                : current == null ? null : current.currencyCode();
        final Long loanId = has(element, LOAN_ID) ? this.fromJsonHelper.extractLongNamed(LOAN_ID, element)
                : current == null ? null : current.loanId();
        final String notes = has(element, NOTES) ? text(element, NOTES) : current == null ? null : current.notes();

        if (periodEnd == null) {
            errors.add(fail(RESOURCE, PERIOD_END, "cannot.be.blank", "periodEnd is required: the last day the statement covers.", null));
        }
        if (periodMonths == null || periodMonths < 1 || periodMonths > 36) {
            errors.add(fail(RESOURCE, PERIOD_MONTHS, "invalid", "periodMonths must be 1 to 36.", periodMonths));
        }
        Basis basis = null;
        if (basisText == null) {
            errors.add(fail(RESOURCE, BASIS, "cannot.be.blank", "basis is required: AUDITED, MANAGEMENT, PROJECTED or TAX_RETURN.", null));
        } else {
            try {
                basis = Basis.valueOf(basisText.toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                errors.add(fail(RESOURCE, BASIS, "invalid", "basis must be AUDITED, MANAGEMENT, PROJECTED or TAX_RETURN.", basisText));
            }
        }
        if (periodEnd != null && basis != null && basis != Basis.PROJECTED && periodEnd.isAfter(DateUtils.getBusinessLocalDate())) {
            errors.add(fail(RESOURCE, PERIOD_END, "in.the.future", "Only a PROJECTED statement can end after today.", periodEnd));
        }
        if (currencyCode == null) {
            errors.add(fail(RESOURCE, CURRENCY_CODE, "cannot.be.blank", "currencyCode is required.", null));
        } else if (!this.store.currencyInUse(currencyCode)) {
            errors.add(fail(RESOURCE, CURRENCY_CODE, "not.in.use", currencyCode + " is not one of the bank's currencies.", currencyCode));
        }
        if (loanId != null && !Objects.equals(this.store.loanClient(loanId).orElse(null), clientId)) {
            errors.add(fail(RESOURCE, LOAN_ID, "not.of.client", "Loan " + loanId + " is not this client's.", loanId));
        }
        if (notes != null && notes.length() > 500) {
            errors.add(fail(RESOURCE, NOTES, "exceeds.max.length", "notes is at most 500 characters.", notes));
        }
        final Map<StatementHead, BigDecimal> lines = has(element, LINES) ? lines(element.getAsJsonObject().get(LINES), errors)
                : currentLines == null ? new EnumMap<>(StatementHead.class) : currentLines;
        if (errors.isEmpty() && lines.isEmpty()) {
            errors.add(fail(RESOURCE, LINES, "cannot.be.blank",
                    "lines is required: an object of head codes and amounts, e.g. {\"REVENUE\": 120000}.", null));
        }
        throwIf(errors);
        return new Terms(periodEnd, periodMonths, basis, currencyCode, loanId, notes, lines);
    }

    private static Map<StatementHead, BigDecimal> lines(final JsonElement value, final List<ApiParameterError> errors) {
        final Map<StatementHead, BigDecimal> lines = new EnumMap<>(StatementHead.class);
        if (!value.isJsonObject()) {
            errors.add(fail(RESOURCE, LINES, "invalid", "lines must be an object of head codes and amounts.", value.toString()));
            return lines;
        }
        for (final Map.Entry<String, JsonElement> entry : value.getAsJsonObject().entrySet()) {
            final StatementHead head = StatementHead.fromCode(entry.getKey());
            final BigDecimal amount = number(entry.getValue());
            if (head == null) {
                errors.add(fail(RESOURCE, LINES, "unknown.head", entry.getKey() + " is not a statement head.", entry.getKey()));
            } else if (amount == null) {
                errors.add(fail(RESOURCE, LINES, "not.a.number", entry.getKey() + " must be a number.", entry.getKey()));
            } else if (amount.signum() < 0 && !head.negativeAllowed()) {
                errors.add(fail(RESOURCE, LINES, "negative", entry.getKey() + " cannot be negative.", entry.getKey()));
            } else if (amount.abs().compareTo(AppraisalJson.MAX_AMOUNT) >= 0 || amount.scale() > 6) {
                errors.add(fail(RESOURCE, LINES, "out.of.range", entry.getKey() + " must be under 10 trillion with at most 6 decimals.",
                        entry.getKey()));
            } else {
                lines.put(head, amount);
            }
        }
        return lines;
    }

    private void refuseDuplicate(final Long clientId, final Terms terms, final Long statementId) {
        this.store.activeDuplicate(clientId, terms.periodEnd(), terms.basis().name(), terms.currencyCode(), statementId)
                .ifPresent(other -> throwIf(List.of(fail(RESOURCE, PERIOD_END, "already.captured",
                        "Statement " + other + " already covers this period on this basis and currency: change it or void it first.",
                        other))));
    }

    private CommandProcessingResult result(final JsonCommand command, final Long id, final ClientFacts client,
            final Map<String, Object> changes) {
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(id).withClientId(client.id())
                .withOfficeId(client.officeId()).with(changes).build();
    }

    private Long userId() {
        return this.context.authenticatedUser().getId();
    }

    private static void putIfChanged(final Map<String, Object> changes, final String name, final Object before, final Object after) {
        if (!Objects.equals(before, after)) {
            changes.put(name, after);
        }
    }
}
