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
package org.apache.fineract.portfolio.loanaccount.servicing;

import static org.apache.fineract.portfolio.creditarrangement.CreditJson.fail;
import static org.apache.fineract.portfolio.creditarrangement.CreditJson.has;
import static org.apache.fineract.portfolio.creditarrangement.CreditJson.number;
import static org.apache.fineract.portfolio.creditarrangement.CreditJson.text;
import static org.apache.fineract.portfolio.creditarrangement.CreditJson.throwIf;

import com.google.gson.JsonElement;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResultBuilder;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.creditarrangement.CreditJson;
import org.apache.fineract.portfolio.loanaccount.exception.LoanNotFoundException;
import org.apache.fineract.portfolio.loanaccount.guarantor.exception.GuarantorNotFoundException;
import org.apache.fineract.portfolio.loanproduct.exception.LoanProductNotFoundException;
import org.springframework.stereotype.Service;

/**
 * Security cover: a loan product may require its loans to be secured, by guarantees and collateral together, to a
 * percent of the principal, and optionally to a minimum percent by each. A guarantee counts what Fineract holds from
 * the guarantor's savings (still held), plus an amount declared for the guarantor when the guarantee holds no funds; an
 * inactive guarantor counts nothing. Collateral counts what is pledged and not released, at quantity times base price
 * times the percent of value it may be lent against, in the loan's currency only. A loan short of cover is refused
 * approval and disbursement, so the rule binds the console and every API caller alike.
 */
@Service
@RequiredArgsConstructor
public class SecurityCoverService {

    private static final String RESOURCE = "loansecuritycover";
    private static final Set<String> RULE = Set.of("coverPercent", "minGuaranteePercent", "minCollateralPercent", "note");
    private static final Set<String> DECLARED = Set.of("amount", "note");
    private static final BigDecimal MAX_PERCENT = new BigDecimal("1000");
    private static final BigDecimal MAX_AMOUNT = new BigDecimal("1E13");
    private static final int MAX_NOTE = 500;

    private final LoanServicingStore store;
    private final FromJsonHelper fromJsonHelper;
    private final PlatformSecurityContext context;

    // ---- the product rule ------------------------------------------------------------------------------------------

    public CommandProcessingResult setRule(final JsonCommand command) {
        final Long productId = command.entityId();
        final JsonElement element = CreditJson.parse(this.fromJsonHelper, command.json(), RULE);
        final List<ApiParameterError> errors = new ArrayList<>();
        final BigDecimal cover = percent(element, "coverPercent", true, errors);
        final BigDecimal minGuarantee = percent(element, "minGuaranteePercent", false, errors);
        final BigDecimal minCollateral = percent(element, "minCollateralPercent", false, errors);
        final String note = note(element, errors);
        if (cover != null && minGuarantee != null && minCollateral != null && minGuarantee.add(minCollateral).compareTo(cover) > 0) {
            errors.add(fail(RESOURCE, "coverPercent", "below.minimums",
                    "The cover asked for must be at least the guarantee and collateral minimums together.", cover));
        }
        throwIf(errors);
        this.store.lockProduct(productId);
        this.store.productName(productId).orElseThrow(() -> new LoanProductNotFoundException(productId));
        this.store.upsertCoverRule(productId, cover, minGuarantee, minCollateral, note, me());
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("coverPercent", cover);
        changes.put("minGuaranteePercent", minGuarantee);
        changes.put("minCollateralPercent", minCollateral);
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(productId).withProductId(productId)
                .with(changes).build();
    }

