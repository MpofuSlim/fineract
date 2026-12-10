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
package org.apache.fineract.accounting.reconciliation.service;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.reflect.TypeToken;
import java.lang.reflect.Type;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.accounting.closure.domain.GLClosure;
import org.apache.fineract.accounting.closure.domain.GLClosureRepository;
import org.apache.fineract.accounting.glaccount.domain.GLAccount;
import org.apache.fineract.accounting.glaccount.domain.GLAccountRepositoryWrapper;
import org.apache.fineract.accounting.journalentry.domain.JournalEntry;
import org.apache.fineract.accounting.journalentry.domain.JournalEntryRepository;
import org.apache.fineract.accounting.journalentry.domain.JournalEntryType;
import org.apache.fineract.accounting.reconciliation.exception.ReconNotFoundException;
import org.apache.fineract.accounting.reconciliation.service.ReconRules.Csv;
import org.apache.fineract.accounting.reconciliation.service.ReconRules.Entry;
import org.apache.fineract.accounting.reconciliation.service.ReconRules.Line;
import org.apache.fineract.accounting.reconciliation.service.ReconRules.Pair;
import org.apache.fineract.accounting.reconciliation.service.ReconRules.RawLine;
import org.apache.fineract.accounting.reconciliation.service.ReconStore.AccountData;
import org.apache.fineract.accounting.reconciliation.service.ReconStore.EntryData;
import org.apache.fineract.accounting.reconciliation.service.ReconStore.GlFacts;
import org.apache.fineract.accounting.reconciliation.service.ReconStore.LineData;
import org.apache.fineract.accounting.reconciliation.service.ReconStore.MatchData;
import org.apache.fineract.accounting.reconciliation.service.ReconStore.StatementData;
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
import org.apache.fineract.organisation.office.domain.Office;
import org.apache.fineract.organisation.office.domain.OfficeRepositoryWrapper;
import org.apache.fineract.useradministration.domain.AppUser;
import org.springframework.stereotype.Service;

/**
 * Bank reconciliation (row 8): reconciliation accounts, statement import, automatic and manual matching, posting a
 * bank-only line, and the reconciliation as at a date.
 */
@Service
@RequiredArgsConstructor
public class ReconService {

    private static final Type MAP = new TypeToken<Map<String, Object>>() {}.getType();
    private static final Set<String> ACCOUNT_PARAMS = Set.of("name", "glAccountId", "officeId", "currencyCode", "bankName",
            "bankAccountNumber", "startDate", "dateToleranceDays");
    private static final Set<String> STATEMENT_PARAMS = Set.of("statementDate", "reference", "openingBalance", "closingBalance", "lines",
            "csv", "autoMatch");
    private static final Set<String> LINE_FIELDS = Set.of("valueDate", "amount", "reference", "description");
    private static final Set<String> MATCH_PARAMS = Set.of("statementLineIds", "journalEntryIds", "note");
    private static final Set<String> POST_PARAMS = Set.of("glAccountId", "officeId", "comments");
    private static final int ASSET = 1;
    private static final int MAX_TOLERANCE = 31;
    private static final int MAX_MATCH_ITEMS = 500;
    public static final String AUTO = "AUTO";
    public static final String MANUAL = "MANUAL";
    public static final String POSTED = "POSTED";

    public record AccountView(Long id, String name, Long glAccountId, String glCode, String glName, Long officeId, String officeName,
            String currencyCode, String bankName, String bankAccountNumber, LocalDate startDate, int dateToleranceDays, int statementCount,
            LocalDate lastStatementDate, BigDecimal lastClosingBalance, int unmatchedLines) {
    }

    public record StatementView(StatementData statement, List<LineData> lines) {
    }

    public record MatchView(Long id, String kind, String note, String matchedBy, LocalDateTime matchedAt, List<LineData> lines,
            List<EntryData> journalEntries) {
    }

    public record Reconciliation(Long accountId, String name, String currencyCode, LocalDate asOf, BigDecimal ledgerBalance,
            BigDecimal bankBalance, LocalDate bankStatementDate, BigDecimal unmatchedLedgerTotal, BigDecimal unmatchedBankTotal,
            BigDecimal adjustedBankBalance, BigDecimal adjustedLedgerBalance, BigDecimal difference, boolean reconciled,
            List<EntryData> unmatchedLedger, List<LineData> unmatchedBank) {
    }

