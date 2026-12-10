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
package org.apache.fineract.organisation.teller.denomination.service;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.reflect.TypeToken;
import java.lang.reflect.Type;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.accounting.common.AccountingConstants.FinancialActivity;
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
import org.apache.fineract.organisation.teller.denomination.exception.DenominationNotFoundException;
import org.apache.fineract.organisation.teller.denomination.service.DenominationRules.Qty;
import org.apache.fineract.organisation.teller.denomination.service.DenominationStore.DenominationData;
import org.apache.fineract.organisation.teller.denomination.service.DenominationStore.EventData;
import org.apache.fineract.organisation.teller.denomination.service.DenominationStore.TillFacts;
import org.apache.fineract.organisation.teller.limit.service.TellerCashPositionReader;
import org.apache.fineract.organisation.teller.transfer.service.CashTransferStore;
import org.springframework.stereotype.Service;

/**
 * Cash denominations (rows 122, 133): the notes and coins of each currency, how many of each a till or a vault holds,
 * counts that set them, exchanges that swap one for another, and recorded movements of cash in and out.
 */
@Service
@RequiredArgsConstructor
public class DenominationService {

    private static final Type MAP = new TypeToken<Map<String, Object>>() {}.getType();
    private static final Set<String> CREATE_PARAMS = Set.of("currencyCode", "value", "kind", "name");
    private static final Set<String> UPDATE_PARAMS = Set.of("name", "active");
    private static final Set<String> COUNT_PARAMS = Set.of("currencyCode", "counts", "note");
    private static final Set<String> EXCHANGE_PARAMS = Set.of("currencyCode", "received", "paidOut", "reference", "note");
    private static final Set<String> MOVE_PARAMS = Set.of("currencyCode", "direction", "quantities", "reference", "note");
    private static final Set<String> QTY_FIELDS = Set.of("denominationId", "quantity");
    private static final int EVENT_LIMIT = 200;

    public record DenominationView(Long id, String currencyCode, BigDecimal value, String kind, String name, boolean active) {
    }

    public record Holding(Long denominationId, String kind, BigDecimal value, String name, boolean active, int quantity,
            BigDecimal amount) {
    }

    public record LastCount(LocalDateTime countedAt, String countedBy, BigDecimal total, BigDecimal cash, BigDecimal difference) {
    }

    public record CurrencyPosition(String currencyCode, List<Holding> holdings, BigDecimal total, BigDecimal cash, BigDecimal notBrokenDown,
            LastCount lastCount) {
    }

    public record Position(String holderType, Long holderId, String name, Long officeId, List<CurrencyPosition> currencies) {
    }

    public record EventLine(Long denominationId, String kind, BigDecimal value, int quantity) {
    }

    public record EventView(Long id, String currencyCode, String kind, String reference, String note, BigDecimal total,
            BigDecimal cashBalance, BigDecimal difference, String madeBy, LocalDateTime madeAt, List<EventLine> lines) {
    }

    /** Who holds the cash: a till (a cashier allocation) or an office's vault. */
    private record Holder(String type, Long id, Long officeId, String name) {
    }

    private final DenominationStore store;
    private final OfficeScope officeScope;
    private final PlatformSecurityContext context;
    private final FromJsonHelper fromJsonHelper;
    private final TellerCashPositionReader positionReader;
    private final CashTransferStore cashTransferStore;

    // ---- denominations

    public List<DenominationView> denominations(final String currencyCode) {
        this.context.authenticatedUser().validateHasReadPermission("DENOMINATION");
        return this.store.denominations(upper(currencyCode)).stream().map(DenominationService::view).toList();
    }

    private static DenominationView view(final DenominationData d) {
        return new DenominationView(d.id(), d.currencyCode(), plain(d.value()), d.kind(), d.name(), d.active());
    }

