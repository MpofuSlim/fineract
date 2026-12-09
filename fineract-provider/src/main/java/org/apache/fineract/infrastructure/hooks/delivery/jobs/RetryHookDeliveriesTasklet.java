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
package org.apache.fineract.infrastructure.hooks.delivery.jobs;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.fineract.infrastructure.hooks.delivery.HookDeliveryService;
import org.springframework.batch.core.StepContribution;
import org.springframework.batch.core.scope.context.ChunkContext;
import org.springframework.batch.core.step.tasklet.Tasklet;
import org.springframework.batch.repeat.RepeatStatus;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Sends the web hook deliveries that are due again, up to 100 a run and for at most 50 seconds. It runs outside the
 * step's transaction, so each claim and each outcome is committed at once: a second instance never sends the same
 * attempt, and no database connection is held while a receiver is slow.
 */
@Slf4j
@RequiredArgsConstructor
@Component
public class RetryHookDeliveriesTasklet implements Tasklet {

    private final HookDeliveryService service;
    private final PlatformTransactionManager transactionManager;

    @Override
    public RepeatStatus execute(final StepContribution contribution, final ChunkContext chunkContext) {
        final TransactionTemplate none = new TransactionTemplate(this.transactionManager);
        none.setPropagationBehavior(TransactionDefinition.PROPAGATION_NOT_SUPPORTED);
        final Integer sent = none.execute(status -> this.service.retryDue(100, 50_000L));
        if (sent != null && sent > 0) {
            log.info("Sent {} hook deliveries again", sent);
        }
        return RepeatStatus.FINISHED;
    }
}
