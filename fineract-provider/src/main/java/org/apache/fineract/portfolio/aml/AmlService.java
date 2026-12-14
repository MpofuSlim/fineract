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
package org.apache.fineract.portfolio.aml;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.reflect.TypeToken;
import java.lang.reflect.Type;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResultBuilder;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.aml.AmlStore.CaseRow;
import org.apache.fineract.portfolio.aml.AmlStore.DeclaredIncome;
import org.apache.fineract.portfolio.aml.AmlStore.ReportRow;
import org.apache.fineract.portfolio.aml.AmlStore.Rule;
import org.apache.fineract.useradministration.domain.AppUser;
import org.springframework.stereotype.Service;

/**
 * Rules, cases, reports and declared incomes: the reads the console shows and the logic of each command.
 *
 * <p>
 * Case states: OPEN, UNDER_WATCH, ESCALATION_PENDING (one person asked to escalate), ESCALATED (a second person agreed;
 * an STR draft exists) and CLOSED. Nobody acts on a case about their own account, and the person who asked to escalate
 * never approves it.
 */
@Service
@RequiredArgsConstructor
public class AmlService {

    public static final String OPEN = "OPEN";
    public static final String UNDER_WATCH = "UNDER_WATCH";
    public static final String ESCALATION_PENDING = "ESCALATION_PENDING";
    public static final String ESCALATED = "ESCALATED";
    public static final String CLOSED = "CLOSED";
    public static final List<String> STATUSES = List.of(OPEN, UNDER_WATCH, ESCALATION_PENDING, ESCALATED, CLOSED);
    public static final List<String> CLOSE_REASONS = List.of("FALSE_POSITIVE", "NO_FURTHER_ACTION");

    private static final Type MAP = new TypeToken<Map<String, Object>>() {}.getType();
    private static final Pattern CURRENCY = Pattern.compile("[A-Z]{3}");
    private static final int LIST_MAX = 200;
    private static final Gson GSON = new Gson();

    private final AmlStore store;
    private final PlatformSecurityContext context;
    private final FromJsonHelper fromJsonHelper;

    // ----- rules

    public record RuleView(Long id, String code, String currency, boolean enabled, Map<String, Object> settings, List<String> settingNames,
            LocalDateTime updatedAt, String updatedBy) {
    }

    private static RuleView view(final Rule r) {
        return new RuleView(r.id(), r.code(), r.currency(), r.enabled(), AmlRules.parse(r.code(), r.settings()),
                AmlRules.settingNames(r.code()), r.updatedAt(), r.updatedBy());
    }

    public List<RuleView> rules() {
        this.context.authenticatedUser().validateHasReadPermission("AMLRULE");
        return this.store.rules().stream().map(AmlService::view).toList();
    }

    public RuleView rule(final Long id) {
        this.context.authenticatedUser().validateHasReadPermission("AMLRULE");
        return view(this.store.rule(id).orElseThrow(() -> notFound("rule", id)));
    }

