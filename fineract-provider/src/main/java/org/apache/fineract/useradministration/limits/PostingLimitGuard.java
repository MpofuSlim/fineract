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
package org.apache.fineract.useradministration.limits;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import java.math.BigDecimal;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.fineract.commands.domain.CommandSource;
import org.apache.fineract.commands.service.CommandPostingGuard;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.portfolio.accountalert.service.AccountAlertGuard;
import org.apache.fineract.portfolio.creditarrangement.CreditGuard;
import org.apache.fineract.useradministration.domain.AppUser;
import org.springframework.stereotype.Component;

/**
 * Measures a command that is about to take effect: which kind of posting it is, its currency and amount, and checks it
 * against the limit of the user who makes it take effect. Approving a loan is also checked against the client's
 * exposure limit, and the credit rules ({@link CreditGuard}) apply, whoever posts. Commands that post nothing pass
 * untouched.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PostingLimitGuard implements CommandPostingGuard {

    /** What a command posts. */
    record Posting(LimitType type, String currencyCode, BigDecimal amount) {
    }

    private final LimitStore store;
    private final CreditGuard creditGuard;
    private final AccountAlertGuard alertGuard;

    @Override
    public LimitBreach check(final CommandSource commandSource, final JsonCommand command, final CommandProcessingResult result,
            final AppUser user) {
        final String entity = commandSource.getEntityName();
        final String action = commandSource.getActionName();
        if ("LOAN".equals(entity) && "APPROVE".equals(action)) {
            checkExposure(loanId(command));
        }
        if (this.alertGuard != null) {
            this.alertGuard.check(commandSource, command);
        }
        if (this.creditGuard != null) {
            this.creditGuard.check(commandSource, command, result);
        }
        final Posting posting = "FXCONVERSION".equals(entity) && "CREATE".equals(action) ? conversion(result)
                : posting(entity, action, command);
        if (posting == null || posting.amount() == null || posting.currencyCode() == null || user == null || user.getId() == null) {
            return null;
        }
        final Optional<LimitStore.EffectiveLimit> limit = this.store.effectiveLimit(user.getId(), posting.type().name(),
                posting.currencyCode());
        if (limit.isEmpty() || posting.amount().compareTo(limit.get().maxAmount()) <= 0) {
            return null;
        }
        return new LimitBreach(posting.type().name(), posting.currencyCode(), posting.amount(), limit.get().maxAmount(),
                this.store.parkable(commandSource.getPermissionCode()));
    }

    Posting posting(final String entity, final String action, final JsonCommand command) {
        if (entity == null || action == null) {
            return null;
        }
        switch (entity) {
            case "SAVINGSACCOUNT", "RECURRINGDEPOSITACCOUNT", "FIXEDDEPOSITACCOUNT" -> {
                final LimitType type = "DEPOSIT".equals(action) ? LimitType.DEPOSIT
                        : "WITHDRAWAL".equals(action) ? LimitType.WITHDRAWAL : null;
                if (type == null) {
                    return null;
                }
                final Long savingsId = command.getSavingsId() != null ? command.getSavingsId() : command.entityId();
                return new Posting(type, this.store.savingsCurrency(savingsId).orElse(null), amount(command, "transactionAmount"));
            }
            case "ACCOUNTTRANSFER" -> {
                if (!"CREATE".equals(action)) {
                    return null;
                }
                final Long fromId = command.longValueOfParameterNamed("fromAccountId");
                final Integer fromType = command.integerValueOfParameterNamed("fromAccountType");
                final String currency = fromId == null ? null
                        : Integer.valueOf(1).equals(fromType) ? this.store.loan(fromId).map(LimitStore.LoanFacts::currencyCode).orElse(null)
                                : this.store.savingsCurrency(fromId).orElse(null);
                return new Posting(LimitType.TRANSFER, currency, amount(command, "transferAmount"));
            }
            case "BULKTRANSFER" -> {
                if (!"CREATE".equals(action)) {
                    return null;
                }
                final Long fromId = command.longValueOfParameterNamed("fromAccountId");
                return new Posting(LimitType.TRANSFER, fromId == null ? null : this.store.savingsCurrency(fromId).orElse(null),
                        sum(command.parsedJson(), "transfers", "transferAmount"));
            }
            case "LOAN" -> {
                return loanPosting(action, command);
            }
            case "JOURNALENTRY" -> {
                if (!"CREATE".equals(action)) {
                    return null;
                }
                BigDecimal amount = amount(command, "amount");
                if (amount == null) {
                    amount = sum(command.parsedJson(), "credits", "amount");
                }
                return new Posting(LimitType.JOURNAL_ENTRY, command.stringValueOfParameterNamed("currencyCode"), amount);
            }
            default -> {
                return null;
            }
        }
    }

    /** A conversion is a transfer out of the account paid from, of what it paid: its handler works that out. */
    private static Posting conversion(final CommandProcessingResult result) {
        if (result == null || result.getChanges() == null) {
            return null;
        }
        final Object currency = result.getChanges().get("fromCurrency");
        final Object amount = result.getChanges().get("fromAmount");
        return currency instanceof String code && amount instanceof BigDecimal value ? new Posting(LimitType.TRANSFER, code, value) : null;
    }

    private Posting loanPosting(final String action, final JsonCommand command) {
        final LimitType type = switch (action) {
            case "APPROVE" -> LimitType.LOAN_APPROVAL;
            case "DISBURSE", "DISBURSETOSAVINGS", "DISBURSEWITHOUTAUTODOWNPAYMENT" -> LimitType.LOAN_DISBURSEMENT;
            case "REPAYMENT" -> LimitType.LOAN_REPAYMENT;
            case "WRITEOFF" -> LimitType.LOAN_WRITE_OFF;
            default -> null;
        };
        if (type == null) {
            return null;
        }
        final Optional<LimitStore.LoanFacts> loan = this.store.loan(loanId(command));
        if (loan.isEmpty()) {
            return null;
        }
        final BigDecimal amount = switch (type) {
            case LOAN_APPROVAL -> firstNonNull(amount(command, "approvedLoanAmount"), loan.get().approved(), loan.get().proposed());
            case LOAN_DISBURSEMENT -> firstNonNull(amount(command, "transactionAmount"), loan.get().approved());
            case LOAN_REPAYMENT -> amount(command, "transactionAmount");
            // the handler has run: what was outstanding is now written off
            case LOAN_WRITE_OFF -> this.store.writtenOff(loanId(command)).orElse(null);
            default -> null;
        };
        return new Posting(type, loan.get().currencyCode(), amount);
    }

    private void checkExposure(final Long loanId) {
        final Optional<LimitStore.LoanFacts> loan = this.store.loan(loanId);
        if (loan.isEmpty() || loan.get().clientId() == null) {
            return;
        }
        final Long clientId = loan.get().clientId();
        final String currency = loan.get().currencyCode();
        final Optional<BigDecimal> limit = this.store.exposureLimitFor(currency, this.store.legalFormOrNull(clientId));
        if (limit.isEmpty()) {
            return;
        }
        // one approval at a time per client, so two cannot each fit under the limit and together exceed it
        this.store.lockClient(clientId);
        final BigDecimal exposure = this.store.exposure(clientId).stream().filter(e -> currency.equals(e.currencyCode()))
                .map(LimitStore.Exposure::total).findFirst().orElse(BigDecimal.ZERO);
        if (exposure.compareTo(limit.get()) > 0) {
            throw new ClientExposureExceededException(clientId, currency, exposure, limit.get());
        }
    }

    private static Long loanId(final JsonCommand command) {
        return command.getLoanId() != null ? command.getLoanId() : command.entityId();
    }

    private static BigDecimal amount(final JsonCommand command, final String name) {
        try {
            return command.bigDecimalValueOfParameterNamed(name);
        } catch (RuntimeException e) {
            // the handler has accepted the command, so its amounts parsed; a value read differently here posts nothing
            log.warn("Posting limits: could not read {} of a command", name, e);
            return null;
        }
    }

    static BigDecimal sum(final JsonElement json, final String array, final String field) {
        if (json == null || !json.isJsonObject() || !json.getAsJsonObject().has(array)
                || !json.getAsJsonObject().get(array).isJsonArray()) {
            return null;
        }
        final JsonArray items = json.getAsJsonObject().getAsJsonArray(array);
        BigDecimal total = BigDecimal.ZERO;
        for (final JsonElement item : items) {
            final BigDecimal value = LimitService.number(item, field);
            if (value == null) {
                return null;
            }
            total = total.add(value);
        }
        return total;
    }

    private static BigDecimal firstNonNull(final BigDecimal... values) {
        for (final BigDecimal value : values) {
            if (value != null) {
                return value;
            }
        }
        return null;
    }
}
