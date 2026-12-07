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
package org.apache.fineract.portfolio.account.jobs.executestandinginstructions;

import static org.assertj.core.api.Assertions.assertThat;

import javax.sql.DataSource;
import org.apache.fineract.portfolio.account.jobs.executestandinginstructions.StandingInstructionBalances.SavingsBalance;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

/**
 * Runs the balance read a sweep and a top-up rely on, on the PostgreSQL version the InnBucks cell runs, against the
 * savings account columns it reads.
 */
@Testcontainers(disabledWithoutDocker = true)
class StandingInstructionBalancesSqlPostgreSQLTest {

    @Container
    private static final PostgreSQLContainer<?> DATABASE = new PostgreSQLContainer<>(DockerImageName.parse("postgres:18.3"));

    private static DataSource dataSource;

    private JdbcTemplate jdbc;
    private StandingInstructionBalances underTest;

    @BeforeEach
    void setUp() {
        if (dataSource == null) {
            dataSource = new SingleConnectionDataSource(DATABASE.getJdbcUrl(), DATABASE.getUsername(), DATABASE.getPassword(), true);
        }
        this.jdbc = new JdbcTemplate(dataSource);
        this.jdbc.execute("drop table if exists m_savings_account");
        this.jdbc.execute("create table m_savings_account (id bigint primary key, currency_digits smallint not null, "
                + "account_balance_derived decimal(19, 6) not null default 0, on_hold_funds_derived decimal(19, 6), "
                + "total_savings_amount_on_hold decimal(19, 6), enforce_min_required_balance boolean not null default false, "
                + "min_required_balance decimal(19, 6), allow_overdraft boolean not null default false, overdraft_limit decimal(19, 6))");
        this.underTest = new StandingInstructionBalances(this.jdbc);
    }

    @Test
    void whatAnAccountCanReleaseIsItsBalanceLessHoldsAndItsMinimumPlusItsOverdraft() {
        this.jdbc.update("insert into m_savings_account (id, currency_digits, account_balance_derived) values (1, 2, 1500)");
        this.jdbc.update("insert into m_savings_account (id, currency_digits, account_balance_derived, on_hold_funds_derived, "
                + "total_savings_amount_on_hold, enforce_min_required_balance, min_required_balance) values (2, 2, 1500, 100, 50, true, 200)");
        // a minimum balance that is not enforced holds nothing back
        this.jdbc.update("insert into m_savings_account (id, currency_digits, account_balance_derived, enforce_min_required_balance, "
                + "min_required_balance, allow_overdraft, overdraft_limit) values (3, 0, 1500, false, 200, true, 1000)");

        assertThat(this.underTest.savingsBalance(1L)).hasValueSatisfying(balance -> {
            assertThat(balance.balance()).isEqualByComparingTo("1500");
            assertThat(balance.withdrawable()).isEqualByComparingTo("1500");
            assertThat(balance.currencyDigits()).isEqualTo(2);
        });
        assertThat(this.underTest.savingsBalance(2L).map(SavingsBalance::withdrawable)).hasValueSatisfying(
                withdrawable -> assertThat(withdrawable).isEqualByComparingTo("1150"));
        assertThat(this.underTest.savingsBalance(3L)).hasValueSatisfying(balance -> {
            assertThat(balance.withdrawable()).isEqualByComparingTo("2500");
            assertThat(balance.currencyDigits()).isZero();
        });
        assertThat(this.underTest.savingsBalance(99L)).isEmpty();
    }
}
