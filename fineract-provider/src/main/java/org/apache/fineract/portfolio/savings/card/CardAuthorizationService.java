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
package org.apache.fineract.portfolio.savings.card;

import static org.apache.fineract.portfolio.creditarrangement.CreditJson.fail;
import static org.apache.fineract.portfolio.creditarrangement.CreditJson.has;
import static org.apache.fineract.portfolio.creditarrangement.CreditJson.number;
import static org.apache.fineract.portfolio.creditarrangement.CreditJson.text;
import static org.apache.fineract.portfolio.creditarrangement.CreditJson.throwIf;
import static org.apache.fineract.portfolio.creditarrangement.CreditJson.upper;
import static org.apache.fineract.portfolio.creditarrangement.CreditJson.whole;

import com.google.gson.JsonElement;
import java.math.BigDecimal;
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
import lombok.extern.slf4j.Slf4j;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResultBuilder;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.organisation.monetary.domain.Money;
import org.apache.fineract.portfolio.creditarrangement.CreditArrangementNotFoundException;
import org.apache.fineract.portfolio.creditarrangement.CreditJson;
import org.apache.fineract.portfolio.paymentdetail.domain.PaymentDetail;
import org.apache.fineract.portfolio.paymentdetail.service.PaymentDetailWritePlatformService;
import org.apache.fineract.portfolio.savings.SavingsTransactionBooleanValues;
import org.apache.fineract.portfolio.savings.card.register.CardRegisterService;
import org.apache.fineract.portfolio.savings.domain.SavingsAccount;
import org.apache.fineract.portfolio.savings.domain.SavingsAccountAssembler;
import org.apache.fineract.portfolio.savings.domain.SavingsAccountRepositoryWrapper;
import org.apache.fineract.portfolio.savings.domain.SavingsAccountTransaction;
import org.apache.fineract.portfolio.savings.domain.SavingsAccountTransactionRepository;
import org.apache.fineract.portfolio.savings.pricing.PricingStore;
import org.apache.fineract.portfolio.savings.service.SavingsAccountDomainService;
import org.springframework.stereotype.Service;

