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

import static org.apache.fineract.accounting.fx.FxJson.date;
import static org.apache.fineract.accounting.fx.FxJson.fail;
import static org.apache.fineract.accounting.fx.FxJson.has;
import static org.apache.fineract.accounting.fx.FxJson.number;
import static org.apache.fineract.accounting.fx.FxJson.text;
import static org.apache.fineract.accounting.fx.FxJson.throwIf;
import static org.apache.fineract.accounting.fx.FxJson.upper;
import static org.apache.fineract.accounting.fx.FxJson.whole;

import com.google.gson.JsonElement;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.accounting.glaccount.domain.GLAccount;
import org.apache.fineract.accounting.glaccount.domain.GLAccountRepositoryWrapper;
import org.apache.fineract.accounting.moneymarket.service.MoneyMarketStore;
import org.apache.fineract.accounting.moneymarket.service.MoneyMarketStore.CounterpartyData;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResultBuilder;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.infrastructure.security.service.OfficeScope;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.organisation.teller.transfer.service.CashTransferJournal;
import org.apache.fineract.organisation.teller.transfer.service.CashTransferJournal.Line;
import org.apache.fineract.useradministration.domain.AppUser;
import org.springframework.stereotype.Service;

/**
 * Forex deals (row 167): the treasury buys one currency from a counterparty and sells it another, at a rate agreed by
 * hand, for value on a date. A dealer captures the ticket, someone else verifies it against the counterparty's
 * confirmation, and it settles on or after its value date.
 *
 * <p>
 * Settlement posts two balanced transactions in the deal's office, one per currency: the currency bought is debited to
 * the account it is received into (a nostro) and credited to that currency's FX position account; the currency sold is
 * debited to its FX position account and credited to the account it is paid from. The position accounts carry the deal
 * into revaluation, which is where its profit or loss against the accounting rates shows.
 *
 * <p>
 * A rate further from the mid rate in force than the configured tolerance ({@value FxSettings#RATE_TOLERANCE}) needs a
 * reason, and the ticket is marked off-market for whoever verifies it.
 */
@Service
@RequiredArgsConstructor
public class FxDealService {

    private static final String RESOURCE = "fxdeal";
    private static final Set<String> CAPTURE_PARAMS = Set.of("counterpartyId", "officeId", "dealType", "boughtCurrency", "boughtAmount",
            "soldCurrency", "soldAmount", "rate", "tradeDate", "valueDate", "receiveAccountId", "payAccountId", "offMarketReason", "note",
            "locale", "dateFormat");
    private static final Set<String> CANCEL_PARAMS = Set.of("reason");
    private static final BigDecimal MAX_AMOUNT = new BigDecimal("1E13");
    private static final BigDecimal MAX_RATE = new BigDecimal("1E9");
    private static final int RATE_DECIMALS = 10;

    /** What open deals will receive and pay in one currency, in all and per value date. */
    public record CurrencyPosition(String currencyCode, BigDecimal toReceive, BigDecimal toPay, BigDecimal net, List<DateRow> byValueDate) {
    }

    public record DateRow(LocalDate valueDate, BigDecimal toReceive, BigDecimal toPay, BigDecimal net) {
    }

    public record Positions(int openDeals, List<CurrencyPosition> currencies) {
    }

    private final FxDealStore store;
    private final FxStore fxStore;
    private final FxRateService rates;
    private final FxSettings settings;
    private final MoneyMarketStore moneyMarketStore;
    private final CashTransferJournal journal;
    private final GLAccountRepositoryWrapper glAccountRepositoryWrapper;
    private final OfficeScope officeScope;
    private final FromJsonHelper fromJsonHelper;
    private final PlatformSecurityContext context;

    public List<FxDealStore.DealData> list(final FxDealStore.DealFilter filter, final int limit) {
        this.context.authenticatedUser().validateHasReadPermission("FXDEAL");
        return this.store.deals(filter, this.officeScope.pattern(), limit);
    }

    public FxDealStore.DealData one(final Long id) {
        this.context.authenticatedUser().validateHasReadPermission("FXDEAL");
        return this.store.deal(id, this.officeScope.pattern()).orElseThrow(() -> new FxNotFoundException(RESOURCE, id));
    }

