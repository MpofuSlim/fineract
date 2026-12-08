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
package org.apache.fineract.portfolio.savings.service;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.reflect.TypeToken;
import java.lang.reflect.Type;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResultBuilder;
import org.apache.fineract.infrastructure.core.data.DataValidatorBuilder;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.exception.InvalidJsonException;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.portfolio.account.data.PortfolioAccountData;
import org.apache.fineract.portfolio.account.service.AccountAssociationsReadPlatformService;
import org.apache.fineract.portfolio.note.domain.Note;
import org.apache.fineract.portfolio.note.domain.NoteRepository;
import org.apache.fineract.portfolio.savings.DepositAccountOnClosureType;
import org.apache.fineract.portfolio.savings.DepositAccountType;
import org.apache.fineract.portfolio.savings.SavingsPeriodFrequencyType;
import org.apache.fineract.portfolio.savings.domain.DepositAccountAssembler;
import org.apache.fineract.portfolio.savings.domain.FixedDepositAccount;
import org.apache.fineract.portfolio.savings.domain.SavingsAccount;
import org.apache.fineract.portfolio.savings.domain.SavingsAccountRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Amending an active fixed deposit (BR comparison row 101, owner decision 2026-12-08).
 *
 * <p>
 * {@code amend} changes what happens at maturity and moves no money. {@code rebook} changes the amount or the term the
 * only way that keeps the deposit's interest and the ledger clean: it closes the deposit early into a savings account
 * of the same client and opens a new deposit from it, through Fineract's own premature close, application, approval and
 * activation, in one transaction. Each is a permission of its own (AMEND_ / REBOOK_FIXEDDEPOSITACCOUNT) that can be put
 * under maker-checker so a supervisor approves it.
 */
@Service
@RequiredArgsConstructor
public class FixedDepositAmendmentService {

    public static final String MATURITY_INSTRUCTION = "maturityInstructionId";
    public static final String TRANSFER_TO_SAVINGS = "transferToSavingsId";
    public static final String TRANSFER_INTEREST = "transferInterestToSavings";
    public static final String NOTE = "note";
    public static final String REBOOKED_ON = "rebookedOnDate";
    public static final String TO_SAVINGS = "toSavingsAccountId";
    public static final String DEPOSIT_AMOUNT = "depositAmount";
    public static final String DEPOSIT_PERIOD = "depositPeriod";
    public static final String DEPOSIT_PERIOD_FREQUENCY = "depositPeriodFrequencyId";
    public static final String PRODUCT = "productId";

    private static final Set<String> AMEND_PARAMETERS = Set.of(MATURITY_INSTRUCTION, TRANSFER_TO_SAVINGS, TRANSFER_INTEREST, NOTE, "locale",
            "dateFormat");
    private static final Set<String> REBOOK_PARAMETERS = Set.of(REBOOKED_ON, TO_SAVINGS, DEPOSIT_AMOUNT, DEPOSIT_PERIOD,
            DEPOSIT_PERIOD_FREQUENCY, PRODUCT, NOTE, "locale", "dateFormat");
    private static final String DATE_FORMAT = "yyyy-MM-dd";

    private final FromJsonHelper fromJsonHelper;
    private final DepositAccountAssembler depositAccountAssembler;
    private final SavingsAccountRepository savingsAccountRepository;
    private final AccountAssociationsReadPlatformService accountAssociationsReadPlatformService;
    private final DepositAccountWritePlatformService depositAccountWritePlatformService;
    private final DepositApplicationProcessWritePlatformService depositApplicationProcessWritePlatformService;
    private final NoteRepository noteRepository;

