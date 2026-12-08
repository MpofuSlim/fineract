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
import static org.apache.fineract.accounting.fx.FxJson.number;
import static org.apache.fineract.accounting.fx.FxJson.text;
import static org.apache.fineract.accounting.fx.FxJson.throwIf;
import static org.apache.fineract.accounting.fx.FxJson.upper;
import static org.apache.fineract.accounting.fx.FxJson.whole;

import com.google.gson.JsonElement;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.configuration.domain.GlobalConfigurationProperty;
import org.apache.fineract.infrastructure.configuration.service.GlobalConfigurationChangeCheck;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResultBuilder;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.springframework.stereotype.Service;

/**
 * Exchange rates (what the bank buys and sells a currency at), accounting rates (what the books translate a currency to
 * the base currency at), the currency a GL account is bound to, and the FX position accounts. Both kinds of rate are
 * append-only: a rate is never changed or removed, a newer one takes over.
 */
@Service
@RequiredArgsConstructor
public class FxRateService implements GlobalConfigurationChangeCheck {

    static final BigDecimal MAX_RATE = new BigDecimal("1E9");
    static final int MAX_RATE_SCALE = 10;
    /** A buy and sell rate further apart than this is a typo, not a spread. */
    static final BigDecimal MAX_SELL_OVER_BUY = new BigDecimal("2");
    static final int CLOCK_SKEW_MINUTES = 5;
    static final int MAX_DAYS_AHEAD = 31;

    private static final String EXCHANGE_RATE = "exchangerate";
    private static final String ACCOUNTING_RATE = "accountingrate";
    private static final String GL_CURRENCY = "glaccountcurrency";
    private static final String POSITION = "fxposition";
    private static final Set<String> EXCHANGE_RATE_PARAMS = Set.of("baseCurrency", "quoteCurrency", "effectiveAt", "buyRate", "sellRate",
            "midRate", "source", "locale");
    private static final Set<String> ACCOUNTING_RATE_PARAMS = Set.of("currencyCode", "rateDate", "rate", "locale", "dateFormat");
    private static final Set<String> GL_CURRENCY_PARAMS = Set.of("currencyCode");
    private static final Set<String> POSITION_PARAMS = Set.of("currencyCode", "glAccountId");
    private static final Set<String> POSITION_DELETE_PARAMS = Set.of("currencyCode");

    private final FxStore store;
    private final FxSettings settings;
    private final FromJsonHelper fromJsonHelper;
    private final PlatformSecurityContext context;

    // ----- exchange rates