    /** What the open (captured and verified) deals will receive and pay, per currency and value date. */
    public Positions positions() {
        this.context.authenticatedUser().validateHasReadPermission("FXDEAL");
        final List<FxDealStore.DealData> open = this.store.openDeals(this.officeScope.pattern());
        final Map<String, Map<LocalDate, BigDecimal[]>> byCurrency = new TreeMap<>();
        for (final FxDealStore.DealData d : open) {
            add(byCurrency, d.boughtCurrency(), d.valueDate(), 0, d.boughtAmount());
            add(byCurrency, d.soldCurrency(), d.valueDate(), 1, d.soldAmount());
        }
        final List<CurrencyPosition> currencies = new ArrayList<>();
        byCurrency.forEach((currency, dates) -> {
            BigDecimal receive = BigDecimal.ZERO;
            BigDecimal pay = BigDecimal.ZERO;
            final List<DateRow> rows = new ArrayList<>();
            for (final Map.Entry<LocalDate, BigDecimal[]> e : dates.entrySet()) {
                receive = receive.add(e.getValue()[0]);
                pay = pay.add(e.getValue()[1]);
                rows.add(new DateRow(e.getKey(), e.getValue()[0], e.getValue()[1], e.getValue()[0].subtract(e.getValue()[1])));
            }
            currencies.add(new CurrencyPosition(currency, receive, pay, receive.subtract(pay), rows));
        });
        return new Positions(open.size(), currencies);
    }

    /** Adds an amount to what a currency receives (side 0) or pays (side 1) on a value date. */
    private static void add(final Map<String, Map<LocalDate, BigDecimal[]>> byCurrency, final String currency, final LocalDate valueDate,
            final int side, final BigDecimal amount) {
        final BigDecimal[] row = byCurrency.computeIfAbsent(currency, c -> new TreeMap<>()).computeIfAbsent(valueDate,
                v -> new BigDecimal[] { BigDecimal.ZERO, BigDecimal.ZERO });
        row[side] = row[side].add(amount);
    }

