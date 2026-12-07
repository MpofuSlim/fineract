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

import java.time.LocalDate;
import java.time.OffsetDateTime;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.fineract.infrastructure.configuration.domain.GlobalConfigurationProperty;
import org.apache.fineract.infrastructure.configuration.domain.GlobalConfigurationRepositoryWrapper;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The credit-policy rule behind automatic loan blocks: a loan in arrears for at least N days has its debits blocked, so
 * no further money goes out on it, until the arrears are cleared.
 *
 * N is the global configuration {@value #CONFIGURATION_NAME}. The blocks the rule holds are exactly the loans it covers
 * on the day it runs: it lifts its own block from a loan that has caught up, and when the configuration is disabled it
 * lifts them all. It never lifts a block a person placed, and never blocks a side a person has already blocked.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LoanArrearsBlockRule {

    public static final String CONFIGURATION_NAME = "loan-block-debits-after-days-in-arrears";

    static final String RULE_SWITCHED_OFF = "The arrears rule is switched off";
    static final String NO_LONGER_IN_ARREARS = "No longer in arrears beyond the limit";

    private final GlobalConfigurationRepositoryWrapper configurations;
    private final LoanBlockStore store;

    /** What one run did. */
    public record Outcome(boolean ruleEnabled, int blocked, int released) {
    }

    @Transactional
    public Outcome apply() {
        final GlobalConfigurationProperty configuration = this.configurations.findOneByNameWithNotFoundDetection(CONFIGURATION_NAME);
        final LocalDate today = DateUtils.getBusinessLocalDate();
        final OffsetDateTime now = DateUtils.getAuditOffsetDateTime();

        final Long days = configuration.getValue();
        if (!configuration.isEnabled() || days == null || days < 1) {
            final int released = this.store.releaseAllAutomaticBlocks(RULE_SWITCHED_OFF, today, now);
            if (configuration.isEnabled()) {
                log.warn("{} is enabled with no usable number of days ({}): no loan is blocked for arrears", CONFIGURATION_NAME, days);
            }
            return new Outcome(false, 0, released);
        }

        // in arrears for at least N days = overdue since (today - N) or earlier
        final LocalDate overdueOnOrBefore = today.minusDays(days);
        final int released = this.store.releaseAutomaticBlocksNoLongerDue(overdueOnOrBefore, NO_LONGER_IN_ARREARS, today, now);
        final int blocked = this.store.blockDebitsOnLoansOverdueSince(overdueOnOrBefore, reasonForBlock(days), today, now);
        log.info("Loan blocks for arrears of {} days or more: {} placed, {} lifted", days, blocked, released);
        return new Outcome(true, blocked, released);
    }

    static String reasonForBlock(final long days) {
        return "In arrears for " + days + " days or more (credit policy)";
    }
}
