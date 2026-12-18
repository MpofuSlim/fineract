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
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.google.gson.JsonParser;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class DepositProductCurrencyGuardTest {

    private final FromJsonHelper json = new FromJsonHelper();
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final DepositProductCurrencyGuard guard = new DepositProductCurrencyGuard(this.jdbc);

    private JsonCommand command(final String body) {
        return JsonCommand.from(body, JsonParser.parseString(body), this.json, "SAVINGSPRODUCT", 13L, null, null, null, null, 13L, null,
                null, null, null, null, null, null);
    }

    private void openAccounts(final long count) {
        when(this.jdbc.queryForObject(anyString(), eq(Long.class), eq(13L))).thenReturn(count);
    }

    @Test
    void aCurrencyChangeIsRefusedWhileTheProductHasOpenAccounts() {
        openAccounts(3);
        assertThatThrownBy(() -> this.guard.requireNoOpenAccounts("savingsproduct", 13L, "ZWD",
                command("{\"currencyCode\":\"ZWG\",\"locale\":\"en\"}"))).isInstanceOf(PlatformApiDataValidationException.class)
                .satisfies(e -> assertThat(((PlatformApiDataValidationException) e).getErrors().get(0).getUserMessageGlobalisationCode())
                        .isEqualTo("validation.msg.savingsproduct.currencyCode.cannot.change.with.accounts"));
    }

    @Test
    void aCurrencyChangeIsAllowedWithNoOpenAccounts() {
        openAccounts(0);
        assertThatCode(() -> this.guard.requireNoOpenAccounts("savingsproduct", 13L, "ZWD",
                command("{\"currencyCode\":\"ZWG\",\"locale\":\"en\"}"))).doesNotThrowAnyException();
    }

    @Test
    void theSameCurrencyOrNoCurrencyNeverAsksTheDatabase() {
        assertThatCode(() -> this.guard.requireNoOpenAccounts("savingsproduct", 13L, "ZWD",
                command("{\"currencyCode\":\"ZWD\",\"description\":\"x\",\"locale\":\"en\"}"))).doesNotThrowAnyException();
        assertThatCode(() -> this.guard.requireNoOpenAccounts("savingsproduct", 13L, "ZWD", command("{\"description\":\"x\"}")))
                .doesNotThrowAnyException();
        verifyNoInteractions(this.jdbc);
    }
}
