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
package org.apache.fineract.infrastructure.security.seal.jobs;

import lombok.extern.slf4j.Slf4j;
import org.apache.fineract.infrastructure.jobs.service.JobName;
import org.apache.fineract.infrastructure.security.seal.AuditSealService;
import org.springframework.batch.core.Job;
import org.springframework.batch.core.Step;
import org.springframework.batch.core.job.builder.JobBuilder;
import org.springframework.batch.core.launch.support.RunIdIncrementer;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.batch.core.step.tasklet.Tasklet;
import org.springframework.batch.repeat.RepeatStatus;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** Seal Audit Records (every minute) and Verify Audit Seals (daily). Neither holds a transaction of its own. */
@Slf4j
@Configuration
public class AuditSealJobsConfig {

    @Autowired
    private JobRepository jobRepository;
    @Autowired
    private PlatformTransactionManager transactionManager;
    @Autowired
    private AuditSealService service;

    private TransactionTemplate none() {
        final TransactionTemplate none = new TransactionTemplate(this.transactionManager);
        none.setPropagationBehavior(TransactionDefinition.PROPAGATION_NOT_SUPPORTED);
        return none;
    }

    @Bean
    protected Tasklet sealAuditRecordsTasklet() {
        return (contribution, chunkContext) -> {
            final Integer sealed = none().execute(status -> this.service.sealPending(AuditSealService.now()));
            if (sealed != null && sealed > 0) {
                log.debug("Sealed {} audit record(s)", sealed);
            }
            return RepeatStatus.FINISHED;
        };
    }

    @Bean
    protected Step sealAuditRecordsStep() {
        return new StepBuilder(JobName.SEAL_AUDIT_RECORDS.name(), this.jobRepository)
                .tasklet(sealAuditRecordsTasklet(), this.transactionManager).build();
    }

    @Bean
    public Job sealAuditRecordsJob() {
        return new JobBuilder(JobName.SEAL_AUDIT_RECORDS.name(), this.jobRepository).start(sealAuditRecordsStep())
                .incrementer(new RunIdIncrementer()).build();
    }

    @Bean
    protected Tasklet verifyAuditSealsTasklet() {
        return (contribution, chunkContext) -> {
            none().execute(status -> this.service.verify());
            return RepeatStatus.FINISHED;
        };
    }

    @Bean
    protected Step verifyAuditSealsStep() {
        return new StepBuilder(JobName.VERIFY_AUDIT_SEALS.name(), this.jobRepository)
                .tasklet(verifyAuditSealsTasklet(), this.transactionManager).build();
    }

    @Bean
    public Job verifyAuditSealsJob() {
        return new JobBuilder(JobName.VERIFY_AUDIT_SEALS.name(), this.jobRepository).start(verifyAuditSealsStep())
                .incrementer(new RunIdIncrementer()).build();
    }
}