    public CommandProcessingResult capture(final JsonCommand command) {
        final JsonElement element = FxJson.parse(this.fromJsonHelper, command.json(), CAPTURE_PARAMS);
        final AppUser user = this.context.authenticatedUser();
        final LocalDate businessDate = DateUtils.getBusinessLocalDate();
        final List<ApiParameterError> errors = new ArrayList<>();
        final Long counterpartyId = whole(element, "counterpartyId");
        final Long officeId = has(element, "officeId") ? whole(element, "officeId") : user.getOffice().getId();
        final String dealType = upper(element, "dealType");
        final String bought = upper(element, "boughtCurrency");
        final String sold = upper(element, "soldCurrency");
        final BigDecimal boughtGiven = number(element, "boughtAmount");
        final BigDecimal soldGiven = number(element, "soldAmount");
        final BigDecimal rate = number(element, "rate");
        final LocalDate tradeDate = has(element, "tradeDate") ? date(element, "tradeDate") : businessDate;
        final LocalDate valueDate = date(element, "valueDate");
        final Long receiveId = whole(element, "receiveAccountId");
        final Long payId = whole(element, "payAccountId");
        final String offMarketReason = text(element, "offMarketReason");
        final String note = text(element, "note");
        if (counterpartyId == null) {
            errors.add(fail(RESOURCE, "counterpartyId", "required", "The counterparty (a money market counterparty).", null));
        }
        if (officeId == null) {
            errors.add(fail(RESOURCE, "officeId", "invalid", "The office the deal is booked in.", text(element, "officeId")));
        }
        if (dealType == null || !FxDealRules.DEAL_TYPES.contains(dealType)) {
            errors.add(fail(RESOURCE, "dealType", "invalid", "SPOT or FORWARD.", dealType));
        }
        if (bought == null) {
            errors.add(fail(RESOURCE, "boughtCurrency", "required", "The currency the bank buys (receives).", null));
        }
        if (sold == null) {
            errors.add(fail(RESOURCE, "soldCurrency", "required", "The currency the bank sells (pays).", null));
        }
        if (has(element, "boughtAmount") == has(element, "soldAmount")) {
            errors.add(fail(RESOURCE, "boughtAmount", "one.of", "Give either boughtAmount or soldAmount; the other follows from the rate.",
                    null));
        } else if (has(element, "boughtAmount") && boughtGiven == null || has(element, "soldAmount") && soldGiven == null) {
            errors.add(fail(RESOURCE, has(element, "boughtAmount") ? "boughtAmount" : "soldAmount", "invalid", "A number.", null));
        }
        if (rate == null || rate.signum() <= 0 || rate.compareTo(MAX_RATE) >= 0 || rate.stripTrailingZeros().scale() > RATE_DECIMALS) {
            errors.add(fail(RESOURCE, "rate", "invalid", "The agreed rate, quoted like the bank's rate for the pair (1 base = rate quote): "
                    + "above 0, at most " + RATE_DECIMALS + " decimals.", text(element, "rate")));
        }
        if (tradeDate == null || tradeDate.isAfter(businessDate)) {
            errors.add(
                    fail(RESOURCE, "tradeDate", "invalid", "The trade date: on or before the business date.", text(element, "tradeDate")));
        }
        if (valueDate == null) {
            errors.add(fail(RESOURCE, "valueDate", "required", "The date the deal settles.", text(element, "valueDate")));
        } else if (tradeDate != null && valueDate.isBefore(tradeDate)) {
            errors.add(fail(RESOURCE, "valueDate", "before.trade", "On or after the trade date.", text(element, "valueDate")));
        } else if (tradeDate != null && dealType != null && FxDealRules.DEAL_TYPES.contains(dealType)
                && !FxDealRules.valueDateFits(dealType, tradeDate, valueDate)) {
            errors.add(fail(RESOURCE, "valueDate", "deal.type", FxDealRules.SPOT.equals(dealType)
                    ? "A spot deal settles at most " + FxDealRules.SPOT_DAYS + " days after it is traded: capture a forward deal."
                    : "A forward deal settles more than " + FxDealRules.SPOT_DAYS + " days after it is traded: capture a spot deal.",
                    text(element, "valueDate")));
        }
        if (receiveId == null) {
            errors.add(fail(RESOURCE, "receiveAccountId", "required", "The GL account the bought currency is received into.", null));
        }
        if (payId == null) {
            errors.add(fail(RESOURCE, "payAccountId", "required", "The GL account the sold currency is paid from.", null));
        }
        if (offMarketReason != null && offMarketReason.length() > 500) {
            errors.add(fail(RESOURCE, "offMarketReason", "too.long", "At most 500 characters.", null));
        }
        if (note != null && note.length() > 500) {
            errors.add(fail(RESOURCE, "note", "too.long", "At most 500 characters.", null));
        }
        throwIf(errors);
        if (bought.equals(sold)) {
            throw new GeneralPlatformDomainRuleException("error.msg.fxdeal.same.currency",
                    "A forex deal buys one currency and sells another.");
        }
        if (!this.store.officeExists(officeId) || !this.officeScope.sees(officeId)) {
            throw new FxNotFoundException("office", officeId);
        }
        final CounterpartyData counterparty = activeCounterparty(counterpartyId);
        final int boughtDecimals = decimals(bought);
        final int soldDecimals = decimals(sold);
        final BigDecimal given = boughtGiven != null ? boughtGiven : soldGiven;
        final int givenDecimals = boughtGiven != null ? boughtDecimals : soldDecimals;
        if (given.signum() <= 0 || given.compareTo(MAX_AMOUNT) >= 0 || given.stripTrailingZeros().scale() > givenDecimals) {
            throw new GeneralPlatformDomainRuleException("error.msg.fxdeal.amount.invalid",
                    "An amount above 0 with at most " + givenDecimals + " decimals.", given);
        }
        final FxRateService.Pair pair = this.rates.pairNow(bought, sold)
                .orElseThrow(() -> new GeneralPlatformDomainRuleException("error.msg.fxdeal.no.rate", "Set up an exchange rate between "
                        + bought + " and " + sold + " first: the deal's rate is quoted like it and checked against its mid rate.", bought,
                        sold));
        final boolean boughtIsBase = pair.fromIsBase();
        final BigDecimal boughtAmount = boughtGiven != null ? boughtGiven.setScale(boughtDecimals)
                : FxDealRules.counterAmount(!boughtIsBase, soldGiven, rate, boughtDecimals);
        final BigDecimal soldAmount = soldGiven != null ? soldGiven.setScale(soldDecimals)
                : FxDealRules.counterAmount(boughtIsBase, boughtGiven, rate, soldDecimals);
        if (boughtAmount.signum() <= 0 || soldAmount.signum() <= 0) {
            throw new GeneralPlatformDomainRuleException("error.msg.fxdeal.too.small", "At that rate the other side comes to nothing.",
                    given);
        }
        final BigDecimal mid = pair.rate().midRate();
        final BigDecimal deviation = FxDealRules.deviationPercent(rate, mid);
        final BigDecimal tolerance = this.settings.rateTolerancePercent().orElse(null);
        final boolean offMarket = !FxDealRules.withinTolerance(deviation, tolerance);
        if (offMarket && offMarketReason == null) {
            throw new GeneralPlatformDomainRuleException("error.msg.fxdeal.off.market",
                    "The rate is " + deviation.stripTrailingZeros().toPlainString() + "% from the mid rate of "
                            + mid.stripTrailingZeros().toPlainString() + ", beyond " + tolerance.toPlainString()
                            + "%: give offMarketReason, and the ticket is marked off-market for whoever verifies it.",
                    deviation, tolerance);
        }
        if (receiveId.equals(payId)) {
            throw new GeneralPlatformDomainRuleException("error.msg.fxdeal.same.account",
                    "The bought currency is received into one account and the sold currency paid from another.");
        }
        nostro(receiveId, bought);
        nostro(payId, sold);
        final Long id = this.store.insertDeal(new FxDealStore.NewDeal(counterparty.id(), officeId, dealType, bought, boughtAmount, sold,
                soldAmount, pair.rate().baseCurrency(), pair.rate().quoteCurrency(), rate, pair.rate().id(), mid, deviation, offMarket,
                offMarket ? offMarketReason : null, tradeDate, valueDate, receiveId, payId, note, user.getId(),
                DateUtils.getLocalDateTimeOfTenant()));
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("reference", FxDealStore.reference(id));
        changes.put("status", FxDealRules.CAPTURED);
        changes.put("boughtAmount", boughtAmount);
        changes.put("soldAmount", soldAmount);
        changes.put("pair", pair.rate().baseCurrency() + "/" + pair.rate().quoteCurrency());
        changes.put("marketMidRate", mid);
        changes.put("deviationPercent", deviation);
        changes.put("offMarket", offMarket);
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(id).withOfficeId(officeId)
                .withResourceIdAsString(FxDealStore.reference(id)).with(changes).build();
    }