    @Transactional
    public CommandProcessingResult amend(final Long accountId, final JsonCommand command) {
        final JsonElement element = parse(command, AMEND_PARAMETERS);
        final FixedDepositAccount account = activeDeposit(accountId, "amend");

        final List<ApiParameterError> errors = new ArrayList<>();
        final DataValidatorBuilder validator = new DataValidatorBuilder(errors).resource("fixeddepositaccount.amend");
        final Integer closureType = this.fromJsonHelper.extractIntegerSansLocaleNamed(MATURITY_INSTRUCTION, element);
        final Long transferTo = this.fromJsonHelper.extractLongNamed(TRANSFER_TO_SAVINGS, element);
        final Boolean transferInterest = this.fromJsonHelper.parameterExists(TRANSFER_INTEREST, element)
                ? this.fromJsonHelper.extractBooleanNamed(TRANSFER_INTEREST, element)
                : null;
        if (closureType == null && transferTo == null && transferInterest == null) {
            validator.reset().parameter(MATURITY_INSTRUCTION).failWithCode("nothing.to.amend",
                    "Send maturityInstructionId, transferToSavingsId or transferInterestToSavings.");
        }
        if (closureType != null) {
            validator.reset().parameter(MATURITY_INSTRUCTION).value(closureType)
                    .isOneOfTheseValues((Object[]) DepositAccountOnClosureType.integerValues());
        }
        final Integer effectiveType = closureType != null ? closureType : account.getOnAccountClosureId();
        final boolean transferOnMaturity = Objects.equals(effectiveType, DepositAccountOnClosureType.TRANSFER_TO_SAVINGS.getValue());
        if (transferTo != null && !transferOnMaturity) {
            validator.reset().parameter(TRANSFER_TO_SAVINGS).value(transferTo).failWithCode("only.with.transfer.to.savings",
                    "transferToSavingsId is used only with maturity instruction 200 (transfer to savings).");
        } else if (transferOnMaturity) {
            final Long effectiveTransferTo = transferTo != null ? transferTo : account.getTransferToSavingsAccountId();
            if (effectiveTransferTo == null) {
                validator.reset().parameter(TRANSFER_TO_SAVINGS).value(null).notNull();
            } else if (transferTo != null && !isClientSavingsAccount(account, transferTo)) {
                validator.reset().parameter(TRANSFER_TO_SAVINGS).value(transferTo).failWithCode(
                        "not.an.active.savings.account.of.the.client.in.the.deposit.currency",
                        "The account must be an active savings account of the same client, in the deposit's currency.");
            }
        }
        if (Boolean.TRUE.equals(transferInterest)
                && this.accountAssociationsReadPlatformService.retriveSavingsLinkedAssociation(accountId) == null) {
            validator.reset().parameter(TRANSFER_INTEREST).value(true).failWithCode("requires.linked.savings.account",
                    "The deposit has no linked savings account to pay interest into.");
        }
        throwIfAny(errors);

        final Map<String, Object> changes = new LinkedHashMap<>(
                account.amendMaturityInstructions(closureType, transferTo, transferInterest));
        this.savingsAccountRepository.save(account);
        saveNote(account, this.fromJsonHelper.extractStringNamed(NOTE, element), changes);

        return new CommandProcessingResultBuilder() //
                .withCommandId(command.commandId()) //
                .withEntityId(accountId) //
                .withOfficeId(account.officeId()) //
                .withClientId(account.clientId()) //
                .withGroupId(account.groupId()) //
                .withSavingsId(accountId) //
                .with(changes) //
                .build();
    }

