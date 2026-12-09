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
package org.apache.fineract.portfolio.savings.pricing;

import static org.apache.fineract.portfolio.creditarrangement.CreditJson.date;
import static org.apache.fineract.portfolio.creditarrangement.CreditJson.fail;
import static org.apache.fineract.portfolio.creditarrangement.CreditJson.has;
import static org.apache.fineract.portfolio.creditarrangement.CreditJson.number;
import static org.apache.fineract.portfolio.creditarrangement.CreditJson.text;
import static org.apache.fineract.portfolio.creditarrangement.CreditJson.throwIf;
import static org.apache.fineract.portfolio.creditarrangement.CreditJson.upper;
import static org.apache.fineract.portfolio.creditarrangement.CreditJson.whole;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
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
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.creditarrangement.CreditArrangementNotFoundException;
import org.apache.fineract.portfolio.creditarrangement.CreditJson;
import org.springframework.stereotype.Service;

/**
 * Dated rate plans on savings products and savings accounts. A product's plan is a rate change for every account on the
 * product that has no plan of its own (a bulk change), from its effective date (today or later: a future-dated change);
 * an account's plan overrides its product's. A plan is never changed: a plan not yet in force may be deleted, and a
 * rate is changed by adding a newer plan, so the rate any day was earned at stays on record. Plans work on the daily
 * balance method, on plain savings accounts.
 */
@Service
@RequiredArgsConstructor
public class RatePlanService {

    static final String RESOURCE = "savingsrateplan";
    static final int DAILY_BALANCE = 1;
    private static final int MAX_TIERS = 20;
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    private static final BigDecimal MAX_BALANCE = new BigDecimal("1E13");
    private static final Set<String> KINDS = Set.of(RatePlanMath.FLAT, RatePlanMath.TIERED, RatePlanMath.INDEXED, RatePlanMath.NOMINAL);
    private static final Set<String> PARAMS = Set.of("effectiveFrom", "kind", "rate", "tierMethod", "tiers", "indexId", "indexCode",
            "margin", "floor", "cap", "note", "locale", "dateFormat");

    private final PricingStore store;
    private final StoredInterestRatePlans plans;
    private final FromJsonHelper fromJsonHelper;
    private final PlatformSecurityContext context;

