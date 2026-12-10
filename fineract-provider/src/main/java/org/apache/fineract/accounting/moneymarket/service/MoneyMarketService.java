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
package org.apache.fineract.accounting.moneymarket.service;

import com.google.gson.reflect.TypeToken;
import java.lang.reflect.Type;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.accounting.glaccount.domain.GLAccount;
import org.apache.fineract.accounting.glaccount.domain.GLAccountRepositoryWrapper;
import org.apache.fineract.accounting.glaccount.domain.GLAccountType;
import org.apache.fineract.accounting.moneymarket.exception.MoneyMarketNotFoundException;
import org.apache.fineract.accounting.moneymarket.service.MoneyMarketRules.LadderRow;
import org.apache.fineract.accounting.moneymarket.service.MoneyMarketRules.LivePosition;
import org.apache.fineract.accounting.moneymarket.service.MoneyMarketStore.BookData;
import org.apache.fineract.accounting.moneymarket.service.MoneyMarketStore.CounterpartyData;
import org.apache.fineract.accounting.moneymarket.service.MoneyMarketStore.DealData;
import org.apache.fineract.accounting.moneymarket.service.MoneyMarketStore.DealFilter;
import org.apache.fineract.accounting.moneymarket.service.MoneyMarketStore.Exposure;
import org.apache.fineract.accounting.moneymarket.service.MoneyMarketStore.PostingData;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResultBuilder;
import org.apache.fineract.infrastructure.core.data.DataValidatorBuilder;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.infrastructure.security.service.OfficeScope;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.organisation.teller.transfer.service.CashTransferJournal;
import org.apache.fineract.organisation.teller.transfer.service.CashTransferJournal.Line;
import org.apache.fineract.useradministration.domain.AppUser;
import org.springframework.stereotype.Service;

/**
 * Money market deals (row 166): placements with and borrowings from other institutions at a fixed rate, from capture by
 * a dealer and verification by someone else, through settlement on the value date and interest accruals, to maturity.
 *
 * <p>
 * Settlement moves the principal: a placement debits the book's placements account and credits the settlement (bank)
 * account, a borrowing the reverse against the borrowings account. An accrual run recognises the interest earned or
 * owed so far (receivable against income, expense against payable). Maturity returns the principal with the interest,
 * clearing what was accrued and recognising the rest.
 */
@Service
@RequiredArgsConstructor
public class MoneyMarketService {

    private static final Type MAP = new TypeToken<Map<String, Object>>() {}.getType();
    private static final Set<String> COUNTERPARTY_PARAMS = Set.of("name", "shortName", "counterpartyType", "limitAmount", "limitCurrency",
            "isActive", "locale");
    private static final Set<String> BOOK_PARAMS = Set.of("name", "officeId", "currencyCode", "placementAccountId", "borrowingAccountId",
            "interestIncomeAccountId", "interestExpenseAccountId", "interestReceivableAccountId", "interestPayableAccountId",
            "settlementAccountId");
    private static final Set<String> DEAL_PARAMS = Set.of("bookId", "counterpartyId", "dealType", "principal", "rate", "dayCount",
            "tradeDate", "valueDate", "maturityDate", "settlementAccountId", "note", "locale", "dateFormat");
    private static final Set<String> CANCEL_PARAMS = Set.of("reason");
    private static final Set<String> ACCRUAL_PARAMS = Set.of("asOfDate", "locale", "dateFormat");
    private static final Pattern CURRENCY = Pattern.compile("[A-Z]{3}");
    private static final BigDecimal MAX_RATE = BigDecimal.valueOf(1000);

    /** A counterparty with what is placed with and borrowed from it, per currency, and its headroom. */
    public record CounterpartyView(CounterpartyData counterparty, List<Exposure> exposures, BigDecimal headroom) {
    }

    /** A deal as its ticket shows it, with its days, what comes back at maturity, its accrual to date and postings. */
    public record DealView(DealData deal, long days, BigDecimal maturityAmount, BigDecimal accruedToday, BigDecimal unaccruedInterest,
            List<PostingData> postings) {
    }

    public record CounterpartyPosition(Long counterpartyId, String name, BigDecimal placements, BigDecimal borrowings,
            BigDecimal limitAmount, BigDecimal headroom, BigDecimal utilisationPercent) {
    }

    public record CurrencyPosition(String currencyCode, int deals, BigDecimal placements, BigDecimal borrowings, BigDecimal net,
            BigDecimal interestReceivable, BigDecimal interestPayable, List<LadderRow> ladder, List<CounterpartyPosition> counterparties) {
    }

    public record Positions(LocalDate asOfDate, Long bookId, List<CurrencyPosition> currencies) {
    }

    private final MoneyMarketStore store;
    private final CashTransferJournal journal;
    private final GLAccountRepositoryWrapper glAccountRepositoryWrapper;
    private final OfficeScope officeScope;
    private final PlatformSecurityContext context;
    private final FromJsonHelper fromJsonHelper;

    // ---- counterparties