    @Transactional
    public CommandProcessingResult rebook(final Long accountId, final JsonCommand command) {
        final JsonElement element = parse(command, REBOOK_PARAMETERS);
        final FixedDepositAccount account = activeDeposit(accountId, "rebook");

        final List<ApiParameterError> errors = new ArrayList<>();
        final DataValidatorBuilder validator = new DataValidatorBuilder(errors).resource("fixeddepositaccount.rebook");
        final LocalDate rebookedOn = this.fromJsonHelper.extractLocalDateNamed(REBOOKED_ON, element);
        validator.reset().parameter(REBOOKED_ON).value(rebookedOn).notNull();
        if (rebookedOn != null && !rebookedOn.equals(DateUtils.getBusinessLocalDate())) {
            validator.reset().parameter(REBOOKED_ON).value(rebookedOn).failWithCode("must.be.today", "A deposit is rebooked as of today.");
        }
        final BigDecimal requestedAmount = this.fromJsonHelper.extractBigDecimalWithLocaleNamed(DEPOSIT_AMOUNT, element);
        validator.reset().parameter(DEPOSIT_AMOUNT).value(requestedAmount).ignoreIfNull().positiveAmount();
        final Integer requestedPeriod = this.fromJsonHelper.extractIntegerWithLocaleNamed(DEPOSIT_PERIOD, element);
        validator.reset().parameter(DEPOSIT_PERIOD).value(requestedPeriod).ignoreIfNull().integerGreaterThanZero();
        final Integer requestedFrequency = this.fromJsonHelper.extractIntegerSansLocaleNamed(DEPOSIT_PERIOD_FREQUENCY, element);
        validator.reset().parameter(DEPOSIT_PERIOD_FREQUENCY).value(requestedFrequency).ignoreIfNull()
                .isOneOfTheseValues((Object[]) SavingsPeriodFrequencyType.integerValues());
        final Long requestedProduct = this.fromJsonHelper.extractLongNamed(PRODUCT, element);
        validator.reset().parameter(PRODUCT).value(requestedProduct).ignoreIfNull().longGreaterThanZero();

        Long viaSavingsId = this.fromJsonHelper.extractLongNamed(TO_SAVINGS, element);
        if (viaSavingsId == null) {
            final PortfolioAccountData linked = this.accountAssociationsReadPlatformService.retriveSavingsLinkedAssociation(accountId);
            viaSavingsId = linked == null ? null : linked.getId();
        }
        SavingsAccount via = null;
        if (viaSavingsId == null) {
            validator.reset().parameter(TO_SAVINGS).value(null).notNull();
        } else if (!isClientSavingsAccount(account, viaSavingsId)) {
            validator.reset().parameter(TO_SAVINGS).value(viaSavingsId).failWithCode(
                    "not.an.active.savings.account.of.the.client.in.the.deposit.currency",
                    "The account must be an active savings account of the same client, in the deposit's currency.");
        } else {
            via = this.savingsAccountRepository.findById(viaSavingsId).orElseThrow();
        }
        throwIfAny(errors);

        final String date = rebookedOn.format(DateTimeFormatter.ofPattern(DATE_FORMAT));
        final String note = this.fromJsonHelper.extractStringNamed(NOTE, element);
        final BigDecimal before = via.getAccountBalance();
        // Read before the early close, which rewrites the deposit's maturity instruction to "transfer to savings".
        final Integer maturityInstruction = account.getOnAccountClosureId();
        final Long maturityTransferTo = account.getTransferToSavingsAccountId();
        final boolean interestToLinked = account.isTransferInterestToLinkedAccount();
        final Long productId = requestedProduct != null ? requestedProduct : account.savingsProduct().getId();
        final Integer period = requestedPeriod != null ? requestedPeriod : account.depositPeriod();
        final Integer frequency = requestedFrequency != null ? requestedFrequency : account.depositPeriodFrequency();

        // 1. Close the deposit early into the savings account, exactly as a premature close would.
        final JsonObject close = dated();
        close.addProperty("closedOnDate", date);
        close.addProperty("onAccountClosureId", DepositAccountOnClosureType.TRANSFER_TO_SAVINGS.getValue());
        close.addProperty(TO_SAVINGS, viaSavingsId);
        close.addProperty("transferDescription", "Rebooked into a new fixed deposit");
        this.depositAccountWritePlatformService.prematureCloseFDAccount(accountId, JsonCommand.fromExistingCommand(command, close));
        final BigDecimal payout = via.getAccountBalance().subtract(before);

        final BigDecimal amount = requestedAmount != null ? requestedAmount : payout;
        if (amount.compareTo(via.getAccountBalance()) > 0) {
            throw new GeneralPlatformDomainRuleException("error.msg.fixeddeposit.rebook.amount.exceeds.savings.balance",
                    "The new deposit is more than the savings account holds after the early closure.", amount, via.getAccountBalance());
        }

        // 2. Open the new deposit, funded from the same savings account at activation.
        final JsonObject apply = dated();
        apply.addProperty("submittedOnDate", date);
        if (account.clientId() != null) {
            apply.addProperty("clientId", account.clientId());
        } else {
            apply.addProperty("groupId", account.groupId());
        }
        apply.addProperty(PRODUCT, productId);
        apply.addProperty(DEPOSIT_AMOUNT, amount.toPlainString());
        apply.addProperty(DEPOSIT_PERIOD, period);
        apply.addProperty(DEPOSIT_PERIOD_FREQUENCY, frequency);
        apply.addProperty("linkAccountId", viaSavingsId);
        apply.addProperty(TRANSFER_INTEREST, interestToLinked);
        if (maturityInstruction != null) {
            apply.addProperty(MATURITY_INSTRUCTION, maturityInstruction);
            if (maturityTransferTo != null) {
                apply.addProperty(TRANSFER_TO_SAVINGS, maturityTransferTo);
            }
        }
        final Long newAccountId = this.depositApplicationProcessWritePlatformService
                .submitFDApplication(JsonCommand.fromExistingCommand(command, apply)).getSavingsId();
        final JsonObject approve = dated();
        approve.addProperty("approvedOnDate", date);
        this.depositApplicationProcessWritePlatformService.approveApplication(newAccountId,
                JsonCommand.fromExistingCommand(command, approve), DepositAccountType.FIXED_DEPOSIT);
        final JsonObject activate = dated();
        activate.addProperty("activatedOnDate", date);
        this.depositAccountWritePlatformService.activateFDAccount(newAccountId, JsonCommand.fromExistingCommand(command, activate));

        // 3. Each account says where the other came from.
        final SavingsAccount replacement = this.savingsAccountRepository.findById(newAccountId).orElseThrow();
        final String reason = StringUtils.isBlank(note) ? "" : ": " + note;
        this.noteRepository.save(Note.savingNote(account, "Rebooked into fixed deposit " + replacement.getAccountNumber() + reason));
        this.noteRepository.save(Note.savingNote(replacement, "Rebooked from fixed deposit " + account.getAccountNumber() + reason));

        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("closedAccountId", accountId);
        changes.put("newAccountId", newAccountId);
        changes.put("viaSavingsAccountId", viaSavingsId);
        changes.put("payoutAmount", payout);
        changes.put(DEPOSIT_AMOUNT, amount);
        if (StringUtils.isNotBlank(note)) {
            changes.put(NOTE, note);
        }
        return new CommandProcessingResultBuilder() //
                .withCommandId(command.commandId()) //
                .withEntityId(accountId) //
                .withSubEntityId(newAccountId) //
                .withOfficeId(account.officeId()) //
                .withClientId(account.clientId()) //
                .withGroupId(account.groupId()) //
                .withSavingsId(newAccountId) //
                .with(changes) //
                .build();
    }

