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
package org.apache.fineract.portfolio.account.bulk.service;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResultBuilder;
import org.apache.fineract.infrastructure.core.domain.ExternalId;
import org.apache.fineract.infrastructure.core.exception.AbstractPlatformException;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.account.PortfolioAccountType;
import org.apache.fineract.portfolio.account.bulk.exception.BulkTransferException;
import org.apache.fineract.portfolio.account.bulk.service.BulkTransferCommandValidator.BulkTransferRequest;
import org.apache.fineract.portfolio.account.bulk.service.BulkTransferCommandValidator.Payment;
import org.apache.fineract.portfolio.account.bulk.service.BulkTransferStore.SourceFacts;
import org.apache.fineract.portfolio.account.bulk.service.BulkTransferStore.TargetFacts;
import org.apache.fineract.portfolio.account.data.AccountTransferDTO;
import org.apache.fineract.portfolio.account.domain.AccountTransferType;
import org.apache.fineract.portfolio.account.service.AccountTransfersWritePlatformService;
import org.apache.fineract.portfolio.savings.exception.SavingsAccountNotFoundException;
import org.apache.fineract.useradministration.domain.AppUser;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * One savings account paying many accounts in one instruction. Each payment is an ordinary account transfer, made by
 * the same service a single transfer or a standing instruction uses, so the account rules apply to each one (a balance
 * too low, an account not active, a block) and each can be undone on its own afterwards. All of them run in one
 * transaction: if any payment is refused, none is made, and the refusal names the payment.
 */
@Service
@RequiredArgsConstructor
public class BulkTransferWritePlatformServiceImpl implements BulkTransferWritePlatformService {

    /** The account transfer's own description holds no more than this. */
    static final int TRANSFER_DESCRIPTION_LENGTH = 100;

    private final PlatformSecurityContext context;
    private final BulkTransferStore store;
    private final BulkTransferCommandValidator validator;
    private final AccountTransfersWritePlatformService accountTransfers;

    @Transactional
    @Override
    public CommandProcessingResult create(final JsonCommand command) {
        final AppUser user = this.context.authenticatedUser();
        final BulkTransferRequest request = this.validator.validate(command.json());

        // the paying account's row first: a second submission of the same batch waits here, then finds the first
        if (!this.store.lockSavingsAccount(request.fromAccountId())) {
            throw new SavingsAccountNotFoundException(request.fromAccountId());
        }
        final SourceFacts source = this.store.findSource(request.fromAccountId())
                .filter(found -> found.within(user.getOffice().getHierarchy()))
                .orElseThrow(() -> new SavingsAccountNotFoundException(request.fromAccountId()));
        if (source.clientId() == null) {
            throw BulkTransferException.payingAccountHasNoClient(source.accountId());
        }
        final Optional<Long> earlier = this.store.findByReference(source.accountId(), request.reference());
        if (earlier.isPresent()) {
            throw BulkTransferException.referenceUsed(source.accountId(), request.reference(), earlier.get());
        }

        // every account paid exists, is held by a client and works in the paying account's currency, before money moves
        for (final Payment payment : request.payments()) {
            final TargetFacts target = this.store.findTarget(payment.toAccountType(), payment.toAccountId())
                    .orElseThrow(() -> BulkTransferException.accountNotFound(payment.legNo(), payment.toAccountType(), payment.toAccountId()));
            if (target.clientId() == null) {
                throw BulkTransferException.accountHasNoClient(payment.legNo(), payment.toAccountType(), payment.toAccountId());
            }
            if (!source.currencyCode().equals(target.currencyCode())) {
                throw BulkTransferException.currencyDiffers(payment.legNo(), payment.toAccountType(), payment.toAccountId(),
                        target.currencyCode(), source.currencyCode());
            }
        }

        final BigDecimal total = request.total();
        final Long bulkTransferId = this.store.insertBatch(request.reference(), request.description(), source.accountId(),
                source.officeId(), source.currencyCode(), total, request.payments().size(), request.transferDate(), user.getId(),
                DateUtils.getAuditOffsetDateTime());
        for (final Payment payment : request.payments()) {
            final Long accountTransferId = pay(request, source, payment);
            this.store.insertItem(bulkTransferId, payment.legNo(), payment.toAccountType(), payment.toAccountId(), payment.amount(),
                    payment.description(), accountTransferId);
        }

        final Map<String, Object> changes = new LinkedHashMap<>(4);
        changes.put("reference", request.reference());
        changes.put("transferCount", request.payments().size());
        changes.put("totalAmount", total.stripTrailingZeros().toPlainString());
        changes.put("currencyCode", source.currencyCode());
        return new CommandProcessingResultBuilder() //
                .withCommandId(command.commandId()) //
                .withEntityId(bulkTransferId) //
                .withSavingsId(source.accountId()) //
                .withClientId(source.clientId()) //
                .withOfficeId(source.officeId()) //
                .with(changes) //
                .build();
    }

    /**
     * Makes one payment as an account transfer. A refusal of it by the account rules is passed on naming the payment;
     * anything else (the database, a fault) passes as it is.
     *
     * @return the account transfer that carried it
     */
    private Long pay(final BulkTransferRequest request, final SourceFacts source, final Payment payment) {
        final Integer transferType = payment.toAccountType() == PortfolioAccountType.LOAN ? AccountTransferType.LOAN_REPAYMENT.getValue()
                : AccountTransferType.ACCOUNT_TRANSFER.getValue();
        final AccountTransferDTO transfer = new AccountTransferDTO(request.transferDate(), payment.amount(), PortfolioAccountType.SAVINGS,
                payment.toAccountType(), source.accountId(), payment.toAccountId(), describe(request.reference(), payment.description()),
                request.locale(), request.formatter(), null, null, null, null, null, transferType, null, null, ExternalId.empty(), null,
                null, null, true, false);
        try {
            return this.accountTransfers.transferFunds(transfer);
        } catch (final PlatformApiDataValidationException e) {
            final ApiParameterError first = e.getErrors() == null || e.getErrors().isEmpty() ? null : e.getErrors().get(0);
            throw BulkTransferException.paymentRefused(payment.legNo(), payment.toAccountType(), payment.toAccountId(),
                    first == null ? e.getGlobalisationMessageCode() : first.getUserMessageGlobalisationCode(),
                    first == null ? e.getDefaultUserMessage() : first.getDefaultUserMessage(), e);
        } catch (final AbstractPlatformException e) {
            throw BulkTransferException.paymentRefused(payment.legNo(), payment.toAccountType(), payment.toAccountId(),
                    e.getGlobalisationMessageCode(), e.getDefaultUserMessage(), e);
        }
    }

    /** What each payment's transfer says: the batch's reference, and the payment's own description when it has one. */
    static String describe(final String reference, final String paymentDescription) {
        final String description = paymentDescription == null ? "Bulk transfer " + reference : reference + ": " + paymentDescription;
        return StringUtils.truncate(description, TRANSFER_DESCRIPTION_LENGTH);
    }
}
