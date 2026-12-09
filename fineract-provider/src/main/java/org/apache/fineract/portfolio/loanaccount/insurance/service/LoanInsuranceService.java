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
package org.apache.fineract.portfolio.loanaccount.insurance.service;

import com.google.gson.reflect.TypeToken;
import java.lang.reflect.Type;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.accounting.glaccount.domain.GLAccount;
import org.apache.fineract.accounting.glaccount.domain.GLAccountRepositoryWrapper;
import org.apache.fineract.accounting.glaccount.domain.GLAccountType;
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
import org.apache.fineract.portfolio.loanaccount.insurance.exception.LoanInsuranceNotFoundException;
import org.apache.fineract.portfolio.loanaccount.insurance.service.LoanInsuranceRules.Refusal;
import org.apache.fineract.portfolio.loanaccount.insurance.service.LoanInsuranceRules.RemittanceGroup;
import org.apache.fineract.portfolio.loanaccount.insurance.service.LoanInsuranceStore.ChargeFacts;
import org.apache.fineract.portfolio.loanaccount.insurance.service.LoanInsuranceStore.ClaimFacts;
import org.apache.fineract.portfolio.loanaccount.insurance.service.LoanInsuranceStore.LoanProductFacts;
import org.apache.fineract.portfolio.loanaccount.insurance.service.LoanInsuranceStore.LoanTransactionFacts;
import org.apache.fineract.portfolio.loanaccount.insurance.service.LoanInsuranceStore.PolicyFacts;
import org.apache.fineract.portfolio.loanaccount.insurance.service.LoanInsuranceStore.ProductData;
import org.springframework.stereotype.Service;

/**
 * Loan insurance commands (row 183): insurance products and the loan products that offer them, policy changes, claims,
 * and remittances of collected premium to the insurer. Policies themselves are opened by {@link LoanInsuranceGuard}
 * when a loan is disbursed.
 */
@Service
@RequiredArgsConstructor
public class LoanInsuranceService {

    private static final int LOAN_CHARGE = 1;
    private static final int NO_ACCOUNTING = 1;
    private static final Type MAP = new TypeToken<Map<String, Object>>() {}.getType();

    private static final Set<String> CREATE_PRODUCT = Set.of("name", "insurerName", "description", "chargeId", "premiumPayableAccountId",
            "active");
    private static final Set<String> UPDATE_PRODUCT = Set.of("name", "insurerName", "description", "active");
    private static final Set<String> LINK = Set.of("loanProductId", "mandatory");
    private static final Set<String> UPDATE_POLICY = Set.of("policyNumber");
    private static final Set<String> REASON = Set.of("reason");
    private static final Set<String> LODGE = Set.of("claimType", "eventDate", "amount", "note", "locale", "dateFormat");
    private static final Set<String> SETTLE = Set.of("transactionId", "note");
    private static final Set<String> REMIT = Set.of("insuranceProductId", "bankAccountId", "remittanceDate", "reference", "locale",
            "dateFormat");

    /** Premium waiting to be paid to the insurer, in the user's offices. */
    public record PendingData(Long insuranceProductId, String insuranceProductName, String insurerName, List<RemittanceGroup> groups) {
    }

    private final LoanInsuranceStore store;
    private final CashTransferJournal journal;
    private final GLAccountRepositoryWrapper glAccountRepositoryWrapper;
    private final OfficeScope officeScope;
    private final PlatformSecurityContext context;
    private final FromJsonHelper fromJsonHelper;

    // ---- insurance products

