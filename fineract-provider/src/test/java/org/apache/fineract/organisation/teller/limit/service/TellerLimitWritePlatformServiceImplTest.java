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
package org.apache.fineract.organisation.teller.limit.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.domain.FineractPlatformTenant;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.organisation.office.domain.Office;
import org.apache.fineract.organisation.teller.exception.CashierNotFoundException;
import org.apache.fineract.organisation.teller.exception.TellerNotFoundException;
import org.apache.fineract.organisation.teller.limit.TellerLimitApprovalCommandType;
import org.apache.fineract.organisation.teller.limit.TellerLimitApprovalStatus;
import org.apache.fineract.organisation.teller.limit.TellerLimitTransactionType;
import org.apache.fineract.organisation.teller.limit.data.TellerCashLimitData;
import org.apache.fineract.organisation.teller.limit.data.TellerLimitApprovalData;
import org.apache.fineract.organisation.teller.limit.exception.TellerLimitApprovalNotFoundException;
import org.apache.fineract.organisation.teller.limit.exception.TellerLimitApprovalStateException;
import org.apache.fineract.organisation.teller.limit.service.TellerLimitStore.AccountFacts;
import org.apache.fineract.organisation.teller.limit.service.TellerLimitStore.CashierFacts;
import org.apache.fineract.organisation.teller.limit.service.TellerLimitStore.Limits;
import org.apache.fineract.organisation.teller.limit.service.TellerLimitStore.TellerFacts;
import org.apache.fineract.useradministration.domain.AppUser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.dao.DuplicateKeyException;

/**
 * What each limit command changes and what it refuses. The requests are read by the real validator; the SQL is covered
 * by TellerLimitSqlPostgreSQLTest.
 */
class TellerLimitWritePlatformServiceImplTest {

    private static final Long TELLER = 3L;
    private static final Long CASHIER = 15L;
    private static final Long STAFF = 9L;
    private static final Long OFFICE = 2L;
    private static final Long USER = 21L;
    private static final Long CHIEF = 4L;
    private static final Long ACCOUNT = 12L;
    private static final Long APPROVAL = 7L;
    private static final String REQUEST = "{\"transactionType\":\"savingsWithdrawal\",\"accountId\":12,\"amount\":5000,"
            + "\"note\":\"School fees\",\"locale\":\"en\"}";

    private AppUser user;
    private TellerLimitStore store;
    private JsonCommand command;
    private TellerLimitWritePlatformServiceImpl underTest;

    @BeforeEach
    void setUp() {
        ThreadLocalContextUtil.setTenant(new FineractPlatformTenant(1L, "default", "Default", "Africa/Harare", null));

        final Office office = mock(Office.class);
        when(office.getHierarchy()).thenReturn(".2.");
        this.user = mock(AppUser.class);
        when(this.user.getOffice()).thenReturn(office);
        when(this.user.getId()).thenReturn(USER);
        when(this.user.getStaffId()).thenReturn(STAFF);
        final PlatformSecurityContext context = mock(PlatformSecurityContext.class);
        when(context.authenticatedUser()).thenReturn(this.user);

        final CashierFacts cashier = new CashierFacts(CASHIER, TELLER, STAFF, OFFICE);
        this.store = mock(TellerLimitStore.class);
        when(this.store.organisationCurrencies()).thenReturn(List.of("USD", "ZWG"));
        when(this.store.findTeller(TELLER, ".2.")).thenReturn(Optional.of(new TellerFacts(TELLER, "Till 3", OFFICE)));
        when(this.store.findCashier(TELLER, CASHIER)).thenReturn(Optional.of(cashier));
        when(this.store.workingTill(eq(STAFF), any(), any())).thenReturn(Optional.of(cashier));
        when(this.store.findAccount(TellerLimitTransactionType.SAVINGS_WITHDRAWAL, ACCOUNT))
                .thenReturn(Optional.of(new AccountFacts(ACCOUNT, "000000012", "USD")));
        when(this.store.limitsOf(TELLER, "USD")).thenReturn(Optional.of(new Limits(null, new BigDecimal("2000"))));
        when(this.store.insertApproval(any(), any(), any(), any(), any(), anyLong(), any())).thenReturn(APPROVAL);
        when(this.store.decide(anyLong(), any(), any(), anyLong(), any())).thenReturn(1);

        final TellerLimitApprovalValidity validity = mock(TellerLimitApprovalValidity.class);
        when(validity.minutes()).thenReturn(30L);
        this.command = mock(JsonCommand.class);
        this.underTest = new TellerLimitWritePlatformServiceImpl(context, this.store, new TellerLimitCommandValidator(new FromJsonHelper()),
                validity);
    }

