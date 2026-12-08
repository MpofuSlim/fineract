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
package org.apache.fineract.organisation.teller.transfer.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.Optional;
import org.apache.fineract.accounting.common.AccountingConstants.FinancialActivity;
import org.apache.fineract.infrastructure.configuration.data.GlobalConfigurationPropertyData;
import org.apache.fineract.infrastructure.configuration.service.ConfigurationReadPlatformService;
import org.apache.fineract.organisation.teller.transfer.exception.CashTransferStateException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

class VaultCashGuardTest {

    private static final Long OFFICE = 2L;
    private static final Long VAULT_ACCOUNT = 101L;

    private ConfigurationReadPlatformService configuration;
    private CashTransferStore store;
    private CashTransferSettings settings;
    private VaultCashGuard underTest;

    @BeforeEach
    void setUp() {
        this.configuration = mock(ConfigurationReadPlatformService.class);
        this.settings = new CashTransferSettings(this.configuration);
        this.store = mock(CashTransferStore.class);
        when(this.store.financialActivityAccount(FinancialActivity.CASH_AT_MAINVAULT.getValue())).thenReturn(Optional.of(VAULT_ACCOUNT));
        when(this.store.ledgerBalance(VAULT_ACCOUNT, OFFICE, "USD")).thenReturn(new BigDecimal("1000"));
        this.underTest = new VaultCashGuard(this.settings, this.store);
    }

    @Test
    void withTheSettingOffAnAllocationIsNotCheckedAgainstTheVault() {
        setting(CashTransferSettings.VAULT_CASH_REQUIRED_FOR_ALLOCATION, false, 0L);
        assertThatCode(() -> this.underTest.checkVaultCoversAllocation(OFFICE, "USD", new BigDecimal("999999"))).doesNotThrowAnyException();

        when(this.configuration.retrieveGlobalConfiguration(CashTransferSettings.VAULT_CASH_REQUIRED_FOR_ALLOCATION)).thenReturn(null);
        assertThatCode(() -> this.underTest.checkVaultCoversAllocation(OFFICE, "USD", new BigDecimal("999999"))).doesNotThrowAnyException();
        verifyNoInteractions(this.store);
    }

    @Test
    void withTheSettingOnTheVaultMustHoldTheAmountByTheBooks() {
        setting(CashTransferSettings.VAULT_CASH_REQUIRED_FOR_ALLOCATION, true, 0L);

        assertThatCode(() -> this.underTest.checkVaultCoversAllocation(OFFICE, "USD", new BigDecimal("1000.00")))
                .doesNotThrowAnyException();
        // the vault's row is locked before its books are read
        final InOrder inOrder = inOrder(this.store);
        inOrder.verify(this.store).lockVault(OFFICE, "USD");
        inOrder.verify(this.store).ledgerBalance(VAULT_ACCOUNT, OFFICE, "USD");

        assertThatThrownBy(() -> this.underTest.checkVaultCoversAllocation(OFFICE, "USD", new BigDecimal("1000.01")))
                .isInstanceOfSatisfying(CashTransferStateException.class, e -> {
                    assertThat(e.getGlobalisationMessageCode()).isEqualTo("error.msg.cash.transfer.insufficient.cash");
                    assertThat(e.getMessage()).contains("The vault holds 1000 USD");
                });
    }

    @Test
    void anAllocationWithSomethingMissingOrNoVaultAccountMappedIsLeftToFailOnItsOwn() {
        setting(CashTransferSettings.VAULT_CASH_REQUIRED_FOR_ALLOCATION, true, 0L);
        assertThatCode(() -> this.underTest.checkVaultCoversAllocation(null, "USD", BigDecimal.ONE)).doesNotThrowAnyException();
        assertThatCode(() -> this.underTest.checkVaultCoversAllocation(OFFICE, null, BigDecimal.ONE)).doesNotThrowAnyException();
        assertThatCode(() -> this.underTest.checkVaultCoversAllocation(OFFICE, "USD", null)).doesNotThrowAnyException();

        when(this.store.financialActivityAccount(FinancialActivity.CASH_AT_MAINVAULT.getValue())).thenReturn(Optional.empty());
        assertThatCode(() -> this.underTest.checkVaultCoversAllocation(OFFICE, "USD", new BigDecimal("999999"))).doesNotThrowAnyException();
    }

    @Test
    void aTransferIsOverdueAfterTheConfiguredHoursAndNeverWhenTheSettingIsOff() {
        setting(CashTransferSettings.OVERDUE_AFTER_HOURS, true, 24L);
        assertThat(this.settings.overdueAfterHours()).isEqualTo(24L);

        setting(CashTransferSettings.OVERDUE_AFTER_HOURS, false, 24L);
        assertThat(this.settings.overdueAfterHours()).isNull();
        setting(CashTransferSettings.OVERDUE_AFTER_HOURS, true, 0L);
        assertThat(this.settings.overdueAfterHours()).isNull();
        setting(CashTransferSettings.OVERDUE_AFTER_HOURS, true, null);
        assertThat(this.settings.overdueAfterHours()).isNull();
        when(this.configuration.retrieveGlobalConfiguration(CashTransferSettings.OVERDUE_AFTER_HOURS)).thenReturn(null);
        assertThat(this.settings.overdueAfterHours()).isNull();
    }

    private void setting(final String name, final boolean enabled, final Long value) {
        final GlobalConfigurationPropertyData setting = mock(GlobalConfigurationPropertyData.class);
        when(setting.isEnabled()).thenReturn(enabled);
        when(setting.getValue()).thenReturn(value);
        when(this.configuration.retrieveGlobalConfiguration(name)).thenReturn(setting);
    }
}
