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
package org.apache.fineract.portfolio.loanaccount.block.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;
import org.apache.fineract.infrastructure.businessdate.domain.BusinessDateType;
import org.apache.fineract.infrastructure.configuration.domain.GlobalConfigurationProperty;
import org.apache.fineract.infrastructure.configuration.domain.GlobalConfigurationRepositoryWrapper;
import org.apache.fineract.infrastructure.core.domain.FineractPlatformTenant;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

class LoanArrearsBlockRuleTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 7);

    private GlobalConfigurationProperty configuration;
    private LoanBlockStore store;
    private LoanArrearsBlockRule underTest;

    @BeforeEach
    void setUp() {
        ThreadLocalContextUtil.setTenant(new FineractPlatformTenant(1L, "default", "Default", "Africa/Harare", null));
        ThreadLocalContextUtil.setBusinessDates(new HashMap<>(Map.of(BusinessDateType.BUSINESS_DATE, TODAY)));

        this.configuration = mock(GlobalConfigurationProperty.class);
        final GlobalConfigurationRepositoryWrapper configurations = mock(GlobalConfigurationRepositoryWrapper.class);
        when(configurations.findOneByNameWithNotFoundDetection(LoanArrearsBlockRule.CONFIGURATION_NAME)).thenReturn(this.configuration);
        this.store = mock(LoanBlockStore.class);
        this.underTest = new LoanArrearsBlockRule(configurations, this.store);
    }

    @AfterEach
    void tearDown() {
        ThreadLocalContextUtil.reset();
    }

    @Test
    void enabledItLiftsWhatNoLongerQualifiesThenBlocksWhatDoes() {
        when(this.configuration.isEnabled()).thenReturn(true);
        when(this.configuration.getValue()).thenReturn(90L);
        final LocalDate cutoff = LocalDate.of(2026, 9, 8); // 90 days before the business date
        when(this.store.releaseAutomaticBlocksNoLongerDue(eq(cutoff), any(), eq(TODAY), any())).thenReturn(2);
        when(this.store.blockDebitsOnLoansOverdueSince(eq(cutoff), any(), eq(TODAY), any())).thenReturn(5);

        final LoanArrearsBlockRule.Outcome outcome = this.underTest.apply();

        final InOrder order = inOrder(this.store);
        order.verify(this.store).releaseAutomaticBlocksNoLongerDue(eq(cutoff), eq(LoanArrearsBlockRule.NO_LONGER_IN_ARREARS), eq(TODAY),
                any());
        order.verify(this.store).blockDebitsOnLoansOverdueSince(eq(cutoff), eq("In arrears for 90 days or more (credit policy)"),
                eq(TODAY), any());
        verify(this.store, never()).releaseAllAutomaticBlocks(any(), any(), any());
        assertThat(outcome).isEqualTo(new LoanArrearsBlockRule.Outcome(true, 5, 2));
    }

    @Test
    void disabledItBlocksNothingAndLiftsItsOwnBlocks() {
        when(this.configuration.isEnabled()).thenReturn(false);
        when(this.configuration.getValue()).thenReturn(90L);
        when(this.store.releaseAllAutomaticBlocks(eq(LoanArrearsBlockRule.RULE_SWITCHED_OFF), eq(TODAY), any())).thenReturn(3);

        final LoanArrearsBlockRule.Outcome outcome = this.underTest.apply();

        verify(this.store, never()).blockDebitsOnLoansOverdueSince(any(), any(), any(), any());
        verify(this.store, never()).releaseAutomaticBlocksNoLongerDue(any(), any(), any(), any());
        assertThat(outcome).isEqualTo(new LoanArrearsBlockRule.Outcome(false, 0, 3));
    }

    @Test
    void enabledWithNoUsableNumberOfDaysItBlocksNothing() {
        when(this.configuration.isEnabled()).thenReturn(true);

        when(this.configuration.getValue()).thenReturn(0L);
        assertThat(this.underTest.apply().ruleEnabled()).isFalse();

        when(this.configuration.getValue()).thenReturn(null);
        assertThat(this.underTest.apply().ruleEnabled()).isFalse();

        // zero days would block every loan the day it falls due: never read as "block everything"
        verify(this.store, never()).blockDebitsOnLoansOverdueSince(any(), any(), any(), any());
    }
}
