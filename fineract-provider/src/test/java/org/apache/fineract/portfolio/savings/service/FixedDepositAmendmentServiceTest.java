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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Map;
import java.util.Optional;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResultBuilder;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.organisation.monetary.domain.MonetaryCurrency;
import org.apache.fineract.portfolio.account.data.PortfolioAccountData;
import org.apache.fineract.portfolio.account.service.AccountAssociationsReadPlatformService;
import org.apache.fineract.portfolio.note.domain.NoteRepository;
import org.apache.fineract.portfolio.savings.DepositAccountType;
import org.apache.fineract.portfolio.savings.domain.DepositAccountAssembler;
import org.apache.fineract.portfolio.savings.domain.FixedDepositAccount;
import org.apache.fineract.portfolio.savings.domain.SavingsAccount;
import org.apache.fineract.portfolio.savings.domain.SavingsAccountRepository;
import org.apache.fineract.portfolio.savings.domain.SavingsProduct;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.MockedStatic;

class FixedDepositAmendmentServiceTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 8);
    private static final MonetaryCurrency USD = new MonetaryCurrency("USD", 2, null);

    private final FromJsonHelper json = new FromJsonHelper();
    private final DepositAccountAssembler assembler = mock(DepositAccountAssembler.class);
    private final SavingsAccountRepository savings = mock(SavingsAccountRepository.class);
    private final AccountAssociationsReadPlatformService associations = mock(AccountAssociationsReadPlatformService.class);
    private final DepositAccountWritePlatformService depositWrites = mock(DepositAccountWritePlatformService.class);
    private final DepositApplicationProcessWritePlatformService applications = mock(DepositApplicationProcessWritePlatformService.class);
    private final NoteRepository notes = mock(NoteRepository.class);
    private final FixedDepositAmendmentService service = new FixedDepositAmendmentService(json, assembler, savings, associations,
            depositWrites, applications, notes);

    private MockedStatic<DateUtils> dateUtils;
    private FixedDepositAccount deposit;

    @BeforeEach
    void setUp() {
        dateUtils = mockStatic(DateUtils.class, CALLS_REAL_METHODS);
        dateUtils.when(DateUtils::getBusinessLocalDate).thenReturn(TODAY);
        deposit = mock(FixedDepositAccount.class);
        when(deposit.isActive()).thenReturn(true);
        when(deposit.clientId()).thenReturn(3L);
        when(deposit.getCurrency()).thenReturn(USD);
        when(deposit.getOnAccountClosureId()).thenReturn(100);
        when(deposit.getTransferToSavingsAccountId()).thenReturn(null); // a mocked Long getter answers 0, not null
        when(deposit.groupId()).thenReturn(null);
        final SavingsProduct product = mock(SavingsProduct.class);
        when(product.getId()).thenReturn(5L);
        when(deposit.savingsProduct()).thenReturn(product);
        when(assembler.assembleFrom(10L, DepositAccountType.FIXED_DEPOSIT)).thenReturn(deposit);
    }

    @AfterEach
    void tearDown() {
        dateUtils.close();
    }

    private SavingsAccount savingsAccount(final long id, final long clientId, final boolean active) {
        final SavingsAccount account = mock(SavingsAccount.class);
        when(account.isActive()).thenReturn(active);
        when(account.clientId()).thenReturn(clientId);
        when(account.groupId()).thenReturn(null);
        when(account.depositAccountType()).thenReturn(DepositAccountType.SAVINGS_DEPOSIT);
        when(account.getCurrency()).thenReturn(USD);
        when(savings.findById(id)).thenReturn(Optional.of(account));
        return account;
    }

    private JsonCommand command(final String body) {
        return JsonCommand.from(body, JsonParser.parseString(body), json, "FIXEDDEPOSITACCOUNT", 10L, null, null, null, null, 10L, null,
                null, null, null, null, null, null);
    }

    @Test
    void amendChangesTheMaturityInstructionAndKeepsTheNote() {
        savingsAccount(20L, 3L, true);
        when(deposit.amendMaturityInstructions(200, 20L, null)).thenReturn(Map.of("maturityInstructionId", 200));

        final CommandProcessingResult result = service.amend(10L,
                command("{\"maturityInstructionId\":200,\"transferToSavingsId\":20,\"note\":\"customer asked\"}"));

        assertThat(result.getChanges()).containsEntry("maturityInstructionId", 200).containsEntry("note", "customer asked");
        verify(savings).save(deposit);
        verify(notes).save(any());
    }

    @Test
    void amendRefusesWhatItCannotDo() {
        assertThatThrownBy(() -> service.amend(10L, command("{}"))).isInstanceOf(PlatformApiDataValidationException.class);
        assertThatThrownBy(() -> service.amend(10L, command("{\"transferToSavingsId\":20}")))
                .isInstanceOf(PlatformApiDataValidationException.class); // only with maturity instruction 200
        assertThatThrownBy(() -> service.amend(10L, command("{\"maturityInstructionId\":200}")))
                .isInstanceOf(PlatformApiDataValidationException.class); // no account to transfer to
        savingsAccount(21L, 4L, true);
        assertThatThrownBy(() -> service.amend(10L, command("{\"maturityInstructionId\":200,\"transferToSavingsId\":21}")))
                .isInstanceOf(PlatformApiDataValidationException.class); // another client's account
        savingsAccount(22L, 3L, false);
        assertThatThrownBy(() -> service.amend(10L, command("{\"maturityInstructionId\":200,\"transferToSavingsId\":22}")))
                .isInstanceOf(PlatformApiDataValidationException.class); // not active
        assertThatThrownBy(() -> service.amend(10L, command("{\"transferInterestToSavings\":true}")))
                .isInstanceOf(PlatformApiDataValidationException.class); // no linked account
        assertThatThrownBy(() -> service.amend(10L, command("{\"maturityInstructionId\":0}")))
                .isInstanceOf(PlatformApiDataValidationException.class);
        verify(deposit, never()).amendMaturityInstructions(any(), any(), any());
    }

    @Test
    void anInactiveDepositIsRefused() {
        when(deposit.isActive()).thenReturn(false);
        assertThatThrownBy(() -> service.amend(10L, command("{\"maturityInstructionId\":100}")))
                .isInstanceOf(GeneralPlatformDomainRuleException.class);
        assertThatThrownBy(() -> service.rebook(10L, command("{\"rebookedOnDate\":\"2026-12-08\",\"dateFormat\":\"yyyy-MM-dd\",\"locale\":\"en\"}")))
                .isInstanceOf(GeneralPlatformDomainRuleException.class);
    }

    @Test
    void rebookIsAsOfTodayThroughTheClientsOwnSavings() {
        savingsAccount(21L, 4L, true);
        assertThatThrownBy(() -> service.rebook(10L,
                command("{\"rebookedOnDate\":\"2026-12-07\",\"toSavingsAccountId\":21,\"dateFormat\":\"yyyy-MM-dd\",\"locale\":\"en\"}")))
                .isInstanceOf(PlatformApiDataValidationException.class);
        assertThatThrownBy(
                () -> service.rebook(10L, command("{\"rebookedOnDate\":\"2026-12-08\",\"dateFormat\":\"yyyy-MM-dd\",\"locale\":\"en\"}")))
                .isInstanceOf(PlatformApiDataValidationException.class); // no savings account and none linked
        verify(depositWrites, never()).prematureCloseFDAccount(anyLong(), any());
    }

    @Test
    void rebookClosesEarlyThenOpensTheNewDepositFromThePayout() {
        final SavingsAccount via = savingsAccount(20L, 3L, true);
        when(via.getAccountBalance()).thenReturn(new BigDecimal("100"), new BigDecimal("1150"), new BigDecimal("1150"));
        final PortfolioAccountData linked = mock(PortfolioAccountData.class);
        when(linked.getId()).thenReturn(20L);
        when(associations.retriveSavingsLinkedAssociation(10L)).thenReturn(linked);
        when(deposit.depositPeriod()).thenReturn(6);
        when(deposit.depositPeriodFrequency()).thenReturn(2);
        when(applications.submitFDApplication(any())).thenReturn(new CommandProcessingResultBuilder().withSavingsId(11L).build());
        final SavingsAccount replacement = mock(SavingsAccount.class);
        when(savings.findById(11L)).thenReturn(Optional.of(replacement));

        when(deposit.getOnAccountClosureId()).thenReturn(300);
        // The early close rewrites the deposit's maturity instruction; the new deposit must keep the one it had.
        when(depositWrites.prematureCloseFDAccount(eq(10L), any())).thenAnswer(invocation -> {
            when(deposit.getOnAccountClosureId()).thenReturn(200);
            return null;
        });

        final CommandProcessingResult result = service.rebook(10L,
                command("{\"rebookedOnDate\":\"2026-12-08\",\"depositPeriod\":12,\"dateFormat\":\"yyyy-MM-dd\",\"locale\":\"en\"}"));

        final InOrder order = inOrder(depositWrites, applications);
        final ArgumentCaptor<JsonCommand> close = ArgumentCaptor.forClass(JsonCommand.class);
        order.verify(depositWrites).prematureCloseFDAccount(eq(10L), close.capture());
        final ArgumentCaptor<JsonCommand> apply = ArgumentCaptor.forClass(JsonCommand.class);
        order.verify(applications).submitFDApplication(apply.capture());
        order.verify(applications).approveApplication(eq(11L), any(), eq(DepositAccountType.FIXED_DEPOSIT));
        order.verify(depositWrites).activateFDAccount(eq(11L), any());

        final JsonObject closeBody = JsonParser.parseString(close.getValue().json()).getAsJsonObject();
        assertThat(closeBody.get("onAccountClosureId").getAsInt()).isEqualTo(200);
        assertThat(closeBody.get("toSavingsAccountId").getAsLong()).isEqualTo(20L);
        final JsonObject applyBody = JsonParser.parseString(apply.getValue().json()).getAsJsonObject();
        assertThat(new BigDecimal(applyBody.get("depositAmount").getAsString())).isEqualByComparingTo("1050");
        assertThat(applyBody.get("depositPeriod").getAsInt()).isEqualTo(12);
        assertThat(applyBody.get("depositPeriodFrequencyId").getAsInt()).isEqualTo(2);
        assertThat(applyBody.get("productId").getAsLong()).isEqualTo(5L);
        assertThat(applyBody.get("linkAccountId").getAsLong()).isEqualTo(20L);
        assertThat(applyBody.get("clientId").getAsLong()).isEqualTo(3L);
        assertThat(applyBody.get("maturityInstructionId").getAsInt()).isEqualTo(300);
        assertThat(result.getChanges()).containsEntry("newAccountId", 11L).containsEntry("closedAccountId", 10L);
    }

    @Test
    void rebookRefusesMoreThanTheSavingsAccountHolds() {
        final SavingsAccount via = savingsAccount(20L, 3L, true);
        when(via.getAccountBalance()).thenReturn(new BigDecimal("0"), new BigDecimal("1000"), new BigDecimal("1000"));

        assertThatThrownBy(() -> service.rebook(10L, command(
                "{\"rebookedOnDate\":\"2026-12-08\",\"toSavingsAccountId\":20,\"depositAmount\":1500,\"dateFormat\":\"yyyy-MM-dd\",\"locale\":\"en\"}")))
                .isInstanceOf(GeneralPlatformDomainRuleException.class);
        verify(applications, never()).submitFDApplication(any());
    }
}