    private final ReconStore store;
    private final OfficeScope officeScope;
    private final PlatformSecurityContext context;
    private final FromJsonHelper fromJsonHelper;
    private final GLClosureRepository glClosureRepository;
    private final GLAccountRepositoryWrapper glAccountRepositoryWrapper;
    private final OfficeRepositoryWrapper officeRepositoryWrapper;
    private final JournalEntryRepository journalEntryRepository;

    // ---- reads

    public List<AccountView> accounts() {
        read();
        return this.store.accounts().stream().filter(this::sees).map(ReconService::view).toList();
    }

    public AccountView account(final Long id) {
        read();
        return view(visible(id));
    }

    public List<StatementData> statements(final Long accountId) {
        read();
        return this.store.statements(visible(accountId).id());
    }

    public StatementView statement(final Long accountId, final Long statementId) {
        read();
        final AccountData a = visible(accountId);
        final StatementData s = this.store.statement(a.id(), statementId).orElseThrow(() -> ReconNotFoundException.statement(statementId));
        return new StatementView(s, this.store.statementLines(s.id()));
    }

    public List<MatchView> matches(final Long accountId, final LocalDate from, final LocalDate to) {
        read();
        final AccountData a = visible(accountId);
        return this.store.matches(a.id(), from, to).stream().map(this::matchView).toList();
    }

    public MatchView match(final Long accountId, final Long matchId) {
        read();
        final AccountData a = visible(accountId);
        return matchView(this.store.match(a.id(), matchId).orElseThrow(() -> ReconNotFoundException.match(matchId)));
    }

    private MatchView matchView(final MatchData m) {
        return new MatchView(m.id(), m.kind(), m.note(), m.matchedBy(), m.matchedAt(), this.store.matchLines(m.id()),
                this.store.matchEntries(m.id()));
    }

    /**
     * The reconciliation as at a date: the ledger's balance and the bank's (the last statement on or before it), what
     * is on one side and not yet matched on the other, and the difference left unexplained, which is nothing when the
     * account reconciles.
     */
    public Reconciliation reconciliation(final Long accountId, final LocalDate asOfDate) {
        read();
        final AccountData a = visible(accountId);
        final LocalDate asOf = asOfDate == null ? DateUtils.getBusinessLocalDate() : asOfDate;
        final int decimals = this.store.decimalPlaces(a.currencyCode());
        final BigDecimal ledger = money(this.store.ledgerBalance(a, asOf), decimals);
        final StatementData statement = this.store.statementAsOf(a.id(), asOf).orElse(null);
        final List<EntryData> entries = this.store.unmatchedEntries(a, asOf);
        final List<LineData> lines = this.store.unmatchedLines(a.id(), asOf);
        final BigDecimal ledgerOnly = money(entries.stream().map(EntryData::amount).reduce(BigDecimal.ZERO, BigDecimal::add), decimals);
        final BigDecimal bankOnly = money(lines.stream().map(LineData::amount).reduce(BigDecimal.ZERO, BigDecimal::add), decimals);
        final BigDecimal bank = statement == null ? null : money(statement.closingBalance(), decimals);
        final BigDecimal adjustedBank = bank == null ? null : bank.add(ledgerOnly);
        final BigDecimal adjustedLedger = ledger.add(bankOnly);
        final BigDecimal difference = adjustedBank == null ? null : adjustedBank.subtract(adjustedLedger);
        return new Reconciliation(a.id(), a.name(), a.currencyCode(), asOf, ledger, bank,
                statement == null ? null : statement.statementDate(), ledgerOnly, bankOnly, adjustedBank, adjustedLedger, difference,
                difference != null && difference.signum() == 0, entries, lines);
    }

    // ---- accounts