    public CommandProcessingResult createProduct(final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), CREATE_PRODUCT);
        final String name = trimmed(command.stringValueOfParameterNamedAllowingNull("name"));
        final String insurerName = trimmed(command.stringValueOfParameterNamedAllowingNull("insurerName"));
        final String description = trimmed(command.stringValueOfParameterNamedAllowingNull("description"));
        final Long chargeId = command.longValueOfParameterNamed("chargeId");
        final Long accountId = command.longValueOfParameterNamed("premiumPayableAccountId");
        final Boolean active = command.booleanObjectValueOfParameterNamed("active");
        final List<ApiParameterError> errors = new ArrayList<>();
        final DataValidatorBuilder validator = new DataValidatorBuilder(errors).resource("loaninsuranceproduct");
        validator.reset().parameter("name").value(name).notBlank().notExceedingLengthOf(100);
        validator.reset().parameter("insurerName").value(insurerName).notBlank().notExceedingLengthOf(150);
        validator.reset().parameter("description").value(description).ignoreIfNull().notExceedingLengthOf(500);
        validator.reset().parameter("chargeId").value(chargeId).notNull();
        validator.reset().parameter("premiumPayableAccountId").value(accountId).notNull();
        validator.throwValidationErrors();

        requireNameFree(name, null);
        final ChargeFacts charge = this.store.charge(chargeId).orElseThrow(() -> invalid("chargeId", chargeId, "does not exist"));
        if (charge.deleted() || charge.appliesTo() != LOAN_CHARGE || charge.penalty() || !charge.active()) {
            throw invalid("chargeId", chargeId, "must be an active loan fee (not a penalty)");
        }
        this.store.productOfCharge(chargeId).ifPresent(other -> {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.insurance.charge.taken",
                    "The charge '" + charge.name() + "' already collects the premium of insurance product " + other + ".", chargeId, other);
        });
        premiumPayableAccount(accountId);
        final Long id = this.store.insertProduct(name, insurerName, description, chargeId, accountId, active == null || active,
                this.context.authenticatedUser().getId());
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(id).build();
    }

    public CommandProcessingResult updateProduct(final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), UPDATE_PRODUCT);
        final ProductData existing = this.store.product(command.entityId())
                .orElseThrow(() -> LoanInsuranceNotFoundException.product(command.entityId()));
        final Map<String, Object> changes = new LinkedHashMap<>();
        String name = existing.name();
        String insurerName = existing.insurerName();
        String description = existing.description();
        boolean active = existing.active();
        final List<ApiParameterError> errors = new ArrayList<>();
        final DataValidatorBuilder validator = new DataValidatorBuilder(errors).resource("loaninsuranceproduct");
        if (command.parameterExists("name")) {
            name = trimmed(command.stringValueOfParameterNamedAllowingNull("name"));
            validator.reset().parameter("name").value(name).notBlank().notExceedingLengthOf(100);
            changes.put("name", name);
        }
        if (command.parameterExists("insurerName")) {
            insurerName = trimmed(command.stringValueOfParameterNamedAllowingNull("insurerName"));
            validator.reset().parameter("insurerName").value(insurerName).notBlank().notExceedingLengthOf(150);
            changes.put("insurerName", insurerName);
        }
        if (command.parameterExists("description")) {
            description = trimmed(command.stringValueOfParameterNamedAllowingNull("description"));
            validator.reset().parameter("description").value(description).ignoreIfNull().notExceedingLengthOf(500);
            changes.put("description", description);
        }
        if (command.parameterExists("active")) {
            final Boolean given = command.booleanObjectValueOfParameterNamed("active");
            validator.reset().parameter("active").value(given).notNull();
            active = given != null && given;
            changes.put("active", active);
        }
        validator.throwValidationErrors();
        if (changes.containsKey("name")) {
            requireNameFree(name, existing.id());
        }
        this.store.updateProduct(existing.id(), name, insurerName, description, active);
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(existing.id()).with(changes).build();
    }

    public CommandProcessingResult link(final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), LINK);
        final Long loanProductId = command.longValueOfParameterNamed("loanProductId");
        final Boolean mandatory = command.booleanObjectValueOfParameterNamed("mandatory");
        final List<ApiParameterError> errors = new ArrayList<>();
        new DataValidatorBuilder(errors).resource("loanproductinsurance").parameter("loanProductId").value(loanProductId).notNull();
        new DataValidatorBuilder(errors).resource("loanproductinsurance").parameter("mandatory").value(mandatory).notNull();
        if (!errors.isEmpty()) {
            throw new PlatformApiDataValidationException(errors);
        }
        final ProductData insurance = this.store.product(command.entityId())
                .orElseThrow(() -> LoanInsuranceNotFoundException.product(command.entityId()));
        final LoanProductFacts loanProduct = this.store.loanProduct(loanProductId)
                .orElseThrow(() -> LoanInsuranceNotFoundException.loanProduct(loanProductId));
        if (!loanProduct.currencyCode().equals(insurance.currencyCode())) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.insurance.currency.mismatch", "The loan product lends in "
                    + loanProduct.currencyCode() + " but the premium charge is in " + insurance.currencyCode() + ".", loanProductId);
        }
        if (loanProduct.accountingType() == NO_ACCOUNTING) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.insurance.loan.product.no.accounting",
                    "The loan product '" + loanProduct.name() + "' keeps no accounts, so its premiums would not be held for the insurer.",
                    loanProductId);
        }
        if (!this.store.premiumBookedTo(loanProductId, insurance.chargeId(), insurance.premiumPayableAccountId())) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.insurance.premium.not.booked",
                    "The loan product '" + loanProduct.name() + "' does not book the premium charge '" + insurance.chargeName()
                            + "' to the insurer's payable account " + insurance.premiumPayableGlCode()
                            + ": map the charge to that account in the loan product's accounting (feeToIncomeAccountMappings).",
                    loanProductId, insurance.chargeId());
        }
        this.store.link(loanProductId, insurance.id(), mandatory);
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("loanProductId", loanProductId);
        changes.put("mandatory", mandatory);
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(insurance.id())
                .withSubEntityId(loanProductId).with(changes).build();
    }

    public CommandProcessingResult unlink(final JsonCommand command) {
        final Long insuranceProductId = command.entityId();
        final Long loanProductId = command.subentityId();
        if (this.store.unlink(loanProductId, insuranceProductId) == 0) {
            throw LoanInsuranceNotFoundException.notOffered(insuranceProductId, loanProductId);
        }
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(insuranceProductId)
                .withSubEntityId(loanProductId).build();
    }

    // ---- policies

    public CommandProcessingResult updatePolicy(final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), UPDATE_POLICY);
        final PolicyFacts policy = visiblePolicy(command.entityId());
        final String number = trimmed(command.stringValueOfParameterNamedAllowingNull("policyNumber"));
        final List<ApiParameterError> errors = new ArrayList<>();
        new DataValidatorBuilder(errors).resource("loaninsurancepolicy").parameter("policyNumber").value(number).notBlank()
                .notExceedingLengthOf(60);
        if (!errors.isEmpty()) {
            throw new PlatformApiDataValidationException(errors);
        }
        if (number.toUpperCase(java.util.Locale.ROOT).startsWith(LoanInsuranceRules.GENERATED_PREFIX)) {
            throw invalid("policyNumber", number,
                    "cannot start with " + LoanInsuranceRules.GENERATED_PREFIX + ", which is kept for the numbers the system gives");
        }
        if (this.store.policyNumberTaken(number, policy.id())) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.insurance.policy.number.taken",
                    "Another policy already has the number " + number + ".", number);
        }
        this.store.updatePolicyNumber(policy.id(), number);
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(policy.id()).withLoanId(policy.loanId())
                .with(Map.of("policyNumber", number)).build();
    }

    public CommandProcessingResult cancelPolicy(final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), REASON);
        final PolicyFacts policy = visiblePolicy(command.entityId());
        final String reason = requiredReason(command, "loaninsurancepolicy");
        if (!LoanInsuranceRules.ACTIVE.equals(policy.status())) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.insurance.policy.not.active",
                    "The policy is " + policy.status() + ": only an active policy is cancelled.", policy.id());
        }
        if (this.store.hasOpenClaim(policy.id())) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.insurance.claim.already.open",
                    "The policy has a claim waiting for the insurer's decision: settle or reject it first.", policy.id());
        }
        this.store.cancel(policy.id(), reason, this.context.authenticatedUser().getId());
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(policy.id()).withLoanId(policy.loanId())
                .build();
    }

    // ---- claims

    public CommandProcessingResult lodgeClaim(final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), LODGE);
        final PolicyFacts policy = visiblePolicy(command.entityId());
        final String claimType = trimmed(command.stringValueOfParameterNamedAllowingNull("claimType"));
        final LocalDate eventDate = command.localDateValueOfParameterNamed("eventDate");
        final BigDecimal givenAmount = command.bigDecimalValueOfParameterNamed("amount");
        final String note = trimmed(command.stringValueOfParameterNamedAllowingNull("note"));
        final LocalDate businessDate = DateUtils.getBusinessLocalDate();
        final List<ApiParameterError> errors = new ArrayList<>();
        final DataValidatorBuilder validator = new DataValidatorBuilder(errors).resource("loaninsuranceclaim");
        validator.reset().parameter("claimType").value(claimType).notBlank().isOneOfTheseStringValues(LoanInsuranceRules.CLAIM_TYPES);
        validator.reset().parameter("eventDate").value(eventDate).notNull().validateDateBeforeOrEqual(businessDate);
        validator.reset().parameter("amount").value(givenAmount).ignoreIfNull().positiveAmount();
        validator.reset().parameter("note").value(note).ignoreIfNull().notExceedingLengthOf(1000);
        validator.throwValidationErrors();
        refuse(LoanInsuranceRules.lodgeRefusal(policy.status(), this.store.hasOpenClaim(policy.id()), policy.startDate(), policy.endDate(),
                eventDate), policy.id());
        final BigDecimal amount = givenAmount != null ? givenAmount : this.store.loanOutstanding(policy.loanId());
        if (amount.signum() <= 0) {
            throw invalid("amount", amount, "must be given: the loan owes nothing to claim");
        }
        final Long claimId = this.store.insertClaim(policy.id(), claimType, eventDate, amount, note,
                this.context.authenticatedUser().getId());
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("claimId", claimId);
        changes.put("amount", amount);
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(policy.id()).withSubEntityId(claimId)
                .withLoanId(policy.loanId()).with(changes).build();
    }

    public CommandProcessingResult settleClaim(final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), SETTLE);
        final PolicyFacts policy = visiblePolicy(command.entityId());
        final ClaimFacts claim = claimOf(policy, command.subentityId());
        final Long transactionId = command.longValueOfParameterNamed("transactionId");
        final String note = trimmed(command.stringValueOfParameterNamedAllowingNull("note"));
        final List<ApiParameterError> errors = new ArrayList<>();
        final DataValidatorBuilder validator = new DataValidatorBuilder(errors).resource("loaninsuranceclaim");
        validator.reset().parameter("transactionId").value(transactionId).notNull();
        validator.reset().parameter("note").value(note).ignoreIfNull().notExceedingLengthOf(1000);
        validator.throwValidationErrors();
        final LoanTransactionFacts transaction = this.store.loanTransaction(transactionId)
                .orElseThrow(() -> LoanInsuranceNotFoundException.loanTransaction(transactionId));
        refuse(LoanInsuranceRules.settleRefusal(claim.status(), policy.loanId(), claim.eventDate(), transaction,
                this.store.transactionSettlesAClaim(transactionId)), claim.id());
        this.store.settleClaim(claim.id(), transactionId, transaction.amount(), note, this.context.authenticatedUser().getId());
        this.store.markClaimed(policy.id());
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("transactionId", transactionId);
        changes.put("paidAmount", transaction.amount());
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(policy.id()).withSubEntityId(claim.id())
                .withLoanId(policy.loanId()).with(changes).build();
    }

    public CommandProcessingResult rejectClaim(final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), REASON);
        final PolicyFacts policy = visiblePolicy(command.entityId());
        final ClaimFacts claim = claimOf(policy, command.subentityId());
        final String reason = requiredReason(command, "loaninsuranceclaim");
        if (!LoanInsuranceRules.LODGED.equals(claim.status())) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.insurance.claim.not.open",
                    "The claim is " + claim.status() + ": only a lodged claim is rejected.", claim.id());
        }
        this.store.rejectClaim(claim.id(), reason, this.context.authenticatedUser().getId());
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(policy.id()).withSubEntityId(claim.id())
                .withLoanId(policy.loanId()).build();
    }

    // ---- remittances

    public PendingData pending(final Long insuranceProductId) {
        this.context.authenticatedUser().validateHasReadPermission("LOANINSURANCEREMITTANCE");
        final ProductData product = this.store.product(insuranceProductId)
                .orElseThrow(() -> LoanInsuranceNotFoundException.product(insuranceProductId));
        return new PendingData(product.id(), product.name(), product.insurerName(), LoanInsuranceRules
                .group(this.store.pending(product.id()).stream().filter(item -> this.officeScope.sees(item.officeId())).toList()));
    }

    public CommandProcessingResult remit(final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), REMIT);
        final Long insuranceProductId = command.longValueOfParameterNamed("insuranceProductId");
        final Long bankAccountId = command.longValueOfParameterNamed("bankAccountId");
        final LocalDate businessDate = DateUtils.getBusinessLocalDate();
        final LocalDate date = command.parameterExists("remittanceDate") ? command.localDateValueOfParameterNamed("remittanceDate")
                : businessDate;
        final String reference = trimmed(command.stringValueOfParameterNamedAllowingNull("reference"));
        final List<ApiParameterError> errors = new ArrayList<>();
        final DataValidatorBuilder validator = new DataValidatorBuilder(errors).resource("loaninsuranceremittance");
        validator.reset().parameter("insuranceProductId").value(insuranceProductId).notNull();
        validator.reset().parameter("bankAccountId").value(bankAccountId).notNull();
        validator.reset().parameter("remittanceDate").value(date).notNull().validateDateBeforeOrEqual(businessDate);
        validator.reset().parameter("reference").value(reference).ignoreIfNull().notExceedingLengthOf(100);
        validator.throwValidationErrors();

        if (!this.store.lockProduct(insuranceProductId)) {
            throw LoanInsuranceNotFoundException.product(insuranceProductId);
        }
        final ProductData product = this.store.product(insuranceProductId)
                .orElseThrow(() -> LoanInsuranceNotFoundException.product(insuranceProductId));
        final GLAccount payable = premiumPayableAccount(product.premiumPayableAccountId());
        final GLAccount bank = this.journal.bankAccount(bankAccountId);
        final List<RemittanceGroup> groups = LoanInsuranceRules
                .group(this.store.pending(product.id()).stream().filter(item -> this.officeScope.sees(item.officeId())).toList());
        if (groups.isEmpty()) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.insurance.nothing.to.remit", "No premium of '" + product.name()
                    + "' collected in your offices is waiting to be paid to " + product.insurerName() + ".", product.id());
        }
        final Long remittanceId = this.store.insertRemittance(product.id(), date, bank.getId(), reference,
                this.context.authenticatedUser().getId());
        final String journalReference = reference != null ? reference : "LIR" + remittanceId;
        int lineNo = 0;
        int items = 0;
        for (final RemittanceGroup group : groups) {
            lineNo++;
            final String transactionId = "LIR" + remittanceId + "-" + lineNo;
            this.journal.post(transactionId, group.officeId(), date, group.currencyCode(),
                    "Premium of " + product.name() + " paid to " + product.insurerName(), journalReference,
                    List.of(Line.debit(payable, group.amount()), Line.credit(bank, group.amount())));
            final Long lineId = this.store.insertRemittanceLine(remittanceId, group.officeId(), group.currencyCode(), group.amount(),
                    transactionId);
            for (final LoanInsuranceStore.PendingPremium item : group.items()) {
                this.store.insertRemittanceItem(remittanceId, lineId, item);
                items++;
            }
        }
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("remittanceDate", date.toString());
        changes.put("lines", lineNo);
        changes.put("items", items);
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(remittanceId).with(changes).build();
    }

    // ---- helpers

    private PolicyFacts visiblePolicy(final Long policyId) {
        final PolicyFacts policy = this.store.lockPolicy(policyId).orElseThrow(() -> LoanInsuranceNotFoundException.policy(policyId));
        if (!this.officeScope.sees(policy.officeId())) {
            throw LoanInsuranceNotFoundException.policy(policyId);
        }
        return policy;
    }

    private ClaimFacts claimOf(final PolicyFacts policy, final Long claimId) {
        final ClaimFacts claim = this.store.claim(claimId).orElseThrow(() -> LoanInsuranceNotFoundException.claim(claimId));
        if (!claim.policyId().equals(policy.id())) {
            throw LoanInsuranceNotFoundException.claim(claimId);
        }
        return claim;
    }

    /** The insurer's payable account: a liability account fit to be posted to. */
    private GLAccount premiumPayableAccount(final Long accountId) {
        final GLAccount account = this.glAccountRepositoryWrapper.findOneWithNotFoundDetection(accountId);
        if (!GLAccountType.LIABILITY.getValue().equals(account.getType())) {
            throw invalid("premiumPayableAccountId", accountId, "must be a liability account");
        }
        if (account.isDisabled() || !account.isDetailAccount()) {
            throw invalid("premiumPayableAccountId", accountId, "must be an enabled detail account");
        }
        return account;
    }

    private void requireNameFree(final String name, final Long exceptId) {
        if (this.store.nameTaken(name, exceptId)) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.insurance.product.name.taken",
                    "An insurance product named '" + name + "' already exists.", name);
        }
    }

    private String requiredReason(final JsonCommand command, final String resource) {
        final String reason = trimmed(command.stringValueOfParameterNamedAllowingNull("reason"));
        final List<ApiParameterError> errors = new ArrayList<>();
        new DataValidatorBuilder(errors).resource(resource).parameter("reason").value(reason).notBlank().notExceedingLengthOf(500);
        if (!errors.isEmpty()) {
            throw new PlatformApiDataValidationException(errors);
        }
        return reason;
    }

    private static void refuse(final Refusal refusal, final Long id) {
        if (refusal != null) {
            throw new GeneralPlatformDomainRuleException(refusal.code(), refusal.message(), id);
        }
    }

    private static PlatformApiDataValidationException invalid(final String parameter, final Object value, final String why) {
        final String message = parameter + " " + why + ".";
        return new PlatformApiDataValidationException(List
                .of(ApiParameterError.parameterError("validation.msg.loaninsurance." + parameter + ".invalid", message, parameter, value)));
    }

    private static String trimmed(final String value) {
        if (value == null) {
            return null;
        }
        final String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