/**
 * Card authorizations on savings accounts. An authorization is APPROVED (its amount is put on hold on the account and
 * stays PENDING) or DECLINED with a reason, never an error, so a card processor always gets a decision. A pending
 * authorization is adjusted (an incremental authorization), reversed, expired by the job after its hold days, or
 * settled. A settlement releases the hold and debits what the card network settled, which may be more or less than was
 * held. A settlement is owed to the network whatever the balance, so it is posted even when it takes the account below
 * zero or past its overdraft: a technical overdraft, recorded on the authorization and listed for collections. A
 * settlement with no authorization (an offline card payment) is a force post. A settled authorization can be refunded,
 * in part or in whole. Every step is kept as an event.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CardAuthorizationService {

    static final String PENDING = "PENDING";
    static final String DECLINED = "DECLINED";
    static final String SETTLED = "SETTLED";
    static final String REVERSED = "REVERSED";
    static final String EXPIRED = "EXPIRED";
    static final String HOLD_DAYS = "card-authorization-hold-days";
    private static final String RESOURCE = "cardauthorization";
    private static final int DEFAULT_HOLD_DAYS = 7;
    private static final BigDecimal MAX_AMOUNT = new BigDecimal("1E13");
    private static final DateTimeFormatter ISO = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final Set<String> AUTHORIZE = Set.of("savingsId", "accountNo", "externalRef", "amount", "currencyCode", "cardRef",
            "merchantName", "merchantCategory", "merchantCountry", "holdDays", "note");
    private static final Set<String> FORCE_POST = Set.of("savingsId", "accountNo", "externalRef", "amount", "currencyCode", "cardRef",
            "merchantName", "merchantCategory", "merchantCountry", "paymentTypeId", "note");
    private static final Set<String> ADJUST = Set.of("amount", "note");
    private static final Set<String> SETTLE = Set.of("amount", "paymentTypeId", "note");
    private static final Set<String> NOTE_ONLY = Set.of("note");
    private static final Set<String> REFUND = Set.of("amount", "paymentTypeId", "note");

    private final CardStore store;
    private final PricingStore pricing;
    private final SavingsAccountAssembler accounts;
    private final SavingsAccountRepositoryWrapper accountRepository;
    private final SavingsAccountTransactionRepository transactionRepository;
    private final SavingsAccountDomainService domainService;
    private final PaymentDetailWritePlatformService paymentDetails;
    private final FromJsonHelper fromJsonHelper;
    private final PlatformSecurityContext context;
    private final CardRegisterService cardRegister;

    // ---- authorize -----------------------------------------------------------------------------------------------

    public CommandProcessingResult authorize(final JsonCommand command) {
        final JsonElement element = CreditJson.parse(this.fromJsonHelper, command.json(), AUTHORIZE);
        final Request request = request(element, true);
        this.store.lockSavings(request.savingsId());
        final Optional<CardStore.Authorization> existing = this.store.byExternalRef(request.externalRef());
        if (existing.isPresent()) {
            return replay(command, existing.get(), request);
        }
        final CardStore.Account account = this.store.account(request.savingsId())
                .orElseThrow(() -> new CreditArrangementNotFoundException("savingsaccount", request.savingsId()));
        String decline = eligibility(account, request.currencyCode());
        if (decline == null) {
            // a card the register knows declines while it is not active, expired, or on another account (row 87)
            decline = this.cardRegister.declineFor(account.id(), request.cardRef());
        }
        SavingsAccount savings = null;
        if (decline == null) {
            savings = this.accounts.assembleFrom(account.id(), false);
            if (request.amount().compareTo(available(savings)) > 0) {
                decline = "INSUFFICIENT_FUNDS";
            } else {
                decline = limitDecline(account.id(), request.amount());
            }
        }
        final int holdDays = request.holdDays() != null ? request.holdDays() : configuredHoldDays();
        final LocalDateTime at = CardStore.now();
        final LocalDateTime expiresAt = decline == null ? at.plusDays(holdDays) : null;
        final Long by = me();
        final Long id = this.store.insert(new CardStore.NewAuthorization(request.externalRef(), account.id(), request.cardRef(),
                request.merchantName(), request.merchantCategory(), request.merchantCountry(), request.currencyCode(), request.amount(),
                decline == null ? PENDING : DECLINED, decline, at, expiresAt, request.note()), by);
        Long holdTransactionId = null;
        if (decline == null) {
            holdTransactionId = hold(savings, request.amount(), "Card authorization " + request.externalRef());
            this.store.setHold(id, request.amount(), holdTransactionId, by);
            this.store.event(id, "AUTHORIZED", request.amount(), holdTransactionId, request.note(), by);
        } else {
            this.store.event(id, "DECLINED", request.amount(), null, decline, by);
        }
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("decision", decline == null ? "APPROVED" : "DECLINED");
        if (decline != null) {
            changes.put("declineReason", decline);
        }
        changes.put("externalRef", request.externalRef());
        changes.put("amount", plain(request.amount()));
        if (holdTransactionId != null) {
            changes.put("holdTransactionId", holdTransactionId);
            changes.put("expiresAt", expiresAt.toString());
        }
        if (savings != null) {
            changes.put("availableBalance", plain(available(savings)));
        }
        return result(command, id, account, changes);
    }

    /** The same external reference sent again: the decision already made, provided it is the same authorization. */
    private CommandProcessingResult replay(final JsonCommand command, final CardStore.Authorization a, final Request request) {
        if (!a.savingsId().equals(request.savingsId()) || a.requestedAmount().compareTo(request.amount()) != 0) {
            throw new GeneralPlatformDomainRuleException("error.msg.cardauthorization.external.ref.taken", "External reference "
                    + a.externalRef() + " is another authorization's: a different account or amount needs its own reference.",
                    a.externalRef());
        }
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("decision", DECLINED.equals(a.status()) ? "DECLINED" : "APPROVED");
        if (a.declineReason() != null) {
            changes.put("declineReason", a.declineReason());
        }
        changes.put("externalRef", a.externalRef());
        changes.put("status", a.status());
        changes.put("replayed", true);
        return result(command, a.id(), this.store.account(a.savingsId()).orElseThrow(), changes);
    }

    // ---- adjust --------------------------------------------------------------------------------------------------

    public CommandProcessingResult adjust(final JsonCommand command) {
        final CardStore.Authorization a = locked(command.entityId());
        requireStatus(a, "be adjusted", PENDING);
        final JsonElement element = CreditJson.parse(this.fromJsonHelper, command.json(), ADJUST);
        final List<ApiParameterError> errors = new ArrayList<>();
        final BigDecimal amount = amount(element, "amount", true, errors);
        final String note = note(element, errors);
        throwIf(errors);
        final CardStore.Account account = this.store.account(a.savingsId()).orElseThrow();
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("externalRef", a.externalRef());
        if (amount.compareTo(a.heldAmount()) == 0) {
            changes.put("decision", "APPROVED");
            changes.put("amount", plain(amount));
            return result(command, a.id(), account, changes);
        }
        final SavingsAccount savings = this.accounts.assembleFrom(a.savingsId(), false);
        final Long by = me();
        if (amount.compareTo(a.heldAmount()) > 0) {
            final BigDecimal increase = amount.subtract(a.heldAmount());
            final String decline = increase.compareTo(available(savings)) > 0 ? "INSUFFICIENT_FUNDS"
                    : limitDecline(a.savingsId(), increase);
            if (decline != null) {
                this.store.event(a.id(), "ADJUST_DECLINED", amount, null, decline, by);
                changes.put("decision", "DECLINED");
                changes.put("declineReason", decline);
                changes.put("amount", plain(a.heldAmount()));
                return result(command, a.id(), account, changes);
            }
        }
        release(savings, a.holdTransactionId(), a.savingsId());
        final Long holdTransactionId = hold(savings, amount, "Card authorization " + a.externalRef());
        this.store.setHold(a.id(), amount, holdTransactionId, by);
        this.store.event(a.id(), "ADJUSTED", amount, holdTransactionId, note, by);
        changes.put("decision", "APPROVED");
        changes.put("amount", plain(amount));
        changes.put("previousAmount", plain(a.heldAmount()));
        changes.put("holdTransactionId", holdTransactionId);
        changes.put("availableBalance", plain(available(savings)));
        return result(command, a.id(), account, changes);
    }

    // ---- settle --------------------------------------------------------------------------------------------------

    public CommandProcessingResult settle(final JsonCommand command) {
        if (command.entityId() == null) {
            return forcePost(command);
        }
        final CardStore.Authorization a = locked(command.entityId());
        requireStatus(a, "be settled", PENDING, EXPIRED);
        final JsonElement element = CreditJson.parse(this.fromJsonHelper, command.json(), SETTLE);
        final List<ApiParameterError> errors = new ArrayList<>();
        BigDecimal amount = amount(element, "amount", false, errors);
        final String note = note(element, errors);
        throwIf(errors);
        if (amount == null) {
            amount = PENDING.equals(a.status()) ? a.heldAmount() : a.requestedAmount();
        }
        final CardStore.Account account = this.store.account(a.savingsId()).orElseThrow();
        final SavingsAccount savings = this.accounts.assembleFrom(a.savingsId(), false);
        if (PENDING.equals(a.status())) {
            release(savings, a.holdTransactionId(), a.savingsId());
        }
        final Map<String, Object> changes = new LinkedHashMap<>();
        settleOn(command, savings, a.id(), amount, note, changes);
        changes.put("externalRef", a.externalRef());
        if (PENDING.equals(a.status())) {
            changes.put("released", plain(a.heldAmount()));
        } else {
            changes.put("settledAfterExpiry", true);
        }
        return result(command, a.id(), account, changes);
    }

    /** A settlement with no authorization before it: an offline card payment the network has already made. */
    private CommandProcessingResult forcePost(final JsonCommand command) {
        final JsonElement element = CreditJson.parse(this.fromJsonHelper, command.json(), FORCE_POST);
        final Request request = request(element, false);
        this.store.lockSavings(request.savingsId());
        if (this.store.byExternalRef(request.externalRef()).isPresent()) {
            throw new GeneralPlatformDomainRuleException("error.msg.cardauthorization.external.ref.taken",
                    "External reference " + request.externalRef() + " is already an authorization: settle that one instead.",
                    request.externalRef());
        }
        final CardStore.Account account = this.store.account(request.savingsId())
                .orElseThrow(() -> new CreditArrangementNotFoundException("savingsaccount", request.savingsId()));
        if (!account.currencyCode().equals(request.currencyCode())) {
            throw new GeneralPlatformDomainRuleException("error.msg.cardauthorization.currency.mismatch",
                    "Savings account " + account.accountNo() + " is in " + account.currencyCode() + ", not " + request.currencyCode() + ".",
                    request.currencyCode());
        }
        final Long by = me();
        final Long id = this.store.insert(new CardStore.NewAuthorization(request.externalRef(), account.id(), request.cardRef(),
                request.merchantName(), request.merchantCategory(), request.merchantCountry(), request.currencyCode(), request.amount(),
                PENDING, null, CardStore.now(), null, request.note()), by);
        this.store.event(id, "FORCE_POSTED", request.amount(), null, request.note(), by);
        final SavingsAccount savings = this.accounts.assembleFrom(account.id(), false);
        final Map<String, Object> changes = new LinkedHashMap<>();
        settleOn(command, savings, id, request.amount(), request.note(), changes);
        changes.put("externalRef", request.externalRef());
        changes.put("forcePosted", true);
        return result(command, id, account, changes);
    }

    private void settleOn(final JsonCommand command, final SavingsAccount savings, final Long id, final BigDecimal amount,
            final String note, final Map<String, Object> changes) {
        final PaymentDetail paymentDetail = has(command.parsedJson(), "paymentTypeId")
                ? this.paymentDetails.createAndPersistPaymentDetail(command, new LinkedHashMap<>())
                : null;
        savings.allowTechnicalOverdraft();
        final SavingsTransactionBooleanValues forced = new SavingsTransactionBooleanValues(false, true, false, false, false, true);
        final SavingsAccountTransaction debit = this.domainService.handleWithdrawal(savings, ISO, DateUtils.getBusinessLocalDate(), amount,
                paymentDetail, forced, false);
        final BigDecimal over = CardFunds.technicalOverdraft(savings.getAccountBalance(), savings.isAllowOverdraft(),
                savings.getOverdraftLimit());
        final Long by = me();
        this.store.settle(id, amount, debit.getId(), over.signum() > 0 ? over : null, by);
        this.store.event(id, "SETTLED", amount, debit.getId(), note, by);
        if (over.signum() > 0) {
            this.store.event(id, "TECHNICAL_OVERDRAFT", over, debit.getId(), null, by);
            log.warn("Card settlement {} took savings account {} {} past what it may be overdrawn", id, savings.getId(), plain(over));
        }
        changes.put("decision", "SETTLED");
        changes.put("amount", plain(amount));
        changes.put("transactionId", debit.getId());
        changes.put("balance", plain(savings.getAccountBalance()));
        if (over.signum() > 0) {
            changes.put("technicalOverdraft", plain(over));
        }
    }

    // ---- reverse, refund, expire ---------------------------------------------------------------------------------

    public CommandProcessingResult reverse(final JsonCommand command) {
        final CardStore.Authorization a = locked(command.entityId());
        requireStatus(a, "be reversed", PENDING);
        final JsonElement element = CreditJson.parse(this.fromJsonHelper, blankToEmpty(command.json()), NOTE_ONLY);
        final List<ApiParameterError> errors = new ArrayList<>();
        final String note = note(element, errors);
        throwIf(errors);
        final SavingsAccount savings = this.accounts.assembleFrom(a.savingsId(), false);
        final Long releaseId = release(savings, a.holdTransactionId(), a.savingsId());
        final Long by = me();
        this.store.end(a.id(), REVERSED, by);
        this.store.event(a.id(), "REVERSED", a.heldAmount(), releaseId, note, by);
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("status", REVERSED);
        changes.put("released", plain(a.heldAmount()));
        changes.put("availableBalance", plain(available(savings)));
        return result(command, a.id(), this.store.account(a.savingsId()).orElseThrow(), changes);
    }

    public CommandProcessingResult refund(final JsonCommand command) {
        final CardStore.Authorization a = locked(command.entityId());
        requireStatus(a, "be refunded", SETTLED);
        final JsonElement element = CreditJson.parse(this.fromJsonHelper, command.json(), REFUND);
        final List<ApiParameterError> errors = new ArrayList<>();
        final BigDecimal amount = amount(element, "amount", true, errors);
        final String note = note(element, errors);
        throwIf(errors);
        final BigDecimal refunded = a.refundedAmount() == null ? BigDecimal.ZERO : a.refundedAmount();
        final BigDecimal left = a.settledAmount().subtract(refunded);
        if (amount.compareTo(left) > 0) {
            throw new GeneralPlatformDomainRuleException("error.msg.cardauthorization.refund.too.large",
                    "At most " + plain(left).toPlainString() + " of this settlement is left to refund.", amount);
        }
        final PaymentDetail paymentDetail = has(command.parsedJson(), "paymentTypeId")
                ? this.paymentDetails.createAndPersistPaymentDetail(command, new LinkedHashMap<>())
                : null;
        final SavingsAccount savings = this.accounts.assembleFrom(a.savingsId(), false);
        final SavingsAccountTransaction credit = this.domainService.handleDeposit(savings, ISO, DateUtils.getBusinessLocalDate(), amount,
                paymentDetail, false, true, false);
        final Long by = me();
        this.store.setRefunded(a.id(), refunded.add(amount), by);
        this.store.event(a.id(), "REFUNDED", amount, credit.getId(), note, by);
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("refunded", plain(amount));
        changes.put("refundedInAll", plain(refunded.add(amount)));
        changes.put("transactionId", credit.getId());
        return result(command, a.id(), this.store.account(a.savingsId()).orElseThrow(), changes);
    }

    /**
     * Releases the holds of pending authorizations past their hold days. One authorization at a time: the job's caller
     * commits each.
     */
    public List<Long> dueToExpire() {
        return this.store.dueToExpire(CardStore.now());
    }

    public void expire(final Long id) {
        final CardStore.Authorization a = this.store.byId(id).orElse(null);
        if (a == null) {
            return;
        }
        this.store.lockSavings(a.savingsId());
        this.store.lock(id);
        final CardStore.Authorization now = this.store.byId(id).orElseThrow();
        if (!PENDING.equals(now.status()) || now.expiresAt() == null || !now.expiresAt().isBefore(CardStore.now())) {
            return;
        }
        final SavingsAccount savings = this.accounts.assembleFrom(now.savingsId(), false);
        final Long releaseId = release(savings, now.holdTransactionId(), now.savingsId());
        final Long by = this.context.getAuthenticatedUserIfPresent() == null ? null : this.context.getAuthenticatedUserIfPresent().getId();
        this.store.end(id, EXPIRED, by);
        this.store.event(id, "EXPIRED", now.heldAmount(), releaseId, null, by);
    }

    // ---- holds ---------------------------------------------------------------------------------------------------

    /** Puts an amount on hold on the account, as Fineract's own hold does, with the card's reference as the reason. */
    private Long hold(final SavingsAccount savings, final BigDecimal amount, final String reason) {
        final SavingsAccountTransaction hold = this.domainService.handleHold(savings, amount, DateUtils.getBusinessLocalDate(), false);
        final Money after = Money.of(savings.getCurrency(), savings.getAccountBalance()).minus(savings.getSavingsHoldAmount())
                .minus(amount);
        savings.holdAmount(amount);
        hold.setRunningBalance(after);
        hold.updateReason(reason.length() > 100 ? reason.substring(0, 100) : reason);
        this.transactionRepository.saveAndFlush(hold);
        this.accountRepository.saveAndFlush(savings);
        return hold.getId();
    }

    /** Releases a card hold, as Fineract's own release does. */
    private Long release(final SavingsAccount savings, final Long holdTransactionId, final Long savingsId) {
        final SavingsAccountTransaction hold = this.transactionRepository.findOneByIdAndSavingsAccountId(holdTransactionId, savingsId);
        if (hold == null || hold.getReleaseIdOfHoldAmountTransaction() != null) {
            return null;
        }
        final SavingsAccountTransaction release = SavingsAccountTransaction.releaseAmount(hold, DateUtils.getBusinessLocalDate());
        savings.releaseOnHoldAmount(hold.getAmount());
        release.setRunningBalance(Money.of(savings.getCurrency(), savings.getAccountBalance()).minus(savings.getSavingsHoldAmount()));
        this.transactionRepository.saveAndFlush(release);
        hold.updateReleaseId(release.getId());
        this.transactionRepository.saveAndFlush(hold);
        this.accountRepository.saveAndFlush(savings);
        return release.getId();
    }

    // ---- decisions -----------------------------------------------------------------------------------------------

    private static String eligibility(final CardStore.Account account, final String currencyCode) {
        if (account.depositType() != 100) {
            return "ACCOUNT_NOT_ELIGIBLE";
        }
        if (account.status() != 300) {
            return "ACCOUNT_NOT_ACTIVE";
        }
        if (account.subStatus() != null && (account.subStatus() == 400 || account.subStatus() == 600)) {
            return "ACCOUNT_BLOCKED";
        }
        if (!account.currencyCode().equals(currencyCode)) {
            return "CURRENCY_MISMATCH";
        }
        return null;
    }

    private static BigDecimal available(final SavingsAccount savings) {
        return CardFunds.available(savings);
    }

    /**
     * The account's withdrawal limits hold card authorizations too: one authorization is held to the per-transaction
     * limit, and a day's withdrawals plus the card holds placed that day are held to the daily ones.
     */
    private String limitDecline(final Long savingsId, final BigDecimal amount) {
        final Optional<PricingStore.Limit> found = this.pricing.limitFor(savingsId);
        if (found.isEmpty()) {
            return null;
        }
        final PricingStore.Limit limit = found.get();
        if (limit.maxPerTransaction() != null && amount.compareTo(limit.maxPerTransaction()) > 0) {
            return "LIMIT_EXCEEDED";
        }
        if (limit.maxPerDay() == null && limit.maxCountPerDay() == null) {
            return null;
        }
        final LocalDate today = DateUtils.getBusinessLocalDate();
        final PricingStore.Usage withdrawn = this.pricing.withdrawalsEnteredOn(savingsId, today);
        final LocalDateTime[] day = CardStore.day(today);
        final CardStore.Pending held = this.store.pendingPlacedOn(savingsId, day[0], day[1]);
        if (limit.maxPerDay() != null && withdrawn.amount().add(held.amount()).add(amount).compareTo(limit.maxPerDay()) > 0) {
            return "LIMIT_EXCEEDED";
        }
        if (limit.maxCountPerDay() != null && withdrawn.count() + held.count() + 1 > limit.maxCountPerDay()) {
            return "LIMIT_EXCEEDED";
        }
        return null;
    }

    private int configuredHoldDays() {
        final String value = this.store.configuredValue(HOLD_DAYS);
        try {
            final int days = value == null ? DEFAULT_HOLD_DAYS : Integer.parseInt(value.trim());
            return days >= 1 && days <= 30 ? days : DEFAULT_HOLD_DAYS;
        } catch (NumberFormatException e) {
            return DEFAULT_HOLD_DAYS;
        }
    }

    // ---- reads ---------------------------------------------------------------------------------------------------

    public record View(CardStore.Authorization authorization, List<CardStore.Event> events) {
    }

    public View view(final Long id) {
        final CardStore.Authorization a = this.store.byId(id).orElseThrow(() -> new CreditArrangementNotFoundException(RESOURCE, id));
        return new View(a, this.store.events(id));
    }

    public View viewByExternalRef(final String externalRef) {
        final CardStore.Authorization a = this.store.byExternalRef(externalRef)
                .orElseThrow(() -> new CreditArrangementNotFoundException(RESOURCE, externalRef));
        return new View(a, this.store.events(a.id()));
    }

    // ---- parsing -------------------------------------------------------------------------------------------------

    record Request(Long savingsId, String externalRef, BigDecimal amount, String currencyCode, String cardRef, String merchantName,
            String merchantCategory, String merchantCountry, Integer holdDays, String note) {
    }

    private Request request(final JsonElement element, final boolean withHoldDays) {
        final List<ApiParameterError> errors = new ArrayList<>();
        Long savingsId = whole(element, "savingsId");
        final String accountNo = text(element, "accountNo");
        if ((savingsId == null) == (accountNo == null)) {
            errors.add(fail(RESOURCE, "savingsId", "one.of", "The account: savingsId or accountNo, not both.", null));
        } else if (savingsId == null) {
            savingsId = this.store.savingsIdByAccountNo(accountNo).orElse(null);
            if (savingsId == null) {
                errors.add(fail(RESOURCE, "accountNo", "not.found", "No savings account " + accountNo + ".", accountNo));
            }
        }
        final String externalRef = text(element, "externalRef");
        if (externalRef == null || externalRef.length() > 100) {
            errors.add(fail(RESOURCE, "externalRef", "invalid", "The processor's reference for this authorization, at most 100 characters.",
                    externalRef));
        }
        final BigDecimal amount = amount(element, "amount", true, errors);
        final String currencyCode = upper(element, "currencyCode");
        if (currencyCode == null || !currencyCode.matches("[A-Z]{3}")) {
            errors.add(fail(RESOURCE, "currencyCode", "invalid", "The ISO code of the currency the account is charged in.",
                    text(element, "currencyCode")));
        }
        final String cardRef = text(element, "cardRef");
        if (cardRef != null && (cardRef.length() > 64 || CardFunds.looksLikeCardNumber(cardRef))) {
            errors.add(fail(RESOURCE, "cardRef", "not.a.token",
                    "A card token or the last four digits, at most 64 characters: a card number is never sent or stored.", null));
        }
        final String merchantName = text(element, "merchantName");
        if (merchantName != null && merchantName.length() > 150) {
            errors.add(fail(RESOURCE, "merchantName", "too.long", "At most 150 characters.", merchantName.length()));
        }
        final String category = text(element, "merchantCategory");
        if (category != null && !category.matches("\\d{4}")) {
            errors.add(fail(RESOURCE, "merchantCategory", "invalid", "The 4-digit merchant category code.", category));
        }
        final String country = upper(element, "merchantCountry");
        if (country != null && !country.matches("[A-Z]{2,3}")) {
            errors.add(fail(RESOURCE, "merchantCountry", "invalid", "The ISO country code, 2 or 3 letters.", country));
        }
        Integer holdDays = null;
        if (withHoldDays && has(element, "holdDays")) {
            final Long days = whole(element, "holdDays");
            if (days == null || days < 1 || days > 30) {
                errors.add(fail(RESOURCE, "holdDays", "invalid", "How long the hold lasts: 1 to 30 days.", text(element, "holdDays")));
            } else {
                holdDays = days.intValue();
            }
        }
        final String note = note(element, errors);
        throwIf(errors);
        return new Request(savingsId, externalRef, amount, currencyCode, cardRef, merchantName, category, country, holdDays, note);
    }

    private static BigDecimal amount(final JsonElement element, final String name, final boolean required,
            final List<ApiParameterError> errors) {
        if (!has(element, name)) {
            if (required) {
                errors.add(fail(RESOURCE, name, "required", "An amount above 0.", null));
            }
            return null;
        }
        final BigDecimal value = number(element, name);
        if (value == null || value.signum() <= 0 || value.compareTo(MAX_AMOUNT) >= 0 || value.stripTrailingZeros().scale() > 6) {
            errors.add(fail(RESOURCE, name, "invalid", "An amount above 0.", text(element, name)));
            return null;
        }
        return value;
    }

    private static String note(final JsonElement element, final List<ApiParameterError> errors) {
        final String note = text(element, "note");
        if (note != null && note.length() > 500) {
            errors.add(fail(RESOURCE, "note", "too.long", "At most 500 characters.", note.length()));
        }
        return note;
    }

    private CardStore.Authorization locked(final Long id) {
        final CardStore.Authorization a = this.store.byId(id).orElseThrow(() -> new CreditArrangementNotFoundException(RESOURCE, id));
        this.store.lockSavings(a.savingsId());
        this.store.lock(id);
        return this.store.byId(id).orElseThrow();
    }

    private static void requireStatus(final CardStore.Authorization a, final String action, final String... allowed) {
        for (final String status : allowed) {
            if (status.equals(a.status())) {
                return;
            }
        }
        throw new GeneralPlatformDomainRuleException("error.msg.cardauthorization.state",
                "Card authorization " + a.externalRef() + " is " + a.status() + " and cannot " + action + ".", a.id(), a.status());
    }

    private Long me() {
        return this.context.authenticatedUser().getId();
    }

    private static String blankToEmpty(final String json) {
        return json == null || json.isBlank() ? "{}" : json;
    }

    private static CommandProcessingResult result(final JsonCommand command, final Long id, final CardStore.Account account,
            final Map<String, Object> changes) {
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(id).withSavingsId(account.id())
                .withClientId(account.clientId()).withOfficeId(account.officeId()).with(changes).build();
    }

    static BigDecimal plain(final BigDecimal value) {
        return value == null ? null : new BigDecimal(value.stripTrailingZeros().toPlainString());
    }
}