    /** Another currency's copy of a rule: {code, currency, enabled?, settings?}. */
    public CommandProcessingResult createRule(final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), Set.of("code", "currency", "enabled", "settings"));
        final JsonObject o = object(command);
        final String code = text(o, "code");
        final List<ApiParameterError> errors = new ArrayList<>();
        if (code == null || !AmlRules.PER_CURRENCY.contains(code)) {
            errors.add(error("code", "invalid", "code: one of " + AmlRules.PER_CURRENCY + ".", code));
        }
        final String currency = currency(o, errors);
        if (currency == null && errors.isEmpty()) {
            errors.add(error("currency", "required", "currency: the ISO code the amounts are in, e.g. USD.", null));
        }
        if (!errors.isEmpty()) {
            throw new PlatformApiDataValidationException(errors);
        }
        if (this.store.ruleExists(code, currency, null)) {
            throw new GeneralPlatformDomainRuleException("error.msg.aml.rule.exists", code + " already has a " + currency + " rule.", code);
        }
        final boolean enabled = bool(o, "enabled", false);
        final String settings = settings(code, null, o, enabled);
        final AppUser by = this.context.authenticatedUser();
        final long id = this.store.insertRule(code, currency, enabled, settings, AmlMonitoringService.now(), by.getUsername());
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(id).build();
    }

    /** {enabled?, currency?, settings?}: settings are merged, and checked as the rule will run. */
    public CommandProcessingResult updateRule(final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), Set.of("currency", "enabled", "settings"));
        final Rule rule = this.store.rule(command.entityId()).orElseThrow(() -> notFound("rule", command.entityId()));
        final JsonObject o = object(command);
        final List<ApiParameterError> errors = new ArrayList<>();
        String currency = rule.currency();
        if (o.has("currency")) {
            if (!AmlRules.PER_CURRENCY.contains(rule.code())) {
                errors.add(error("currency", "not.used", rule.code() + " has no currency.", null));
            } else {
                currency = currency(o, errors);
            }
        }
        if (!errors.isEmpty()) {
            throw new PlatformApiDataValidationException(errors);
        }
        final boolean enabled = bool(o, "enabled", rule.enabled());
        if (enabled && AmlRules.PER_CURRENCY.contains(rule.code()) && currency == null) {
            throw new PlatformApiDataValidationException(
                    List.of(error("currency", "required", "currency is required to switch " + rule.code() + " on.", null)));
        }
        if (currency != null && !currency.equals(rule.currency()) && this.store.ruleExists(rule.code(), currency, rule.id())) {
            throw new GeneralPlatformDomainRuleException("error.msg.aml.rule.exists", rule.code() + " already has a " + currency + " rule.",
                    rule.code());
        }
        final String settings = settings(rule.code(), AmlRules.parse(rule.code(), rule.settings()), o, enabled);
        final Map<String, Object> changes = new LinkedHashMap<>();
        if (enabled != rule.enabled()) {
            changes.put("enabled", enabled);
        }
        if (currency != null && !currency.equals(rule.currency())) {
            changes.put("currency", currency);
        }
        if (!settings.equals(rule.settings())) {
            changes.put("settings", AmlRules.parse(rule.code(), settings));
        }
        if (!changes.isEmpty()) {
            this.store.updateRule(rule.id(), currency, enabled, settings, AmlMonitoringService.now(),
                    this.context.authenticatedUser().getUsername());
        }
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(rule.id()).with(changes).build();
    }

    private String settings(final String code, final Map<String, Object> current, final JsonObject o, final boolean enabled) {
        final JsonElement e = o.get("settings");
        if (e != null && !e.isJsonNull() && !e.isJsonObject()) {
            throw new PlatformApiDataValidationException(List.of(error("settings", "invalid", "settings must be an object.", null)));
        }
        final Map<String, Object> merged = new LinkedHashMap<>();
        final List<AmlRules.Problem> problems = AmlRules.merge(code, current,
                e == null || e.isJsonNull() ? new JsonObject() : e.getAsJsonObject(), enabled, merged);
        if (!problems.isEmpty()) {
            final List<ApiParameterError> errors = new ArrayList<>();
            for (final AmlRules.Problem p : problems) {
                errors.add(error("settings." + p.parameter(), "invalid", p.message(), null));
            }
            throw new PlatformApiDataValidationException(errors);
        }
        return GSON.toJson(merged);
    }

    // ----- cases

    public record CaseDetail(CaseRow caseInfo, List<AmlStore.HitRow> hits, List<AmlStore.NoteRow> notes) {
    }

    public AmlStore.Page cases(final String status, final String ruleCode, final Long clientId, final Integer offset, final Integer limit) {
        this.context.authenticatedUser().validateHasReadPermission("AMLCASE");
        final List<ApiParameterError> errors = new ArrayList<>();
        final String s = status == null ? "open" : status.trim();
        if (!"open".equals(s) && !"all".equals(s) && !STATUSES.contains(s)) {
            errors.add(error("status", "invalid", "status: open (the default), all, or one of " + STATUSES + ".", status));
        }
        if (ruleCode != null && !AmlRules.CODES.contains(ruleCode)) {
            errors.add(error("ruleCode", "invalid", "ruleCode: one of " + AmlRules.CODES + ".", ruleCode));
        }
        final int lim = limit == null ? 50 : limit;
        final int off = offset == null ? 0 : offset;
        if (lim < 1 || lim > LIST_MAX) {
            errors.add(error("limit", "invalid", "limit: 1 to " + LIST_MAX + ".", limit));
        }
        if (off < 0) {
            errors.add(error("offset", "invalid", "offset: 0 or more.", offset));
        }
        if (!errors.isEmpty()) {
            throw new PlatformApiDataValidationException(errors);
        }
        return this.store.cases(s, ruleCode, clientId, off, lim);
    }

    public CaseDetail caseDetail(final Long id) {
        this.context.authenticatedUser().validateHasReadPermission("AMLCASE");
        final CaseRow c = this.store.caseRow(id).orElseThrow(() -> notFound("case", id));
        return new CaseDetail(c, this.store.hits(id), this.store.notes(id));
    }

    public record Summary(Map<String, Map<String, Long>> open, List<RuleView> rules, Map<String, LocalDateTime> lastRuns) {
    }

    public Summary summary() {
        this.context.authenticatedUser().validateHasReadPermission("AMLCASE");
        final Map<String, Map<String, Long>> open = new LinkedHashMap<>();
        for (final Object[] row : this.store.openCounts()) {
            open.computeIfAbsent((String) row[0], k -> new LinkedHashMap<>()).put((String) row[1], (Long) row[2]);
        }
        final Map<String, LocalDateTime> runs = new LinkedHashMap<>();
        for (final Object[] w : this.store.watermarks()) {
            runs.put((String) w[0], (LocalDateTime) w[2]);
        }
        return new Summary(open, this.store.rules().stream().map(AmlService::view).toList(), runs);
    }

    /** A note on the case: {note}, at most 1000 characters. Any state. */
    public CommandProcessingResult note(final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), Set.of("note"));
        final String note = limited(command, "note", 1000, true);
        final CaseRow c = workable(command.entityId());
        final AppUser by = this.context.authenticatedUser();
        this.store.addNote(c.id(), AmlMonitoringService.now(), by.getId(), by.getUsername(), "NOTE", note);
        return result(command, c, Map.of("note", note));
    }

    /** {command: close | watch | escalate | approveescalation | rejectescalation}, with the body each takes. */
    public CommandProcessingResult act(final JsonCommand command, final String action) {
        final CaseRow c = workable(command.entityId());
        final AppUser by = this.context.authenticatedUser();
        final LocalDateTime now = AmlMonitoringService.now();
        final Map<String, Object> changes = new LinkedHashMap<>();
        switch (action) {
            case "CLOSE" -> {
                this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), Set.of("reason", "note"));
                final String reason = text(object(command), "reason");
                if (reason == null || !CLOSE_REASONS.contains(reason)) {
                    throw new PlatformApiDataValidationException(
                            List.of(error("reason", "invalid", "reason: one of " + CLOSE_REASONS + ".", reason)));
                }
                final String note = limited(command, "note", 1000, true);
                requireStatus(c, OPEN, UNDER_WATCH);
                move(c, CLOSED);
                this.store.decide(c.id(), reason, now, by.getId(), by.getUsername(), note, null);
                this.store.addNote(c.id(), now, by.getId(), by.getUsername(), "CLOSE " + reason, note);
                changes.put("status", CLOSED);
                changes.put("decision", reason);
            }
            case "WATCH" -> {
                this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), Set.of("until", "note"));
                final String note = limited(command, "note", 1000, true);
                final LocalDate until = date(object(command), "until");
                if (until != null && !until.isAfter(LocalDate.now(java.time.ZoneOffset.UTC))) {
                    throw new PlatformApiDataValidationException(List.of(error("until", "past", "until must be a future date.", until)));
                }
                requireStatus(c, OPEN, UNDER_WATCH);
                if (!UNDER_WATCH.equals(c.status())) {
                    move(c, UNDER_WATCH);
                    changes.put("status", UNDER_WATCH);
                }
                this.store.watch(c.id(), until);
                this.store.addNote(c.id(), now, by.getId(), by.getUsername(), "WATCH", note);
                if (until != null) {
                    changes.put("watchUntil", until.toString());
                }
            }
            case "ESCALATE" -> {
                this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), Set.of("note"));
                final String note = limited(command, "note", 1000, true);
                requireStatus(c, OPEN, UNDER_WATCH);
                move(c, ESCALATION_PENDING);
                this.store.requestEscalation(c.id(), now, by.getId(), by.getUsername());
                this.store.addNote(c.id(), now, by.getId(), by.getUsername(), "ESCALATE", note);
                changes.put("status", ESCALATION_PENDING);
            }
            case "APPROVEESCALATION" -> {
                this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), Set.of("note"));
                final String note = limited(command, "note", 1000, false);
                requireStatus(c, ESCALATION_PENDING);
                if (by.getId().equals(c.escalationRequestedById())) {
                    throw new GeneralPlatformDomainRuleException("error.msg.aml.case.escalation.same.person",
                            "Another person must approve the escalation you asked for.", c.id());
                }
                move(c, ESCALATED);
                final long reportId = this.store.insertReport("STR", c.id(), draft(c, by, now, note), now, by.getUsername());
                this.store.decide(c.id(), ESCALATED, now, by.getId(), by.getUsername(), note, reportId);
                this.store.addNote(c.id(), now, by.getId(), by.getUsername(), "APPROVE ESCALATION", note);
                changes.put("status", ESCALATED);
                changes.put("reportId", reportId);
            }
            case "REJECTESCALATION" -> {
                this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), Set.of("note"));
                final String note = limited(command, "note", 1000, true);
                requireStatus(c, ESCALATION_PENDING);
                if (by.getId().equals(c.escalationRequestedById())) {
                    throw new GeneralPlatformDomainRuleException("error.msg.aml.case.escalation.same.person",
                            "Another person must decide the escalation you asked for.", c.id());
                }
                move(c, OPEN);
                this.store.addNote(c.id(), now, by.getId(), by.getUsername(), "REJECT ESCALATION", note);
                changes.put("status", OPEN);
            }
            default -> throw new IllegalArgumentException(action);
        }
        return result(command, c, changes);
    }

    /** Locks the case and refuses a person whose own account it is about. */
    private CaseRow workable(final Long id) {
        final CaseRow c = this.store.lockCase(id).orElseThrow(() -> notFound("case", id));
        final AppUser by = this.context.authenticatedUser();
        if (this.store.isUserOneOf(by.getId(), this.store.caseClients(c.id()))) {
            throw new GeneralPlatformDomainRuleException("error.msg.aml.case.own.account",
                    "This case is about your own account: another person must work it.", c.id());
        }
        return c;
    }

    private static void requireStatus(final CaseRow c, final String... allowed) {
        if (!List.of(allowed).contains(c.status())) {
            throw new GeneralPlatformDomainRuleException("error.msg.aml.case.status",
                    "The case is " + c.status() + "; this needs it to be " + String.join(" or ", allowed) + ".", c.id());
        }
    }

    private void move(final CaseRow c, final String to) {
        if (!this.store.setStatus(c.id(), c.status(), to)) {
            throw new GeneralPlatformDomainRuleException("error.msg.aml.case.changed", "The case changed meanwhile: reload it.", c.id());
        }
    }

    private static CommandProcessingResult result(final JsonCommand command, final CaseRow c, final Map<String, Object> changes) {
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(c.id()).withClientId(c.clientId())
                .with(changes).build();
    }

    // ----- reports

    /**
     * The STR draft: who, which accounts, what the rule saw, and the case's notes. Content for compliance to complete
     * and file.
     */
    String draft(final CaseRow c, final AppUser by, final LocalDateTime now, final String note) {
        final Map<String, Object> d = new LinkedHashMap<>();
        d.put("reportType", "SUSPICIOUS_TRANSACTION_REPORT");
        d.put("status", "DRAFT");
        d.put("preparedAt", now.toString() + "Z");
        d.put("approvedBy", by.getUsername());
        d.put("caseId", c.id());
        d.put("rule", c.ruleCode());
        d.put("reason", c.summary());
        d.put("currency", c.currency());
        d.put("totalAmount", c.totalAmount());
        final List<Map<String, Object>> subjects = new ArrayList<>();
        for (final Long clientId : this.store.caseClients(c.id())) {
            this.store.clientFacts(clientId).ifPresent(f -> {
                final Map<String, Object> s = new LinkedHashMap<>();
                s.put("clientId", f[0]);
                s.put("name", f[1]);
                s.put("externalId", f[2]);
                s.put("mobile", f[3]);
                s.put("email", f[4]);
                s.put("dateOfBirth", f[5] == null ? null : f[5].toString());
                s.put("office", f[6]);
                final List<Map<String, String>> ids = new ArrayList<>();
                for (final Object[] i : this.store.clientIdentifiers(clientId)) {
                    ids.add(Map.of("type", String.valueOf(i[0]), "number", String.valueOf(i[1])));
                }
                s.put("identifiers", ids);
                subjects.add(s);
            });
        }
        d.put("subjects", subjects);
        final List<Map<String, Object>> txns = new ArrayList<>();
        for (final AmlStore.HitRow h : this.store.hits(c.id())) {
            final Map<String, Object> t = new LinkedHashMap<>();
            t.put("transactionId", h.transactionId());
            t.put("account", h.accountNo());
            t.put("clientId", h.clientId());
            t.put("amount", h.amount());
            t.put("at", h.occurredAt() == null ? null : h.occurredAt().toString() + "Z");
            t.put("detail", h.detail());
            txns.add(t);
        }
        d.put("transactions", txns);
        final List<String> notes = new ArrayList<>();
        for (final AmlStore.NoteRow n : this.store.notes(c.id())) {
            notes.add(n.createdAt() + "Z " + n.createdBy() + " " + n.action() + ": " + n.note());
        }
        if (note != null) {
            notes.add(now + "Z " + by.getUsername() + " APPROVE ESCALATION: " + note);
        }
        d.put("analystNotes", notes);
        return GSON.toJson(d);
    }

    public List<ReportRow> reports(final String status) {
        this.context.authenticatedUser().validateHasReadPermission("AMLREPORT");
        if (status != null && !List.of("DRAFT", "FILED").contains(status)) {
            throw new PlatformApiDataValidationException(List.of(error("status", "invalid", "status: DRAFT or FILED.", status)));
        }
        return this.store.reports(status);
    }

    public ReportRow report(final Long id) {
        this.context.authenticatedUser().validateHasReadPermission("AMLREPORT");
        return this.store.report(id).orElseThrow(() -> notFound("report", id));
    }

    /** {fiuReference, filedOn: yyyy-MM-dd}: records that the report went to the FIU. */
    public CommandProcessingResult markFiled(final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), Set.of("fiuReference", "filedOn"));
        final String reference = limited(command, "fiuReference", 100, true);
        final LocalDate filedOn = date(object(command), "filedOn");
        if (filedOn == null || filedOn.isAfter(LocalDate.now(java.time.ZoneOffset.UTC))) {
            throw new PlatformApiDataValidationException(
                    List.of(error("filedOn", "invalid", "filedOn: the day it was filed, yyyy-MM-dd, not in the future.", filedOn)));
        }
        final ReportRow r = this.store.report(command.entityId()).orElseThrow(() -> notFound("report", command.entityId()));
        if (!this.store.markFiled(r.id(), AmlMonitoringService.now(), this.context.authenticatedUser().getUsername(), reference, filedOn)) {
            throw new GeneralPlatformDomainRuleException("error.msg.aml.report.filed", "Report " + r.id() + " is already filed.", r.id());
        }
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(r.id())
                .with(Map.of("status", "FILED", "fiuReference", reference, "filedOn", filedOn.toString())).build();
    }

    public record CashEntry(Long transactionId, String type, BigDecimal amount, String at, Long accountId, String accountNo,
            String office) {
    }

    public record CashClient(Long clientId, String name, String externalId, BigDecimal total, boolean singleOverThreshold,
            List<CashEntry> transactions) {
    }

    public record CashReport(LocalDate date, String currency, BigDecimal threshold, List<CashClient> clients) {
    }

    /**
     * Cash deposits and withdrawals on the day: every client whose cash that day, taken together, reached the threshold
     * (the STRUCTURING rule's threshold for the currency, or the one given).
     */
    public CashReport cashReport(final LocalDate day, final String currency, final BigDecimal threshold) {
        this.context.authenticatedUser().validateHasReadPermission("AMLREPORT");
        final List<ApiParameterError> errors = new ArrayList<>();
        if (day == null) {
            errors.add(error("date", "required", "date: yyyy-MM-dd.", null));
        }
        if (currency == null || !CURRENCY.matcher(currency).matches()) {
            errors.add(error("currency", "invalid", "currency: an ISO code, e.g. USD.", currency));
        }
        if (!errors.isEmpty()) {
            throw new PlatformApiDataValidationException(errors);
        }
        BigDecimal limit = threshold;
        if (limit == null) {
            limit = this.store.rules().stream().filter(r -> AmlRules.STRUCTURING.equals(r.code()) && currency.equals(r.currency()))
                    .map(r -> (BigDecimal) AmlRules.parse(r.code(), r.settings()).get("threshold")).filter(java.util.Objects::nonNull)
                    .findFirst().orElse(null);
        }
        if (limit == null || limit.signum() <= 0) {
            throw new PlatformApiDataValidationException(List.of(error("threshold", "required",
                    "threshold: give one, or set the STRUCTURING rule's threshold for " + currency + ".", threshold)));
        }
        final Map<Long, List<Object[]>> byClient = new LinkedHashMap<>();
        for (final Object[] row : this.store.cashOn(day, currency)) {
            byClient.computeIfAbsent((Long) row[1], k -> new ArrayList<>()).add(row);
        }
        final List<CashClient> out = new ArrayList<>();
        for (final Map.Entry<Long, List<Object[]>> e : byClient.entrySet()) {
            BigDecimal total = BigDecimal.ZERO;
            boolean single = false;
            final List<CashEntry> entries = new ArrayList<>();
            for (final Object[] row : e.getValue()) {
                final BigDecimal amount = (BigDecimal) row[7];
                total = total.add(amount);
                single |= amount.compareTo(limit) >= 0;
                entries.add(new CashEntry((Long) row[0], ((Integer) row[6]) == AmlStore.DEPOSIT ? "DEPOSIT" : "WITHDRAWAL", amount,
                        row[8] == null ? null : row[8].toString(), (Long) row[4], (String) row[5], (String) row[9]));
            }
            if (total.compareTo(limit) >= 0) {
                final Object[] first = e.getValue().get(0);
                out.add(new CashClient(e.getKey(), (String) first[2], (String) first[3], total, single, entries));
            }
        }
        return new CashReport(day, currency, limit, out);
    }

    public static String cashCsv(final CashReport r) {
        final StringBuilder b = new StringBuilder(
                "date,currency,threshold,clientId,name,externalId,clientTotal,transactionId,type,amount,at,account,office\n");
        for (final CashClient c : r.clients()) {
            for (final CashEntry t : c.transactions()) {
                b.append(String.join(",",
                        List.of(r.date().toString(), r.currency(), r.threshold().toPlainString(), String.valueOf(c.clientId()),
                                csv(c.name()), csv(c.externalId()), c.total().toPlainString(), String.valueOf(t.transactionId()), t.type(),
                                t.amount().toPlainString(), csv(t.at()), csv(t.accountNo()), csv(t.office()))))
                        .append('\n');
            }
        }
        return b.toString();
    }

    static String csv(final String s) {
        if (s == null) {
            return "";
        }
        String v = s;
        // a cell starting with = + - @ would run as a formula in a spreadsheet
        if (!v.isEmpty() && "=+-@\t\r".indexOf(v.charAt(0)) >= 0) {
            v = "'" + v;
        }
        return v.contains(",") || v.contains("\"") || v.contains("\n") ? "\"" + v.replace("\"", "\"\"") + "\"" : v;
    }

    // ----- declared income

    public DeclaredIncome declaredIncome(final Long clientId) {
        this.context.authenticatedUser().validateHasReadPermission("CLIENT");
        visibleClient(clientId);
        return this.store.declaredIncome(clientId).orElseThrow(() -> notFound("declared income for client", clientId));
    }

    /** A client in the user's office or below; any other reads like one that does not exist. */
    private void visibleClient(final Long clientId) {
        final String mine = this.context.officeHierarchy();
        final String theirs = this.store.clientOfficeHierarchy(clientId).orElse(null);
        if (theirs == null || mine == null || !theirs.startsWith(mine)) {
            throw notFound("client", clientId);
        }
    }

    /** {monthlyAmount, currency, source?, declaredOn?: yyyy-MM-dd (default today)}. */
    public CommandProcessingResult saveDeclaredIncome(final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), Set.of("monthlyAmount", "currency", "source", "declaredOn"));
        final JsonObject o = object(command);
        final List<ApiParameterError> errors = new ArrayList<>();
        BigDecimal amount = null;
        try {
            amount = o.has("monthlyAmount") && !o.get("monthlyAmount").isJsonNull() ? o.get("monthlyAmount").getAsBigDecimal() : null;
        } catch (RuntimeException e) {
            amount = null;
        }
        if (amount == null || amount.signum() <= 0) {
            errors.add(error("monthlyAmount", "invalid", "monthlyAmount: the client's declared monthly income, more than 0.", null));
        }
        final String currency = currency(o, errors);
        if (currency == null && errors.stream().noneMatch(e -> "currency".equals(e.getParameterName()))) {
            errors.add(error("currency", "required", "currency: an ISO code, e.g. USD.", null));
        }
        if (!errors.isEmpty()) {
            throw new PlatformApiDataValidationException(errors);
        }
        final String source = limited(command, "source", 100, false);
        LocalDate declaredOn = date(o, "declaredOn");
        if (declaredOn == null) {
            declaredOn = LocalDate.now(java.time.ZoneOffset.UTC);
        }
        final Long clientId = command.getClientId() != null ? command.getClientId() : command.entityId();
        visibleClient(clientId);
        this.store.saveDeclaredIncome(new DeclaredIncome(clientId, amount, currency, source, declaredOn, AmlMonitoringService.now(),
                this.context.authenticatedUser().getUsername()));
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(clientId).withClientId(clientId)
                .with(Map.of("monthlyAmount", amount, "currency", currency)).build();
    }

    // ----- helpers

    private static JsonObject object(final JsonCommand command) {
        return command.parsedJson() == null || !command.parsedJson().isJsonObject() ? new JsonObject()
                : command.parsedJson().getAsJsonObject();
    }

    private static String text(final JsonObject o, final String name) {
        final JsonElement e = o.get(name);
        if (e == null || e.isJsonNull() || !e.isJsonPrimitive()) {
            return null;
        }
        final String v = e.getAsString().trim();
        return v.isEmpty() ? null : v;
    }

    private static boolean bool(final JsonObject o, final String name, final boolean dflt) {
        final JsonElement e = o.get(name);
        if (e == null || e.isJsonNull()) {
            return dflt;
        }
        if (!e.isJsonPrimitive() || !e.getAsJsonPrimitive().isBoolean()) {
            throw new PlatformApiDataValidationException(List.of(error(name, "invalid", name + " must be true or false.", null)));
        }
        return e.getAsBoolean();
    }

    private static String currency(final JsonObject o, final List<ApiParameterError> errors) {
        final String c = text(o, "currency");
        if (c == null) {
            return null;
        }
        final String up = c.toUpperCase(Locale.ROOT);
        if (!CURRENCY.matcher(up).matches()) {
            errors.add(error("currency", "invalid", "currency: an ISO code, e.g. USD.", c));
            return null;
        }
        return up;
    }

    private static LocalDate date(final JsonObject o, final String name) {
        final String v = text(o, name);
        if (v == null) {
            return null;
        }
        try {
            return LocalDate.parse(v);
        } catch (DateTimeParseException e) {
            throw new PlatformApiDataValidationException(List.of(error(name, "invalid", name + ": yyyy-MM-dd.", v)));
        }
    }

    private static String limited(final JsonCommand command, final String name, final int max, final boolean required) {
        final String v = text(object(command), name);
        if (required && v == null) {
            throw new PlatformApiDataValidationException(
                    List.of(error(name, "required", name + " is required (at most " + max + ").", null)));
        }
        if (v != null && v.length() > max) {
            throw new PlatformApiDataValidationException(
                    List.of(error(name, "too.long", name + ": at most " + max + " characters.", null)));
        }
        return v;
    }

    private static AmlNotFoundException notFound(final String what, final Long id) {
        return new AmlNotFoundException(what, id);
    }

    private static ApiParameterError error(final String parameter, final String reason, final String message, final Object value) {
        return ApiParameterError.parameterError("validation.msg.aml." + parameter + "." + reason, message, parameter, value);
    }
}