    public CommandProcessingResult create(final JsonCommand command) {
        final Long productId = command.getProductId();
        final Long savingsId = productId == null ? (command.getSavingsId() != null ? command.getSavingsId() : command.entityId()) : null;
        final String owner = requireEligibleOwner(productId, savingsId);
        final JsonElement element = CreditJson.parse(this.fromJsonHelper, command.json(), PARAMS);
        final LocalDate today = DateUtils.getBusinessLocalDate();
        final List<ApiParameterError> errors = new ArrayList<>();

        final LocalDate effectiveFrom = has(element, "effectiveFrom") ? date(element, "effectiveFrom") : today;
        if (effectiveFrom == null) {
            errors.add(fail(RESOURCE, "effectiveFrom", "invalid", "A date, as yyyy-MM-dd or in the given dateFormat.",
                    text(element, "effectiveFrom")));
        } else if (effectiveFrom.isBefore(today)) {
            errors.add(fail(RESOURCE, "effectiveFrom", "in.past",
                    "Today or later: interest already earned is never recomputed at a new rate.", effectiveFrom.toString()));
        }
        final String kind = upper(element, "kind");
        if (kind == null || !KINDS.contains(kind)) {
            errors.add(fail(RESOURCE, "kind", "invalid", "One of FLAT, TIERED, INDEXED or NOMINAL.", text(element, "kind")));
            throwIf(errors);
        }
        refuseOthers(element, kind, errors);

        BigDecimal rate = null;
        String tierMethod = null;
        List<RatePlanMath.Tier> tiers = List.of();
        Long indexId = null;
        BigDecimal margin = null;
        BigDecimal floor = null;
        BigDecimal cap = null;
        switch (kind) {
            case RatePlanMath.FLAT -> rate = percent(element, "rate", true, false, errors);
            case RatePlanMath.TIERED -> {
                tierMethod = has(element, "tierMethod") ? upper(element, "tierMethod") : RatePlanMath.SLAB;
                if (!RatePlanMath.SLAB.equals(tierMethod) && !RatePlanMath.BAND.equals(tierMethod)) {
                    errors.add(fail(RESOURCE, "tierMethod", "invalid",
                            "SLAB (the whole balance at the rate of the tier it reaches) or BAND (each slice at its own tier's rate).",
                            text(element, "tierMethod")));
                }
                tiers = tiers(element, errors);
            }
            case RatePlanMath.INDEXED -> {
                indexId = index(element, errors);
                margin = has(element, "margin") ? percent(element, "margin", false, true, errors) : BigDecimal.ZERO;
                floor = percent(element, "floor", false, false, errors);
                cap = percent(element, "cap", false, false, errors);
                if (floor != null && cap != null && floor.compareTo(cap) > 0) {
                    errors.add(fail(RESOURCE, "cap", "below.floor", "The cap is at least the floor.", cap));
                }
            }
            default -> {
                // NOMINAL: the account's own rate
            }
        }
        final String note = note(element, errors);
        throwIf(errors);
        if (this.store.planOn(productId, savingsId, effectiveFrom)) {
            throw new GeneralPlatformDomainRuleException("error.msg.savingsrateplan.date.taken",
                    owner + " already has a rate plan from " + effectiveFrom + ": delete it first if it is not yet in force.",
                    effectiveFrom.toString());
        }
        final Long by = this.context.authenticatedUser().getId();
        final Long planId = this.store.insertPlan(productId, savingsId, effectiveFrom, kind, rate, tierMethod, indexId, margin, floor, cap,
                note, by);
        for (final RatePlanMath.Tier tier : tiers) {
            this.store.insertTier(planId, tier.fromBalance(), tier.rate());
        }
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("effectiveFrom", effectiveFrom.toString());
        changes.put("kind", kind);
        if (productId != null) {
            changes.put("accountsFollowing", this.store.accountsFollowing(productId));
        }
        final CommandProcessingResultBuilder result = new CommandProcessingResultBuilder().withCommandId(command.commandId())
                .withEntityId(planId).with(changes);
        return productId != null ? result.withProductId(productId).build() : result.withSavingsId(savingsId).build();
    }

    public CommandProcessingResult delete(final JsonCommand command) {
        final Long planId = command.entityId();
        final PricingStore.StoredPlan plan = this.store.plan(planId)
                .orElseThrow(() -> new CreditArrangementNotFoundException(RESOURCE, planId));
        if (plan.productId() != null) {
            this.store.lockProduct(plan.productId());
        } else {
            this.store.lockSavings(plan.savingsId());
        }
        if (!plan.effectiveFrom().isAfter(DateUtils.getBusinessLocalDate())) {
            throw new GeneralPlatformDomainRuleException("error.msg.savingsrateplan.in.force", "The rate plan from " + plan.effectiveFrom()
                    + " is in force and is kept as the record of the rate earned: add a newer plan to change the rate.", planId);
        }
        this.store.deletePlan(planId);
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("deleted", true);
        changes.put("effectiveFrom", plan.effectiveFrom().toString());
        final CommandProcessingResultBuilder result = new CommandProcessingResultBuilder().withCommandId(command.commandId())
                .withEntityId(planId).with(changes);
        return plan.productId() != null ? result.withProductId(plan.productId()).build() : result.withSavingsId(plan.savingsId()).build();
    }

    // ---- reads ---------------------------------------------------------------------------------------------------

    public record TierView(BigDecimal fromBalance, BigDecimal rate) {
    }

    public record PlanView(Long id, String scope, Long productId, Long savingsId, LocalDate effectiveFrom, String status, String kind,
            BigDecimal rate, String tierMethod, List<TierView> tiers, Long indexId, String indexCode, BigDecimal margin, BigDecimal floor,
            BigDecimal cap, String note, String createdBy, LocalDateTime createdAt) {
    }

