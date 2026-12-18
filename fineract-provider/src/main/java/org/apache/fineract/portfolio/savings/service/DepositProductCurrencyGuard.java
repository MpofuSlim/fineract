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

import java.util.List;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * A savings, fixed deposit or recurring deposit product keeps its currency while it has an open account. An account
 * keeps the currency it was opened in, so changing the product's would leave its accounts, and their charges and
 * interest, in another currency than their product. Open means anything not withdrawn, rejected, closed or closed early
 * (400, 500, 600, 800).
 */
@Component
@RequiredArgsConstructor
public class DepositProductCurrencyGuard {

    private static final String CURRENCY_CODE = "currencyCode";

    private final JdbcTemplate jdbcTemplate;

    /**
     * Refuses the command when it changes the currency of a product that has open accounts.
     *
     * @param resource
     *            the product resource name used in error codes (savingsproduct, fixeddepositproduct,
     *            recurringdepositproduct)
     */
    public void requireNoOpenAccounts(final String resource, final Long productId, final String currentCurrency,
            final JsonCommand command) {
        if (!command.isChangeInStringParameterNamed(CURRENCY_CODE, currentCurrency)) {
            return;
        }
        final Long open = this.jdbcTemplate.queryForObject(
                "select count(*) from m_savings_account where product_id = ? and status_enum not in (400, 500, 600, 800)", Long.class,
                productId);
        if (open != null && open > 0) {
            final String message = "This product has " + open + " open account(s) in " + currentCurrency
                    + ". Its currency cannot change while any are open: create a new product in the new currency instead.";
            throw new PlatformApiDataValidationException(List.of(ApiParameterError.parameterError(
                    "validation.msg." + resource + ".currencyCode.cannot.change.with.accounts", message, CURRENCY_CODE, open)));
        }
    }
}