    public CommandProcessingResult createCounterparty(final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), COUNTERPARTY_PARAMS);
        final CounterpartyData c = counterpartyFrom(command, null);
        final Long id = this.store.insertCounterparty(c.name(), c.shortName(), c.counterpartyType(), c.limitCurrency(), c.limitAmount(),
                this.context.authenticatedUser().getId(), DateUtils.getLocalDateTimeOfTenant());
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(id).build();
    }

    public CommandProcessingResult updateCounterparty(final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), COUNTERPARTY_PARAMS);
        final CounterpartyData before = this.store.counterparty(command.entityId())
                .orElseThrow(() -> MoneyMarketNotFoundException.counterparty(command.entityId()));
        final CounterpartyData after = counterpartyFrom(command, before);
        this.store.updateCounterparty(after, DateUtils.getLocalDateTimeOfTenant());
        final Map<String, Object> changes = new LinkedHashMap<>();
        change(changes, "name", before.name(), after.name());
        change(changes, "shortName", before.shortName(), after.shortName());
        change(changes, "counterpartyType", before.counterpartyType(), after.counterpartyType());
        if (!sameAmount(before.limitAmount(), after.limitAmount())) {
            changes.put("limitAmount", after.limitAmount());
        }
        change(changes, "limitCurrency", before.limitCurrency(), after.limitCurrency());
        change(changes, "isActive", before.active(), after.active());
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(before.id()).with(changes).build();
    }

    private CounterpartyData counterpartyFrom(final JsonCommand command, final CounterpartyData stored) {
        final String name = text(command, "name", stored == null ? null : stored.name());
        final String shortName = text(command, "shortName", stored == null ? null : stored.shortName());
        final String type = command.parameterExists("counterpartyType")
                ? upper(command.stringValueOfParameterNamedAllowingNull("counterpartyType"))
                : stored == null ? null : stored.counterpartyType();
        final BigDecimal limit = command.parameterExists("limitAmount") ? command.bigDecimalValueOfParameterNamed("limitAmount")
                : stored == null ? null : stored.limitAmount();
        final String limitCurrency = command.parameterExists("limitCurrency")
                ? upper(command.stringValueOfParameterNamedAllowingNull("limitCurrency"))
                : stored == null ? null : stored.limitCurrency();
        final boolean active = command.parameterExists("isActive")
                ? Boolean.TRUE.equals(command.booleanObjectValueOfParameterNamed("isActive"))
                : stored == null || stored.active();
        final List<ApiParameterError> errors = new ArrayList<>();
        final DataValidatorBuilder validator = new DataValidatorBuilder(errors).resource("mmcounterparty");
        validator.reset().parameter("name").value(name).notBlank().notExceedingLengthOf(100);
        validator.reset().parameter("shortName").value(shortName).ignoreIfNull().notExceedingLengthOf(20);
        validator.reset().parameter("counterpartyType").value(type).notBlank();
        if (type != null && !MoneyMarketRules.COUNTERPARTY_TYPES.contains(type)) {
            validator.reset().parameter("counterpartyType").failWithCode("invalid",
                    "counterpartyType: one of " + String.join(", ", MoneyMarketRules.COUNTERPARTY_TYPES));
        }
        validator.reset().parameter("limitAmount").value(limit).ignoreIfNull().zeroOrPositiveAmount();
        if ((limit == null) != (limitCurrency == null)) {
            validator.reset().parameter("limitCurrency").failWithCode("required", "limitAmount and limitCurrency go together");
        }
        if (limitCurrency != null && !CURRENCY.matcher(limitCurrency).matches()) {
            validator.reset().parameter("limitCurrency").failWithCode("invalid", "limitCurrency: a three-letter ISO code");
        }
        validator.throwValidationErrors();
        if (this.store.counterpartyNameTaken(name, stored == null ? null : stored.id())) {
            throw new GeneralPlatformDomainRuleException("error.msg.mmcounterparty.name.taken",
                    "A counterparty named '" + name + "' already exists.", name);
        }
        return new CounterpartyData(stored == null ? null : stored.id(), name, shortName, type, limitCurrency, limit, active, null, null,
                null);
    }

    public List<CounterpartyView> counterparties() {
        this.context.authenticatedUser().validateHasReadPermission("MMDEAL");
        final List<Exposure> all = this.store.exposures(null);
        return this.store.counterparties().stream().map(c -> view(c, all.stream().filter(e -> e.counterpartyId().equals(c.id())).toList()))
                .toList();
    }

    public CounterpartyView counterparty(final Long id) {
        this.context.authenticatedUser().validateHasReadPermission("MMDEAL");
        final CounterpartyData c = this.store.counterparty(id).orElseThrow(() -> MoneyMarketNotFoundException.counterparty(id));
        return view(c, this.store.exposures(id));
    }

    private static CounterpartyView view(final CounterpartyData c, final List<Exposure> exposures) {
        final BigDecimal placed = exposures.stream().filter(e -> e.currencyCode().equals(c.limitCurrency())).map(Exposure::placements)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        return new CounterpartyView(c, exposures, MoneyMarketRules.headroom(c.limitAmount(), placed));
    }

    // ---- books

    public CommandProcessingResult createBook(final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), BOOK_PARAMS);
        final AppUser user = this.context.authenticatedUser();
        final BookData b = bookFrom(command, null, user);
        final Long id = this.store.insertBook(b, user.getId(), DateUtils.getLocalDateTimeOfTenant());
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(id).withOfficeId(b.officeId()).build();
    }

    public CommandProcessingResult updateBook(final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), BOOK_PARAMS);
        final AppUser user = this.context.authenticatedUser();
        final BookData before = this.store.book(command.entityId(), this.officeScope.pattern())
                .orElseThrow(() -> MoneyMarketNotFoundException.book(command.entityId()));
        final BookData after = bookFrom(command, before, user);
        final boolean accountingChanged = !Objects.equals(before.officeId(), after.officeId())
                || !before.currencyCode().equals(after.currencyCode())
                || !List.of(before.placementAccountId(), before.borrowingAccountId(), before.interestIncomeAccountId(),
                        before.interestExpenseAccountId(), before.interestReceivableAccountId(), before.interestPayableAccountId())
                        .equals(List.of(after.placementAccountId(), after.borrowingAccountId(), after.interestIncomeAccountId(),
                                after.interestExpenseAccountId(), after.interestReceivableAccountId(), after.interestPayableAccountId()));
        final int open = this.store.openDeals(before.id());
        if (accountingChanged && open > 0) {
            throw new GeneralPlatformDomainRuleException("error.msg.mmbook.in.use", "The book has " + open
                    + " open deal(s) accounted on its office, currency and accounts; only its name and settlement account can change.",
                    before.id(), open);
        }
        this.store.updateBook(after, DateUtils.getLocalDateTimeOfTenant());
        final Map<String, Object> changes = new LinkedHashMap<>();
        change(changes, "name", before.name(), after.name());
        change(changes, "officeId", before.officeId(), after.officeId());
        change(changes, "currencyCode", before.currencyCode(), after.currencyCode());
        change(changes, "settlementAccountId", before.settlementAccountId(), after.settlementAccountId());
        if (accountingChanged && !changes.containsKey("officeId") && !changes.containsKey("currencyCode")) {
            changes.put("accounts", "changed");
        }
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(before.id())
                .withOfficeId(after.officeId()).with(changes).build();
    }

    private BookData bookFrom(final JsonCommand command, final BookData stored, final AppUser user) {
        final String name = text(command, "name", stored == null ? null : stored.name());
        final Long officeId = command.parameterExists("officeId") ? command.longValueOfParameterNamed("officeId")
                : stored == null ? user.getOffice().getId() : stored.officeId();
        final String currency = command.parameterExists("currencyCode")
                ? upper(command.stringValueOfParameterNamedAllowingNull("currencyCode"))
                : stored == null ? null : stored.currencyCode();
        final Long placement = id(command, "placementAccountId", stored == null ? null : stored.placementAccountId());
        final Long borrowing = id(command, "borrowingAccountId", stored == null ? null : stored.borrowingAccountId());
        final Long income = id(command, "interestIncomeAccountId", stored == null ? null : stored.interestIncomeAccountId());
        final Long expense = id(command, "interestExpenseAccountId", stored == null ? null : stored.interestExpenseAccountId());
        final Long receivable = id(command, "interestReceivableAccountId", stored == null ? null : stored.interestReceivableAccountId());
        final Long payable = id(command, "interestPayableAccountId", stored == null ? null : stored.interestPayableAccountId());
        final Long settlement = id(command, "settlementAccountId", stored == null ? null : stored.settlementAccountId());
        final List<ApiParameterError> errors = new ArrayList<>();
        final DataValidatorBuilder validator = new DataValidatorBuilder(errors).resource("mmbook");
        validator.reset().parameter("name").value(name).notBlank().notExceedingLengthOf(100);
        validator.reset().parameter("currencyCode").value(currency).notBlank();
        validator.reset().parameter("placementAccountId").value(placement).notNull();
        validator.reset().parameter("borrowingAccountId").value(borrowing).notNull();
        validator.reset().parameter("interestIncomeAccountId").value(income).notNull();
        validator.reset().parameter("interestExpenseAccountId").value(expense).notNull();
        validator.reset().parameter("interestReceivableAccountId").value(receivable).notNull();
        validator.reset().parameter("interestPayableAccountId").value(payable).notNull();
        validator.reset().parameter("settlementAccountId").value(settlement).notNull();
        validator.throwValidationErrors();
        if (officeId == null || !this.store.officeExists(officeId) || !this.officeScope.sees(officeId)) {
            throw MoneyMarketNotFoundException.office(officeId);
        }
        if (!this.store.currencyExists(currency)) {
            throw invalid("currencyCode", currency, "a currency the bank has set up");
        }
        account(placement, GLAccountType.ASSET, currency, "placementAccountId", "an asset account");
        account(borrowing, GLAccountType.LIABILITY, currency, "borrowingAccountId", "a liability account");
        account(income, GLAccountType.INCOME, currency, "interestIncomeAccountId", "an income account");
        account(expense, GLAccountType.EXPENSE, currency, "interestExpenseAccountId", "an expense account");
        account(receivable, GLAccountType.ASSET, currency, "interestReceivableAccountId", "an asset account");
        account(payable, GLAccountType.LIABILITY, currency, "interestPayableAccountId", "a liability account");
        settlementAccount(settlement, currency);
        if (this.store.bookNameTaken(name, stored == null ? null : stored.id())) {
            throw new GeneralPlatformDomainRuleException("error.msg.mmbook.name.taken", "A book named '" + name + "' already exists.",
                    name);
        }
        return new BookData(stored == null ? null : stored.id(), name, officeId, null, null, currency, placement, borrowing, income,
                expense, receivable, payable, settlement, null, null, null);
    }

    public List<BookData> books() {
        this.context.authenticatedUser().validateHasReadPermission("MMDEAL");
        return this.store.books(this.officeScope.pattern());
    }

    public BookData book(final Long id) {
        this.context.authenticatedUser().validateHasReadPermission("MMDEAL");
        return this.store.book(id, this.officeScope.pattern()).orElseThrow(() -> MoneyMarketNotFoundException.book(id));
    }

    // ---- deals

    public CommandProcessingResult captureDeal(final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), DEAL_PARAMS);
        final AppUser user = this.context.authenticatedUser();
        final Long bookId = command.longValueOfParameterNamed("bookId");
        final Long counterpartyId = command.longValueOfParameterNamed("counterpartyId");
        final String dealType = upper(command.stringValueOfParameterNamedAllowingNull("dealType"));
        final BigDecimal principal = command.bigDecimalValueOfParameterNamed("principal");
        final BigDecimal rate = command.bigDecimalValueOfParameterNamed("rate");
        final String dayCount = command.parameterExists("dayCount") ? upper(command.stringValueOfParameterNamedAllowingNull("dayCount"))
                : MoneyMarketRules.ACT_365;
        final LocalDate businessDate = DateUtils.getBusinessLocalDate();
        final LocalDate tradeDate = command.parameterExists("tradeDate") ? command.localDateValueOfParameterNamed("tradeDate")
                : businessDate;
        final LocalDate valueDate = command.localDateValueOfParameterNamed("valueDate");
        final LocalDate maturityDate = command.localDateValueOfParameterNamed("maturityDate");
        final String note = trimmed(command.stringValueOfParameterNamedAllowingNull("note"));
        final List<ApiParameterError> errors = new ArrayList<>();
        final DataValidatorBuilder validator = new DataValidatorBuilder(errors).resource("mmdeal");
        validator.reset().parameter("bookId").value(bookId).notNull();
        validator.reset().parameter("counterpartyId").value(counterpartyId).notNull();
        validator.reset().parameter("dealType").value(dealType).notBlank();
        if (dealType != null && !MoneyMarketRules.DEAL_TYPES.contains(dealType)) {
            validator.reset().parameter("dealType").failWithCode("invalid", "dealType: PLACEMENT or BORROWING");
        }
        validator.reset().parameter("principal").value(principal).notNull().positiveAmount();
        validator.reset().parameter("rate").value(rate).notNull().zeroOrPositiveAmount();
        if (rate != null && rate.compareTo(MAX_RATE) > 0) {
            validator.reset().parameter("rate").failWithCode("too.high", "rate: an annual percentage, at most 1000");
        }
        if (dayCount == null || !MoneyMarketRules.DAY_COUNTS.contains(dayCount)) {
            validator.reset().parameter("dayCount").failWithCode("invalid", "dayCount: ACT_365 or ACT_360");
        }
        validator.reset().parameter("tradeDate").value(tradeDate).notNull().validateDateBeforeOrEqual(businessDate);
        validator.reset().parameter("valueDate").value(valueDate).notNull();
        validator.reset().parameter("maturityDate").value(maturityDate).notNull();
        if (valueDate != null && tradeDate != null && valueDate.isBefore(tradeDate)) {
            validator.reset().parameter("valueDate").failWithCode("before.trade", "valueDate: on or after the trade date");
        }
        if (valueDate != null && maturityDate != null && !maturityDate.isAfter(valueDate)) {
            validator.reset().parameter("maturityDate").failWithCode("not.after.value", "maturityDate: after the value date");
        }
        validator.reset().parameter("note").value(note).ignoreIfNull().notExceedingLengthOf(500);
        validator.throwValidationErrors();
        final BookData book = this.store.book(bookId, this.officeScope.pattern())
                .orElseThrow(() -> MoneyMarketNotFoundException.book(bookId));
        final CounterpartyData counterparty = activeCounterparty(counterpartyId);
        final Long settlementId = command.parameterExists("settlementAccountId") ? command.longValueOfParameterNamed("settlementAccountId")
                : book.settlementAccountId();
        settlementAccount(settlementId, book.currencyCode());
        if (MoneyMarketRules.PLACEMENT.equals(dealType)) {
            requireWithinLimit(counterparty, book.currencyCode(), principal, null);
        }
        final int scale = this.store.decimalPlaces(book.currencyCode());
        final BigDecimal interest = MoneyMarketRules.interest(principal, rate, MoneyMarketRules.days(valueDate, maturityDate), dayCount,
                scale);
        final Long id = this.store.insertDeal(book.id(), counterparty.id(), dealType, principal, rate, dayCount, tradeDate, valueDate,
                maturityDate, interest, settlementId, note, user.getId(), DateUtils.getLocalDateTimeOfTenant());
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(id).withOfficeId(book.officeId())
                .withResourceIdAsString(String.format("MM%06d", id)).build();
    }

    /** A second person confirms the deal ticket against the counterparty's confirmation. */
    public CommandProcessingResult verifyDeal(final JsonCommand command) {
        final AppUser user = this.context.authenticatedUser();
        final DealData deal = lockedDeal(command.entityId(), MoneyMarketRules.VERIFIED);
        if (user.getId().equals(deal.capturedById())) {
            throw new GeneralPlatformDomainRuleException("error.msg.mmdeal.verify.own",
                    "A deal is verified by someone other than the dealer who captured it.", deal.id());
        }
        final CounterpartyData counterparty = activeCounterparty(deal.counterpartyId());
        if (MoneyMarketRules.PLACEMENT.equals(deal.dealType())) {
            requireWithinLimit(counterparty, deal.currencyCode(), deal.principal(), deal.id());
        }
        this.store.verify(deal.id(), user.getId(), DateUtils.getLocalDateTimeOfTenant());
        return result(command, deal, MoneyMarketRules.VERIFIED);
    }

    /** Moves the principal on the value date. */
    public CommandProcessingResult settleDeal(final JsonCommand command) {
        final AppUser user = this.context.authenticatedUser();
        final DealData deal = lockedDeal(command.entityId(), MoneyMarketRules.SETTLED);
        if (DateUtils.getBusinessLocalDate().isBefore(deal.valueDate())) {
            throw new GeneralPlatformDomainRuleException("error.msg.mmdeal.settle.before.value",
                    "The deal settles on its value date, " + deal.valueDate() + ".", deal.id(), deal.valueDate());
        }
        final BookData book = bookOf(deal);
        final GLAccount settlement = this.journal.bankAccount(deal.settlementAccountId());
        final boolean placement = MoneyMarketRules.PLACEMENT.equals(deal.dealType());
        final List<Line> lines = placement
                ? List.of(Line.debit(gl(book.placementAccountId()), deal.principal()), Line.credit(settlement, deal.principal()))
                : List.of(Line.debit(settlement, deal.principal()), Line.credit(gl(book.borrowingAccountId()), deal.principal()));
        final String transactionId = "MMS" + deal.id();
        this.journal.post(transactionId, book.officeId(), deal.valueDate(), book.currencyCode(),
                (placement ? "Placement with " : "Borrowing from ") + deal.counterpartyName() + ", deal " + deal.reference(),
                deal.reference(), lines);
        final LocalDateTime now = DateUtils.getLocalDateTimeOfTenant();
        this.store.insertPosting(deal.id(), "SETTLEMENT", transactionId, deal.valueDate(), deal.principal(), user.getId(), now);
        this.store.setStatus(deal.id(), MoneyMarketRules.SETTLED);
        return result(command, deal, MoneyMarketRules.SETTLED);
    }

    /** Returns the principal with the interest, clearing what was accrued and recognising the rest. */
    public CommandProcessingResult matureDeal(final JsonCommand command) {
        final AppUser user = this.context.authenticatedUser();
        final DealData deal = lockedDeal(command.entityId(), MoneyMarketRules.MATURED);
        if (DateUtils.getBusinessLocalDate().isBefore(deal.maturityDate())) {
            throw new GeneralPlatformDomainRuleException("error.msg.mmdeal.mature.before.maturity",
                    "The deal matures on " + deal.maturityDate() + ".", deal.id(), deal.maturityDate());
        }
        final BookData book = bookOf(deal);
        final GLAccount settlement = this.journal.bankAccount(deal.settlementAccountId());
        final BigDecimal accrued = deal.accruedAmount();
        final BigDecimal rest = deal.interestAmount().subtract(accrued);
        final BigDecimal total = deal.principal().add(deal.interestAmount());
        final boolean placement = MoneyMarketRules.PLACEMENT.equals(deal.dealType());
        final List<Line> lines = placement
                ? List.of(Line.debit(settlement, total), Line.credit(gl(book.placementAccountId()), deal.principal()),
                        Line.credit(gl(book.interestReceivableAccountId()), accrued), Line.credit(gl(book.interestIncomeAccountId()), rest))
                : List.of(Line.debit(gl(book.borrowingAccountId()), deal.principal()),
                        Line.debit(gl(book.interestPayableAccountId()), accrued), Line.debit(gl(book.interestExpenseAccountId()), rest),
                        Line.credit(settlement, total));
        final String transactionId = "MMM" + deal.id();
        this.journal.post(transactionId, book.officeId(), deal.maturityDate(), book.currencyCode(),
                "Maturity of deal " + deal.reference() + " with " + deal.counterpartyName(), deal.reference(), lines);
        final LocalDateTime now = DateUtils.getLocalDateTimeOfTenant();
        this.store.insertPosting(deal.id(), "MATURITY", transactionId, deal.maturityDate(), total, user.getId(), now);
        this.store.setAccrued(deal.id(), deal.interestAmount(), deal.maturityDate());
        this.store.close(deal.id(), MoneyMarketRules.MATURED, null, user.getId(), now);
        return result(command, deal, MoneyMarketRules.MATURED);
    }

    public CommandProcessingResult cancelDeal(final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), CANCEL_PARAMS);
        final AppUser user = this.context.authenticatedUser();
        final String reason = trimmed(command.stringValueOfParameterNamedAllowingNull("reason"));
        final List<ApiParameterError> errors = new ArrayList<>();
        new DataValidatorBuilder(errors).resource("mmdeal").reset().parameter("reason").value(reason).notBlank().notExceedingLengthOf(500);
        if (!errors.isEmpty()) {
            throw new PlatformApiDataValidationException(errors);
        }
        final DealData deal = lockedDeal(command.entityId(), MoneyMarketRules.CANCELLED);
        this.store.close(deal.id(), MoneyMarketRules.CANCELLED, reason, user.getId(), DateUtils.getLocalDateTimeOfTenant());
        return result(command, deal, MoneyMarketRules.CANCELLED);
    }

    /**
     * Recognises the interest earned or owed by the date on every settled deal in the user's offices: a placement
     * debits interest receivable and credits income, a borrowing debits expense and credits interest payable. A deal
     * already accrued to the date is left alone, so running twice posts nothing more.
     */
    public CommandProcessingResult accrue(final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), ACCRUAL_PARAMS);
        final AppUser user = this.context.authenticatedUser();
        final LocalDate businessDate = DateUtils.getBusinessLocalDate();
        final LocalDate asOf = command.parameterExists("asOfDate") ? command.localDateValueOfParameterNamed("asOfDate") : businessDate;
        final List<ApiParameterError> errors = new ArrayList<>();
        new DataValidatorBuilder(errors).resource("mmaccrual").reset().parameter("asOfDate").value(asOf).notNull()
                .validateDateBeforeOrEqual(businessDate);
        if (!errors.isEmpty()) {
            throw new PlatformApiDataValidationException(errors);
        }
        final LocalDateTime now = DateUtils.getLocalDateTimeOfTenant();
        final Map<String, BigDecimal> totals = new TreeMap<>();
        int posted = 0;
        for (final DealData listed : this.store.settledDeals(this.officeScope.pattern(), null)) {
            if (!asOf.isAfter(listed.valueDate()) || (listed.accruedToDate() != null && !asOf.isAfter(listed.accruedToDate()))) {
                continue;
            }
            this.store.lockDeal(listed.id());
            final DealData deal = this.store.deal(listed.id(), this.officeScope.pattern()).orElseThrow();
            if (!MoneyMarketRules.SETTLED.equals(deal.status())) {
                continue;
            }
            final int scale = this.store.decimalPlaces(deal.currencyCode());
            final BigDecimal target = MoneyMarketRules.accruedBy(deal.interestAmount(), deal.valueDate(), deal.maturityDate(), asOf, scale);
            final BigDecimal delta = target.subtract(deal.accruedAmount());
            if (delta.signum() <= 0) {
                continue;
            }
            final BookData book = bookOf(deal);
            final boolean placement = MoneyMarketRules.PLACEMENT.equals(deal.dealType());
            final List<Line> lines = placement
                    ? List.of(Line.debit(gl(book.interestReceivableAccountId()), delta),
                            Line.credit(gl(book.interestIncomeAccountId()), delta))
                    : List.of(Line.debit(gl(book.interestExpenseAccountId()), delta),
                            Line.credit(gl(book.interestPayableAccountId()), delta));
            final String transactionId = "MMA" + deal.id() + "-" + (this.store.postingCount(deal.id(), "ACCRUAL") + 1);
            this.journal.post(transactionId, book.officeId(), asOf, book.currencyCode(),
                    "Interest accrued to " + asOf + " on deal " + deal.reference(), deal.reference(), lines);
            this.store.insertPosting(deal.id(), "ACCRUAL", transactionId, asOf, delta, user.getId(), now);
            this.store.setAccrued(deal.id(), target, asOf);
            totals.merge(deal.currencyCode(), delta, BigDecimal::add);
            posted++;
        }
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("asOfDate", asOf.toString());
        changes.put("dealsAccrued", posted);
        changes.put("accruedByCurrency", totals);
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).with(changes).build();
    }

    public List<DealData> deals(final DealFilter filter, final int limit, final int offset) {
        this.context.authenticatedUser().validateHasReadPermission("MMDEAL");
        if (filter.status() != null && !Set.of(MoneyMarketRules.CAPTURED, MoneyMarketRules.VERIFIED, MoneyMarketRules.SETTLED,
                MoneyMarketRules.MATURED, MoneyMarketRules.CANCELLED).contains(filter.status())) {
            throw invalid("status", filter.status(), "CAPTURED, VERIFIED, SETTLED, MATURED or CANCELLED");
        }
        if (filter.dealType() != null && !MoneyMarketRules.DEAL_TYPES.contains(filter.dealType())) {
            throw invalid("dealType", filter.dealType(), "PLACEMENT or BORROWING");
        }
        return this.store.deals(filter, this.officeScope.pattern(), limit, offset);
    }

    public DealView deal(final Long id) {
        this.context.authenticatedUser().validateHasReadPermission("MMDEAL");
        final DealData deal = this.store.deal(id, this.officeScope.pattern()).orElseThrow(() -> MoneyMarketNotFoundException.deal(id));
        final int scale = this.store.decimalPlaces(deal.currencyCode());
        final boolean live = MoneyMarketRules.SETTLED.equals(deal.status());
        final BigDecimal accruedToday = live
                ? MoneyMarketRules.accruedBy(deal.interestAmount(), deal.valueDate(), deal.maturityDate(), DateUtils.getBusinessLocalDate(),
                        scale)
                : null;
        return new DealView(deal, MoneyMarketRules.days(deal.valueDate(), deal.maturityDate()), deal.principal().add(deal.interestAmount()),
                accruedToday, live ? deal.interestAmount().subtract(deal.accruedAmount()) : null, this.store.postings(id));
    }

    /**
     * What the treasury holds and owes: settled deals with a value date by the date, per currency, with the interest
     * earned and owed to the date, the maturity ladder from the date and the exposure to each counterparty.
     */
    public Positions positions(final LocalDate asOfDate, final Long bookId) {
        this.context.authenticatedUser().validateHasReadPermission("MMDEAL");
        if (bookId != null) {
            this.store.book(bookId, this.officeScope.pattern()).orElseThrow(() -> MoneyMarketNotFoundException.book(bookId));
        }
        final LocalDate asOf = asOfDate == null ? DateUtils.getBusinessLocalDate() : asOfDate;
        final Map<String, List<DealData>> byCurrency = new TreeMap<>();
        for (final DealData deal : this.store.settledDeals(this.officeScope.pattern(), bookId)) {
            if (!deal.valueDate().isAfter(asOf)) {
                byCurrency.computeIfAbsent(deal.currencyCode(), k -> new ArrayList<>()).add(deal);
            }
        }
        final Map<Long, CounterpartyData> counterparties = new LinkedHashMap<>();
        this.store.counterparties().forEach(c -> counterparties.put(c.id(), c));
        final List<CurrencyPosition> currencies = new ArrayList<>();
        for (final Map.Entry<String, List<DealData>> entry : byCurrency.entrySet()) {
            final String currency = entry.getKey();
            final int scale = this.store.decimalPlaces(currency);
            BigDecimal placements = BigDecimal.ZERO;
            BigDecimal borrowings = BigDecimal.ZERO;
            BigDecimal receivable = BigDecimal.ZERO;
            BigDecimal payable = BigDecimal.ZERO;
            final List<LivePosition> live = new ArrayList<>();
            final Map<Long, BigDecimal[]> perCounterparty = new LinkedHashMap<>();
            for (final DealData deal : entry.getValue()) {
                final BigDecimal accrued = MoneyMarketRules.accruedBy(deal.interestAmount(), deal.valueDate(), deal.maturityDate(), asOf,
                        scale);
                final BigDecimal[] sums = perCounterparty.computeIfAbsent(deal.counterpartyId(),
                        k -> new BigDecimal[] { BigDecimal.ZERO, BigDecimal.ZERO });
                if (MoneyMarketRules.PLACEMENT.equals(deal.dealType())) {
                    placements = placements.add(deal.principal());
                    receivable = receivable.add(accrued);
                    sums[0] = sums[0].add(deal.principal());
                } else {
                    borrowings = borrowings.add(deal.principal());
                    payable = payable.add(accrued);
                    sums[1] = sums[1].add(deal.principal());
                }
                live.add(new LivePosition(deal.dealType(), deal.principal(), deal.maturityDate()));
            }
            final List<CounterpartyPosition> exposure = new ArrayList<>();
            for (final Map.Entry<Long, BigDecimal[]> sums : perCounterparty.entrySet()) {
                final CounterpartyData c = counterparties.get(sums.getKey());
                final BigDecimal limit = c != null && currency.equals(c.limitCurrency()) ? c.limitAmount() : null;
                final BigDecimal placed = sums.getValue()[0];
                exposure.add(new CounterpartyPosition(sums.getKey(), c == null ? null : c.name(), placed, sums.getValue()[1], limit,
                        MoneyMarketRules.headroom(limit, placed), limit == null || limit.signum() == 0 ? null
                                : placed.multiply(BigDecimal.valueOf(100)).divide(limit, 2, RoundingMode.HALF_UP)));
            }
            currencies.add(new CurrencyPosition(currency, entry.getValue().size(), placements, borrowings, placements.subtract(borrowings),
                    receivable, payable, MoneyMarketRules.ladder(live, asOf), exposure));
        }
        return new Positions(asOf, bookId, currencies);
    }

    // ---- helpers

    private DealData lockedDeal(final Long id, final String to) {
        this.store.lockDeal(id);
        final DealData deal = this.store.deal(id, this.officeScope.pattern()).orElseThrow(() -> MoneyMarketNotFoundException.deal(id));
        final String problem = MoneyMarketRules.transitionProblem(deal.status(), to);
        if (problem != null) {
            throw new GeneralPlatformDomainRuleException("error.msg.mmdeal.status.invalid", problem, id, deal.status(), to);
        }
        return deal;
    }

    private BookData bookOf(final DealData deal) {
        return this.store.book(deal.bookId(), this.officeScope.pattern())
                .orElseThrow(() -> MoneyMarketNotFoundException.book(deal.bookId()));
    }

    private CounterpartyData activeCounterparty(final Long id) {
        final CounterpartyData counterparty = this.store.counterparty(id).orElseThrow(() -> MoneyMarketNotFoundException.counterparty(id));
        if (!counterparty.active()) {
            throw new GeneralPlatformDomainRuleException("error.msg.mmcounterparty.inactive",
                    "The treasury no longer deals with " + counterparty.name() + ".", id);
        }
        return counterparty;
    }

    /** The limit applies to placements in the limit's currency; other currencies are not converted. */
    private void requireWithinLimit(final CounterpartyData counterparty, final String currency, final BigDecimal principal,
            final Long exceptDealId) {
        if (counterparty.limitAmount() == null || !currency.equals(counterparty.limitCurrency())) {
            return;
        }
        final BigDecimal outstanding = this.store.outstandingPlacements(counterparty.id(), currency, exceptDealId);
        final BigDecimal headroom = MoneyMarketRules.headroom(counterparty.limitAmount(), outstanding);
        if (principal.compareTo(headroom) > 0) {
            throw new GeneralPlatformDomainRuleException("error.msg.mmdeal.limit.exceeded",
                    "Placing " + plain(principal) + " " + currency + " with " + counterparty.name() + " exceeds its limit of "
                            + plain(counterparty.limitAmount()) + " " + currency + ": " + plain(outstanding) + " is already placed, "
                            + plain(headroom.max(BigDecimal.ZERO)) + " can be.",
                    counterparty.id(), principal, headroom);
        }
    }

    private CommandProcessingResult result(final JsonCommand command, final DealData deal, final String status) {
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("status", status);
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(deal.id()).withOfficeId(deal.officeId())
                .withResourceIdAsString(deal.reference()).with(changes).build();
    }

    private GLAccount gl(final Long id) {
        return this.glAccountRepositoryWrapper.findOneWithNotFoundDetection(id);
    }

    private void account(final Long accountId, final GLAccountType type, final String currency, final String parameter, final String what) {
        final GLAccount account = gl(accountId);
        if (!type.getValue().equals(account.getType()) || account.isDisabled() || !account.isDetailAccount()) {
            throw invalid(parameter, accountId, "must be an enabled detail account, " + what);
        }
        requireCurrency(account, currency, parameter);
    }

    /** A bank (asset) account the deals settle through, in the book's currency when it is bound to one. */
    private void settlementAccount(final Long accountId, final String currency) {
        requireCurrency(this.journal.bankAccount(accountId), currency, "settlementAccountId");
    }

    private static void requireCurrency(final GLAccount account, final String currency, final String parameter) {
        if (account.getCurrencyCode() != null && !account.getCurrencyCode().equals(currency)) {
            throw invalid(parameter, account.getId(),
                    "the account takes entries in " + account.getCurrencyCode() + " only, not " + currency);
        }
    }

    private static PlatformApiDataValidationException invalid(final String parameter, final Object value, final String why) {
        return new PlatformApiDataValidationException(List.of(ApiParameterError
                .parameterError("validation.msg.mm." + parameter + ".invalid", parameter + ": " + why + ".", parameter, value)));
    }

    private static String plain(final BigDecimal value) {
        return value.stripTrailingZeros().toPlainString();
    }

    private static boolean sameAmount(final BigDecimal a, final BigDecimal b) {
        return a == null ? b == null : b != null && a.compareTo(b) == 0;
    }

    private static void change(final Map<String, Object> changes, final String key, final Object before, final Object after) {
        if (!Objects.equals(before, after)) {
            changes.put(key, after);
        }
    }

    private static Long id(final JsonCommand command, final String name, final Long stored) {
        return command.parameterExists(name) ? command.longValueOfParameterNamed(name) : stored;
    }

    private static String text(final JsonCommand command, final String name, final String stored) {
        return command.parameterExists(name) ? trimmed(command.stringValueOfParameterNamedAllowingNull(name)) : stored;
    }

    private static String upper(final String value) {
        return value == null || value.isBlank() ? null : value.trim().toUpperCase(Locale.ROOT);
    }

    private static String trimmed(final String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