    /** A second person confirms the ticket against the counterparty's confirmation. */
    public CommandProcessingResult verify(final JsonCommand command) {
        final AppUser user = this.context.authenticatedUser();
        final FxDealStore.DealData deal = lockedDeal(command.entityId(), FxDealRules.VERIFIED);
        if (user.getId().equals(deal.capturedById())) {
            throw new GeneralPlatformDomainRuleException("error.msg.fxdeal.verify.own",
                    "A deal is verified by someone other than the dealer who captured it.", deal.id());
        }
        activeCounterparty(deal.counterpartyId());
        this.store.verifyDeal(deal.id(), user.getId(), DateUtils.getLocalDateTimeOfTenant());
        return result(command, deal, FxDealRules.VERIFIED, Map.of());
    }

    /** Moves both currencies on or after the value date, through each currency's FX position account. */
    public CommandProcessingResult settle(final JsonCommand command) {
        final AppUser user = this.context.authenticatedUser();
        final FxDealStore.DealData deal = lockedDeal(command.entityId(), FxDealRules.SETTLED);
        final LocalDate today = DateUtils.getBusinessLocalDate();
        if (today.isBefore(deal.valueDate())) {
            throw new GeneralPlatformDomainRuleException("error.msg.fxdeal.settle.before.value",
                    "The deal settles on its value date, " + deal.valueDate() + ".", deal.id(), deal.valueDate());
        }
        final GLAccount receive = nostro(deal.receiveAccountId(), deal.boughtCurrency());
        final GLAccount pay = nostro(deal.payAccountId(), deal.soldCurrency());
        final GLAccount boughtPosition = glOf(position(deal.boughtCurrency()));
        final GLAccount soldPosition = glOf(position(deal.soldCurrency()));
        final String description = "Forex deal " + deal.reference() + " with " + deal.counterpartyName() + ": bought "
                + deal.boughtAmount().toPlainString() + " " + deal.boughtCurrency() + ", sold " + deal.soldAmount().toPlainString() + " "
                + deal.soldCurrency() + " at " + deal.rate().stripTrailingZeros().toPlainString();
        this.journal.post("FXD" + deal.id() + "B", deal.officeId(), deal.valueDate(), deal.boughtCurrency(), description, deal.reference(),
                List.of(Line.debit(receive, deal.boughtAmount()), Line.credit(boughtPosition, deal.boughtAmount())));
        this.journal.post("FXD" + deal.id() + "S", deal.officeId(), deal.valueDate(), deal.soldCurrency(), description, deal.reference(),
                List.of(Line.debit(soldPosition, deal.soldAmount()), Line.credit(pay, deal.soldAmount())));
        this.store.settleDeal(deal.id(), user.getId(), DateUtils.getLocalDateTimeOfTenant());
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("boughtTransactionId", "FXD" + deal.id() + "B");
        changes.put("soldTransactionId", "FXD" + deal.id() + "S");
        return result(command, deal, FxDealRules.SETTLED, changes);
    }