    public record ProductPlans(Long productId, String productName, String currencyCode, BigDecimal nominalRate, boolean dailyBalance,
            long accountsFollowing, List<PlanView> plans) {
    }

    public record Preview(LocalDate date, BigDecimal balance, String source, Long planId, BigDecimal annualRate) {
    }

    public record AccountPlans(Long savingsId, String accountNo, Long productId, String currencyCode, BigDecimal nominalRate,
            boolean dailyBalance, String followingToday, Long planInForceId, List<PlanView> accountPlans, List<PlanView> productPlans,
            Preview preview) {
    }

    public ProductPlans productPlans(final Long productId) {
        final PricingStore.Product product = this.store.product(productId)
                .orElseThrow(() -> new CreditArrangementNotFoundException("savingsproduct", productId));
        return new ProductPlans(product.id(), product.name(), product.currencyCode(), plain(product.nominalRate()),
                product.interestCalculationType() == DAILY_BALANCE, this.store.accountsFollowing(productId),
                views(this.store.productPlans(productId)));
    }

    public PlanView plan(final Long planId) {
        final PricingStore.StoredPlan plan = this.store.plan(planId)
                .orElseThrow(() -> new CreditArrangementNotFoundException(RESOURCE, planId));
        final List<PricingStore.StoredPlan> siblings = plan.productId() != null ? this.store.productPlans(plan.productId())
                : this.store.accountPlans(plan.savingsId());
        return views(siblings).stream().filter(v -> v.id().equals(planId)).findFirst().orElseThrow();
    }

    public AccountPlans accountPlans(final Long savingsId, final BigDecimal balance, final LocalDate on) {
        final PricingStore.Account account = this.store.account(savingsId)
                .orElseThrow(() -> new CreditArrangementNotFoundException("savingsaccount", savingsId));
        final LocalDate today = DateUtils.getBusinessLocalDate();
        final List<PlanView> own = views(this.store.accountPlans(savingsId));
        final List<PlanView> product = views(this.store.productPlans(account.productId()));
        final RatePlanMath math = account.depositType() == 100 ? this.plans.math(savingsId) : null;
        final RatePlanMath.Plan inForce = math == null ? null : math.inForce(today);
        final String following = inForce == null || RatePlanMath.NOMINAL.equals(inForce.kind()) ? "NOMINAL"
                : own.stream().anyMatch(p -> p.id().equals(inForce.id())) ? "ACCOUNT" : "PRODUCT";
        Preview preview = null;
        if (balance != null) {
            final LocalDate day = on == null ? today : on;
            final RatePlanMath.Plan plan = math == null ? null : math.inForce(day);
            final BigDecimal rate = math == null ? null : math.annualRate(day, balance);
            preview = rate == null
                    ? new Preview(day, plain(balance), "NOMINAL", plan == null ? null : plan.id(), plain(account.nominalRate()))
                    : new Preview(day, plain(balance), own.stream().anyMatch(p -> p.id().equals(plan.id())) ? "ACCOUNT" : "PRODUCT",
                            plan.id(), plain(rate.setScale(6, java.math.RoundingMode.HALF_EVEN)));
        }
        return new AccountPlans(account.id(), account.accountNo(), account.productId(), account.currencyCode(),
                plain(account.nominalRate()), account.interestCalculationType() == DAILY_BALANCE, following,
                inForce == null ? null : inForce.id(), own, product, preview);
    }

