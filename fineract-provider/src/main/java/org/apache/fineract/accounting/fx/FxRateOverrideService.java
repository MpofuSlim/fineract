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

import com.google.gson.JsonElement;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResultBuilder;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.infrastructure.security.service.OfficeScope;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.useradministration.domain.AppUser;
import org.springframework.stereotype.Service;

/**
 * Conversions at a rate given by hand (row 139): asked for by one person with a reason, and made only when someone else
 * approves it, on the day it was asked for. The rate may be at most the configured tolerance from the bank's rate in
 * force (global configuration {@value FxSettings#RATE_TOLERANCE}, when enabled), checked when asked for and again when
 * approved. Nothing moves until approval; the conversion then runs as an ordinary one at that rate.
 */
@Service
@RequiredArgsConstructor
public class FxRateOverrideService {

    private static final String RESOURCE = "fxrateoverride";
    private static final Set<String> PARAMS = Set.of("fromSavingsId", "toSavingsId", "amount", "toAmount", "rate", "reason", "note",
            "signedBy", "locale");
    private static final Set<String> DECISION_PARAMS = Set.of("note");
    private static final BigDecimal MAX_RATE = new BigDecimal("1E9");
    private static final int RATE_DECIMALS = 10;

    private final FxDealStore store;
    private final FxConversionService conversions;
    private final FxRateService rates;
    private final FxSettings settings;
    private final OfficeScope officeScope;
    private final FromJsonHelper fromJsonHelper;
    private final PlatformSecurityContext context;

    public List<FxDealStore.OverrideData> list(final String status, final int limit) {
        this.context.authenticatedUser().validateHasReadPermission("FXRATEOVERRIDE");
        return this.store.overrides(status, this.officeScope.pattern(), limit);
    }

    public FxDealStore.OverrideData one(final Long id) {
        this.context.authenticatedUser().validateHasReadPermission("FXRATEOVERRIDE");
        return this.store.override(id).filter(o -> this.officeScope.sees(o.officeId()))
                .orElseThrow(() -> new FxNotFoundException(RESOURCE, id));
    }

    public CommandProcessingResult request(final JsonCommand command) {
        final JsonElement element = FxJson.parse(this.fromJsonHelper, command.json(), PARAMS);
        final List<ApiParameterError> errors = new ArrayList<>();
        final BigDecimal rate = number(element, "rate");
        if (rate == null || rate.signum() <= 0 || rate.compareTo(MAX_RATE) >= 0 || rate.stripTrailingZeros().scale() > RATE_DECIMALS) {
            errors.add(fail(RESOURCE, "rate", "invalid", "The rate to convert at, quoted like the bank's rate for the pair (1 base = "
                    + "rate quote): above 0, at most " + RATE_DECIMALS + " decimals.", text(element, "rate")));
        }
        final String reason = text(element, "reason");
        if (reason == null || reason.length() > 500) {
            errors.add(fail(RESOURCE, "reason", reason == null ? "required" : "too.long",
                    "Why this rate rather than the bank's: at most 500 characters.", null));
        }
        throwIf(errors);
        final FxConversionService.Request request = this.conversions.request(element);
        final FxConversionService.Prepared prepared = this.conversions.prepare(request, rate);
        if (!this.officeScope.sees(prepared.from().officeId())) {
            throw new GeneralPlatformDomainRuleException("error.msg.savingsaccount.id.invalid", "No savings account " + request.fromId(),
                    request.fromId());
        }
        final FxConversionService.Quote quote = prepared.quote();
        final BigDecimal tableRate = tableRate(quote);
        final BigDecimal deviation = requireWithinTolerance(rate, tableRate);
        final AppUser user = this.context.authenticatedUser();
        final Long id = this.store.insertOverride(new FxDealStore.NewOverride(request.fromId(), request.toId(), prepared.from().officeId(),
                quote.fromCurrency(), quote.toCurrency(), request.amount(), request.toAmount(), quote.side(), rate, tableRate,
                quote.midRate(), quote.rateId(), deviation, quote.fromAmount(), quote.toAmount(), reason, request.note(), command.json(),
                user.getId(), DateUtils.getLocalDateTimeOfTenant(), DateUtils.getBusinessLocalDate()));
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("status", FxDealRules.PENDING);
        changes.put("side", quote.side());
        changes.put("rate", rate);
        changes.put("tableRate", tableRate);
        changes.put("midRate", quote.midRate());
        changes.put("deviationPercent", deviation);
        changes.put("fromAmount", quote.fromAmount());
        changes.put("toAmount", quote.toAmount());
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(id).withSavingsId(request.fromId())
                .withOfficeId(prepared.from().officeId()).with(changes).build();
    }

