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
import static org.apache.fineract.accounting.fx.FxJson.whole;

import com.google.gson.JsonElement;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.accounting.glaccount.domain.GLAccount;
import org.apache.fineract.accounting.glaccount.domain.GLAccountRepository;
import org.apache.fineract.accounting.journalentry.domain.JournalEntry;
import org.apache.fineract.accounting.journalentry.domain.JournalEntryRepository;
import org.apache.fineract.accounting.journalentry.domain.JournalEntryType;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResultBuilder;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.organisation.office.domain.Office;
import org.apache.fineract.organisation.office.domain.OfficeRepositoryWrapper;
import org.apache.fineract.portfolio.savings.SavingsTransactionBooleanValues;
import org.apache.fineract.portfolio.savings.domain.SavingsAccount;
import org.apache.fineract.portfolio.savings.domain.SavingsAccountAssembler;
import org.apache.fineract.portfolio.savings.domain.SavingsAccountTransaction;
import org.apache.fineract.portfolio.savings.mandate.service.SavingsSignatures;
import org.apache.fineract.portfolio.savings.service.SavingsAccountDomainService;
import org.springframework.stereotype.Service;

/**
 * Converting money between two savings accounts in different currencies at the bank's buy or sell rate. The account
 * paid from is debited and the account paid to is credited as an account transfer, each in its own currency; when the
 * products keep books, each currency is then moved between the liability transfer account (which an account transfer
 * passes through) and that currency's FX position account, and the spread (what the customer received less than at the
 * mid rate) is credited to FX spread income.
 */
@Service
@RequiredArgsConstructor
public class FxConversionService {

    private static final String RESOURCE = "fxconversion";
    private static final Set<String> PARAMS = Set.of("fromSavingsId", "toSavingsId", "amount", "toAmount", "rateId", "note", "signedBy",
            "locale");
    private static final BigDecimal MAX_AMOUNT = new BigDecimal("1E13");
    private static final int NONE = 1;

    private final FxStore store;
    private final FxRateService rates;
    private final FxSettings settings;
    private final FromJsonHelper fromJsonHelper;
    private final PlatformSecurityContext context;
    private final SavingsAccountAssembler savingsAccountAssembler;
    private final SavingsAccountDomainService savingsAccountDomainService;
    private final OfficeRepositoryWrapper officeRepository;
    private final GLAccountRepository glAccountRepository;
    private final JournalEntryRepository journalEntryRepository;

    /** What a conversion would pay now, without making it. */
    public record Quote(String fromCurrency, String toCurrency, String side, BigDecimal rate, BigDecimal midRate, BigDecimal fromAmount,
            BigDecimal toAmount, BigDecimal midToAmount, BigDecimal spread, Long rateId, LocalDateTime rateEffectiveAt, String pair) {
    }

    public Quote quote(final String fromCurrency, final String toCurrency, final BigDecimal amount, final BigDecimal toAmount) {
        return quote(fromCurrency, toCurrency, amount, toAmount, null);
    }

    /**
     * What a conversion pays: at the bank's buy or sell rate in force, or at {@code overrideRate} when one is given
     * (quoted like the pair, base to quote). The spread is measured against the mid rate in force either way.
     */
    public Quote quote(final String fromCurrency, final String toCurrency, final BigDecimal amount, final BigDecimal toAmount,
            final BigDecimal overrideRate) {
        if (fromCurrency == null || toCurrency == null || fromCurrency.equals(toCurrency)) {
            throw new GeneralPlatformDomainRuleException("error.msg.fxconversion.currencies", "Name two different currencies.");
        }
        if ((amount == null) == (toAmount == null)) {
            throw new GeneralPlatformDomainRuleException("error.msg.fxconversion.amount",
                    "Give either the amount paid or the amount " + "received (toAmount), not both.");
        }
        final int fromDecimals = decimals(fromCurrency);
        final int toDecimals = decimals(toCurrency);
        final BigDecimal given = amount != null ? amount : toAmount;
        if (given.signum() <= 0 || given.compareTo(MAX_AMOUNT) >= 0
                || given.stripTrailingZeros().scale() > (amount != null ? fromDecimals : toDecimals)) {
            throw new GeneralPlatformDomainRuleException("error.msg.fxconversion.amount.invalid",
                    "An amount above 0 with at most " + (amount != null ? fromDecimals : toDecimals) + " decimals.", given);
        }
        final FxRateService.Pair pair = this.rates.pairNow(fromCurrency, toCurrency)
                .orElseThrow(() -> new GeneralPlatformDomainRuleException("error.msg.fxconversion.no.rate",
                        "There is no exchange rate " + "between " + fromCurrency + " and " + toCurrency + " in force.", fromCurrency,
                        toCurrency));
        final FxStore.ExchangeRate applied = overrideRate == null ? pair.rate() : at(pair.rate(), overrideRate);
        final FxQuote q = amount != null ? FxQuote.forAmountPaid(pair.fromIsBase(), applied, amount, toDecimals)
                : FxQuote.forAmountReceived(pair.fromIsBase(), applied, toAmount, fromDecimals, toDecimals);
        if (q.toAmount().signum() <= 0) {
            throw new GeneralPlatformDomainRuleException("error.msg.fxconversion.too.small",
                    "That amount converts to nothing in " + toCurrency + ".", amount);
        }
        return new Quote(fromCurrency, toCurrency, q.side(), q.rate(), q.midRate(), q.fromAmount(), q.toAmount(), q.midToAmount(),
                q.spread(), pair.rate().id(), pair.rate().effectiveAt(), pair.rate().baseCurrency() + "/" + pair.rate().quoteCurrency());
    }