    public CommandProcessingResult createDenomination(final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), CREATE_PARAMS);
        final JsonObject o = command.parsedJson().getAsJsonObject();
        final List<ApiParameterError> errors = new ArrayList<>();
        final String currency = upper(string(o, "currencyCode"));
        final BigDecimal value = decimal(o.get("value"), "value", errors);
        final String kind = upper(string(o, "kind"));
        final String name = trimmed(string(o, "name"));
        if (currency == null) {
            errors.add(error("currencyCode", "required", "currencyCode: the currency the note or coin is in.", null));
        }
        if (value == null && errors.stream().noneMatch(e -> "value".equals(e.getParameterName()))) {
            errors.add(error("value", "required", "value: what one note or coin is worth, such as 20 or 0.50.", null));
        }
        if (!DenominationRules.NOTE.equals(kind) && !DenominationRules.COIN.equals(kind)) {
            errors.add(error("kind", "invalid", "kind: NOTE or COIN.", kind));
        }
        if (name != null && name.length() > 50) {
            errors.add(error("name", "too.long", "name: at most 50 characters.", null));
        }
        throwIf(errors);
        if (!this.store.currencyExists(currency)) {
            throw new GeneralPlatformDomainRuleException("error.msg.denomination.currency.unknown",
                    "The bank does not use " + currency + ".", currency);
        }
        final int decimals = this.store.decimalPlaces(currency);
        if (value.signum() <= 0 || value.stripTrailingZeros().scale() > decimals) {
            throw new PlatformApiDataValidationException(
                    List.of(error("value", "invalid", "value: more than nothing, at most " + decimals + " decimals.", value)));
        }
        if (this.store.taken(currency, value, kind)) {
            throw new GeneralPlatformDomainRuleException("error.msg.denomination.exists", "A " + kind.toLowerCase(Locale.ROOT) + " of "
                    + value.stripTrailingZeros().toPlainString() + " " + currency + " exists already.", value);
        }
        final Long id = this.store.insert(currency, value, kind, name);
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(id).build();
    }

    public CommandProcessingResult updateDenomination(final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), UPDATE_PARAMS);
        final DenominationData d = this.store.denomination(command.entityId())
                .orElseThrow(() -> DenominationNotFoundException.denomination(command.entityId()));
        final JsonObject o = command.parsedJson().getAsJsonObject();
        final String name = o.has("name") ? trimmed(string(o, "name")) : d.name();
        final boolean active = o.has("active") && !o.get("active").isJsonNull() ? o.get("active").getAsBoolean() : d.active();
        if (name != null && name.length() > 50) {
            throw new PlatformApiDataValidationException(List.of(error("name", "too.long", "name: at most 50 characters.", null)));
        }
        this.store.update(d.id(), name, active);
        final Map<String, Object> changes = new LinkedHashMap<>();
        if (!Objects.equals(name, d.name())) {
            changes.put("name", name);
        }
        if (active != d.active()) {
            changes.put("active", active);
        }
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(d.id()).with(changes).build();
    }

    public CommandProcessingResult deleteDenomination(final JsonCommand command) {
        final DenominationData d = this.store.denomination(command.entityId())
                .orElseThrow(() -> DenominationNotFoundException.denomination(command.entityId()));
        if (this.store.used(d.id())) {
            throw new GeneralPlatformDomainRuleException("error.msg.denomination.in.use",
                    "This denomination is held or has been counted: switch it off (active false) instead.", d.id());
        }
        this.store.delete(d.id());
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(d.id()).build();
    }

    // ---- positions

    public Position position(final String holderType, final Long holderId, final String currencyCode) {
        this.context.authenticatedUser().validateHasReadPermission("CASHDENOMINATION");
        final Holder holder = holder(holderType, holderId);
        final Map<Long, Integer> holdings = this.store.holdings(holder.type(), holder.id());
        final List<DenominationData> all = this.store.denominations(null);
        final Set<String> currencies = new LinkedHashSet<>();
        if (currencyCode != null) {
            currencies.add(upper(currencyCode));
        } else {
            all.stream().filter(d -> d.active() || holdings.getOrDefault(d.id(), 0) > 0).forEach(d -> currencies.add(d.currencyCode()));
        }
        final List<CurrencyPosition> positions = new ArrayList<>();
        for (final String currency : currencies) {
            final int decimals = this.store.decimalPlaces(currency);
            final List<Holding> lines = new ArrayList<>();
            BigDecimal total = BigDecimal.ZERO;
            for (final DenominationData d : all) {
                final int quantity = holdings.getOrDefault(d.id(), 0);
                if (!d.currencyCode().equals(currency) || !d.active() && quantity == 0) {
                    continue;
                }
                final BigDecimal amount = d.value().multiply(BigDecimal.valueOf(quantity)).setScale(decimals, RoundingMode.HALF_UP);
                lines.add(new Holding(d.id(), d.kind(), plain(d.value()), d.name(), d.active(), quantity, amount));
                total = total.add(amount);
            }
            final BigDecimal cash = cash(holder, currency, decimals);
            final LastCount last = this.store.events(holder.type(), holder.id(), currency, DenominationRules.COUNT, 1).stream().findFirst()
                    .map(e -> new LastCount(e.madeAt(), e.madeBy(), money(e.total(), decimals), money(e.cashBalance(), decimals),
                            money(e.difference(), decimals)))
                    .orElse(null);
            positions.add(new CurrencyPosition(currency, lines, total, cash, cash == null ? null : cash.subtract(total), last));
        }
        return new Position(holder.type(), holder.id(), holder.name(), holder.officeId(), positions);
    }

    public List<EventView> events(final String holderType, final Long holderId, final String currencyCode) {
        this.context.authenticatedUser().validateHasReadPermission("CASHDENOMINATION");
        final Holder holder = holder(holderType, holderId);
        final Map<Long, DenominationData> byId = new HashMap<>();
        this.store.denominations(null).forEach(d -> byId.put(d.id(), d));
        return this.store.events(holder.type(), holder.id(), upper(currencyCode), null, EVENT_LIMIT).stream().map(e -> eventView(e, byId))
                .toList();
    }

    private EventView eventView(final EventData e, final Map<Long, DenominationData> byId) {
        final int decimals = this.store.decimalPlaces(e.currencyCode());
        return new EventView(e.id(), e.currencyCode(), e.kind(), e.reference(), e.note(), money(e.total(), decimals),
                money(e.cashBalance(), decimals), money(e.difference(), decimals), e.madeBy(), e.madeAt(), e.lines().stream().map(l -> {
                    final DenominationData d = byId.get(l.denominationId());
                    return new EventLine(l.denominationId(), d == null ? null : d.kind(), d == null ? null : plain(d.value()),
                            l.quantity());
                }).toList());
    }

    // ---- counts, exchanges and movements

    /** Sets what the holder holds in one currency, note by note: every denomination not named is set to none. */
    public CommandProcessingResult count(final String holderType, final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), COUNT_PARAMS);
        final Holder holder = lockedHolder(holderType, command.entityId());
        final JsonObject o = command.parsedJson().getAsJsonObject();
        final String currency = currency(o);
        final Map<Long, DenominationData> ofCurrency = ofCurrency(currency);
        final List<ApiParameterError> errors = new ArrayList<>();
        final List<Qty> counts = quantities(o, "counts", ofCurrency, true, false, errors);
        final String note = note(o, errors);
        throwIf(errors);
        final int decimals = this.store.decimalPlaces(currency);
        final Map<Long, Integer> counted = new HashMap<>();
        counts.forEach(q -> counted.put(q.denominationId(), q.quantity()));
        for (final Long id : ofCurrency.keySet()) {
            this.store.setHolding(holder.type(), holder.id(), id, counted.getOrDefault(id, 0));
        }
        final BigDecimal total = money(DenominationRules.total(counts, values(ofCurrency)), decimals);
        final BigDecimal cash = cash(holder, currency, decimals);
        final BigDecimal difference = cash == null ? null : total.subtract(cash);
        this.store.insertEvent(holder.type(), holder.id(), currency, DenominationRules.COUNT, null, note, total, cash, difference, counts,
                this.context.authenticatedUser().getId(), DateUtils.getLocalDateTimeOfTenant());
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("currencyCode", currency);
        changes.put("total", total);
        changes.put("cash", cash);
        changes.put("difference", difference);
        return result(command, holder, changes);
    }

    /** Swaps notes and coins of the same total: what the customer hands in, for what the holder pays out. */
    public CommandProcessingResult exchange(final String holderType, final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), EXCHANGE_PARAMS);
        final Holder holder = lockedHolder(holderType, command.entityId());
        final JsonObject o = command.parsedJson().getAsJsonObject();
        final String currency = currency(o);
        final Map<Long, DenominationData> ofCurrency = ofCurrency(currency);
        final List<ApiParameterError> errors = new ArrayList<>();
        final List<Qty> received = quantities(o, "received", ofCurrency, false, true, errors);
        final List<Qty> paidOut = quantities(o, "paidOut", ofCurrency, false, false, errors);
        final String reference = reference(o, errors);
        final String note = note(o, errors);
        throwIf(errors);
        if (received.isEmpty() || paidOut.isEmpty()) {
            throw new PlatformApiDataValidationException(
                    List.of(error("received", "required", "An exchange receives some notes or coins and pays out others.", null)));
        }
        final Set<Long> both = new HashSet<>();
        received.forEach(q -> both.add(q.denominationId()));
        if (paidOut.stream().anyMatch(q -> both.contains(q.denominationId()))) {
            throw new PlatformApiDataValidationException(
                    List.of(error("paidOut", "same", "A denomination is either received or paid out in one exchange, not both.", null)));
        }
        final Map<Long, BigDecimal> values = values(ofCurrency);
        final BigDecimal in = DenominationRules.total(received, values);
        final BigDecimal out = DenominationRules.total(paidOut, values);
        if (in.compareTo(out) != 0) {
            throw new GeneralPlatformDomainRuleException("error.msg.denomination.exchange.unbalanced", "Received "
                    + in.stripTrailingZeros().toPlainString() + " but paying out " + out.stripTrailingZeros().toPlainString() + ".", in);
        }
        apply(holder, currency, received, paidOut, ofCurrency);
        final List<Qty> lines = new ArrayList<>(received);
        paidOut.forEach(q -> lines.add(new Qty(q.denominationId(), -q.quantity())));
        final int decimals = this.store.decimalPlaces(currency);
        this.store.insertEvent(holder.type(), holder.id(), currency, DenominationRules.EXCHANGE, reference, note, money(in, decimals), null,
                null, lines, this.context.authenticatedUser().getId(), DateUtils.getLocalDateTimeOfTenant());
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("currencyCode", currency);
        changes.put("exchanged", money(in, decimals));
        return result(command, holder, changes);
    }

    /** Records the notes and coins of cash that came in or went out (a deposit, a withdrawal, a transfer). */
    public CommandProcessingResult move(final String holderType, final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), MOVE_PARAMS);
        final Holder holder = lockedHolder(holderType, command.entityId());
        final JsonObject o = command.parsedJson().getAsJsonObject();
        final String currency = currency(o);
        final String direction = upper(string(o, "direction"));
        if (!DenominationRules.IN.equals(direction) && !DenominationRules.OUT.equals(direction)) {
            throw new PlatformApiDataValidationException(List.of(error("direction", "invalid", "direction: IN or OUT.", direction)));
        }
        final boolean in = DenominationRules.IN.equals(direction);
        final Map<Long, DenominationData> ofCurrency = ofCurrency(currency);
        final List<ApiParameterError> errors = new ArrayList<>();
        final List<Qty> quantities = quantities(o, "quantities", ofCurrency, false, in, errors);
        final String reference = reference(o, errors);
        final String note = note(o, errors);
        throwIf(errors);
        if (quantities.isEmpty()) {
            throw new PlatformApiDataValidationException(
                    List.of(error("quantities", "required", "quantities: the notes and coins that moved.", null)));
        }
        apply(holder, currency, in ? quantities : List.of(), in ? List.of() : quantities, ofCurrency);
        final int decimals = this.store.decimalPlaces(currency);
        final BigDecimal total = money(DenominationRules.total(quantities, values(ofCurrency)), decimals);
        this.store.insertEvent(holder.type(), holder.id(), currency, direction, reference, note, total, null, null,
                in ? quantities : quantities.stream().map(q -> new Qty(q.denominationId(), -q.quantity())).toList(),
                this.context.authenticatedUser().getId(), DateUtils.getLocalDateTimeOfTenant());
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("currencyCode", currency);
        changes.put("direction", direction);
        changes.put("total", total);
        return result(command, holder, changes);
    }

    private void apply(final Holder holder, final String currency, final List<Qty> added, final List<Qty> taken,
            final Map<Long, DenominationData> ofCurrency) {
        final Map<Long, Integer> before = this.store.holdings(holder.type(), holder.id());
        final Map<Long, Integer> after = DenominationRules.apply(before, added, taken);
        final List<Long> shortOf = DenominationRules.shortOf(after);
        if (!shortOf.isEmpty()) {
            final List<String> names = shortOf.stream()
                    .map(id -> describe(ofCurrency.get(id)) + " (holds " + before.getOrDefault(id, 0) + ")").toList();
            throw new GeneralPlatformDomainRuleException("error.msg.denomination.short",
                    "Not enough on hand in " + currency + ": " + String.join(", ", names) + ".", shortOf);
        }
        final Set<Long> changed = new HashSet<>();
        added.forEach(q -> changed.add(q.denominationId()));
        taken.forEach(q -> changed.add(q.denominationId()));
        for (final Long id : changed) {
            this.store.setHolding(holder.type(), holder.id(), id, after.get(id));
        }
    }

    // ---- helpers

    private Holder holder(final String holderType, final Long holderId) {
        if (DenominationRules.TILL.equals(holderType)) {
            final TillFacts till = this.store.till(holderId).orElse(null);
            if (till == null || !this.officeScope.sees(till.officeId())) {
                throw DenominationNotFoundException.till(holderId);
            }
            return new Holder(DenominationRules.TILL, till.cashierId(), till.officeId(),
                    till.tellerName() + (till.staffName() == null ? "" : " - " + till.staffName()));
        }
        if (!this.store.officeExists(holderId) || !this.officeScope.sees(holderId)) {
            throw DenominationNotFoundException.vault(holderId);
        }
        return new Holder(DenominationRules.VAULT, holderId, holderId, null);
    }

    private Holder lockedHolder(final String holderType, final Long holderId) {
        final Holder holder = holder(holderType, holderId);
        this.store.lockHolder(holder.type(), holder.id());
        return holder;
    }

    /**
     * What the system says the holder has in cash: the till's net cash, or the vault account's balance (null when
     * unmapped).
     */
    private BigDecimal cash(final Holder holder, final String currency, final int decimals) {
        if (DenominationRules.TILL.equals(holder.type())) {
            return money(this.positionReader.netCash(holder.id(), currency), decimals);
        }
        final Long vaultAccount = this.cashTransferStore.financialActivityAccount(FinancialActivity.CASH_AT_MAINVAULT.getValue())
                .orElse(null);
        return vaultAccount == null ? null : money(this.cashTransferStore.ledgerBalance(vaultAccount, holder.id(), currency), decimals);
    }

    private String currency(final JsonObject o) {
        final String currency = upper(string(o, "currencyCode"));
        if (currency == null) {
            throw new PlatformApiDataValidationException(List.of(error("currencyCode", "required", "currencyCode: the currency.", null)));
        }
        if (!this.store.currencyExists(currency)) {
            throw new GeneralPlatformDomainRuleException("error.msg.denomination.currency.unknown",
                    "The bank does not use " + currency + ".", currency);
        }
        return currency;
    }

    private Map<Long, DenominationData> ofCurrency(final String currency) {
        final Map<Long, DenominationData> byId = new LinkedHashMap<>();
        this.store.denominations(currency).forEach(d -> byId.put(d.id(), d));
        if (byId.isEmpty()) {
            throw new GeneralPlatformDomainRuleException("error.msg.denomination.none",
                    "No notes or coins are set up for " + currency + ".", currency);
        }
        return byId;
    }

    private static Map<Long, BigDecimal> values(final Map<Long, DenominationData> byId) {
        final Map<Long, BigDecimal> values = new HashMap<>();
        byId.forEach((id, d) -> values.put(id, d.value()));
        return values;
    }

    /**
     * A list of {denominationId, quantity}: each denomination of the currency, named once; quantities whole numbers, at
     * least one (none allowed when counting); inactive ones refused when cash comes in.
     */
    private static List<Qty> quantities(final JsonObject o, final String name, final Map<Long, DenominationData> ofCurrency,
            final boolean zeroAllowed, final boolean incoming, final List<ApiParameterError> errors) {
        final List<Qty> out = new ArrayList<>();
        if (!o.has(name) || o.get(name).isJsonNull()) {
            return out;
        }
        if (!o.get(name).isJsonArray()) {
            errors.add(error(name, "invalid", name + ": a list of {denominationId, quantity}.", null));
            return out;
        }
        final JsonArray array = o.getAsJsonArray(name);
        final Set<Long> seen = new HashSet<>();
        for (int i = 0; i < array.size(); i++) {
            final String at = name + "[" + i + "]";
            final JsonElement e = array.get(i);
            if (!e.isJsonObject() || !QTY_FIELDS.containsAll(e.getAsJsonObject().keySet())) {
                errors.add(error(at, "invalid", "Each entry is {denominationId, quantity}.", null));
                continue;
            }
            final Long id = longValue(e.getAsJsonObject(), "denominationId");
            final Long quantity = longValue(e.getAsJsonObject(), "quantity");
            final DenominationData d = id == null ? null : ofCurrency.get(id);
            if (d == null || !seen.add(id)) {
                errors.add(error(at + ".denominationId", "invalid", "denominationId: a note or coin of the currency, named once.", id));
                continue;
            }
            if (incoming && !d.active()) {
                errors.add(error(at + ".denominationId", "inactive", describe(d) + " is no longer taken in.", id));
                continue;
            }
            if (quantity == null || quantity < (zeroAllowed ? 0 : 1) || quantity > DenominationRules.MAX_QUANTITY) {
                errors.add(error(at + ".quantity", "invalid", "quantity: a whole number, " + (zeroAllowed ? "0" : "1") + " or more.",
                        quantity));
                continue;
            }
            out.add(new Qty(id, quantity.intValue()));
        }
        return out;
    }

    /** A value without trailing zeros and never in exponent form: 100, 20, 0.5. */
    static BigDecimal plain(final BigDecimal value) {
        final BigDecimal stripped = value.stripTrailingZeros();
        return stripped.scale() < 0 ? stripped.setScale(0) : stripped;
    }

    private static String describe(final DenominationData d) {
        return d == null ? "?"
                : d.currencyCode() + " " + d.value().stripTrailingZeros().toPlainString() + " " + d.kind().toLowerCase(Locale.ROOT);
    }

    private static String note(final JsonObject o, final List<ApiParameterError> errors) {
        final String note = trimmed(string(o, "note"));
        if (note != null && note.length() > 500) {
            errors.add(error("note", "too.long", "note: at most 500 characters.", null));
        }
        return note;
    }

    private static String reference(final JsonObject o, final List<ApiParameterError> errors) {
        final String reference = trimmed(string(o, "reference"));
        if (reference != null && reference.length() > 100) {
            errors.add(error("reference", "too.long", "reference: at most 100 characters.", null));
        }
        return reference;
    }

    private static CommandProcessingResult result(final JsonCommand command, final Holder holder, final Map<String, Object> changes) {
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(holder.id())
                .withOfficeId(holder.officeId()).with(changes).build();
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

    /** A number as plain JSON, 20 or 0.50; no locale. Absent or null: null. */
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
            errors.add(error(parameter, "not.a.number", parameter + ": a number such as 20 or 0.50.", null));
        }
        return number;
    }

    private static BigDecimal money(final BigDecimal amount, final int decimals) {
        return amount == null ? null : amount.setScale(decimals, RoundingMode.HALF_UP);
    }

    private static void throwIf(final List<ApiParameterError> errors) {
        if (!errors.isEmpty()) {
            throw new PlatformApiDataValidationException(errors);
        }
    }

    private static ApiParameterError error(final String parameter, final String code, final String message, final Object value) {
        return ApiParameterError.parameterErrorWithValue("validation.msg.denomination." + parameter + "." + code, message, parameter,
                value == null ? null : Objects.toString(value));
    }

    private static String trimmed(final String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static String upper(final String s) {
        return s == null || s.isBlank() ? null : s.trim().toUpperCase(Locale.ROOT);
    }
}
