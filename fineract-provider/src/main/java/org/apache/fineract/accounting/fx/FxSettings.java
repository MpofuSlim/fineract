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
package org.apache.fineract.accounting.fx;

import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * The base currency of the books, and the GL account FX spread income is credited to, from the global configuration.
 */
@Component
@RequiredArgsConstructor
public class FxSettings {

    public static final String BASE_CURRENCY = "accounting-base-currency";
    public static final String SPREAD_INCOME_GL = "fx-spread-income-gl-account";
    public static final String RATE_TOLERANCE = "fx-rate-override-max-deviation-percent";

    private final JdbcTemplate jdbcTemplate;

    /** The base currency, when one is set and enabled. */
    public Optional<String> baseCurrency() {
        return this.jdbcTemplate
                .queryForList("select string_value from c_configuration where name = ? and enabled = true", String.class, BASE_CURRENCY)
                .stream().filter(v -> v != null && !v.isBlank()).map(v -> v.trim().toUpperCase(java.util.Locale.ROOT)).findFirst();
    }

    /**
     * How far, in percent either way, a rate given by hand (a rate override, a forex deal) may be from the rate in
     * force without needing more: when the setting is enabled. Disabled, any rate may be given.
     */
    public Optional<java.math.BigDecimal> rateTolerancePercent() {
        return this.jdbcTemplate
                .queryForList("select value from c_configuration where name = ? and enabled = true", Long.class, RATE_TOLERANCE).stream()
                .filter(java.util.Objects::nonNull).map(java.math.BigDecimal::valueOf).findFirst();
    }

    /** The spread income GL account, when one is set and enabled. */
    public Optional<Long> spreadIncomeGl() {
        return this.jdbcTemplate.queryForList("select value from c_configuration where name = ? and enabled = true and value > 0",
                Long.class, SPREAD_INCOME_GL).stream().findFirst();
    }
}