    public CommandProcessingResult createExchangeRate(final JsonCommand command) {
        final JsonElement element = FxJson.parse(this.fromJsonHelper, command.json(), EXCHANGE_RATE_PARAMS);
        final List<ApiParameterError> errors = new ArrayList<>();
        final String base = currency(element, "baseCurrency", EXCHANGE_RATE, errors);
        final String quote = currency(element, "quoteCurrency", EXCHANGE_RATE, errors);
        if (base != null && base.equals(quote)) {
            errors.add(fail(EXCHANGE_RATE, "quoteCurrency", "same.as.base", "A rate is between two different currencies.", quote));
        }
        final BigDecimal buy = rate(element, "buyRate", EXCHANGE_RATE, errors, true);
        final BigDecimal sell = rate(element, "sellRate", EXCHANGE_RATE, errors, true);
        BigDecimal mid = rate(element, "midRate", EXCHANGE_RATE, errors, false);
        final LocalDateTime now = FxStore.now();
        LocalDateTime effectiveAt = now;
        if (has(element, "effectiveAt")) {
            effectiveAt = FxJson.moment(element, "effectiveAt");
            if (effectiveAt == null) {
                errors.add(fail(EXCHANGE_RATE, "effectiveAt", "invalid",
                        "An ISO-8601 date and time, e.g. 2026-12-08T14:00:00Z; leave it " + "out for now.", text(element, "effectiveAt")));
            } else if (effectiveAt.isBefore(now.minusMinutes(CLOCK_SKEW_MINUTES))) {
                errors.add(fail(EXCHANGE_RATE, "effectiveAt", "in.past",
                        "A rate takes effect now or later: what was in force before is " + "history and stays as it was.",
                        text(element, "effectiveAt")));
            } else if (effectiveAt.isAfter(now.plusDays(MAX_DAYS_AHEAD))) {
                errors.add(fail(EXCHANGE_RATE, "effectiveAt", "too.far.ahead", "At most " + MAX_DAYS_AHEAD + " days ahead.",
                        text(element, "effectiveAt")));
            }
        }
        final String source = text(element, "source");
        if (source != null && source.length() > 100) {
            errors.add(fail(EXCHANGE_RATE, "source", "too.long", "At most 100 characters.", null));
        }
        if (buy != null && sell != null) {
            if (mid == null) {
                mid = plain(buy.add(sell).divide(BigDecimal.valueOf(2), MAX_RATE_SCALE, RoundingMode.HALF_EVEN));
            }
            if (buy.compareTo(mid) > 0 || mid.compareTo(sell) > 0) {
                errors.add(fail(EXCHANGE_RATE, "midRate", "outside.spread",
                        "buyRate <= midRate <= sellRate: the bank buys a currency for " + "less than it sells it.", mid));
            }
            if (sell.compareTo(buy.multiply(MAX_SELL_OVER_BUY)) > 0) {
                errors.add(fail(EXCHANGE_RATE, "sellRate", "spread.too.wide", "The sell rate is more than twice the buy rate: check "
                        + "both are quoted the same way (1 " + base + " = rate " + quote + ").", sell));
            }
        }
        throwIf(errors);
        if (this.store.pairExists(quote, base)) {
            throw new GeneralPlatformDomainRuleException("error.msg.exchangerate.pair.quoted.other.way", "Rates between " + base + " and "
                    + quote + " are quoted as 1 " + quote + " = rate " + base + ": quote this one that way too.", base, quote);
        }
        final Optional<LocalDateTime> latest = this.store.latestEffectiveAt(base, quote);
        if (latest.isPresent() && !effectiveAt.isAfter(latest.get())) {
            throw new GeneralPlatformDomainRuleException("error.msg.exchangerate.not.after.latest",
                    "A " + base + "/" + quote + " rate already takes effect at " + latest.get() + "Z: a new one takes effect after it.",
                    latest.get());
        }
        final Long id = this.store.insertExchangeRate(base, quote, effectiveAt, buy, sell, mid, source,
                this.context.authenticatedUser().getId());
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("baseCurrency", base);
        changes.put("quoteCurrency", quote);
        changes.put("effectiveAt", effectiveAt.toString() + "Z");
        changes.put("buyRate", buy);
        changes.put("sellRate", sell);
        changes.put("midRate", mid);
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(id).with(changes).build();
    }

    /** The rate a conversion from one currency into another uses now, and whether the currency paid is its base. */
    public record Pair(FxStore.ExchangeRate rate, boolean fromIsBase) {
    }

    public Optional<Pair> pairNow(final String from, final String to) {
        final LocalDateTime now = FxStore.now();
        final Optional<FxStore.ExchangeRate> direct = this.store.rateInForce(from, to, now);
        if (direct.isPresent()) {
            return Optional.of(new Pair(direct.get(), true));
        }
        return this.store.rateInForce(to, from, now).map(r -> new Pair(r, false));
    }

    // ----- accounting rates

    public CommandProcessingResult createAccountingRate(final JsonCommand command) {
        final JsonElement element = FxJson.parse(this.fromJsonHelper, command.json(), ACCOUNTING_RATE_PARAMS);
        final List<ApiParameterError> errors = new ArrayList<>();
        final String base = this.settings.baseCurrency()
                .orElseThrow(() -> new GeneralPlatformDomainRuleException("error.msg.accountingrate.no.base.currency",
                        "Set the accounting base currency (global configuration " + FxSettings.BASE_CURRENCY + ") first."));
        final String currency = currency(element, "currencyCode", ACCOUNTING_RATE, errors);
        if (base.equals(currency)) {
            errors.add(fail(ACCOUNTING_RATE, "currencyCode", "is.base", base + " is the base currency: it is always 1.", currency));
        }
        final BigDecimal rate = rate(element, "rate", ACCOUNTING_RATE, errors, true);
        final LocalDate date = FxJson.date(element, "rateDate");
        final LocalDate today = LocalDate.now(ZoneOffset.UTC);
        if (date == null) {
            errors.add(fail(ACCOUNTING_RATE, "rateDate", "invalid", "The date the rate takes effect, yyyy-MM-dd (or in dateFormat).",
                    text(element, "rateDate")));
        } else if (date.isAfter(today.plusDays(MAX_DAYS_AHEAD))) {
            errors.add(fail(ACCOUNTING_RATE, "rateDate", "too.far.ahead", "At most " + MAX_DAYS_AHEAD + " days ahead.", date));
        }
        throwIf(errors);
        final Optional<LocalDate> latest = this.store.latestAccountingRateDate(currency);
        if (latest.isPresent() && !date.isAfter(latest.get())) {
            throw new GeneralPlatformDomainRuleException("error.msg.accountingrate.not.after.latest",
                    "There is already a " + currency + " accounting rate from " + latest.get()
                            + ": a new one starts after it. Rates are never changed: what the books "
                            + "were translated at stays as it was.",
                    latest.get());
        }
        final Optional<LocalDate> closed = this.store.latestClosure();
        if (closed.isPresent() && !date.isAfter(closed.get())) {
            throw new GeneralPlatformDomainRuleException("error.msg.accountingrate.in.closed.period",
                    "The books are closed up to " + closed.get() + ": a rate starts after that.", closed.get());
        }
        final Long id = this.store.insertAccountingRate(currency, date, rate, this.context.authenticatedUser().getId());
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("currencyCode", currency);
        changes.put("baseCurrency", base);
        changes.put("rateDate", date.toString());
        changes.put("rate", rate);
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(id).with(changes).build();
    }