    private static List<PlanView> views(final List<PricingStore.StoredPlan> plans) {
        final LocalDate today = DateUtils.getBusinessLocalDate();
        Long current = null;
        for (final PricingStore.StoredPlan plan : plans) {
            if (!plan.effectiveFrom().isAfter(today)) {
                current = plan.id();
            }
        }
        final List<PlanView> views = new ArrayList<>();
        for (final PricingStore.StoredPlan p : plans) {
            final String status = p.effectiveFrom().isAfter(today) ? "FUTURE" : p.id().equals(current) ? "IN_FORCE" : "SUPERSEDED";
            views.add(new PlanView(p.id(), p.productId() != null ? "PRODUCT" : "ACCOUNT", p.productId(), p.savingsId(), p.effectiveFrom(),
                    status, p.kind(), plain(p.rate()), p.tierMethod(),
                    p.tiers().stream().map(t -> new TierView(plain(t.fromBalance()), plain(t.rate()))).toList(), p.indexId(), p.indexCode(),
                    plain(p.margin()), plain(p.floor()), plain(p.cap()), p.note(), p.createdBy(), p.createdAt()));
        }
        return views;
    }

    // ---- validation ----------------------------------------------------------------------------------------------

    private String requireEligibleOwner(final Long productId, final Long savingsId) {
        if (productId != null) {
            this.store.lockProduct(productId);
            final PricingStore.Product product = this.store.product(productId)
                    .orElseThrow(() -> new CreditArrangementNotFoundException("savingsproduct", productId));
            if (product.depositType() != 100) {
                throw new GeneralPlatformDomainRuleException("error.msg.savingsrateplan.product.not.eligible",
                        "Savings product " + product.name() + " is a deposit product: rate plans go on savings products.", productId);
            }
            if (product.interestCalculationType() != DAILY_BALANCE) {
                throw new GeneralPlatformDomainRuleException("error.msg.savingsrateplan.not.daily.balance",
                        "Savings product " + product.name()
                                + " computes interest on the average daily balance: rate plans work on the daily balance method.",
                        productId);
            }
            return "Savings product " + product.name();
        }
        this.store.lockSavings(savingsId);
        final PricingStore.Account account = this.store.account(savingsId)
                .orElseThrow(() -> new CreditArrangementNotFoundException("savingsaccount", savingsId));
        if (account.depositType() != 100 || account.status() > 300) {
            throw new GeneralPlatformDomainRuleException("error.msg.savingsrateplan.account.not.eligible",
                    "Savings account " + account.accountNo() + " is not an open savings account: rate plans go on open savings accounts.",
                    savingsId);
        }
        if (account.interestCalculationType() != DAILY_BALANCE) {
            throw new GeneralPlatformDomainRuleException("error.msg.savingsrateplan.not.daily.balance", "Savings account "
                    + account.accountNo() + " computes interest on the average daily balance: rate plans work on the daily balance method.",
                    savingsId);
        }
        return "Savings account " + account.accountNo();
    }

    private static void refuseOthers(final JsonElement element, final String kind, final List<ApiParameterError> errors) {
        final Map<String, Set<String>> belongs = Map.of("rate", Set.of(RatePlanMath.FLAT), "tierMethod", Set.of(RatePlanMath.TIERED),
                "tiers", Set.of(RatePlanMath.TIERED), "indexId", Set.of(RatePlanMath.INDEXED), "indexCode", Set.of(RatePlanMath.INDEXED),
                "margin", Set.of(RatePlanMath.INDEXED), "floor", Set.of(RatePlanMath.INDEXED), "cap", Set.of(RatePlanMath.INDEXED));
        belongs.entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(e -> {
            if (has(element, e.getKey()) && !e.getValue().contains(kind)) {
                errors.add(fail(RESOURCE, e.getKey(), "not.for.kind", "Not part of a " + kind + " plan.", null));
            }
        });
    }

    /** A rate in percent: 0 to 100 (or -100 to 100 when it may be negative), at most 6 decimals. */
    private static BigDecimal percent(final JsonElement element, final String name, final boolean required, final boolean signed,
            final List<ApiParameterError> errors) {
        if (!has(element, name)) {
            if (required) {
                errors.add(fail(RESOURCE, name, "required", "A yearly rate in percent.", null));
            }
            return null;
        }
        final BigDecimal value = number(element, name);
        final BigDecimal low = signed ? HUNDRED.negate() : BigDecimal.ZERO;
        if (value == null || value.compareTo(low) < 0 || value.compareTo(HUNDRED) > 0 || value.stripTrailingZeros().scale() > 6) {
            errors.add(fail(RESOURCE, name, "invalid", "A yearly rate in percent, from " + low + " to 100, at most 6 decimals.",
                    text(element, name)));
            return null;
        }
        return value;
    }

