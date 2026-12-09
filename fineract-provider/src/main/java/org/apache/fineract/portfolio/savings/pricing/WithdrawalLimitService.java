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

import static org.apache.fineract.portfolio.creditarrangement.CreditJson.fail;
import static org.apache.fineract.portfolio.creditarrangement.CreditJson.has;
import static org.apache.fineract.portfolio.creditarrangement.CreditJson.number;
import static org.apache.fineract.portfolio.creditarrangement.CreditJson.text;
import static org.apache.fineract.portfolio.creditarrangement.CreditJson.throwIf;
import static org.apache.fineract.portfolio.savings.pricing.RatePlanService.plain;

import com.google.gson.JsonElement;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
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
 * Withdrawal limits on savings: the most one withdrawal may take, the most a day's withdrawals may take, and how many
 * withdrawals a day. A product's limits hold every account on it that has none of its own; an account's own limits
 * replace its product's whole. They bind every withdrawal, transfer out and currency conversion entered by a person,
 * whoever posts it; a day is the business day the withdrawal is entered on.
 */
@Service
public class WithdrawalLimitService {

    private static final String RESOURCE = "savingswithdrawallimit";
    private static final BigDecimal MAX_AMOUNT = new BigDecimal("1E13");
    private static final int MAX_COUNT = 10_000;
    private static final Set<String> PARAMS = Set.of("maxPerTransaction", "maxPerDay", "maxCountPerDay", "note");
    private static final Set<String> DELETE_PARAMS = Set.of("note");

    private final PricingStore store;
    private final FromJsonHelper fromJsonHelper;
    private final PlatformSecurityContext context;

    @PersistenceContext
    private EntityManager entityManager;

    public WithdrawalLimitService(final PricingStore store, final FromJsonHelper fromJsonHelper, final PlatformSecurityContext context) {
        this.store = store;
        this.fromJsonHelper = fromJsonHelper;
        this.context = context;
    }

    public CommandProcessingResult update(final JsonCommand command) {
        final Long productId = command.getProductId();
        final Long savingsId = productId == null ? (command.getSavingsId() != null ? command.getSavingsId() : command.entityId()) : null;
        requireEligibleOwner(productId, savingsId);
        final JsonElement element = CreditJson.parse(this.fromJsonHelper, command.json(), PARAMS);
        final List<ApiParameterError> errors = new ArrayList<>();
        final BigDecimal perTransaction = amount(element, "maxPerTransaction", errors);
        final BigDecimal perDay = amount(element, "maxPerDay", errors);
        Integer count = null;
        if (has(element, "maxCountPerDay")) {
            final BigDecimal raw = number(element, "maxCountPerDay");
            if (raw == null || raw.stripTrailingZeros().scale() > 0 || raw.signum() <= 0
                    || raw.compareTo(BigDecimal.valueOf(MAX_COUNT)) > 0) {
                errors.add(fail(RESOURCE, "maxCountPerDay", "invalid", "A whole number of withdrawals a day, from 1 to " + MAX_COUNT + ".",
                        text(element, "maxCountPerDay")));
            } else {
                count = raw.intValueExact();
            }
        }
        if (perTransaction == null && perDay == null && count == null && errors.isEmpty()) {
            errors.add(fail(RESOURCE, "maxPerTransaction", "required",
                    "At least one of maxPerTransaction, maxPerDay and maxCountPerDay: to remove the limits, delete them.", null));
        }
        if (perTransaction != null && perDay != null && perTransaction.compareTo(perDay) > 0) {
            errors.add(fail(RESOURCE, "maxPerTransaction", "above.daily", "One withdrawal may not take more than a day's withdrawals.",
                    perTransaction));
        }
        final String note = RatePlanService.note(element, errors);
        throwIf(errors);
        final Optional<PricingStore.Limit> before = productId != null ? this.store.productLimit(productId)
                : this.store.accountLimit(savingsId);
        final Long by = this.context.authenticatedUser().getId();
        this.store.upsertLimit(productId, savingsId, perTransaction, perDay, count, note, by);
        final Map<String, Object> changes = new LinkedHashMap<>();
        record("maxPerTransaction", before.map(PricingStore.Limit::maxPerTransaction).orElse(null), perTransaction, productId, savingsId,
                note, by, changes);
        record("maxPerDay", before.map(PricingStore.Limit::maxPerDay).orElse(null), perDay, productId, savingsId, note, by, changes);
        record("maxCountPerDay", before.map(PricingStore.Limit::maxCountPerDay).orElse(null), count, productId, savingsId, note, by,
                changes);
        return result(command, productId, savingsId, changes);
    }