    // ----- the currency a GL account is bound to

    public CommandProcessingResult setGlCurrency(final JsonCommand command) {
        final FxStore.GlFacts gl = this.store.gl(command.entityId())
                .orElseThrow(() -> new GeneralPlatformDomainRuleException("error.msg.glaccount.id.invalid",
                        "No GL account " + command.entityId(), command.entityId()));
        final JsonElement element = FxJson.parse(this.fromJsonHelper, command.json(), GL_CURRENCY_PARAMS);
        final List<ApiParameterError> errors = new ArrayList<>();
        final String currency = has(element, "currencyCode") ? currency(element, "currencyCode", GL_CURRENCY, errors) : null;
        throwIf(errors);
        if (currency != null) {
            if (gl.usage() != 1) {
                throw new GeneralPlatformDomainRuleException("error.msg.glaccountcurrency.header",
                        "GL account " + gl.glCode() + " is a header account: it takes no entries, so there is nothing to bind.", gl.id());
            }
            final List<String> others = this.store.otherCurrenciesOf(gl.id(), currency);
            if (!others.isEmpty()) {
                throw new GeneralPlatformDomainRuleException("error.msg.glaccountcurrency.other.currencies",
                        "GL account " + gl.glCode() + " already has entries in, or is mapped to products in, " + String.join(", ", others)
                                + ": it can't be bound to " + currency + ".",
                        gl.id(), others);
            }
            final List<String> positions = this.store.positionCurrenciesOf(gl.id()).stream().filter(c -> !c.equals(currency)).toList();
            if (!positions.isEmpty()) {
                throw new GeneralPlatformDomainRuleException("error.msg.glaccountcurrency.position.account", "GL account " + gl.glCode()
                        + " is the FX position account of " + String.join(", ", positions) + ": it can only be bound to that currency.",
                        gl.id(), positions);
            }
        }
        this.store.setGlCurrency(gl.id(), currency);
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("previousCurrencyCode", gl.currencyCode());
        changes.put("currencyCode", currency);
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(gl.id()).with(changes).build();
    }

    /** Accounts bound to a currency that are mapped to products in another: their postings will be refused. */
    public record CurrencyConflict(Long glAccountId, String glCode, String name, String currencyCode, List<String> otherCurrencies) {
    }

    public List<CurrencyConflict> currencyConflicts() {
        final List<CurrencyConflict> conflicts = new ArrayList<>();
        for (final FxStore.GlFacts gl : this.store.glsWithCurrency()) {
            final List<String> others = this.store.otherCurrenciesOf(gl.id(), gl.currencyCode());
            if (!others.isEmpty()) {
                conflicts.add(new CurrencyConflict(gl.id(), gl.glCode(), gl.name(), gl.currencyCode(), others));
            }
        }
        return conflicts;
    }

    // ----- FX position accounts: where a conversion moves each currency to and from

    public CommandProcessingResult setPositionAccount(final JsonCommand command) {
        final JsonElement element = FxJson.parse(this.fromJsonHelper, command.json(), POSITION_PARAMS);
        final List<ApiParameterError> errors = new ArrayList<>();
        final String currency = currency(element, "currencyCode", POSITION, errors);
        final Long glId = whole(element, "glAccountId");
        if (glId == null) {
            errors.add(fail(POSITION, "glAccountId", "required", "The GL account that holds the bank's position in the currency.",
                    text(element, "glAccountId")));
        }
        throwIf(errors);
        final FxStore.GlFacts gl = this.store.gl(glId)
                .orElseThrow(() -> new GeneralPlatformDomainRuleException("error.msg.glaccount.id.invalid", "No GL account " + glId, glId));
        requirePostable(gl, "an FX position account");
        if (gl.classification() > 2) {
            throw new GeneralPlatformDomainRuleException("error.msg.fxposition.classification", "An FX position account is an asset or "
                    + "liability account, so revaluation takes it in; " + gl.glCode() + " isn't one.", gl.id());
        }
        if (gl.currencyCode() != null && !gl.currencyCode().equals(currency)) {
            throw new GeneralPlatformDomainRuleException("error.msg.fxposition.currency",
                    "GL account " + gl.glCode() + " is bound to " + gl.currencyCode() + ", not " + currency + ".", gl.id());
        }
        this.store.setPositionGl(currency, gl.id(), this.context.authenticatedUser().getId());
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("currencyCode", currency);
        changes.put("glAccountId", gl.id());
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(gl.id()).with(changes).build();
    }