    @AfterEach
    void tearDown() {
        ThreadLocalContextUtil.reset();
    }

    // ---- setting limits --------------------------------------------------------------------------------------------

    @Test
    void theSetOfLimitsReplacesWhatTheTillHad() {
        when(this.store.limits(TELLER)).thenReturn(List.of(limit("USD", "50000", "2000"), limit("ZWG", "900000", null)));
        when(this.store.deleteLimitsExcept(TELLER, List.of("USD"))).thenReturn(1);
        when(this.command.json()).thenReturn("{\"limits\":[{\"currencyCode\":\"USD\",\"cashLimit\":60000,\"transactionLimit\":2000}],"
                + "\"locale\":\"en\"}");

        final CommandProcessingResult result = this.underTest.updateLimits(TELLER, this.command);

        // under the till's lock from before what it had is read: two requests at once run one after the other
        final InOrder inOrder = inOrder(this.store);
        inOrder.verify(this.store).lockTeller(TELLER);
        inOrder.verify(this.store).limits(TELLER);
        inOrder.verify(this.store).deleteLimitsExcept(TELLER, List.of("USD"));
        inOrder.verify(this.store).saveLimits(eq(TELLER), eq("USD"), eq(new BigDecimal("60000")), eq(new BigDecimal("2000")), any(),
                eq(USER));
        assertThat(result.getResourceId()).isEqualTo(TELLER);
        assertThat(result.getOfficeId()).isEqualTo(OFFICE);
        assertThat(result.getChanges()).containsKeys("limitsBefore", "limits");
        assertThat(result.getChanges().get("limits"))
                .isEqualTo(List.of(Map.of("currencyCode", "USD", "cashLimit", "60000", "transactionLimit", "2000")));
    }

    @Test
    void aCurrencyWhoseLimitsAreAsTheyWereIsNotWrittenAgain() {
        when(this.store.limits(TELLER)).thenReturn(List.of(limit("USD", "50000.000000", "2000.000000")));
        when(this.command.json()).thenReturn("{\"limits\":[{\"currencyCode\":\"USD\",\"cashLimit\":50000,\"transactionLimit\":2000}],"
                + "\"locale\":\"en\"}");

        final CommandProcessingResult result = this.underTest.updateLimits(TELLER, this.command);

        verify(this.store, never()).saveLimits(anyLong(), any(), any(), any(), any(), anyLong());
        assertThat(result.getChanges()).isNullOrEmpty();
    }

    @Test
    void limitsAreSetOnlyOnATillTheCallerMaySee() {
        when(this.store.findTeller(TELLER, ".2.")).thenReturn(Optional.empty());
        when(this.command.json()).thenReturn("{\"limits\":[]}");

        assertThatThrownBy(() -> this.underTest.updateLimits(TELLER, this.command)).isInstanceOf(TellerNotFoundException.class);
        verify(this.store, never()).deleteLimitsExcept(anyLong(), any());
    }

    // ---- asking for an approval ------------------------------------------------------------------------------------

    @Test
    void theCashierWorkingTheTillAsksForAnApproval() {
        when(this.command.json()).thenReturn(REQUEST);

        final CommandProcessingResult result = this.underTest.requestApproval(TELLER, CASHIER, this.command);

        verify(this.store).insertApproval(eq(new CashierFacts(CASHIER, TELLER, STAFF, OFFICE)),
                eq(TellerLimitTransactionType.SAVINGS_WITHDRAWAL), eq(new AccountFacts(ACCOUNT, "000000012", "USD")),
                eq(new BigDecimal("5000")), eq("School fees"), eq(USER), any());
        assertThat(result.getResourceId()).isEqualTo(APPROVAL);
        assertThat(result.getSubResourceId()).isEqualTo(CASHIER);
        assertThat(result.getChanges()).containsEntry("transactionType", "savingsWithdrawal").containsEntry("currencyCode", "USD");
    }

    @Test
    void nobodyAsksOnBehalfOfAnotherTill() {
        when(this.command.json()).thenReturn(REQUEST);

        // working another till
        when(this.store.workingTill(eq(STAFF), any(), any())).thenReturn(Optional.of(new CashierFacts(16L, 4L, STAFF, OFFICE)));
        assertStateRefusal("error.msg.teller.limit.approval.not.own.till");
        // working none
        when(this.store.workingTill(eq(STAFF), any(), any())).thenReturn(Optional.empty());
        assertStateRefusal("error.msg.teller.limit.approval.not.own.till");
        // not a member of staff at all
        when(this.user.getStaffId()).thenReturn(null);
        assertStateRefusal("error.msg.teller.limit.approval.not.own.till");
        verify(this.store, never()).insertApproval(any(), any(), any(), any(), any(), anyLong(), any());
    }