    public CommandProcessingResult delete(final JsonCommand command) {
        final Long productId = command.getProductId();
        final Long savingsId = productId == null ? (command.getSavingsId() != null ? command.getSavingsId() : command.entityId()) : null;
        requireEligibleOwner(productId, savingsId);
        final JsonElement element = CreditJson.parse(this.fromJsonHelper,
                command.json() == null || command.json().isBlank() ? "{}" : command.json(), DELETE_PARAMS);
        final List<ApiParameterError> errors = new ArrayList<>();
        final String note = RatePlanService.note(element, errors);
        throwIf(errors);
        final PricingStore.Limit before = (productId != null ? this.store.productLimit(productId) : this.store.accountLimit(savingsId))
                .orElseThrow(() -> new CreditArrangementNotFoundException(RESOURCE, productId != null ? productId : savingsId));
        final Long by = this.context.authenticatedUser().getId();
        this.store.deleteLimit(productId, savingsId);
        final Map<String, Object> changes = new LinkedHashMap<>();
        record("maxPerTransaction", before.maxPerTransaction(), null, productId, savingsId, note, by, changes);
        record("maxPerDay", before.maxPerDay(), null, productId, savingsId, note, by, changes);
        record("maxCountPerDay", before.maxCountPerDay(), null, productId, savingsId, note, by, changes);
        changes.put("deleted", true);
        return result(command, productId, savingsId, changes);
    }

    /**
     * Refuses a debit that takes an account past its withdrawal limits. Called as the debit takes effect, inside its
     * transaction, so the debit itself is counted and a refusal undoes it.
     */
    public void requireWithin(final Long savingsId, final BigDecimal amount) {
        final Optional<PricingStore.Limit> found = this.store.limitFor(savingsId);
        if (found.isEmpty()) {
            return;
        }
        final PricingStore.Limit limit = found.get();
        final String accountNo = this.store.account(savingsId).map(PricingStore.Account::accountNo).orElse(String.valueOf(savingsId));
        if (limit.maxPerTransaction() != null && amount != null && amount.compareTo(limit.maxPerTransaction()) > 0) {
            throw refused(savingsId, "per.transaction", "Savings account " + accountNo + " may withdraw at most "
                    + plain(limit.maxPerTransaction()).toPlainString() + " in one transaction.", limit.maxPerTransaction());
        }
        if (limit.maxPerDay() == null && limit.maxCountPerDay() == null) {
            return;
        }
        this.entityManager.flush();
        final PricingStore.Usage usage = this.store.withdrawalsEnteredOn(savingsId, DateUtils.getBusinessLocalDate());
        if (limit.maxPerDay() != null && usage.amount().compareTo(limit.maxPerDay()) > 0) {
            final BigDecimal earlier = usage.amount().subtract(amount == null ? BigDecimal.ZERO : amount).max(BigDecimal.ZERO);
            throw refused(savingsId, "per.day",
                    "Savings account " + accountNo + " may withdraw at most " + plain(limit.maxPerDay()).toPlainString() + " a day: "
                            + plain(earlier).toPlainString() + " is already withdrawn today.",
                    limit.maxPerDay());
        }
        if (limit.maxCountPerDay() != null && usage.count() > limit.maxCountPerDay()) {
            throw refused(savingsId, "count.per.day", "Savings account " + accountNo + " may make at most " + limit.maxCountPerDay()
                    + " withdrawal" + (limit.maxCountPerDay() == 1 ? "" : "s") + " a day.", limit.maxCountPerDay());
        }
    }

    private static GeneralPlatformDomainRuleException refused(final Long savingsId, final String which, final String message,
            final Object limit) {
        return new GeneralPlatformDomainRuleException("error.msg.savingsaccount.withdrawal.limit." + which, message, savingsId, limit);
    }

    // ---- reads ---------------------------------------------------------------------------------------------------

    public record LimitView(BigDecimal maxPerTransaction, BigDecimal maxPerDay, Integer maxCountPerDay, String note, String updatedBy,
            java.time.LocalDateTime updatedAt) {
    }

    public record Today(LocalDate date, int withdrawals, BigDecimal withdrawn, BigDecimal remainingToday, Integer withdrawalsLeft) {
    }

    public record ProductLimits(Long productId, String productName, String currencyCode, LimitView limits,
            List<PricingStore.LimitChange> changes) {
    }

    public record AccountLimits(Long savingsId, String accountNo, Long productId, String currencyCode, String source, LimitView limits,
            LimitView accountLimits, LimitView productLimits, Today today, List<PricingStore.LimitChange> changes) {
    }