    /** The rate in force with one rate for both sides in place of its buy and sell rates; its mid rate is kept. */
    private static FxStore.ExchangeRate at(final FxStore.ExchangeRate r, final BigDecimal rate) {
        return new FxStore.ExchangeRate(r.id(), r.baseCurrency(), r.quoteCurrency(), r.effectiveAt(), rate, rate, r.midRate(), r.source(),
                r.createdBy(), r.createdAt());
    }

    /** The accounts, amount and note of a conversion request, checked. */
    public record Request(Long fromId, Long toId, BigDecimal amount, BigDecimal toAmount, String note) {
    }

    /**
     * What a conversion moves, worked out and checked: the two accounts, the quote and the ledger accounts it posts to.
     */
    public record Prepared(FxStore.SavingsFacts from, FxStore.SavingsFacts to, Quote quote, boolean books, Long positionFrom,
            Long positionTo, Long spreadIncome) {
    }

    public CommandProcessingResult create(final JsonCommand command) {
        final JsonElement element = FxJson.parse(this.fromJsonHelper, command.json(), PARAMS);
        final Request request = request(element);
        final Prepared prepared = prepare(request, null);
        final Long rateId = whole(element, "rateId");
        if (has(element, "rateId") && !prepared.quote().rateId().equals(rateId)) {
            throw new GeneralPlatformDomainRuleException("error.msg.fxconversion.rate.changed",
                    "The rate changed since the quote: quote " + "again.", rateId, prepared.quote().rateId());
        }
        return execute(command, command.commandId(), request, prepared, null);
    }

    /** Reads and checks a conversion request's accounts, amount and note. */
    public Request request(final JsonElement element) {
        final List<ApiParameterError> errors = new ArrayList<>();
        final Long fromId = whole(element, "fromSavingsId");
        final Long toId = whole(element, "toSavingsId");
        if (fromId == null) {
            errors.add(fail(RESOURCE, "fromSavingsId", "required", "The savings account paid from.", text(element, "fromSavingsId")));
        }
        if (toId == null) {
            errors.add(fail(RESOURCE, "toSavingsId", "required", "The savings account paid to.", text(element, "toSavingsId")));
        }
        if (has(element, "amount") == has(element, "toAmount")) {
            errors.add(fail(RESOURCE, "amount", "one.of", "Give either amount (paid) or toAmount (received).", null));
        }
        final BigDecimal amount = number(element, "amount");
        final BigDecimal toAmount = number(element, "toAmount");
        if (has(element, "amount") && amount == null || has(element, "toAmount") && toAmount == null) {
            errors.add(fail(RESOURCE, has(element, "amount") ? "amount" : "toAmount", "invalid", "A number.", null));
        }
        final String note = text(element, "note");
        if (note != null && note.length() > 500) {
            errors.add(fail(RESOURCE, "note", "too.long", "At most 500 characters.", null));
        }
        throwIf(errors);
        if (fromId.equals(toId)) {
            throw new GeneralPlatformDomainRuleException("error.msg.fxconversion.same.account", "Convert between two accounts.");
        }
        return new Request(fromId, toId, amount, toAmount, note);
    }