    public CommandProcessingResult cancel(final JsonCommand command) {
        final JsonElement element = FxJson.parse(this.fromJsonHelper, command.json(), CANCEL_PARAMS);
        final String reason = text(element, "reason");
        if (reason == null || reason.length() > 500) {
            throwIf(List.of(fail(RESOURCE, "reason", reason == null ? "required" : "too.long",
                    "Why it is cancelled: at most 500 characters.", null)));
        }
        final AppUser user = this.context.authenticatedUser();
        final FxDealStore.DealData deal = lockedDeal(command.entityId(), FxDealRules.CANCELLED);
        this.store.cancelDeal(deal.id(), reason, user.getId(), DateUtils.getLocalDateTimeOfTenant());
        return result(command, deal, FxDealRules.CANCELLED, Map.of());
    }

    private FxDealStore.DealData lockedDeal(final Long id, final String to) {
        final FxDealStore.DealData deal = this.store.lockDeal(id, this.officeScope.pattern())
                .orElseThrow(() -> new FxNotFoundException(RESOURCE, id));
        if (!FxDealRules.canMove(deal.status(), to)) {
            throw new GeneralPlatformDomainRuleException("error.msg.fxdeal.status",
                    "A " + deal.status().toLowerCase(Locale.ROOT) + " deal cannot be " + to.toLowerCase(Locale.ROOT) + ".", deal.id(),
                    deal.status());
        }
        return deal;
    }

    private CounterpartyData activeCounterparty(final Long id) {
        final CounterpartyData counterparty = this.moneyMarketStore.counterparty(id)
                .orElseThrow(() -> new FxNotFoundException("counterparty", id));
        if (!counterparty.active()) {
            throw new GeneralPlatformDomainRuleException("error.msg.mmcounterparty.inactive",
                    "The treasury no longer deals with " + counterparty.name() + ".", id);
        }
        return counterparty;
    }

    /**
     * An account the deal receives into or pays from: a usable asset account, bound to the currency if bound at all.
     */
    private GLAccount nostro(final Long glId, final String currency) {
        final GLAccount account = this.journal.bankAccount(glId);
        final FxStore.GlFacts gl = this.fxStore.gl(glId).orElseThrow();
        if (gl.currencyCode() != null && !gl.currencyCode().equals(currency)) {
            throw new GeneralPlatformDomainRuleException("error.msg.fxdeal.account.currency",
                    "GL account " + gl.glCode() + " is bound to " + gl.currencyCode() + ", not " + currency + ".", glId);
        }
        if (!this.fxStore.positionCurrenciesOf(glId).isEmpty()) {
            throw new GeneralPlatformDomainRuleException("error.msg.fxdeal.account.position",
                    "GL account " + gl.glCode() + " is an FX position account: name the nostro the money moves through.", glId);
        }
        return account;
    }

    private Long position(final String currency) {
        final Long glId = this.fxStore.positionGl(currency)
                .orElseThrow(() -> new GeneralPlatformDomainRuleException("error.msg.fxdeal.no.position.account",
                        "Set the FX position account for " + currency + " first.", currency));
        FxRateService.requirePostable(this.fxStore.gl(glId).orElseThrow(), "the " + currency + " FX position");
        return glId;
    }

    private GLAccount glOf(final Long glId) {
        return this.glAccountRepositoryWrapper.findOneWithNotFoundDetection(glId);
    }

    private int decimals(final String currency) {
        return this.fxStore.currencyDecimals(currency)
                .orElseThrow(() -> new GeneralPlatformDomainRuleException("error.msg.fxdeal.currency.not.in.use",
                        currency + " is not a currency the organisation uses.", currency));
    }

    private static CommandProcessingResult result(final JsonCommand command, final FxDealStore.DealData deal, final String status,
            final Map<String, Object> extra) {
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("reference", deal.reference());
        changes.put("status", status);
        changes.putAll(extra);
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(deal.id()).withOfficeId(deal.officeId())
                .withResourceIdAsString(deal.reference()).with(changes).build();
    }
}
