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
package org.apache.fineract.accounting.securities.service;

import com.google.gson.reflect.TypeToken;
import java.lang.reflect.Type;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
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
import org.apache.fineract.accounting.glaccount.domain.GLAccountType;
import org.apache.fineract.accounting.moneymarket.service.MoneyMarketRules;
import org.apache.fineract.accounting.moneymarket.service.MoneyMarketStore;
import org.apache.fineract.accounting.moneymarket.service.MoneyMarketStore.CounterpartyData;
import org.apache.fineract.accounting.securities.exception.SecurityNotFoundException;
import org.apache.fineract.accounting.securities.service.SecurityStore.BookData;
import org.apache.fineract.accounting.securities.service.SecurityStore.PositionData;
import org.apache.fineract.accounting.securities.service.SecurityStore.SecurityData;
import org.apache.fineract.accounting.securities.service.SecurityStore.TradeData;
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
 * Treasury bills and bonds (row 168): the securities the treasury deals in, the books it holds them in, trades from
 * capture by a dealer and verification by someone else to settlement, and the positions they build, held at amortised
 * cost with the coupon accrued, through coupons and sales to maturity.
 *
 * <p>
 * Postings, in the book's office and currency:
 * <ul>
 * <li>a purchase debits the investment account with the price paid and interest receivable with the coupon bought, and
 * credits the settlement account;</li>
 * <li>an accrual moves the carrying amount towards the nominal (investment against interest income) and recognises the
 * coupon earned (interest receivable against interest income);</li>
 * <li>a coupon received debits the settlement account and clears what was accrued for it, the rest to income;</li>
 * <li>a sale takes its share of the carrying amount and accrued coupon out, with the difference on the price to gain or
 * loss and on the coupon to interest income;</li>
 * <li>maturity receives the nominal and the last coupon, clearing the position.</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
public class SecurityService {

    private static final Type MAP = new TypeToken<Map<String, Object>>() {}.getType();
    private static final Set<String> SECURITY_PARAMS = Set.of("code", "name", "securityType", "issuer", "currencyCode", "issueDate",
            "maturityDate", "couponRate", "couponFrequency", "dayCount", "active", "locale", "dateFormat");
    private static final Set<String> SECURITY_UPDATE_PARAMS = Set.of("name", "issuer", "active");
    private static final Set<String> BOOK_PARAMS = Set.of("name", "officeId", "currencyCode", "investmentAccountId",
            "interestReceivableAccountId", "interestIncomeAccountId", "gainAccountId", "lossAccountId", "settlementAccountId");
    private static final Set<String> TRADE_PARAMS = Set.of("bookId", "securityId", "counterpartyId", "side", "nominal", "price",
            "accruedInterest", "tradeDate", "settlementDate", "settlementAccountId", "note", "locale", "dateFormat");
    private static final Set<String> CANCEL_PARAMS = Set.of("reason");
    private static final Set<String> ACCRUAL_PARAMS = Set.of("asOfDate", "locale", "dateFormat");
    private static final Set<String> COUPON_PARAMS = Set.of("couponDate", "locale", "dateFormat");
    private static final BigDecimal MAX_PRICE = BigDecimal.valueOf(1000);
    private static final BigDecimal MAX_RATE = BigDecimal.valueOf(100);
    private static final DateTimeFormatter DAY = DateTimeFormatter.BASIC_ISO_DATE;

    public record SecurityView(SecurityData security, List<LocalDate> couponDates, BigDecimal couponPerHundred) {
    }

    public record PositionView(PositionData position, BigDecimal unamortised, long daysToMaturity, String bucket, LocalDate nextCouponDate,
            BigDecimal nextCoupon, List<SecurityStore.PostingData> postings) {
    }

    public record PortfolioLine(Long positionId, String bookName, String securityCode, String securityName, String securityType,
            LocalDate maturityDate, long daysToMaturity, String bucket, BigDecimal nominal, BigDecimal carryingAmount,
            BigDecimal unamortised, BigDecimal accruedInterest) {
    }

    public record PortfolioCurrency(String currencyCode, int positions, BigDecimal nominal, BigDecimal carryingAmount,
            BigDecimal accruedInterest, List<PortfolioLine> lines) {
    }

    public record Portfolio(LocalDate asOfDate, List<PortfolioCurrency> currencies) {
    }

    private final SecurityStore store;
    private final MoneyMarketStore moneyMarketStore;
    private final CashTransferJournal journal;
    private final GLAccountRepositoryWrapper glAccountRepositoryWrapper;
    private final OfficeScope officeScope;
    private final PlatformSecurityContext context;
    private final FromJsonHelper fromJsonHelper;

    // ---- securities

    public List<SecurityData> securities(final String type, final String currency, final Boolean active) {
        readable();
        return this.store.securities(type, currency, active);
    }

    public SecurityView security(final Long id) {
        readable();
        final SecurityData s = this.store.security(id).orElseThrow(() -> SecurityNotFoundException.security(id));
        if (!s.bond()) {
            return new SecurityView(s, List.of(), BigDecimal.ZERO);
        }
        return new SecurityView(s, SecurityRules.couponDates(s.issueDate(), s.maturityDate(), s.couponFrequency()),
                SecurityRules.coupon(BigDecimal.valueOf(100), s.couponRate(), s.couponFrequency(), 6).stripTrailingZeros());
    }