    @Test
    void anApprovalIsOnlyForAnAmountAboveTheLimit() {
        when(this.command.json()).thenReturn(REQUEST.replace("5000", "2000"));
        assertStateRefusal("error.msg.teller.limit.approval.not.needed");

        // a till with no transaction limit in the account's currency needs none either
        when(this.command.json()).thenReturn(REQUEST);
        when(this.store.limitsOf(TELLER, "USD")).thenReturn(Optional.of(new Limits(new BigDecimal("50000"), null)));
        assertStateRefusal("error.msg.teller.limit.approval.not.needed");
        when(this.store.limitsOf(TELLER, "USD")).thenReturn(Optional.empty());
        assertStateRefusal("error.msg.teller.limit.approval.not.needed");
    }

    @Test
    void theAccountAndTheTillAllocationMustExist() {
        when(this.command.json()).thenReturn(REQUEST);

        when(this.store.findAccount(TellerLimitTransactionType.SAVINGS_WITHDRAWAL, ACCOUNT)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> this.underTest.requestApproval(TELLER, CASHIER, this.command))
                .isInstanceOf(PlatformApiDataValidationException.class);

        when(this.store.findCashier(TELLER, CASHIER)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> this.underTest.requestApproval(TELLER, CASHIER, this.command))
                .isInstanceOf(CashierNotFoundException.class);
    }

    @Test
    void theSameRequestIsNotMadeTwiceWhileOneWaits() {
        when(this.command.json()).thenReturn(REQUEST);
        when(this.store.waitingApprovalId(CASHIER, TellerLimitTransactionType.SAVINGS_WITHDRAWAL, ACCOUNT, new BigDecimal("5000")))
                .thenReturn(Optional.of(6L));

        assertThatThrownBy(() -> this.underTest.requestApproval(TELLER, CASHIER, this.command))
                .isInstanceOfSatisfying(TellerLimitApprovalStateException.class, e -> {
                    assertThat(e.getGlobalisationMessageCode()).isEqualTo("error.msg.teller.limit.approval.already.requested");
                    assertThat(e.getMessage()).contains("request 6");
                });

        // found by looking, under the till's lock, before anything is written: the unique key is never met
        final InOrder inOrder = inOrder(this.store);
        inOrder.verify(this.store).lockCashier(CASHIER);
        inOrder.verify(this.store).waitingApprovalId(CASHIER, TellerLimitTransactionType.SAVINGS_WITHDRAWAL, ACCOUNT, new BigDecimal("5000"));
        verify(this.store, never()).insertApproval(any(), any(), any(), any(), any(), anyLong(), any());
    }

    @Test
    void theUniqueKeyIsTheBackstopAndNothingIsReadAfterIt() {
        when(this.command.json()).thenReturn(REQUEST);
        when(this.store.waitingApprovalId(CASHIER, TellerLimitTransactionType.SAVINGS_WITHDRAWAL, ACCOUNT, new BigDecimal("5000")))
                .thenReturn(Optional.empty());
        when(this.store.insertApproval(any(), any(), any(), any(), any(), anyLong(), any()))
                .thenThrow(new DuplicateKeyException("uk_m_teller_limit_approval_one_pending"));

        assertThatThrownBy(() -> this.underTest.requestApproval(TELLER, CASHIER, this.command))
                .isInstanceOfSatisfying(TellerLimitApprovalStateException.class, e -> {
                    assertThat(e.getGlobalisationMessageCode()).isEqualTo("error.msg.teller.limit.approval.already.requested");
                    assertThat(e.getCause()).isInstanceOf(DuplicateKeyException.class);
                });

        // PostgreSQL has ended the transaction by then: a read after the refusal would fail with another error
        verify(this.store, times(1)).waitingApprovalId(any(), any(), any(), any());
    }

    // ---- deciding --------------------------------------------------------------------------------------------------

    @Test
    void someoneElseApprovesAndTheApprovalIsUsableForTheConfiguredTime() {
        when(this.user.getId()).thenReturn(CHIEF);
        when(this.store.findApproval(eq(APPROVAL), eq(".2."), eq(30L), any())).thenReturn(Optional.of(approval(TellerLimitApprovalStatus.PENDING)));
        when(this.command.json()).thenReturn("{\"note\":\"ID checked\"}");

        final CommandProcessingResult result = this.underTest.decide(TellerLimitApprovalCommandType.APPROVE, APPROVAL, this.command);

        verify(this.store).decide(eq(APPROVAL), eq(TellerLimitApprovalStatus.APPROVED), eq("ID checked"), eq(CHIEF), any());
        assertThat(result.getResourceId()).isEqualTo(APPROVAL);
        assertThat(result.getOfficeId()).isEqualTo(OFFICE);
        assertThat(result.getChanges()).containsEntry("status", "approved").containsKey("validUntil");
    }