    public CommandProcessingResult deleteRule(final JsonCommand command) {
        final Long productId = command.entityId();
        this.store.lockProduct(productId);
        this.store.productName(productId).orElseThrow(() -> new LoanProductNotFoundException(productId));
        if (this.store.deleteCoverRule(productId) == 0) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.security.cover.no.rule",
                    "This product has no security cover rule.", productId);
        }
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(productId).withProductId(productId)
                .build();
    }

    public Map<String, Object> ruleView(final Long productId) {
        final String name = this.store.productName(productId).orElseThrow(() -> new LoanProductNotFoundException(productId));
        final Map<String, Object> view = new LinkedHashMap<>();
        view.put("productId", productId);
        view.put("productName", name);
        view.put("rule", this.store.coverRule(productId).orElse(null));
        return view;
    }

    // ---- what a guarantor is declared to cover ---------------------------------------------------------------------

    public CommandProcessingResult setDeclared(final JsonCommand command) {
        final Long guarantorId = command.entityId();
        final Long loanId = command.getLoanId();
        final JsonElement element = CreditJson.parse(this.fromJsonHelper, command.json(), DECLARED);
        final List<ApiParameterError> errors = new ArrayList<>();
        BigDecimal amount = null;
        if (has(element, "amount")) {
            amount = number(element, "amount");
            if (amount == null || amount.signum() <= 0 || amount.compareTo(MAX_AMOUNT) >= 0 || amount.scale() > 6) {
                errors.add(fail(RESOURCE, "amount", "invalid", "The amount must be a positive number, or null to clear it.", amount));
            }
        }
        final String note = note(element, errors);
        throwIf(errors);
        this.store.lockLoan(loanId);
        final Long owner = this.store.guarantorLoan(guarantorId).orElseThrow(() -> new GuarantorNotFoundException(loanId, guarantorId));
        if (!owner.equals(loanId)) {
            throw new GuarantorNotFoundException(loanId, guarantorId);
        }
        this.store.setDeclaredGuarantee(guarantorId, amount, note, me());
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("declaredAmount", amount);
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(guarantorId).withLoanId(loanId)
                .with(changes).build();
    }

    // ---- assessment ------------------------------------------------------------------------------------------------

    public Map<String, Object> view(final Long loanId) {
        final LoanServicingStore.Loan loan = this.store.loan(loanId).orElseThrow(() -> new LoanNotFoundException(loanId));
        final List<LoanServicingStore.Guarantee> guarantees = this.store.guarantees(loanId);
        final List<LoanServicingStore.Collateral> collateral = this.store.collateral(loanId, loan.currencyCode());
        final Optional<LoanServicingStore.CoverRule> rule = this.store.coverRule(loan.productId());
        final Map<String, Object> view = new LinkedHashMap<>();
        view.put("loanId", loanId);
        view.put("accountNo", loan.accountNo());
        view.put("currencyCode", loan.currencyCode());
        view.put("principal", loan.principal());
        view.put("rule", rule.orElse(null));
        view.put("assessment", rule.map(r -> assess(r, loan, guarantees, collateral)).orElse(null));
        view.put("guarantees", guarantees);
        view.put("collateral", collateral);
        return view;
    }

    /** Refuses the approval or disbursement of a loan short of its product's cover; nothing when it has no rule. */
    public void requireCover(final Long loanId, final String doing) {
        final LoanServicingStore.Loan loan = this.store.loan(loanId).orElseThrow(() -> new LoanNotFoundException(loanId));
        final Optional<LoanServicingStore.CoverRule> rule = this.store.coverRule(loan.productId());
        if (rule.isEmpty()) {
            return;
        }
        final SecurityCover.Result result = assess(rule.get(), loan, this.store.guarantees(loanId),
                this.store.collateral(loanId, loan.currencyCode()));
        if (!result.met()) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.security.cover.short",
                    "The loan cannot " + doing + ": its security covers " + result.covered().toPlainString() + " of the "
                            + result.required().toPlainString() + " its product requires (short of " + String.join(", ", result.shortOf())
                            + ").",
                    loanId, result.required(), result.covered(), result.shortfall(), result.shortOf());
        }
    }

    static SecurityCover.Result assess(final LoanServicingStore.CoverRule rule, final LoanServicingStore.Loan loan,
            final List<LoanServicingStore.Guarantee> guarantees, final List<LoanServicingStore.Collateral> collateral) {
        final BigDecimal guaranteed = guarantees.stream().map(LoanServicingStore.Guarantee::counted).reduce(BigDecimal.ZERO,
                BigDecimal::add);
        final BigDecimal pledged = collateral.stream().filter(LoanServicingStore.Collateral::counted)
                .map(LoanServicingStore.Collateral::value).reduce(BigDecimal.ZERO, BigDecimal::add);
        return SecurityCover.assess(new SecurityCover.Rule(rule.coverPercent(), rule.minGuaranteePercent(), rule.minCollateralPercent()),
                loan.principal(), guaranteed, pledged);
    }

    // ---- helpers ---------------------------------------------------------------------------------------------------

    private static BigDecimal percent(final JsonElement element, final String name, final boolean required,
            final List<ApiParameterError> errors) {
        if (!has(element, name)) {
            if (required) {
                errors.add(fail(RESOURCE, name, "required", name + " is required.", null));
            }
            return null;
        }
        final BigDecimal value = number(element, name);
        if (value == null || value.signum() < 0 || (required && value.signum() == 0) || value.compareTo(MAX_PERCENT) > 0
                || value.scale() > 4) {
            errors.add(fail(RESOURCE, name, "invalid", name + " must be a percent above 0 and at most 1000.", value));
            return null;
        }
        return value;
    }

    private static String note(final JsonElement element, final List<ApiParameterError> errors) {
        final String note = text(element, "note");
        if (note != null && note.length() > MAX_NOTE) {
            errors.add(fail(RESOURCE, "note", "too.long", "The note is at most " + MAX_NOTE + " characters.", note.length()));
        }
        return note;
    }

    private Long me() {
        return this.context.authenticatedUser().getId();
    }
}