    /**
     * Works out what a request would move, at the rate in force or at {@code overrideRate}, and checks it can be
     * posted.
     */
    public Prepared prepare(final Request request, final BigDecimal overrideRate) {
        final FxStore.SavingsFacts from = savings(request.fromId());
        final FxStore.SavingsFacts to = savings(request.toId());
        if (from.currencyCode().equals(to.currencyCode())) {
            throw new GeneralPlatformDomainRuleException("error.msg.fxconversion.same.currency",
                    "Both accounts are in " + from.currencyCode() + ": use an account transfer.");
        }
        final Quote quote = quote(from.currencyCode(), to.currencyCode(), request.amount(), request.toAmount(), overrideRate);
        final boolean books = from.accountingType() != NONE;
        if (books != (to.accountingType() != NONE)) {
            throw new GeneralPlatformDomainRuleException("error.msg.fxconversion.mixed.accounting", "One account's product keeps books and "
                    + "the other's doesn't: a conversion between them would leave one currency unbalanced.");
        }
        Long positionFrom = null;
        Long positionTo = null;
        Long spreadIncome = null;
        if (books) {
            if (from.suspenseGlId() == null) {
                throw new GeneralPlatformDomainRuleException("error.msg.fxconversion.no.liability.transfer.account",
                        "Map the liability " + "transfer financial activity account first: savings-to-savings transfers pass through it.");
            }
            positionFrom = position(from.currencyCode());
            positionTo = position(to.currencyCode());
            if (quote.spread().signum() > 0) {
                spreadIncome = this.settings.spreadIncomeGl()
                        .orElseThrow(() -> new GeneralPlatformDomainRuleException("error.msg.fxconversion.no.spread.income.account",
                                "Set the FX spread income account (global configuration " + FxSettings.SPREAD_INCOME_GL + ") first."));
            }
        }
        return new Prepared(from, to, quote, books, positionFrom, positionTo, spreadIncome);
    }

    /**
     * Makes a prepared conversion: the withdrawal and the deposit (with the mandate signatures {@code signatures}
     * carries), the record of it, and its ledger entries. {@code rateOverrideId} names the approved rate override it
     * ran at, if any.
     */
    public CommandProcessingResult execute(final JsonCommand signatures, final Long commandId, final Request request,
            final Prepared prepared, final Long rateOverrideId) {
        final FxStore.SavingsFacts from = prepared.from();
        final FxStore.SavingsFacts to = prepared.to();
        final Quote quote = prepared.quote();
        final Long fromId = request.fromId();
        final Long toId = request.toId();
        final LocalDate date = DateUtils.getBusinessLocalDate();
        final DateTimeFormatter fmt = DateTimeFormatter.ofPattern("yyyy-MM-dd");
        final SavingsAccountTransaction[] made = SavingsSignatures.with(signatures, () -> {
            final SavingsAccount fromAccount = this.savingsAccountAssembler.assembleFrom(fromId, false);
            final SavingsTransactionBooleanValues flags = new SavingsTransactionBooleanValues(true, true,
                    fromAccount.isWithdrawalFeeApplicableForTransfer(), false, false);
            final SavingsAccountTransaction withdrawal = this.savingsAccountDomainService.handleWithdrawal(fromAccount, fmt, date,
                    quote.fromAmount(), null, flags, false);
            final SavingsAccount toAccount = this.savingsAccountAssembler.assembleFrom(toId, false);
            final SavingsAccountTransaction deposit = this.savingsAccountDomainService.handleDeposit(toAccount, fmt, date, quote.toAmount(),
                    null, true, true, false);
            return new SavingsAccountTransaction[] { withdrawal, deposit };
        });
        final BigDecimal spreadBase = spreadInBase(quote, date);
        final Long id = this.store.insertConversion(new FxStore.NewConversion(fromId, toId, from.currencyCode(), to.currencyCode(),
                quote.fromAmount(), quote.toAmount(), quote.side(), quote.rate(), quote.midRate(), quote.midToAmount(), quote.spread(),
                spreadBase, this.settings.baseCurrency().orElse(null), quote.rateId(), made[0].getId(), made[1].getId(), date,
                request.note(), this.context.authenticatedUser().getId(), rateOverrideId));
        final String transactionId = "FXC" + id;
        this.store.setConversionTransaction(id, transactionId);
        if (prepared.books()) {
            final Office fromOffice = this.officeRepository.findOneWithNotFoundDetection(from.officeId());
            final Office toOffice = this.officeRepository.findOneWithNotFoundDetection(to.officeId());
            final String description = "FX conversion " + id + ": " + quote.fromAmount().toPlainString() + " " + from.currencyCode()
                    + " to " + quote.toAmount().toPlainString() + " " + to.currencyCode();
            post(fromOffice, from.currencyCode(), transactionId, date, from.suspenseGlId(), prepared.positionFrom(), quote.fromAmount(),
                    description);
            post(toOffice, to.currencyCode(), transactionId, date, prepared.positionTo(), to.suspenseGlId(), quote.toAmount(), description);
            if (prepared.spreadIncome() != null) {
                post(toOffice, to.currencyCode(), transactionId, date, prepared.positionTo(), prepared.spreadIncome(), quote.spread(),
                        "FX spread on conversion " + id);
            }
        }
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("fromSavingsId", fromId);
        changes.put("toSavingsId", toId);
        changes.put("fromCurrency", from.currencyCode());
        changes.put("toCurrency", to.currencyCode());
        changes.put("fromAmount", quote.fromAmount());
        changes.put("toAmount", quote.toAmount());
        changes.put("side", quote.side());
        changes.put("rate", quote.rate());
        changes.put("midRate", quote.midRate());
        changes.put("spread", quote.spread());
        changes.put("rateId", quote.rateId());
        if (rateOverrideId != null) {
            changes.put("rateOverrideId", rateOverrideId);
        }
        changes.put("transactionId", transactionId);
        changes.put("withdrawalTransactionId", made[0].getId());
        changes.put("depositTransactionId", made[1].getId());
        return new CommandProcessingResultBuilder().withCommandId(commandId).withEntityId(id).withSavingsId(fromId)
                .withOfficeId(from.officeId()).with(changes).build();
    }