    private static List<RatePlanMath.Tier> tiers(final JsonElement element, final List<ApiParameterError> errors) {
        if (!has(element, "tiers") || !element.getAsJsonObject().get("tiers").isJsonArray()) {
            errors.add(fail(RESOURCE, "tiers", "required", "A list of { fromBalance, rate }, the first from 0.", null));
            return List.of();
        }
        final JsonArray array = element.getAsJsonObject().getAsJsonArray("tiers");
        if (array.isEmpty() || array.size() > MAX_TIERS) {
            errors.add(fail(RESOURCE, "tiers", "count", "From 1 to " + MAX_TIERS + " tiers.", array.size()));
            return List.of();
        }
        final List<RatePlanMath.Tier> tiers = new ArrayList<>();
        BigDecimal previous = null;
        for (int i = 0; i < array.size(); i++) {
            final JsonElement item = array.get(i);
            final String at = "tiers[" + i + "]";
            if (!item.isJsonObject()) {
                errors.add(fail(RESOURCE, at, "invalid", "An object { fromBalance, rate }.", null));
                continue;
            }
            final JsonObject tier = item.getAsJsonObject();
            for (final String key : tier.keySet()) {
                if (!"fromBalance".equals(key) && !"rate".equals(key)) {
                    errors.add(fail(RESOURCE, at + "." + key, "unsupported", "A tier has only fromBalance and rate.", null));
                }
            }
            final BigDecimal from = number(item, "fromBalance");
            final BigDecimal rate = number(item, "rate");
            if (from == null || from.signum() < 0 || from.compareTo(MAX_BALANCE) >= 0) {
                errors.add(fail(RESOURCE, at + ".fromBalance", "invalid", "A balance from 0.", text(item, "fromBalance")));
                continue;
            }
            if (i == 0 && from.signum() != 0) {
                errors.add(fail(RESOURCE, at + ".fromBalance", "first.not.zero", "The first tier starts at 0, so every balance has a rate.",
                        from));
            }
            if (previous != null && from.compareTo(previous) <= 0) {
                errors.add(fail(RESOURCE, at + ".fromBalance", "not.ascending", "Each tier starts above the one before.", from));
            }
            if (rate == null || rate.signum() < 0 || rate.compareTo(HUNDRED) > 0 || rate.stripTrailingZeros().scale() > 6) {
                errors.add(fail(RESOURCE, at + ".rate", "invalid", "A yearly rate in percent, from 0 to 100, at most 6 decimals.",
                        text(item, "rate")));
                continue;
            }
            previous = from;
            tiers.add(new RatePlanMath.Tier(from, rate));
        }
        return tiers;
    }

    private Long index(final JsonElement element, final List<ApiParameterError> errors) {
        final Long indexId = whole(element, "indexId");
        final String code = text(element, "indexCode");
        if (indexId == null && code == null) {
            errors.add(fail(RESOURCE, "indexId", "required", "The index the rate follows: indexId or indexCode.", null));
            return null;
        }
        final java.util.Optional<PricingStore.Index> index = indexId != null ? this.store.index(indexId) : this.store.indexByCode(code);
        if (index.isEmpty()) {
            errors.add(fail(RESOURCE, indexId != null ? "indexId" : "indexCode", "not.found", "No such interest index.",
                    indexId != null ? indexId : code));
            return null;
        }
        return index.get().id();
    }

    static String note(final JsonElement element, final List<ApiParameterError> errors) {
        final String note = text(element, "note");
        if (note != null && note.length() > 500) {
            errors.add(fail(RESOURCE, "note", "too.long", "At most 500 characters.", note.length()));
        }
        return note;
    }

    static BigDecimal plain(final BigDecimal value) {
        return value == null ? null : new BigDecimal(value.stripTrailingZeros().toPlainString());
    }
}