    @Test
    void aRejectionSaysWhyAndGivesNoTimeToUseIt() {
        when(this.user.getId()).thenReturn(CHIEF);
        when(this.store.findApproval(eq(APPROVAL), eq(".2."), eq(30L), any())).thenReturn(Optional.of(approval(TellerLimitApprovalStatus.PENDING)));

        when(this.command.json()).thenReturn("{}");
        assertThatThrownBy(() -> this.underTest.decide(TellerLimitApprovalCommandType.REJECT, APPROVAL, this.command))
                .isInstanceOf(PlatformApiDataValidationException.class);

        when(this.command.json()).thenReturn("{\"note\":\"Signature differs\"}");
        final CommandProcessingResult result = this.underTest.decide(TellerLimitApprovalCommandType.REJECT, APPROVAL, this.command);

        verify(this.store).decide(eq(APPROVAL), eq(TellerLimitApprovalStatus.REJECTED), eq("Signature differs"), eq(CHIEF), any());
        assertThat(result.getChanges()).containsEntry("status", "rejected").doesNotContainKey("validUntil");
    }

    @Test
    void thePersonWhoAskedDoesNotDecide() {
        when(this.store.findApproval(eq(APPROVAL), eq(".2."), eq(30L), any())).thenReturn(Optional.of(approval(TellerLimitApprovalStatus.PENDING)));
        when(this.command.json()).thenReturn("{}");

        assertThatThrownBy(() -> this.underTest.decide(TellerLimitApprovalCommandType.APPROVE, APPROVAL, this.command))
                .isInstanceOfSatisfying(TellerLimitApprovalStateException.class,
                        e -> assertThat(e.getGlobalisationMessageCode()).isEqualTo("error.msg.teller.limit.approval.own.request"));
        verify(this.store, never()).decide(anyLong(), any(), any(), anyLong(), any());
    }

    @Test
    void aRequestAlreadyDecidedIsLeftAsItWasDecided() {
        when(this.user.getId()).thenReturn(CHIEF);
        when(this.store.findApproval(eq(APPROVAL), eq(".2."), eq(30L), any())).thenReturn(Optional.of(approval(TellerLimitApprovalStatus.REJECTED)));
        when(this.store.decide(anyLong(), any(), any(), anyLong(), any())).thenReturn(0);
        when(this.command.json()).thenReturn("{}");

        assertThatThrownBy(() -> this.underTest.decide(TellerLimitApprovalCommandType.APPROVE, APPROVAL, this.command))
                .isInstanceOfSatisfying(TellerLimitApprovalStateException.class, e -> {
                    assertThat(e.getGlobalisationMessageCode()).isEqualTo("error.msg.teller.limit.approval.not.pending");
                    assertThat(e.getMessage()).contains("already rejected");
                });
    }

    @Test
    void aRequestOutsideTheCallersOfficesIsNotFound() {
        when(this.store.findApproval(eq(APPROVAL), eq(".2."), eq(30L), any())).thenReturn(Optional.empty());
        when(this.command.json()).thenReturn("{}");

        assertThatThrownBy(() -> this.underTest.decide(TellerLimitApprovalCommandType.APPROVE, APPROVAL, this.command))
                .isInstanceOf(TellerLimitApprovalNotFoundException.class);
    }

    // ---- stand-ins -------------------------------------------------------------------------------------------------

    private void assertStateRefusal(final String code) {
        assertThatThrownBy(() -> this.underTest.requestApproval(TELLER, CASHIER, this.command)).isInstanceOfSatisfying(
                TellerLimitApprovalStateException.class, e -> assertThat(e.getGlobalisationMessageCode()).isEqualTo(code));
    }

    private static TellerCashLimitData limit(final String currency, final String cashLimit, final String transactionLimit) {
        return new TellerCashLimitData(currency, cashLimit == null ? null : new BigDecimal(cashLimit),
                transactionLimit == null ? null : new BigDecimal(transactionLimit),
                OffsetDateTime.of(2026, 12, 1, 8, 0, 0, 0, ZoneOffset.UTC), "chief.teller");
    }

    private static TellerLimitApprovalData approval(final TellerLimitApprovalStatus status) {
        return TellerLimitApprovalData.builder().id(APPROVAL).tellerId(TELLER).cashierId(CASHIER).staffId(STAFF).officeId(OFFICE)
                .transactionType(TellerLimitTransactionType.SAVINGS_WITHDRAWAL.toData()).accountId(ACCOUNT).currencyCode("USD")
                .amount(new BigDecimal("5000")).status(status.toData()).note("School fees").requestedByUserId(USER).build();
    }
}