    /** Makes the conversion at the rate asked for: someone other than who asked, on the day it was asked. */
    public CommandProcessingResult approve(final JsonCommand command) {
        final String note = decisionNote(command, false);
        final AppUser user = this.context.authenticatedUser();
        final FxDealStore.OverrideData o = lockedPending(command.entityId());
        if (user.getId().equals(o.requestedById())) {
            throw new GeneralPlatformDomainRuleException("error.msg.fxrateoverride.approve.own",
                    "A rate override is approved by someone other than who asked for it.", o.id());
        }
        final LocalDate today = DateUtils.getBusinessLocalDate();
        if (!today.equals(o.requestedOn())) {
            throw new GeneralPlatformDomainRuleException(
                    "error.msg.fxrateoverride.expired", "Asked for on " + o.requestedOn()
                            + ": rates move, so an override is approved the day it is asked for. Reject it " + "and ask again.",
                    o.id(), o.requestedOn());
        }
        final JsonElement element = this.fromJsonHelper.parse(this.store.overrideRequestJson(o.id()));
        final FxConversionService.Request request = this.conversions.request(element);
        final FxConversionService.Prepared prepared = this.conversions.prepare(request, o.rate());
        requireWithinTolerance(o.rate(), tableRate(prepared.quote()));
        final CommandProcessingResult made = this.conversions.execute(JsonCommand.fromJsonElement(null, element, this.fromJsonHelper),
                command.commandId(), request, prepared, o.id());
        this.store.decideOverride(o.id(), FxDealRules.APPROVED, user.getId(), DateUtils.getLocalDateTimeOfTenant(), note,
                made.getResourceId());
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("status", FxDealRules.APPROVED);
        changes.put("conversionId", made.getResourceId());
        changes.putAll(made.getChanges());
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(o.id()).withSavingsId(request.fromId())
                .withOfficeId(o.officeId()).with(changes).build();
    }

    /** Turns the request down, or withdraws it: a note saying why is needed. */
    public CommandProcessingResult reject(final JsonCommand command) {
        final String note = decisionNote(command, true);
        final AppUser user = this.context.authenticatedUser();
        final FxDealStore.OverrideData o = lockedPending(command.entityId());
        this.store.decideOverride(o.id(), FxDealRules.REJECTED, user.getId(), DateUtils.getLocalDateTimeOfTenant(), note, null);
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("status", FxDealRules.REJECTED);
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(o.id()).withOfficeId(o.officeId())
                .with(changes).build();
    }

    /**
     * The bank's rate in force on the side the conversion is on: its buy rate when it buys the base currency, else its
     * sell.
     */
    private BigDecimal tableRate(final FxConversionService.Quote quote) {
        final FxRateService.Pair pair = this.rates.pairNow(quote.fromCurrency(), quote.toCurrency())
                .orElseThrow(() -> new GeneralPlatformDomainRuleException("error.msg.fxconversion.no.rate",
                        "There is no exchange rate between " + quote.fromCurrency() + " and " + quote.toCurrency() + " in force.",
                        quote.fromCurrency(), quote.toCurrency()));
        return pair.fromIsBase() ? pair.rate().buyRate() : pair.rate().sellRate();
    }

    private BigDecimal requireWithinTolerance(final BigDecimal rate, final BigDecimal tableRate) {
        final BigDecimal deviation = FxDealRules.deviationPercent(rate, tableRate);
        final BigDecimal tolerance = this.settings.rateTolerancePercent().orElse(null);
        if (!FxDealRules.withinTolerance(deviation, tolerance)) {
            throw new GeneralPlatformDomainRuleException("error.msg.fxrateoverride.beyond.tolerance",
                    "The rate is " + deviation.stripTrailingZeros().toPlainString() + "% from the bank's rate of "
                            + tableRate.stripTrailingZeros().toPlainString() + "; at most " + tolerance.toPlainString() + "% either way.",
                    deviation, tolerance);
        }
        return deviation;
    }

    private FxDealStore.OverrideData lockedPending(final Long id) {
        final FxDealStore.OverrideData o = this.store.lockOverride(id).filter(x -> this.officeScope.sees(x.officeId()))
                .orElseThrow(() -> new FxNotFoundException(RESOURCE, id));
        if (!FxDealRules.PENDING.equals(o.status())) {
            throw new GeneralPlatformDomainRuleException("error.msg.fxrateoverride.not.pending",
                    "This override was " + o.status().toLowerCase(java.util.Locale.ROOT) + " already.", o.id(), o.status());
        }
        return o;
    }

    private String decisionNote(final JsonCommand command, final boolean required) {
        final JsonElement element = command.json() == null || command.json().isBlank() ? null
                : FxJson.parse(this.fromJsonHelper, command.json(), DECISION_PARAMS);
        final String note = has(element, "note") ? text(element, "note") : null;
        final List<ApiParameterError> errors = new ArrayList<>();
        if (required && note == null || note != null && note.length() > 500) {
            errors.add(fail(RESOURCE, "note", note == null ? "required" : "too.long",
                    required ? "Why it is turned down: at most 500 characters." : "At most 500 characters.", null));
        }
        throwIf(errors);
        return note;
    }
}
