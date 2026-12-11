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
package org.apache.fineract.infrastructure.security.alert.jobs;

import lombok.extern.slf4j.Slf4j;
import org.apache.fineract.infrastructure.jobs.service.JobName;
import org.apache.fineract.infrastructure.security.alert.SecurityAlertService;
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
 * Raise Security Alerts (every two minutes): read the new records, then email what has not gone out. No transaction of
 * its own.
 */
@Slf4j
@Configuration
public class SecurityAlertJobConfig {

    @Autowired
    private JobRepository jobRepository;
    @Autowired
    private PlatformTransactionManager transactionManager;
    @Autowired
    private SecurityAlertService service;

    @Bean
    protected Tasklet raiseSecurityAlertsTasklet() {
        return (contribution, chunkContext) -> {
            final TransactionTemplate none = new TransactionTemplate(this.transactionManager);
            none.setPropagationBehavior(TransactionDefinition.PROPAGATION_NOT_SUPPORTED);
            none.executeWithoutResult(status -> {
                final int raised = this.service.scan(SecurityAlertService.now());
                if (raised > 0) {
                    log.info("Raised {} security alert(s)", raised);
                }
                this.service.notifyPending(SecurityAlertService.now());
            });
            return RepeatStatus.FINISHED;
        };
    }

    @Bean
    protected Step raiseSecurityAlertsStep() {
        return new StepBuilder(JobName.RAISE_SECURITY_ALERTS.name(), this.jobRepository)
                .tasklet(raiseSecurityAlertsTasklet(), this.transactionManager).build();
    }

    @Bean
    public Job raiseSecurityAlertsJob() {
        return new JobBuilder(JobName.RAISE_SECURITY_ALERTS.name(), this.jobRepository).start(raiseSecurityAlertsStep())
                .incrementer(new RunIdIncrementer()).build();
    }
}