    public CommandProcessingResult createSecurity(final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), SECURITY_PARAMS);
        final String code = trimmed(command.stringValueOfParameterNamedAllowingNull("code"));
        final String name = trimmed(command.stringValueOfParameterNamedAllowingNull("name"));
        final String type = upper(command.stringValueOfParameterNamedAllowingNull("securityType"));
        final String issuer = trimmed(command.stringValueOfParameterNamedAllowingNull("issuer"));
        final String currency = upper(command.stringValueOfParameterNamedAllowingNull("currencyCode"));
        final LocalDate issueDate = command.localDateValueOfParameterNamed("issueDate");
        final LocalDate maturityDate = command.localDateValueOfParameterNamed("maturityDate");
        final BigDecimal couponRate = command.bigDecimalValueOfParameterNamed("couponRate");
        final Integer frequency = command.integerValueOfParameterNamed("couponFrequency");
        final String dayCount = command.parameterExists("dayCount") ? upper(command.stringValueOfParameterNamedAllowingNull("dayCount"))
                : SecurityRules.ACT_365;
        final boolean active = !command.parameterExists("active") || command.booleanPrimitiveValueOfParameterNamed("active");
        final List<ApiParameterError> errors = new ArrayList<>();
        final DataValidatorBuilder v = new DataValidatorBuilder(errors).resource("security");
        v.reset().parameter("code").value(code).notBlank().notExceedingLengthOf(30);
        v.reset().parameter("name").value(name).notBlank().notExceedingLengthOf(100);
        v.reset().parameter("issuer").value(issuer).ignoreIfNull().notExceedingLengthOf(100);
        v.reset().parameter("securityType").value(type).notBlank();
        if (type != null && !SecurityRules.TYPES.contains(type)) {
            v.reset().parameter("securityType").failWithCode("invalid", "securityType: TREASURY_BILL or BOND");
        }
        v.reset().parameter("currencyCode").value(currency).notBlank();
        v.reset().parameter("issueDate").value(issueDate).notNull();
        v.reset().parameter("maturityDate").value(maturityDate).notNull();
        if (issueDate != null && maturityDate != null && !maturityDate.isAfter(issueDate)) {
            v.reset().parameter("maturityDate").failWithCode("not.after.issue", "maturityDate: after the issue date");
        }
        if (dayCount == null || !SecurityRules.DAY_COUNTS.contains(dayCount)) {
            v.reset().parameter("dayCount").failWithCode("invalid", "dayCount: ACT_365 or ACT_360");
        }
        if (SecurityRules.BOND.equals(type)) {
            v.reset().parameter("couponRate").value(couponRate).notNull().positiveAmount();
            if (couponRate != null && couponRate.compareTo(MAX_RATE) > 0) {
                v.reset().parameter("couponRate").failWithCode("too.high", "couponRate: an annual percentage, at most 100");
            }
            if (frequency == null || !SecurityRules.FREQUENCIES.contains(frequency)) {
                v.reset().parameter("couponFrequency").failWithCode("invalid", "couponFrequency: coupons a year, 1, 2, 4 or 12");
            }
        } else if (couponRate != null && couponRate.signum() != 0 || frequency != null) {
            v.reset().parameter("couponRate").failWithCode("bill", "A treasury bill pays no coupon: it is bought at a discount.");
        }
        v.throwValidationErrors();
        if (!this.store.currencyExists(currency)) {
            throw invalid("currencyCode", currency, "a currency the bank has set up");
        }
        if (this.store.codeTaken(code, null)) {
            throw new GeneralPlatformDomainRuleException("error.msg.security.code.taken", "A security with code " + code + " exists.",
                    code);
        }
        final boolean bond = SecurityRules.BOND.equals(type);
        final Long id = this.store
                .insertSecurity(
                        new SecurityData(null, code, name, type, issuer, currency, issueDate, maturityDate,
                                bond ? couponRate : BigDecimal.ZERO, bond ? frequency : null, dayCount, active, null, null),
                        this.context.authenticatedUser().getId(), now());
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(id).build();
    }

    /** A security's terms are fixed once it exists; its name, issuer and whether it is still dealt in can change. */
    public CommandProcessingResult updateSecurity(final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), SECURITY_UPDATE_PARAMS);
        final SecurityData s = this.store.security(command.entityId())
                .orElseThrow(() -> SecurityNotFoundException.security(command.entityId()));
        final String name = command.parameterExists("name") ? trimmed(command.stringValueOfParameterNamedAllowingNull("name")) : s.name();
        final String issuer = command.parameterExists("issuer") ? trimmed(command.stringValueOfParameterNamedAllowingNull("issuer"))
                : s.issuer();
        final boolean active = command.parameterExists("active") ? command.booleanPrimitiveValueOfParameterNamed("active") : s.active();
        final List<ApiParameterError> errors = new ArrayList<>();
        final DataValidatorBuilder v = new DataValidatorBuilder(errors).resource("security");
        v.reset().parameter("name").value(name).notBlank().notExceedingLengthOf(100);
        v.reset().parameter("issuer").value(issuer).ignoreIfNull().notExceedingLengthOf(100);
        v.throwValidationErrors();
        this.store.updateSecurity(s.id(), name, issuer, active, now());
        final Map<String, Object> changes = new LinkedHashMap<>();
        change(changes, "name", s.name(), name);
        change(changes, "issuer", s.issuer(), issuer);
        change(changes, "active", s.active(), active);
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(s.id()).with(changes).build();
    }

    // ---- books

    public List<BookData> books() {
        readable();
        return this.store.books(this.officeScope.pattern());
    }

    public BookData book(final Long id) {
        readable();
        return bookOf(id);
    }

    public CommandProcessingResult createBook(final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), BOOK_PARAMS);
        final BookData b = bookFrom(command, null);
        final Long id = this.store.insertBook(b, this.context.authenticatedUser().getId(), now());
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(id).withOfficeId(b.officeId()).build();
    }

    /** A book's office and currency never change; its accounts only while nothing is held or pending in it. */
    public CommandProcessingResult updateBook(final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), BOOK_PARAMS);
        final BookData stored = bookOf(command.entityId());
        final BookData after = bookFrom(command, stored);
        if (!stored.officeId().equals(after.officeId()) || !stored.currencyCode().equals(after.currencyCode())) {
            throw new GeneralPlatformDomainRuleException("error.msg.securitybook.office.currency.fixed",
                    "A book's office and currency never change: open another book.", stored.id());
        }
        final boolean accountsChanged = !stored.investmentAccountId().equals(after.investmentAccountId())
                || !stored.interestReceivableAccountId().equals(after.interestReceivableAccountId())
                || !stored.interestIncomeAccountId().equals(after.interestIncomeAccountId())
                || !stored.gainAccountId().equals(after.gainAccountId()) || !stored.lossAccountId().equals(after.lossAccountId());
        if (accountsChanged && this.store.bookInUse(stored.id())) {
            throw new GeneralPlatformDomainRuleException("error.msg.securitybook.in.use",
                    "The book holds securities or has trades pending: "
                            + "its balances stand on its accounts, so only its name and settlement account can change.",
                    stored.id());
        }
        this.store.updateBook(after, now());
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(stored.id())
                .withOfficeId(stored.officeId()).build();
    }

    private BookData bookFrom(final JsonCommand command, final BookData stored) {
        final String name = command.parameterExists("name") ? trimmed(command.stringValueOfParameterNamedAllowingNull("name"))
                : stored == null ? null : stored.name();
        final Long officeId = command.parameterExists("officeId") ? command.longValueOfParameterNamed("officeId")
                : stored == null ? this.context.authenticatedUser().getOffice().getId() : stored.officeId();
        final String currency = command.parameterExists("currencyCode")
                ? upper(command.stringValueOfParameterNamedAllowingNull("currencyCode"))
                : stored == null ? null : stored.currencyCode();
        final Long investment = idOr(command, "investmentAccountId", stored == null ? null : stored.investmentAccountId());
        final Long receivable = idOr(command, "interestReceivableAccountId", stored == null ? null : stored.interestReceivableAccountId());
        final Long income = idOr(command, "interestIncomeAccountId", stored == null ? null : stored.interestIncomeAccountId());
        final Long gain = idOr(command, "gainAccountId", stored == null ? null : stored.gainAccountId());
        final Long loss = idOr(command, "lossAccountId", stored == null ? null : stored.lossAccountId());
        final Long settlement = idOr(command, "settlementAccountId", stored == null ? null : stored.settlementAccountId());
        final List<ApiParameterError> errors = new ArrayList<>();
        final DataValidatorBuilder v = new DataValidatorBuilder(errors).resource("securitybook");
        v.reset().parameter("name").value(name).notBlank().notExceedingLengthOf(100);
        v.reset().parameter("officeId").value(officeId).notNull();
        v.reset().parameter("currencyCode").value(currency).notBlank();
        v.reset().parameter("investmentAccountId").value(investment).notNull();
        v.reset().parameter("interestReceivableAccountId").value(receivable).notNull();
        v.reset().parameter("interestIncomeAccountId").value(income).notNull();
        v.reset().parameter("gainAccountId").value(gain).notNull();
        v.reset().parameter("lossAccountId").value(loss).notNull();
        v.reset().parameter("settlementAccountId").value(settlement).notNull();
        v.throwValidationErrors();
        if (!this.store.officeExists(officeId) || !this.officeScope.sees(officeId)) {
            throw SecurityNotFoundException.office(officeId);
        }
        if (!this.store.currencyExists(currency)) {
            throw invalid("currencyCode", currency, "a currency the bank has set up");
        }
        if (this.store.bookNameTaken(name, stored == null ? null : stored.id())) {
            throw new GeneralPlatformDomainRuleException("error.msg.securitybook.name.taken", "A book named " + name + " exists.", name);
        }
        if (investment.equals(receivable)) {
            throw invalid("interestReceivableAccountId", receivable, "a different account from the investment account");
        }
        account(investment, GLAccountType.ASSET, currency, "investmentAccountId", "an asset account");
        account(receivable, GLAccountType.ASSET, currency, "interestReceivableAccountId", "an asset account");
        account(income, GLAccountType.INCOME, currency, "interestIncomeAccountId", "an income account");
        account(gain, GLAccountType.INCOME, currency, "gainAccountId", "an income account");
        account(loss, GLAccountType.EXPENSE, currency, "lossAccountId", "an expense account");
        settlementAccount(settlement, currency);
        return new BookData(stored == null ? null : stored.id(), name, officeId, null, currency, investment, receivable, income, gain, loss,
                settlement, null, null);
    }

    // ---- trades

    public List<TradeData> trades(final SecurityStore.TradeFilter filter, final int limit) {
        readable();
        return this.store.trades(filter, this.officeScope.pattern(), limit);
    }

    public TradeData trade(final Long id) {
        readable();
        return this.store.trade(id, this.officeScope.pattern()).orElseThrow(() -> SecurityNotFoundException.trade(id));
    }

    public CommandProcessingResult captureTrade(final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), TRADE_PARAMS);
        final AppUser user = this.context.authenticatedUser();
        final LocalDate today = DateUtils.getBusinessLocalDate();
        final Long bookId = command.longValueOfParameterNamed("bookId");
        final Long securityId = command.longValueOfParameterNamed("securityId");
        final Long counterpartyId = command.longValueOfParameterNamed("counterpartyId");
        final String side = upper(command.stringValueOfParameterNamedAllowingNull("side"));
        final BigDecimal nominal = command.bigDecimalValueOfParameterNamed("nominal");
        final BigDecimal price = command.bigDecimalValueOfParameterNamed("price");
        final BigDecimal accruedGiven = command.parameterExists("accruedInterest")
                ? command.bigDecimalValueOfParameterNamed("accruedInterest")
                : null;
        final LocalDate tradeDate = command.parameterExists("tradeDate") ? command.localDateValueOfParameterNamed("tradeDate") : today;
        final LocalDate settlementDate = command.parameterExists("settlementDate")
                ? command.localDateValueOfParameterNamed("settlementDate")
                : tradeDate;
        final String note = trimmed(command.stringValueOfParameterNamedAllowingNull("note"));
        final List<ApiParameterError> errors = new ArrayList<>();
        final DataValidatorBuilder v = new DataValidatorBuilder(errors).resource("securitytrade");
        v.reset().parameter("bookId").value(bookId).notNull();
        v.reset().parameter("securityId").value(securityId).notNull();
        v.reset().parameter("side").value(side).notBlank();
        if (side != null && !SecurityRules.SIDES.contains(side)) {
            v.reset().parameter("side").failWithCode("invalid", "side: BUY or SELL");
        }
        v.reset().parameter("nominal").value(nominal).notNull().positiveAmount();
        v.reset().parameter("price").value(price).notNull().positiveAmount();
        if (price != null && price.compareTo(MAX_PRICE) > 0) {
            v.reset().parameter("price").failWithCode("too.high", "price: percent of face value, at most 1000");
        }
        v.reset().parameter("accruedInterest").value(accruedGiven).ignoreIfNull().zeroOrPositiveAmount();
        v.reset().parameter("tradeDate").value(tradeDate).notNull().validateDateBeforeOrEqual(today);
        v.reset().parameter("settlementDate").value(settlementDate).notNull();
        if (tradeDate != null && settlementDate != null && settlementDate.isBefore(tradeDate)) {
            v.reset().parameter("settlementDate").failWithCode("before.trade", "settlementDate: on or after the trade date");
        }
        v.reset().parameter("note").value(note).ignoreIfNull().notExceedingLengthOf(500);
        v.throwValidationErrors();
        final BookData book = bookOf(bookId);
        final SecurityData security = this.store.security(securityId).orElseThrow(() -> SecurityNotFoundException.security(securityId));
        if (!security.currencyCode().equals(book.currencyCode())) {
            throw new GeneralPlatformDomainRuleException("error.msg.securitytrade.currency",
                    security.code() + " is in " + security.currencyCode() + "; book " + book.name() + " holds " + book.currencyCode() + ".",
                    securityId);
        }
        if (SecurityRules.BUY.equals(side) && !security.active()) {
            throw new GeneralPlatformDomainRuleException("error.msg.securitytrade.inactive",
                    security.code() + " is no longer dealt in: it can be sold, not bought.", securityId);
        }
        if (settlementDate.isBefore(security.issueDate()) || !settlementDate.isBefore(security.maturityDate())) {
            throw new GeneralPlatformDomainRuleException("error.msg.securitytrade.settlement.date",
                    "A trade in " + security.code() + " settles on or after its issue date, " + security.issueDate()
                            + ", and before it matures, " + security.maturityDate() + ".",
                    settlementDate);
        }
        if (counterpartyId != null) {
            activeCounterparty(counterpartyId);
        }
        final Long settlementId = command.parameterExists("settlementAccountId") ? command.longValueOfParameterNamed("settlementAccountId")
                : book.settlementAccountId();
        settlementAccount(settlementId, book.currencyCode());
        final int scale = this.store.decimalPlaces(book.currencyCode());
        if (nominal.stripTrailingZeros().scale() > scale) {
            throw invalid("nominal", nominal, "at most " + scale + " decimals");
        }
        if (accruedGiven != null && !security.bond() && accruedGiven.signum() != 0) {
            throw invalid("accruedInterest", accruedGiven, "a treasury bill pays no coupon, so none is bought or sold");
        }
        if (SecurityRules.SELL.equals(side)) {
            requireHeld(book, security, nominal, null);
        }
        final BigDecimal consideration = SecurityRules.consideration(nominal, price, scale);
        final BigDecimal accrued = accruedGiven != null ? accruedGiven.setScale(scale, java.math.RoundingMode.HALF_UP)
                : security.bond()
                        ? SecurityRules.accrued(nominal, security.couponRate(),
                                SecurityRules.days(SecurityRules.previousCoupon(security.issueDate(), security.maturityDate(),
                                        security.couponFrequency(), settlementDate), settlementDate),
                                security.dayCount(), scale)
                        : BigDecimal.ZERO.setScale(scale);
        final Long id = this.store.insertTrade(new SecurityStore.NewTrade(book.id(), security.id(), counterpartyId, side, nominal, price,
                consideration, accrued, consideration.add(accrued), tradeDate, settlementDate, settlementId, note, user.getId(), now()));
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("reference", SecurityStore.reference(id));
        changes.put("status", SecurityRules.CAPTURED);
        changes.put("consideration", consideration);
        changes.put("accruedInterest", accrued);
        changes.put("settlementAmount", consideration.add(accrued));
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(id).withOfficeId(book.officeId())
                .withResourceIdAsString(SecurityStore.reference(id)).with(changes).build();
    }

    /** A second person checks the ticket against the counterparty's confirmation. */
    public CommandProcessingResult verifyTrade(final JsonCommand command) {
        final AppUser user = this.context.authenticatedUser();
        final TradeData trade = lockedTrade(command.entityId(), SecurityRules.VERIFIED);
        if (user.getId().equals(trade.capturedById())) {
            throw new GeneralPlatformDomainRuleException("error.msg.securitytrade.verify.own",
                    "A trade is verified by someone other than the dealer who captured it.", trade.id());
        }
        if (trade.counterpartyId() != null) {
            activeCounterparty(trade.counterpartyId());
        }
        this.store.verifyTrade(trade.id(), user.getId(), now());
        return tradeResult(command, trade, SecurityRules.VERIFIED, Map.of());
    }

    /** Moves the money and the security, on or after the settlement date. */
    public CommandProcessingResult settleTrade(final JsonCommand command) {
        final AppUser user = this.context.authenticatedUser();
        final TradeData trade = lockedTrade(command.entityId(), SecurityRules.SETTLED);
        final LocalDate today = DateUtils.getBusinessLocalDate();
        if (today.isBefore(trade.settlementDate())) {
            throw new GeneralPlatformDomainRuleException("error.msg.securitytrade.settle.before.date",
                    "The trade settles on " + trade.settlementDate() + ".", trade.id(), trade.settlementDate());
        }
        final BookData book = bookOf(trade.bookId());
        final SecurityData security = this.store.security(trade.securityId()).orElseThrow();
        final int scale = this.store.decimalPlaces(book.currencyCode());
        final PositionData position = this.store.lockedPositionOf(book.id(), security.id(), trade.settlementDate(),
                security.bond()
                        ? SecurityRules.previousCoupon(security.issueDate(), security.maturityDate(), security.couponFrequency(),
                                trade.settlementDate())
                        : null);
        // posted on the settlement date, or on the day the position was last accrued to when that is later
        final LocalDate on = position.accruedTo().isAfter(trade.settlementDate()) ? position.accruedTo() : trade.settlementDate();
        if (!on.isBefore(security.maturityDate())) {
            throw new GeneralPlatformDomainRuleException("error.msg.securitytrade.matured",
                    security.code() + " matured on " + security.maturityDate() + ": cancel the trade.", trade.id());
        }
        final PositionData accrued = accrueTo(position, security, book, on, user, scale);
        final GLAccount settlement = this.journal.bankAccount(trade.settlementAccountId());
        final String transactionId = "SCT" + trade.id();
        final String description = (SecurityRules.BUY.equals(trade.side()) ? "Purchase of " : "Sale of ")
                + trade.nominal().stripTrailingZeros().toPlainString() + " " + security.code() + " at "
                + trade.price().stripTrailingZeros().toPlainString() + ", trade " + trade.reference();
        final Map<String, Object> changes = new LinkedHashMap<>();
        if (SecurityRules.BUY.equals(trade.side())) {
            final List<Line> lines = List.of(Line.debit(gl(book.investmentAccountId()), trade.consideration()),
                    Line.debit(gl(book.interestReceivableAccountId()), trade.accruedInterest()),
                    Line.credit(settlement, trade.settlementAmount()));
            this.journal.post(transactionId, book.officeId(), on, book.currencyCode(), description, trade.reference(), lines);
            // a position bought again after it was sold out or matured starts its coupons afresh
            final LocalDate lastCoupon = accrued.nominal().signum() == 0 && security.bond()
                    ? SecurityRules.previousCoupon(security.issueDate(), security.maturityDate(), security.couponFrequency(), on)
                    : accrued.lastCouponDate();
            this.store.updatePosition(accrued.id(), accrued.nominal().add(trade.nominal()),
                    accrued.carryingAmount().add(trade.consideration()), accrued.accruedInterest().add(trade.accruedInterest()),
                    accrued.accruedTo(), lastCoupon, SecurityRules.OPEN);
            this.store.settleTrade(trade.id(), null, null, user.getId(), now());
        } else {
            if (trade.nominal().compareTo(accrued.nominal()) > 0) {
                throw new GeneralPlatformDomainRuleException("error.msg.securitytrade.not.held",
                        "Book " + book.name() + " holds " + accrued.nominal().stripTrailingZeros().toPlainString() + " of "
                                + security.code() + "; it cannot sell " + trade.nominal().stripTrailingZeros().toPlainString() + ".",
                        trade.id());
            }
            final BigDecimal carryingOut = SecurityRules.share(accrued.carryingAmount(), trade.nominal(), accrued.nominal(), scale);
            final BigDecimal accruedOut = SecurityRules.share(accrued.accruedInterest(), trade.nominal(), accrued.nominal(), scale);
            final BigDecimal priceGain = money(trade.consideration().subtract(carryingOut), scale);
            final BigDecimal interestGain = money(trade.accruedInterest().subtract(accruedOut), scale);
            final List<Line> lines = new ArrayList<>();
            lines.add(Line.debit(settlement, trade.settlementAmount()));
            lines.add(Line.credit(gl(book.investmentAccountId()), carryingOut));
            lines.add(Line.credit(gl(book.interestReceivableAccountId()), accruedOut));
            signed(lines, gl(book.interestIncomeAccountId()), gl(book.interestIncomeAccountId()), interestGain);
            signed(lines, gl(book.gainAccountId()), gl(book.lossAccountId()), priceGain);
            this.journal.post(transactionId, book.officeId(), on, book.currencyCode(), description, trade.reference(), lines);
            final BigDecimal nominalLeft = accrued.nominal().subtract(trade.nominal());
            this.store.updatePosition(accrued.id(), nominalLeft, accrued.carryingAmount().subtract(carryingOut),
                    accrued.accruedInterest().subtract(accruedOut), accrued.accruedTo(), accrued.lastCouponDate(),
                    nominalLeft.signum() == 0 ? SecurityRules.CLOSED : SecurityRules.OPEN);
            this.store.settleTrade(trade.id(), carryingOut, priceGain, user.getId(), now());
            changes.put("carryingReleased", carryingOut);
            changes.put("gainLoss", priceGain);
        }
        this.store.insertPosting(accrued.id(), trade.id(), trade.side().equals(SecurityRules.BUY) ? "PURCHASE" : "SALE", transactionId, on,
                trade.settlementAmount(), user.getId(), now());
        changes.put("positionId", accrued.id());
        changes.put("transactionId", transactionId);
        return tradeResult(command, trade, SecurityRules.SETTLED, changes);
    }

    public CommandProcessingResult cancelTrade(final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), CANCEL_PARAMS);
        final String reason = trimmed(command.stringValueOfParameterNamedAllowingNull("reason"));
        final List<ApiParameterError> errors = new ArrayList<>();
        new DataValidatorBuilder(errors).resource("securitytrade").reset().parameter("reason").value(reason).notBlank()
                .notExceedingLengthOf(500);
        if (!errors.isEmpty()) {
            throw new PlatformApiDataValidationException(errors);
        }
        final TradeData trade = lockedTrade(command.entityId(), SecurityRules.CANCELLED);
        this.store.cancelTrade(trade.id(), reason, this.context.authenticatedUser().getId(), now());
        return tradeResult(command, trade, SecurityRules.CANCELLED, Map.of());
    }

    // ---- positions

    public List<PositionData> positions(final String status, final Long bookId) {
        readable();
        return this.store.positions(status, bookId, this.officeScope.pattern());
    }

    public PositionView position(final Long id) {
        readable();
        final PositionData p = this.store.position(id, this.officeScope.pattern())
                .orElseThrow(() -> SecurityNotFoundException.position(id));
        final SecurityData s = this.store.security(p.securityId()).orElseThrow();
        final LocalDate today = DateUtils.getBusinessLocalDate();
        final LocalDate next = s.bond() ? SecurityRules.nextCoupon(s.issueDate(), s.maturityDate(), s.couponFrequency(), p.lastCouponDate())
                : null;
        final int scale = this.store.decimalPlaces(p.currencyCode());
        return new PositionView(p, p.nominal().subtract(p.carryingAmount()), Math.max(0, SecurityRules.days(today, p.maturityDate())),
                MoneyMarketRules.bucket(today, p.maturityDate()), next,
                next == null ? null : SecurityRules.coupon(p.nominal(), s.couponRate(), s.couponFrequency(), scale),
                this.store.postings(id));
    }

    /** What the open positions hold, per currency, with each position's carrying amount and the coupon accrued. */
    public Portfolio portfolio() {
        readable();
        final LocalDate today = DateUtils.getBusinessLocalDate();
        final Map<String, List<PortfolioLine>> byCurrency = new TreeMap<>();
        for (final PositionData p : this.store.positions(SecurityRules.OPEN, null, this.officeScope.pattern())) {
            byCurrency.computeIfAbsent(p.currencyCode(), c -> new ArrayList<>())
                    .add(new PortfolioLine(p.id(), p.bookName(), p.securityCode(), p.securityName(), p.securityType(), p.maturityDate(),
                            Math.max(0, SecurityRules.days(today, p.maturityDate())), MoneyMarketRules.bucket(today, p.maturityDate()),
                            p.nominal(), p.carryingAmount(), p.nominal().subtract(p.carryingAmount()), p.accruedInterest()));
        }
        final List<PortfolioCurrency> currencies = new ArrayList<>();
        byCurrency.forEach((currency,
                lines) -> currencies.add(new PortfolioCurrency(currency, lines.size(),
                        lines.stream().map(PortfolioLine::nominal).reduce(BigDecimal.ZERO, BigDecimal::add),
                        lines.stream().map(PortfolioLine::carryingAmount).reduce(BigDecimal.ZERO, BigDecimal::add),
                        lines.stream().map(PortfolioLine::accruedInterest).reduce(BigDecimal.ZERO, BigDecimal::add), lines)));
        return new Portfolio(today, currencies);
    }

    /**
     * Brings every open position in the user's offices up to a date (default today): the carrying amount moves towards
     * the nominal and the coupon earned is recognised. A position already accrued to the date is left alone, so running
     * twice posts nothing more.
     */
    public CommandProcessingResult accrue(final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), ACCRUAL_PARAMS);
        final AppUser user = this.context.authenticatedUser();
        final LocalDate today = DateUtils.getBusinessLocalDate();
        final LocalDate asOf = command.parameterExists("asOfDate") ? command.localDateValueOfParameterNamed("asOfDate") : today;
        final List<ApiParameterError> errors = new ArrayList<>();
        new DataValidatorBuilder(errors).resource("securityaccrual").reset().parameter("asOfDate").value(asOf).notNull()
                .validateDateBeforeOrEqual(today);
        if (!errors.isEmpty()) {
            throw new PlatformApiDataValidationException(errors);
        }
        int accrued = 0;
        BigDecimal amortised = BigDecimal.ZERO;
        BigDecimal coupons = BigDecimal.ZERO;
        for (final Long id : this.store.positionsToAccrue(asOf, this.officeScope.pattern())) {
            final PositionData before = this.store.lockPosition(id).orElseThrow();
            final SecurityData security = this.store.security(before.securityId()).orElseThrow();
            final BookData book = this.store.book(before.bookId(), "%").orElseThrow();
            final int scale = this.store.decimalPlaces(book.currencyCode());
            final PositionData after = accrueTo(before, security, book, asOf, user, scale);
            if (after != before) {
                accrued++;
                amortised = amortised.add(after.carryingAmount().subtract(before.carryingAmount()));
                coupons = coupons.add(after.accruedInterest().subtract(before.accruedInterest()));
            }
        }
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("asOfDate", asOf.toString());
        changes.put("positions", accrued);
        changes.put("amortised", amortised.setScale(2, java.math.RoundingMode.HALF_UP));
        changes.put("couponAccrued", coupons.setScale(2, java.math.RoundingMode.HALF_UP));
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).with(changes).build();
    }

    /** Receives a bond's coupon due on a coupon date: the next one after the last received, on or before today. */
    public CommandProcessingResult coupon(final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), COUPON_PARAMS);
        final AppUser user = this.context.authenticatedUser();
        final LocalDate today = DateUtils.getBusinessLocalDate();
        final PositionData position = lockedOpenPosition(command.entityId());
        final SecurityData security = this.store.security(position.securityId()).orElseThrow();
        if (!security.bond()) {
            throw new GeneralPlatformDomainRuleException("error.msg.securityposition.no.coupon",
                    security.code() + " is a treasury bill: it pays no coupon.", position.id());
        }
        final LocalDate due = SecurityRules.nextCoupon(security.issueDate(), security.maturityDate(), security.couponFrequency(),
                position.lastCouponDate());
        final LocalDate couponDate = command.parameterExists("couponDate") ? command.localDateValueOfParameterNamed("couponDate") : due;
        if (due == null || !due.isBefore(security.maturityDate()) || !due.equals(couponDate)) {
            throw new GeneralPlatformDomainRuleException("error.msg.securityposition.coupon.date",
                    due == null || !due.isBefore(security.maturityDate()) ? "Only the last coupon is left: it is paid at maturity."
                            : "The next coupon due is on " + due + ".",
                    position.id(), due);
        }
        if (today.isBefore(couponDate)) {
            throw new GeneralPlatformDomainRuleException("error.msg.securityposition.coupon.early",
                    "The coupon is paid on " + couponDate + ".", position.id(), couponDate);
        }
        final BookData book = this.store.book(position.bookId(), "%").orElseThrow();
        final int scale = this.store.decimalPlaces(book.currencyCode());
        final PositionData accrued = accrueTo(position, security, book, couponDate, user, scale);
        final BigDecimal afterCoupon = SecurityRules.accrued(accrued.nominal(), security.couponRate(),
                SecurityRules.days(couponDate, accrued.accruedTo()), security.dayCount(), scale);
        final BigDecimal cleared = money(accrued.accruedInterest().subtract(afterCoupon).max(BigDecimal.ZERO), scale);
        final BigDecimal cash = SecurityRules.coupon(accrued.nominal(), security.couponRate(), security.couponFrequency(), scale);
        final List<Line> lines = new ArrayList<>();
        lines.add(Line.debit(gl(book.settlementAccountId()), cash));
        lines.add(Line.credit(gl(book.interestReceivableAccountId()), cleared));
        signed(lines, gl(book.interestIncomeAccountId()), gl(book.interestIncomeAccountId()), cash.subtract(cleared));
        final String transactionId = "SCC" + position.id() + "-" + couponDate.format(DAY);
        this.journal.post(transactionId, book.officeId(), couponDate, book.currencyCode(),
                "Coupon on " + accrued.nominal().stripTrailingZeros().toPlainString() + " " + security.code() + " due " + couponDate,
                security.code(), lines);
        this.store.updatePosition(position.id(), accrued.nominal(), accrued.carryingAmount(), accrued.accruedInterest().subtract(cleared),
                accrued.accruedTo(), couponDate, SecurityRules.OPEN);
        this.store.insertPosting(position.id(), null, "COUPON", transactionId, couponDate, cash, user.getId(), now());
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("couponDate", couponDate.toString());
        changes.put("amount", cash);
        changes.put("accruedCleared", cleared);
        changes.put("transactionId", transactionId);
        return positionResult(command, position, changes);
    }

    /** Receives the nominal and the last coupon at maturity, clearing the position. */
    public CommandProcessingResult mature(final JsonCommand command) {
        final AppUser user = this.context.authenticatedUser();
        final LocalDate today = DateUtils.getBusinessLocalDate();
        final PositionData position = lockedOpenPosition(command.entityId());
        final SecurityData security = this.store.security(position.securityId()).orElseThrow();
        if (today.isBefore(security.maturityDate())) {
            throw new GeneralPlatformDomainRuleException("error.msg.securityposition.not.matured",
                    security.code() + " matures on " + security.maturityDate() + ".", position.id(), security.maturityDate());
        }
        if (security.bond() && SecurityRules
                .nextCoupon(security.issueDate(), security.maturityDate(), security.couponFrequency(), position.lastCouponDate())
                .isBefore(security.maturityDate())) {
            throw new GeneralPlatformDomainRuleException("error.msg.securityposition.coupon.outstanding",
                    "Receive the coupons due before maturity first.", position.id());
        }
        final BookData book = this.store.book(position.bookId(), "%").orElseThrow();
        final int scale = this.store.decimalPlaces(book.currencyCode());
        final PositionData accrued = accrueTo(position, security, book, security.maturityDate(), user, scale);
        final BigDecimal coupon = security.bond()
                ? SecurityRules.coupon(accrued.nominal(), security.couponRate(), security.couponFrequency(), scale)
                : BigDecimal.ZERO.setScale(scale);
        final BigDecimal cash = money(accrued.nominal().add(coupon), scale);
        final List<Line> lines = new ArrayList<>();
        lines.add(Line.debit(gl(book.settlementAccountId()), cash));
        lines.add(Line.credit(gl(book.investmentAccountId()), accrued.carryingAmount()));
        lines.add(Line.credit(gl(book.interestReceivableAccountId()), accrued.accruedInterest()));
        signed(lines, gl(book.interestIncomeAccountId()), gl(book.interestIncomeAccountId()),
                cash.subtract(accrued.carryingAmount()).subtract(accrued.accruedInterest()));
        final String transactionId = "SCM" + position.id();
        this.journal.post(transactionId, book.officeId(), security.maturityDate(), book.currencyCode(),
                "Maturity of " + accrued.nominal().stripTrailingZeros().toPlainString() + " " + security.code(), security.code(), lines);
        this.store.updatePosition(position.id(), BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, security.maturityDate(),
                security.bond() ? security.maturityDate() : accrued.lastCouponDate(), SecurityRules.CLOSED);
        this.store.insertPosting(position.id(), null, "MATURITY", transactionId, security.maturityDate(), cash, user.getId(), now());
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("amount", cash);
        changes.put("nominal", money(accrued.nominal(), scale));
        changes.put("coupon", coupon);
        changes.put("transactionId", transactionId);
        return positionResult(command, position, changes);
    }

    // ---- helpers

    /**
     * Posts a position's amortisation and coupon from its last accrual to {@code date} (never past maturity) and
     * returns it as it then stands; the same object when there was nothing to post.
     */
    private PositionData accrueTo(final PositionData p, final SecurityData security, final BookData book, final LocalDate date,
            final AppUser user, final int scale) {
        final LocalDate to = date.isAfter(security.maturityDate()) ? security.maturityDate() : date;
        if (!to.isAfter(p.accruedTo()) || p.nominal().signum() == 0) {
            if (p.nominal().signum() == 0 && to.isAfter(p.accruedTo())) {
                this.store.updatePosition(p.id(), p.nominal(), p.carryingAmount(), p.accruedInterest(), to, p.lastCouponDate(), p.status());
                return withAccrual(p, p.carryingAmount(), p.accruedInterest(), to);
            }
            return p;
        }
        final BigDecimal amortisation = SecurityRules.amortisation(p.carryingAmount(), p.nominal(), p.accruedTo(), to,
                security.maturityDate(), scale);
        final BigDecimal coupon = security.bond()
                ? SecurityRules.accrued(p.nominal(), security.couponRate(), SecurityRules.days(p.accruedTo(), to), security.dayCount(),
                        scale)
                : BigDecimal.ZERO.setScale(scale);
        final List<Line> lines = new ArrayList<>();
        final GLAccount income = gl(book.interestIncomeAccountId());
        if (amortisation.signum() > 0) {
            lines.add(Line.debit(gl(book.investmentAccountId()), amortisation));
            lines.add(Line.credit(income, amortisation));
        } else if (amortisation.signum() < 0) {
            lines.add(Line.debit(income, amortisation.negate()));
            lines.add(Line.credit(gl(book.investmentAccountId()), amortisation.negate()));
        }
        if (coupon.signum() > 0) {
            lines.add(Line.debit(gl(book.interestReceivableAccountId()), coupon));
            lines.add(Line.credit(income, coupon));
        }
        if (!lines.isEmpty()) {
            final String transactionId = "SCA" + p.id() + "-" + to.format(DAY);
            this.journal.post(transactionId, book.officeId(), to, book.currencyCode(), "Accrual on " + security.code() + " to " + to,
                    security.code(), lines);
            this.store.insertPosting(p.id(), null, "ACCRUAL", transactionId, to, amortisation.add(coupon), user.getId(), now());
        }
        final BigDecimal carrying = p.carryingAmount().add(amortisation);
        final BigDecimal accruedInterest = p.accruedInterest().add(coupon);
        this.store.updatePosition(p.id(), p.nominal(), carrying, accruedInterest, to, p.lastCouponDate(), p.status());
        return withAccrual(p, carrying, accruedInterest, to);
    }

    private static PositionData withAccrual(final PositionData p, final BigDecimal carrying, final BigDecimal accrued, final LocalDate to) {
        return new PositionData(p.id(), p.bookId(), p.bookName(), p.officeId(), p.securityId(), p.securityCode(), p.securityName(),
                p.securityType(), p.currencyCode(), p.maturityDate(), p.nominal(), carrying, accrued, to, p.lastCouponDate(), p.status());
    }

    /**
     * A line for a signed amount: positive is credited to {@code credit}, negative debited to {@code debit}; zero is
     * none.
     */
    private static void signed(final List<Line> lines, final GLAccount credit, final GLAccount debit, final BigDecimal amount) {
        if (amount.signum() > 0) {
            lines.add(Line.credit(credit, amount));
        } else if (amount.signum() < 0) {
            lines.add(Line.debit(debit, amount.negate()));
        }
    }

    private void requireHeld(final BookData book, final SecurityData security, final BigDecimal nominal, final Long exceptTradeId) {
        final BigDecimal held = this.store.positionOf(book.id(), security.id()).map(PositionData::nominal).orElse(BigDecimal.ZERO);
        final BigDecimal pending = this.store.pendingSales(book.id(), security.id(), exceptTradeId);
        if (nominal.add(pending).compareTo(held) > 0) {
            throw new GeneralPlatformDomainRuleException("error.msg.securitytrade.not.held",
                    "Book " + book.name() + " holds " + held.stripTrailingZeros().toPlainString() + " of " + security.code() + ", with "
                            + pending.stripTrailingZeros().toPlainString() + " already being sold; it cannot sell "
                            + nominal.stripTrailingZeros().toPlainString() + " more.",
                    security.id(), held, pending);
        }
    }

    private TradeData lockedTrade(final Long id, final String to) {
        final TradeData trade = this.store.lockTrade(id, this.officeScope.pattern()).orElseThrow(() -> SecurityNotFoundException.trade(id));
        final String problem = SecurityRules.transitionProblem(trade.status(), to);
        if (problem != null) {
            throw new GeneralPlatformDomainRuleException("error.msg.securitytrade.status", problem, trade.id(), trade.status());
        }
        return trade;
    }

    private PositionData lockedOpenPosition(final Long id) {
        this.store.position(id, this.officeScope.pattern()).orElseThrow(() -> SecurityNotFoundException.position(id));
        final PositionData p = this.store.lockPosition(id).orElseThrow(() -> SecurityNotFoundException.position(id));
        if (!SecurityRules.OPEN.equals(p.status()) || p.nominal().signum() == 0) {
            throw new GeneralPlatformDomainRuleException("error.msg.securityposition.closed", "The position holds nothing.", id);
        }
        return p;
    }

    private BookData bookOf(final Long id) {
        return this.store.book(id, this.officeScope.pattern()).orElseThrow(() -> SecurityNotFoundException.book(id));
    }

    private CounterpartyData activeCounterparty(final Long id) {
        final CounterpartyData counterparty = this.moneyMarketStore.counterparty(id)
                .orElseThrow(() -> SecurityNotFoundException.counterparty(id));
        if (!counterparty.active()) {
            throw new GeneralPlatformDomainRuleException("error.msg.mmcounterparty.inactive",
                    "The treasury no longer deals with " + counterparty.name() + ".", id);
        }
        return counterparty;
    }

    private void readable() {
        this.context.authenticatedUser().validateHasReadPermission("SECURITY");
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

    private void settlementAccount(final Long accountId, final String currency) {
        requireCurrency(this.journal.bankAccount(accountId), currency, "settlementAccountId");
    }

    private static void requireCurrency(final GLAccount account, final String currency, final String parameter) {
        if (account.getCurrencyCode() != null && !account.getCurrencyCode().equals(currency)) {
            throw invalid(parameter, account.getId(),
                    "the account takes entries in " + account.getCurrencyCode() + " only, not " + currency);
        }
    }

    private static Long idOr(final JsonCommand command, final String parameter, final Long stored) {
        return command.parameterExists(parameter) ? command.longValueOfParameterNamed(parameter) : stored;
    }

    private static CommandProcessingResult tradeResult(final JsonCommand command, final TradeData trade, final String status,
            final Map<String, Object> extra) {
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("reference", trade.reference());
        changes.put("status", status);
        changes.putAll(extra);
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(trade.id())
                .withOfficeId(trade.officeId()).withResourceIdAsString(trade.reference()).with(changes).build();
    }

    private static CommandProcessingResult positionResult(final JsonCommand command, final PositionData position,
            final Map<String, Object> changes) {
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(position.id())
                .withOfficeId(position.officeId()).with(changes).build();
    }

    private static PlatformApiDataValidationException invalid(final String parameter, final Object value, final String why) {
        return new PlatformApiDataValidationException(List.of(ApiParameterError
                .parameterError("validation.msg.security." + parameter + ".invalid", parameter + ": " + why + ".", parameter, value)));
    }

    private static void change(final Map<String, Object> changes, final String name, final Object before, final Object after) {
        if (before == null ? after != null : !before.equals(after)) {
            changes.put(name, after);
        }
    }

    private static String trimmed(final String value) {
        if (value == null) {
            return null;
        }
        final String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String upper(final String value) {
        final String trimmed = trimmed(value);
        return trimmed == null ? null : trimmed.toUpperCase(Locale.ROOT);
    }

    private static BigDecimal money(final BigDecimal amount, final int scale) {
        return amount.setScale(scale, java.math.RoundingMode.HALF_UP);
    }

    private static LocalDateTime now() {
        return DateUtils.getLocalDateTimeOfTenant();
    }
}