    private void post(final Office office, final String currency, final String transactionId, final LocalDate date, final Long debitGl,
            final Long creditGl, final BigDecimal amount, final String description) {
        this.journalEntryRepository.saveAndFlush(JournalEntry.createNew(office, null, glAccount(debitGl), currency, transactionId, false,
                date, JournalEntryType.DEBIT, amount, description, null, null, null, null, null, null, null));
        this.journalEntryRepository.saveAndFlush(JournalEntry.createNew(office, null, glAccount(creditGl), currency, transactionId, false,
                date, JournalEntryType.CREDIT, amount, description, null, null, null, null, null, null, null));
    }

    private BigDecimal spreadInBase(final Quote quote, final LocalDate date) {
        final Optional<String> base = this.settings.baseCurrency();
        if (base.isEmpty()) {
            return null;
        }
        if (base.get().equals(quote.toCurrency())) {
            return quote.spread();
        }
        final int decimals = this.store.currencyDecimals(base.get()).orElse(2);
        return this.store.accountingRate(quote.toCurrency(), date)
                .map(rate -> quote.spread().multiply(rate).setScale(decimals, RoundingMode.HALF_EVEN)).orElse(null);
    }

    private GLAccount glAccount(final Long id) {
        return this.glAccountRepository.findById(id)
                .orElseThrow(() -> new GeneralPlatformDomainRuleException("error.msg.glaccount.id.invalid", "No GL account " + id, id));
    }

    private Long position(final String currency) {
        final Long glId = this.store.positionGl(currency)
                .orElseThrow(() -> new GeneralPlatformDomainRuleException("error.msg.fxconversion.no.position.account",
                        "Set the FX position account for " + currency + " first.", currency));
        final FxStore.GlFacts gl = this.store.gl(glId).orElseThrow();
        FxRateService.requirePostable(gl, "the " + currency + " FX position");
        return glId;
    }

    private FxStore.SavingsFacts savings(final Long id) {
        return this.store.savings(id).orElseThrow(
                () -> new GeneralPlatformDomainRuleException("error.msg.savingsaccount.id.invalid", "No savings account " + id, id));
    }

    private int decimals(final String currency) {
        return this.store.currencyDecimals(currency)
                .orElseThrow(() -> new GeneralPlatformDomainRuleException("error.msg.fxconversion.currency.not.in.use",
                        currency + " is not a currency the organisation uses.", currency));
    }
}