    public ProductLimits productLimits(final Long productId) {
        final PricingStore.Product product = this.store.product(productId)
                .orElseThrow(() -> new CreditArrangementNotFoundException("savingsproduct", productId));
        return new ProductLimits(product.id(), product.name(), product.currencyCode(),
                this.store.productLimit(productId).map(WithdrawalLimitService::view).orElse(null),
                this.store.limitChanges(productId, null));
    }

    public AccountLimits accountLimits(final Long savingsId) {
        final PricingStore.Account account = this.store.account(savingsId)
                .orElseThrow(() -> new CreditArrangementNotFoundException("savingsaccount", savingsId));
        final LimitView own = this.store.accountLimit(savingsId).map(WithdrawalLimitService::view).orElse(null);
        final LimitView product = account.depositType() == 100
                ? this.store.productLimit(account.productId()).map(WithdrawalLimitService::view).orElse(null)
                : null;
        final LimitView effective = own != null ? own : product;
        final LocalDate today = DateUtils.getBusinessLocalDate();
        final PricingStore.Usage usage = this.store.withdrawalsEnteredOn(savingsId, today);
        final Today spent = new Today(today, usage.count(), plain(usage.amount()),
                effective == null || effective.maxPerDay() == null ? null
                        : plain(effective.maxPerDay().subtract(usage.amount()).max(BigDecimal.ZERO)),
                effective == null || effective.maxCountPerDay() == null ? null : Math.max(0, effective.maxCountPerDay() - usage.count()));
        return new AccountLimits(account.id(), account.accountNo(), account.productId(), account.currencyCode(),
                own != null ? "ACCOUNT" : product != null ? "PRODUCT" : "NONE", effective, own, product, spent,
                this.store.limitChanges(null, savingsId));
    }

    private static LimitView view(final PricingStore.Limit limit) {
        return new LimitView(plain(limit.maxPerTransaction()), plain(limit.maxPerDay()), limit.maxCountPerDay(), limit.note(),
                limit.updatedBy(), limit.updatedAt());
    }

    // ---- helpers -------------------------------------------------------------------------------------------------

    private void requireEligibleOwner(final Long productId, final Long savingsId) {
        if (productId != null) {
            this.store.lockProduct(productId);
            final PricingStore.Product product = this.store.product(productId)
                    .orElseThrow(() -> new CreditArrangementNotFoundException("savingsproduct", productId));
            if (product.depositType() != 100) {
                throw new GeneralPlatformDomainRuleException("error.msg.savingswithdrawallimit.product.not.eligible",
                        "Savings product " + product.name() + " is a deposit product: withdrawal limits go on savings products.",
                        productId);
            }
            return;
        }
        this.store.lockSavings(savingsId);
        final PricingStore.Account account = this.store.account(savingsId)
                .orElseThrow(() -> new CreditArrangementNotFoundException("savingsaccount", savingsId));
        if (account.depositType() != 100 || account.status() > 300) {
            throw new GeneralPlatformDomainRuleException("error.msg.savingswithdrawallimit.account.not.eligible", "Savings account "
                    + account.accountNo() + " is not an open savings account: withdrawal limits go on open savings accounts.", savingsId);
        }
    }

    private static BigDecimal amount(final JsonElement element, final String name, final List<ApiParameterError> errors) {
        if (!has(element, name)) {
            return null;
        }
        final BigDecimal value = number(element, name);
        if (value == null || value.signum() <= 0 || value.compareTo(MAX_AMOUNT) >= 0 || value.stripTrailingZeros().scale() > 6) {
            errors.add(fail(RESOURCE, name, "invalid", "An amount above 0, in the account's currency.", text(element, name)));
            return null;
        }
        return value;
    }

    private void record(final String field, final Object before, final Object after, final Long productId, final Long savingsId,
            final String note, final Long by, final Map<String, Object> changes) {
        final String old = before instanceof BigDecimal b ? plain(b).toPlainString() : before == null ? null : before.toString();
        final String now = after instanceof BigDecimal a ? plain(a).toPlainString() : after == null ? null : after.toString();
        if (!Objects.equals(old, now)) {
            this.store.recordLimitChange(productId, savingsId, field, old, now, note, by);
            changes.put(field, after instanceof BigDecimal a ? plain(a) : after);
        }
    }

    private static CommandProcessingResult result(final JsonCommand command, final Long productId, final Long savingsId,
            final Map<String, Object> changes) {
        final CommandProcessingResultBuilder result = new CommandProcessingResultBuilder().withCommandId(command.commandId())
                .withEntityId(productId != null ? productId : savingsId).with(changes);
        return productId != null ? result.withProductId(productId).build() : result.withSavingsId(savingsId).build();
    }
}
