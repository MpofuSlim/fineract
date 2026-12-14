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
package org.apache.fineract.portfolio.aml.jobs;

import lombok.extern.slf4j.Slf4j;
import org.apache.fineract.infrastructure.jobs.service.JobName;
import org.apache.fineract.portfolio.aml.AmlMonitoringService;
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

/**
 * Run AML Monitoring (every five minutes) and Check Shared Client Identities (daily). Each batch and each group runs in
 * a transaction of its own, so neither job holds one.
 */
@Slf4j
@Configuration
public class AmlJobsConfig {

    @Autowired
    private JobRepository jobRepository;
    @Autowired
    private PlatformTransactionManager transactionManager;
    @Autowired
    private AmlMonitoringService service;

    private TransactionTemplate none() {
        final TransactionTemplate t = new TransactionTemplate(this.transactionManager);
        t.setPropagationBehavior(TransactionDefinition.PROPAGATION_NOT_SUPPORTED);
        return t;
    }

    @Bean
    protected Tasklet runAmlMonitoringTasklet() {
        return (contribution, chunkContext) -> {
            none().executeWithoutResult(status -> {
                final AmlMonitoringService.RunResult r = this.service.scan(AmlMonitoringService.now());
                if (r.hits() > 0) {
                    log.info("AML monitoring read {} transaction(s), {} new hit(s)", r.read(), r.hits());
                }
            });
            return RepeatStatus.FINISHED;
        };
    }

    @Bean
    protected Step runAmlMonitoringStep() {
        return new StepBuilder(JobName.RUN_AML_MONITORING.name(), this.jobRepository)
                .tasklet(runAmlMonitoringTasklet(), this.transactionManager).build();
    }

    @Bean
    public Job runAmlMonitoringJob() {
        return new JobBuilder(JobName.RUN_AML_MONITORING.name(), this.jobRepository).start(runAmlMonitoringStep())
                .incrementer(new RunIdIncrementer()).build();
    }

    @Bean
    protected Tasklet checkSharedClientIdentitiesTasklet() {
        return (contribution, chunkContext) -> {
            none().executeWithoutResult(status -> {
                final int hits = this.service.checkIdentities(AmlMonitoringService.now());
                if (hits > 0) {
                    log.info("AML shared identities: {} new hit(s)", hits);
                }
            });
            return RepeatStatus.FINISHED;
        };
    }

    @Bean
    protected Step checkSharedClientIdentitiesStep() {
        return new StepBuilder(JobName.CHECK_SHARED_CLIENT_IDENTITIES.name(), this.jobRepository)
                .tasklet(checkSharedClientIdentitiesTasklet(), this.transactionManager).build();
    }

    @Bean
    public Job checkSharedClientIdentitiesJob() {
        return new JobBuilder(JobName.CHECK_SHARED_CLIENT_IDENTITIES.name(), this.jobRepository).start(checkSharedClientIdentitiesStep())
                .incrementer(new RunIdIncrementer()).build();
    }
}