    private JsonElement parse(final JsonCommand command, final Set<String> supported) {
        final String json = command.json();
        if (StringUtils.isBlank(json)) {
            throw new InvalidJsonException();
        }
        final Type typeOfMap = new TypeToken<Map<String, Object>>() {}.getType();
        this.fromJsonHelper.checkForUnsupportedParameters(typeOfMap, json, supported);
        return this.fromJsonHelper.parse(json);
    }

    private FixedDepositAccount activeDeposit(final Long accountId, final String action) {
        final FixedDepositAccount account = (FixedDepositAccount) this.depositAccountAssembler.assembleFrom(accountId,
                DepositAccountType.FIXED_DEPOSIT);
        if (!account.isActive()) {
            throw new GeneralPlatformDomainRuleException("error.msg.fixeddeposit." + action + ".account.not.active",
                    "Only an active fixed deposit can be amended or rebooked.", accountId);
        }
        return account;
    }

    /** An active, plain savings account of the deposit's own client (or group), in the deposit's currency. */
    boolean isClientSavingsAccount(final FixedDepositAccount deposit, final Long savingsId) {
        return this.savingsAccountRepository.findById(savingsId).filter(SavingsAccount::isActive)
                .filter(s -> s.depositAccountType() == DepositAccountType.SAVINGS_DEPOSIT)
                .filter(s -> Objects.equals(s.clientId(), deposit.clientId()) && Objects.equals(s.groupId(), deposit.groupId()))
                .filter(s -> Objects.equals(s.getCurrency().getCode(), deposit.getCurrency().getCode())).isPresent();
    }

    private void saveNote(final SavingsAccount account, final String note, final Map<String, Object> changes) {
        if (StringUtils.isNotBlank(note)) {
            this.noteRepository.save(Note.savingNote(account, note));
            changes.put(NOTE, note);
        }
    }

    private static JsonObject dated() {
        final JsonObject body = new JsonObject();
        body.addProperty("locale", "en");
        body.addProperty("dateFormat", DATE_FORMAT);
        return body;
    }

    private static void throwIfAny(final List<ApiParameterError> errors) {
        if (!errors.isEmpty()) {
            throw new PlatformApiDataValidationException(errors);
        }
    }
}