    public CommandProcessingResult createAccount(final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), ACCOUNT_PARAMS);
        final AppUser user = this.context.authenticatedUser();
        final JsonObject o = command.parsedJson().getAsJsonObject();
        final List<ApiParameterError> errors = new ArrayList<>();
        final AccountData a = accountFrom(o, null, errors);
        throwIf(errors);
        checkAccount(a);
        final Long id = this.store.insertAccount(a.name(), a.glAccountId(), a.officeId(), a.currencyCode(), a.bankName(),
                a.bankAccountNumber(), a.startDate(), a.dateToleranceDays(), user.getId(), DateUtils.getLocalDateTimeOfTenant());
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(id).withOfficeId(a.officeId()).build();
    }

    public CommandProcessingResult updateAccount(final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), ACCOUNT_PARAMS);
        final AccountData current = locked(command.entityId());
        final JsonObject o = command.parsedJson().getAsJsonObject();
        final List<ApiParameterError> errors = new ArrayList<>();
        final AccountData a = accountFrom(o, current, errors);
        throwIf(errors);
        final boolean reshaped = !Objects.equals(a.glAccountId(), current.glAccountId())
                || !Objects.equals(a.officeId(), current.officeId()) || !Objects.equals(a.currencyCode(), current.currencyCode())
                || !Objects.equals(a.startDate(), current.startDate());
        if (reshaped && current.statementCount() > 0) {
            throw new GeneralPlatformDomainRuleException("error.msg.recon.account.in.use",
                    "Account " + current.name() + " has statements: its GL account, office, currency and start date no longer change.",
                    current.id());
        }
        checkAccount(a);
        this.store.updateAccount(a, DateUtils.getLocalDateTimeOfTenant());
        final Map<String, Object> changes = new LinkedHashMap<>();
        for (final String key : o.keySet()) {
            changes.put(key, o.get(key).isJsonNull() ? null : o.get(key).getAsString());
        }
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(a.id()).withOfficeId(a.officeId())
                .with(changes).build();
    }

    public CommandProcessingResult deleteAccount(final JsonCommand command) {
        final AccountData a = locked(command.entityId());
        if (a.statementCount() > 0) {
            throw new GeneralPlatformDomainRuleException("error.msg.recon.account.in.use",
                    "Account " + a.name() + " has statements: it cannot be deleted.", a.id());
        }
        this.store.deleteAccount(a.id());
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(a.id()).build();
    }

    private AccountData accountFrom(final JsonObject o, final AccountData current, final List<ApiParameterError> errors) {
        final String name = o.has("name") || current == null ? trimmed(string(o, "name")) : current.name();
        final Long glAccountId = o.has("glAccountId") || current == null ? longValue(o, "glAccountId") : current.glAccountId();
        final Long officeId = o.has("officeId") || current == null ? longValue(o, "officeId") : current.officeId();
        final String currency = o.has("currencyCode") || current == null ? upper(string(o, "currencyCode")) : current.currencyCode();
        final String bankName = o.has("bankName") || current == null ? trimmed(string(o, "bankName")) : current.bankName();
        final String number = o.has("bankAccountNumber") || current == null ? trimmed(string(o, "bankAccountNumber"))
                : current.bankAccountNumber();
        final LocalDate startDate = o.has("startDate") || current == null ? date(string(o, "startDate"), "startDate", errors)
                : current.startDate();
        final Long tolerance = o.has("dateToleranceDays") ? longValue(o, "dateToleranceDays")
                : current == null ? Long.valueOf(3) : Long.valueOf(current.dateToleranceDays());
        if (name == null || name.length() > 100) {
            errors.add(error("name", "invalid", "name: required, at most 100 characters.", name));
        }
        if (glAccountId == null) {
            errors.add(error("glAccountId", "required", "glAccountId: the GL account the bank account is kept in.", null));
        }
        if (currency == null) {
            errors.add(error("currencyCode", "required", "currencyCode: the account's currency.", null));
        }
        if (startDate == null && errors.stream().noneMatch(e -> "startDate".equals(e.getParameterName()))) {
            errors.add(error("startDate", "required", "startDate: yyyy-MM-dd, the first day reconciled.", null));
        }
        if (bankName != null && bankName.length() > 100) {
            errors.add(error("bankName", "too.long", "bankName: at most 100 characters.", null));
        }
        if (number != null && number.length() > 50) {
            errors.add(error("bankAccountNumber", "too.long", "bankAccountNumber: at most 50 characters.", null));
        }
        if (tolerance == null || tolerance < 0 || tolerance > MAX_TOLERANCE) {
            errors.add(error("dateToleranceDays", "invalid", "dateToleranceDays: 0 to " + MAX_TOLERANCE + ".", tolerance));
        }
        return new AccountData(current == null ? null : current.id(), name, glAccountId, null, null, officeId, null, null, currency,
                bankName, number, startDate, tolerance == null ? 0 : tolerance.intValue(), current == null ? 0 : current.statementCount(),
                null, null, 0);
    }

    private void checkAccount(final AccountData a) {
        final GlFacts gl = this.store.glAccount(a.glAccountId()).orElse(null);
        if (gl == null || gl.type() != ASSET || !gl.detail() || gl.disabled()) {
            throw new PlatformApiDataValidationException(List.of(error("glAccountId", "invalid",
                    "glAccountId: an enabled asset detail account (the bank account the bank keeps for us).", a.glAccountId())));
        }
        if (!this.store.currencyExists(a.currencyCode())) {
            throw new GeneralPlatformDomainRuleException("error.msg.recon.currency.unknown",
                    "The bank does not use " + a.currencyCode() + ".", a.currencyCode());
        }
        if (gl.currencyCode() != null && !gl.currencyCode().equals(a.currencyCode())) {
            throw new GeneralPlatformDomainRuleException("error.msg.recon.currency.mismatch",
                    "Account " + gl.glCode() + " is kept in " + gl.currencyCode() + ", not " + a.currencyCode() + ".", a.currencyCode());
        }
        if (a.officeId() == null ? !headOffice() : !this.officeScope.sees(a.officeId())) {
            throw new PlatformApiDataValidationException(List.of(error("officeId", "invalid",
                    "officeId: an office that is yours or under yours; none (every office) is a head office user's.", a.officeId())));
        }
        if (this.store.nameTaken(a.name(), a.id())) {
            throw new GeneralPlatformDomainRuleException("error.msg.recon.account.name.taken",
                    "A reconciliation account is named " + a.name() + ".", a.name());
        }
        if (this.store.duplicate(a.glAccountId(), a.officeId(), a.currencyCode(), a.id())) {
            throw new GeneralPlatformDomainRuleException("error.msg.recon.account.duplicate",
                    "Another reconciliation account already reconciles this GL account, office and currency.", a.glAccountId());
        }
    }

    // ---- statements

    public CommandProcessingResult importStatement(final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), STATEMENT_PARAMS);
        final AppUser user = this.context.authenticatedUser();
        final AccountData a = locked(command.entityId());
        final JsonObject o = command.parsedJson().getAsJsonObject();
        final int decimals = this.store.decimalPlaces(a.currencyCode());
        final List<ApiParameterError> errors = new ArrayList<>();
        final LocalDate date = date(string(o, "statementDate"), "statementDate", errors);
        final String reference = trimmed(string(o, "reference"));
        final BigDecimal opening = decimal(o.get("openingBalance"), "openingBalance", errors);
        final BigDecimal closing = decimal(o.get("closingBalance"), "closingBalance", errors);
        if (date == null && errors.isEmpty()) {
            errors.add(error("statementDate", "required", "statementDate: yyyy-MM-dd.", null));
        }
        if (opening == null && errors.stream().noneMatch(e -> "openingBalance".equals(e.getParameterName()))) {
            errors.add(error("openingBalance", "required", "openingBalance: the statement's opening balance.", null));
        }
        if (closing == null && errors.stream().noneMatch(e -> "closingBalance".equals(e.getParameterName()))) {
            errors.add(error("closingBalance", "required", "closingBalance: the statement's closing balance.", null));
        }
        if (reference != null && reference.length() > 100) {
            errors.add(error("reference", "too.long", "reference: at most 100 characters.", null));
        }
        final List<RawLine> lines = lines(o, errors);
        throwIf(errors);
        for (int i = 0; i < lines.size(); i++) {
            final RawLine l = lines.get(i);
            final String at = "lines[" + i + "]";
            if (l.amount().signum() == 0 || l.amount().stripTrailingZeros().scale() > decimals) {
                errors.add(error(at + ".amount", "invalid", "amount: not nothing, at most " + decimals + " decimals.", l.amount()));
            }
            if (l.valueDate().isBefore(a.startDate()) || l.valueDate().isAfter(date)) {
                errors.add(error(at + ".valueDate", "invalid",
                        "valueDate: from the account's start date (" + a.startDate() + ") to the statement date.", l.valueDate()));
            }
            if (l.reference() != null && l.reference().length() > 100 || l.description() != null && l.description().length() > 500) {
                errors.add(error(at, "too.long", "reference: at most 100 characters; description: at most 500.", null));
            }
        }
        throwIf(errors);
        if (date.isBefore(a.startDate())) {
            throw new GeneralPlatformDomainRuleException("error.msg.recon.statement.before.start",
                    "The statement is dated before the account's start date, " + a.startDate() + ".", date);
        }
        final StatementData last = this.store.lastStatement(a.id()).orElse(null);
        if (last != null && date.isBefore(last.statementDate())) {
            throw new GeneralPlatformDomainRuleException("error.msg.recon.statement.out.of.order",
                    "The last statement is dated " + last.statementDate() + ": statements are imported in order.", date);
        }
        if (last != null && opening.compareTo(last.closingBalance()) != 0) {
            throw new GeneralPlatformDomainRuleException("error.msg.recon.statement.opening.mismatch",
                    "The opening balance is " + opening.toPlainString() + " but the last statement closed at "
                            + money(last.closingBalance(), decimals).toPlainString() + ": a statement is missing, or one is wrong.",
                    opening);
        }
        final BigDecimal sum = lines.stream().map(RawLine::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
        if (opening.add(sum).compareTo(closing) != 0) {
            throw new GeneralPlatformDomainRuleException("error.msg.recon.statement.unbalanced", "The opening balance plus the lines is "
                    + opening.add(sum).toPlainString() + ", not the closing balance " + closing.toPlainString() + ".", closing);
        }
        if (reference != null && this.store.statementReferenceTaken(a.id(), reference)) {
            throw new GeneralPlatformDomainRuleException("error.msg.recon.statement.duplicate",
                    "Statement " + reference + " has been imported already.", reference);
        }
        final LocalDateTime now = DateUtils.getLocalDateTimeOfTenant();
        final Long id = this.store.insertStatement(a.id(), date, reference, opening, closing, lines, user.getId(), now);
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("lines", lines.size());
        final boolean auto = !o.has("autoMatch") || o.get("autoMatch").isJsonNull() || o.get("autoMatch").getAsBoolean();
        if (auto) {
            changes.putAll(autoMatch(a, user, now));
        }
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(a.id()).withSubEntityId(id)
                .withOfficeId(a.officeId()).with(changes).build();
    }

    private List<RawLine> lines(final JsonObject o, final List<ApiParameterError> errors) {
        final boolean hasLines = o.has("lines") && !o.get("lines").isJsonNull();
        final boolean hasCsv = o.has("csv") && !o.get("csv").isJsonNull();
        if (hasLines == hasCsv) {
            errors.add(error("lines", "required", "Give the statement's lines as lines (a list) or csv (text), one of them.", null));
            return List.of();
        }
        if (hasCsv) {
            final Csv csv = ReconRules.parseCsv(string(o, "csv"));
            csv.problems().forEach(p -> errors
                    .add(error("csv", "line." + p.lineNumber(), "csv line " + p.lineNumber() + ": " + p.message(), p.lineNumber())));
            return csv.lines();
        }
        if (!o.get("lines").isJsonArray() || o.getAsJsonArray("lines").size() > ReconRules.MAX_LINES) {
            errors.add(error("lines", "invalid",
                    "lines: a list of at most " + ReconRules.MAX_LINES + " {valueDate, amount, reference, " + "description}.", null));
            return List.of();
        }
        final JsonArray array = o.getAsJsonArray("lines");
        final List<RawLine> lines = new ArrayList<>();
        for (int i = 0; i < array.size(); i++) {
            final String at = "lines[" + i + "]";
            final JsonElement e = array.get(i);
            if (!e.isJsonObject() || !LINE_FIELDS.containsAll(e.getAsJsonObject().keySet())) {
                errors.add(error(at, "invalid", "Each line is {valueDate, amount, reference, description}.", null));
                continue;
            }
            final JsonObject line = e.getAsJsonObject();
            final int before = errors.size();
            final LocalDate valueDate = date(string(line, "valueDate"), at + ".valueDate", errors);
            final BigDecimal amount = decimal(line.get("amount"), at + ".amount", errors);
            if (errors.size() > before) {
                continue;
            }
            if (valueDate == null || amount == null) {
                errors.add(error(at, "required", "valueDate and amount are required.", null));
                continue;
            }
            lines.add(new RawLine(valueDate, amount, trimmed(string(line, "reference")), trimmed(string(line, "description"))));
        }
        return lines;
    }

    public CommandProcessingResult deleteStatement(final JsonCommand command) {
        final AccountData a = locked(command.entityId());
        final StatementData s = this.store.statement(a.id(), command.subentityId())
                .orElseThrow(() -> ReconNotFoundException.statement(command.subentityId()));
        final StatementData last = this.store.lastStatement(a.id()).orElseThrow();
        if (!last.id().equals(s.id())) {
            throw new GeneralPlatformDomainRuleException("error.msg.recon.statement.not.last",
                    "Only the last statement can be deleted; later ones chain from this one.", s.id());
        }
        if (s.matchedLines() > 0) {
            throw new GeneralPlatformDomainRuleException("error.msg.recon.statement.matched",
                    s.matchedLines() + " of its lines are matched: unmatch them first.", s.id());
        }
        this.store.deleteStatement(s.id());
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(a.id()).withSubEntityId(s.id()).build();
    }

    // ---- matching

    public CommandProcessingResult autoMatch(final JsonCommand command) {
        final AccountData a = locked(command.entityId());
        final Map<String, Object> changes = autoMatch(a, this.context.authenticatedUser(), DateUtils.getLocalDateTimeOfTenant());
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(a.id()).with(changes).build();
    }

    private Map<String, Object> autoMatch(final AccountData a, final AppUser user, final LocalDateTime now) {
        final List<Line> lines = this.store.unmatchedLines(a.id(), null).stream()
                .map(l -> new Line(l.id(), l.valueDate(), l.amount(), l.reference())).toList();
        final List<Entry> entries = this.store.unmatchedEntries(a, (LocalDate) null).stream()
                .map(e -> new Entry(e.id(), e.date(), e.amount(), e.reference(), e.transactionId())).toList();
        final List<Pair> pairs = ReconRules.autoMatch(lines, entries, a.dateToleranceDays());
        int byReference = 0;
        for (final Pair pair : pairs) {
            final Long matchId = this.store.insertMatch(a.id(), AUTO, "Matched by " + pair.by().toLowerCase(Locale.ROOT).replace('_', ' '),
                    user.getId(), now);
            this.store.link(matchId, List.of(pair.lineId()), List.of(pair.entryId()));
            if (ReconRules.BY_REFERENCE.equals(pair.by())) {
                byReference++;
            }
        }
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("matched", pairs.size());
        changes.put("matchedByReference", byReference);
        changes.put("matchedByAmountAndDate", pairs.size() - byReference);
        changes.put("unmatchedLines", lines.size() - pairs.size());
        return changes;
    }

    /** Matches statement lines and journal entries by hand: any number of each, whose amounts add up to the same. */
    public CommandProcessingResult createMatch(final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), MATCH_PARAMS);
        final AccountData a = locked(command.entityId());
        final JsonObject o = command.parsedJson().getAsJsonObject();
        final List<ApiParameterError> errors = new ArrayList<>();
        final Set<Long> lineIds = ids(o, "statementLineIds", errors);
        final Set<Long> entryIds = ids(o, "journalEntryIds", errors);
        final String note = trimmed(string(o, "note"));
        if (note != null && note.length() > 500) {
            errors.add(error("note", "too.long", "note: at most 500 characters.", null));
        }
        throwIf(errors);
        if (lineIds.size() + entryIds.size() < 2 || lineIds.size() + entryIds.size() > MAX_MATCH_ITEMS) {
            throw new PlatformApiDataValidationException(List.of(error("statementLineIds", "count",
                    "A match has at least two items (lines, entries or both) and at most " + MAX_MATCH_ITEMS + ".", null)));
        }
        final List<LineData> lines = this.store.lines(a.id(), lineIds);
        if (lines.size() != lineIds.size() || lines.stream().anyMatch(l -> l.matchId() != null)) {
            throw new GeneralPlatformDomainRuleException("error.msg.recon.match.line.unavailable",
                    "Every line must be an unmatched line of this account's statements.", a.id());
        }
        final List<EntryData> entries = this.store.unmatchedEntries(a, entryIds);
        if (entries.size() != entryIds.size()) {
            throw new GeneralPlatformDomainRuleException("error.msg.recon.match.entry.unavailable",
                    "Every journal entry must be an unmatched "
                            + "entry on this account's GL account, in its currency and office, from its start date, neither reversed nor a reversal.",
                    a.id());
        }
        final BigDecimal bank = lines.stream().map(LineData::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
        final BigDecimal ledger = entries.stream().map(EntryData::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
        if (bank.compareTo(ledger) != 0) {
            throw new GeneralPlatformDomainRuleException("error.msg.recon.match.unbalanced", "The lines add up to " + bank.toPlainString()
                    + " and the journal entries to " + ledger.toPlainString() + ": a match must balance.", bank);
        }
        final Long matchId = this.store.insertMatch(a.id(), MANUAL, note, this.context.authenticatedUser().getId(),
                DateUtils.getLocalDateTimeOfTenant());
        this.store.link(matchId, lineIds, entryIds);
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(a.id()).withSubEntityId(matchId)
                .build();
    }

    /** Undoes a match. A journal entry posted from a line stays in the ledger: only the match goes. */
    public CommandProcessingResult deleteMatch(final JsonCommand command) {
        final AccountData a = locked(command.entityId());
        final MatchData m = this.store.match(a.id(), command.subentityId())
                .orElseThrow(() -> ReconNotFoundException.match(command.subentityId()));
        this.store.deleteMatch(m.id());
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(a.id()).withSubEntityId(m.id()).build();
    }

    /**
     * Posts a journal entry for a line the ledger does not have (a bank charge, interest, a fee), against a contra
     * account, dated the line's value date, and matches the two.
     */
    public CommandProcessingResult postLine(final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), POST_PARAMS);
        final AccountData a = locked(command.entityId());
        final JsonObject o = command.parsedJson().getAsJsonObject();
        final LineData line = this.store.lines(a.id(), List.of(command.subentityId())).stream().findFirst()
                .orElseThrow(() -> ReconNotFoundException.line(command.subentityId()));
        if (line.matchId() != null) {
            throw new GeneralPlatformDomainRuleException("error.msg.recon.line.matched", "Line " + line.id() + " is matched already.",
                    line.id());
        }
        final Long contraId = longValue(o, "glAccountId");
        final Long officeId = a.officeId() != null ? a.officeId() : longValue(o, "officeId");
        final String comments = trimmed(string(o, "comments"));
        final GlFacts contra = contraId == null ? null : this.store.glAccount(contraId).orElse(null);
        final List<ApiParameterError> errors = new ArrayList<>();
        if (contra == null || !contra.detail() || contra.disabled() || !contra.manualEntriesAllowed() || contra.id().equals(a.glAccountId())
                || contra.currencyCode() != null && !contra.currencyCode().equals(a.currencyCode())) {
            errors.add(error("glAccountId", "invalid", "glAccountId: an enabled detail account taking manual entries, in the account's "
                    + "currency, other than the reconciled account.", contraId));
        }
        if (officeId == null || !this.officeScope.sees(officeId)) {
            errors.add(error("officeId", "invalid",
                    "officeId: the office to post in (required when the account is for every office), yours " + "or under yours.",
                    officeId));
        }
        if (comments != null && comments.length() > 500) {
            errors.add(error("comments", "too.long", "comments: at most 500 characters.", null));
        }
        throwIf(errors);
        final GLClosure closure = this.glClosureRepository.getClosureCovering(officeId, line.valueDate());
        if (closure != null) {
            throw new GeneralPlatformDomainRuleException("error.msg.recon.post.closed", "The books of the office are closed up to "
                    + closure.getClosingDate() + ": the line's value date " + line.valueDate() + " cannot be posted.", line.valueDate());
        }
        final Office office = this.officeRepositoryWrapper.findOneWithNotFoundDetection(officeId);
        final GLAccount bankAccount = this.glAccountRepositoryWrapper.findOneWithNotFoundDetection(a.glAccountId());
        final GLAccount contraAccount = this.glAccountRepositoryWrapper.findOneWithNotFoundDetection(contraId);
        final BigDecimal amount = line.amount().abs();
        final boolean moneyIn = line.amount().signum() > 0;
        final String transactionId = "RC" + a.id() + "-" + line.id();
        final String description = comments != null ? comments
                : line.description() != null ? line.description() : "Bank statement line " + line.lineNumber();
        final JournalEntry bankSide = this.journalEntryRepository.saveAndFlush(JournalEntry.createNew(office, null, bankAccount,
                a.currencyCode(), transactionId, true, line.valueDate(), moneyIn ? JournalEntryType.DEBIT : JournalEntryType.CREDIT, amount,
                description, null, null, line.reference(), null, null, null, null));
        this.journalEntryRepository.saveAndFlush(JournalEntry.createNew(office, null, contraAccount, a.currencyCode(), transactionId, true,
                line.valueDate(), moneyIn ? JournalEntryType.CREDIT : JournalEntryType.DEBIT, amount, description, null, null,
                line.reference(), null, null, null, null));
        final Long matchId = this.store.insertMatch(a.id(), POSTED, description, this.context.authenticatedUser().getId(),
                DateUtils.getLocalDateTimeOfTenant());
        this.store.link(matchId, List.of(line.id()), List.of(bankSide.getId()));
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("transactionId", transactionId);
        changes.put("matchId", matchId);
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(a.id()).withSubEntityId(line.id())
                .withOfficeId(officeId).with(changes).build();
    }

    // ---- helpers

    private void read() {
        this.context.authenticatedUser().validateHasReadPermission("RECONACCOUNT");
    }

    private boolean headOffice() {
        return this.context.authenticatedUser().getOffice().getParent() == null;
    }

    private boolean sees(final AccountData a) {
        return a.officeId() == null ? headOffice() : this.officeScope.sees(a.officeId());
    }

    /** The account, if the user may see it; otherwise not found, so a read never says it exists. */
    private AccountData visible(final Long id) {
        final AccountData a = this.store.account(id).orElse(null);
        if (a == null || !sees(a)) {
            throw ReconNotFoundException.account(id);
        }
        return a;
    }

    private AccountData locked(final Long id) {
        final AccountData a = this.store.lockAccount(id).orElse(null);
        if (a == null || !sees(a)) {
            throw ReconNotFoundException.account(id);
        }
        return a;
    }

    private static AccountView view(final AccountData a) {
        return new AccountView(a.id(), a.name(), a.glAccountId(), a.glCode(), a.glName(), a.officeId(), a.officeName(), a.currencyCode(),
                a.bankName(), a.bankAccountNumber(), a.startDate(), a.dateToleranceDays(), a.statementCount(), a.lastStatementDate(),
                a.lastClosingBalance(), a.unmatchedLines());
    }

    private static Set<Long> ids(final JsonObject o, final String name, final List<ApiParameterError> errors) {
        final Set<Long> ids = new LinkedHashSet<>();
        if (!o.has(name) || o.get(name).isJsonNull()) {
            return ids;
        }
        if (!o.get(name).isJsonArray()) {
            errors.add(error(name, "invalid", name + ": a list of ids.", null));
            return ids;
        }
        final Set<String> seen = new HashSet<>();
        for (final JsonElement e : o.getAsJsonArray(name)) {
            final Long id = e.isJsonPrimitive() && e.getAsJsonPrimitive().isNumber() ? e.getAsLong() : null;
            if (id == null || !seen.add(String.valueOf(id))) {
                errors.add(error(name, "invalid", name + ": ids, each once.", null));
                return ids;
            }
            ids.add(id);
        }
        return ids;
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

    private static LocalDate date(final String value, final String parameter, final List<ApiParameterError> errors) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(value.trim());
        } catch (DateTimeParseException e) {
            errors.add(error(parameter, "invalid", parameter + ": yyyy-MM-dd.", value));
            return null;
        }
    }

    /** A number as plain JSON, 1500 or -12.50; no locale. Absent or null: null. */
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
            errors.add(error(parameter, "not.a.number", parameter + ": a number such as -125.50.", null));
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
        return ApiParameterError.parameterErrorWithValue("validation.msg.recon." + parameter + "." + code, message, parameter,
                value == null ? null : Objects.toString(value));
    }

    private static String trimmed(final String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static String upper(final String s) {
        return s == null || s.isBlank() ? null : s.trim().toUpperCase(Locale.ROOT);
    }
}