    public CommandProcessingResult deletePositionAccount(final JsonCommand command) {
        final JsonElement element = FxJson.parse(this.fromJsonHelper, command.json(), POSITION_DELETE_PARAMS);
        final String currency = upper(element, "currencyCode");
        final Long glId = currency == null ? null : this.store.positionGl(currency).orElse(null);
        if (glId == null) {
            throw new FxNotFoundException("fxposition", currency);
        }
        this.store.deletePositionGl(currency);
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(glId)
                .with(Map.of("currencyCode", currency)).build();
    }

    // ----- the base currency and the spread income account, from the global configuration

    @Override
    public void check(final GlobalConfigurationProperty property) {
        if (FxSettings.BASE_CURRENCY.equals(property.getName())) {
            final String value = property.getStringValue() == null ? null : property.getStringValue().trim().toUpperCase(Locale.ROOT);
            final boolean set = property.isEnabled() && value != null && !value.isEmpty();
            if (set && this.store.currencyDecimals(value).isEmpty()) {
                throw new GeneralPlatformDomainRuleException("error.msg.fx.base.currency.not.in.use",
                        value + " is not a currency the organisation uses: add it first.", value);
            }
            final Optional<String> current = this.settings.baseCurrency();
            final boolean changes = !current.equals(set ? Optional.of(value) : Optional.empty());
            if (changes && this.store.anyAccountingRate()) {
                throw new GeneralPlatformDomainRuleException("error.msg.fx.base.currency.in.use", "Accounting rates are quoted against "
                        + current.orElse("the base currency") + ": the base currency can't change once there are any.");
            }
        } else if (FxSettings.SPREAD_INCOME_GL.equals(property.getName()) && property.isEnabled() && property.getValue() != null
                && property.getValue() > 0) {
            final FxStore.GlFacts gl = this.store.gl(property.getValue())
                    .orElseThrow(() -> new GeneralPlatformDomainRuleException("error.msg.glaccount.id.invalid",
                            "No GL account " + property.getValue(), property.getValue()));
            requirePostable(gl, "FX spread income");
            if (gl.classification() != 4) {
                throw new GeneralPlatformDomainRuleException("error.msg.fx.spread.income.not.income",
                        "FX spread is credited to an income " + "account; " + gl.glCode() + " isn't one.", gl.id());
            }
        }
    }

    // ----- shared checks

    static void requirePostable(final FxStore.GlFacts gl, final String use) {
        if (gl.usage() != 1 || gl.disabled() || gl.offBalanceSheet()) {
            throw new GeneralPlatformDomainRuleException("error.msg.fx.gl.not.postable", "GL account " + gl.glCode() + " can't be used for "
                    + use + ": it must be an enabled detail account on the balance sheet.", gl.id(), use);
        }
    }

    private String currency(final JsonElement element, final String name, final String resource, final List<ApiParameterError> errors) {
        final String code = upper(element, name);
        if (code == null || this.store.currencyDecimals(code).isEmpty()) {
            errors.add(fail(resource, name, "not.in.use", "A currency the organisation uses.", text(element, name)));
            return null;
        }
        return code;
    }

    private static BigDecimal rate(final JsonElement element, final String name, final String resource,
            final List<ApiParameterError> errors, final boolean required) {
        if (!has(element, name)) {
            if (required) {
                errors.add(fail(resource, name, "required", "A rate above 0.", null));
            }
            return null;
        }
        final BigDecimal value = number(element, name);
        if (value == null || value.signum() <= 0 || value.compareTo(MAX_RATE) >= 0 || value.stripTrailingZeros().scale() > MAX_RATE_SCALE) {
            errors.add(fail(resource, name, "invalid", "A rate above 0, below 1E9, with at most " + MAX_RATE_SCALE + " decimals.",
                    text(element, name)));
            return null;
        }
        return plain(value);
    }

    /** Without trailing zeros, and never in exponent form. */
    static BigDecimal plain(final BigDecimal value) {
        final BigDecimal stripped = value.stripTrailingZeros();
        return stripped.scale() < 0 ? stripped.setScale(0) : stripped;
    }
}
