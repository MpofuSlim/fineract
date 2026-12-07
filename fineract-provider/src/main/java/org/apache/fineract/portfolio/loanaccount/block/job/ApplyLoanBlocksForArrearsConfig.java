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
package org.apache.fineract.portfolio.loanaccount.block.job;

import java.util.List;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.jobs.service.jobname.JobNameData;
import org.apache.fineract.infrastructure.jobs.service.jobname.JobNameProvider;
import org.apache.fineract.infrastructure.jobs.service.jobname.SimpleJobNameProvider;
import org.apache.fineract.portfolio.loanaccount.block.service.LoanArrearsBlockRule;
import org.springframework.batch.core.Job;
import org.springframework.batch.core.Step;
import org.springframework.batch.core.job.builder.JobBuilder;
import org.springframework.batch.core.launch.support.RunIdIncrementer;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * Registers the nightly job that applies the arrears rule. The job row itself (name, schedule, active) is in changelog
 * 0242; the name here must match it.
 */
@Configuration
@RequiredArgsConstructor
public class ApplyLoanBlocksForArrearsConfig {

    private final JobRepository jobRepository;
    private final PlatformTransactionManager transactionManager;
    private final LoanArrearsBlockRule rule;

    @Bean
    public JobNameProvider loanBlockJobNameProvider() {
        return new SimpleJobNameProvider(List.of(new JobNameData(LoanBlockJobName.APPLY_LOAN_BLOCKS_FOR_ARREARS.name(),
                LoanBlockJobName.APPLY_LOAN_BLOCKS_FOR_ARREARS.toString())));
    }

    @Bean
    protected Step applyLoanBlocksForArrearsStep() {
        return new StepBuilder(LoanBlockJobName.APPLY_LOAN_BLOCKS_FOR_ARREARS.name(), this.jobRepository)
                .tasklet(applyLoanBlocksForArrearsTasklet(), this.transactionManager).build();
    }

    @Bean
    public Job applyLoanBlocksForArrearsJob() {
        return new JobBuilder(LoanBlockJobName.APPLY_LOAN_BLOCKS_FOR_ARREARS.name(), this.jobRepository)
                .start(applyLoanBlocksForArrearsStep()).incrementer(new RunIdIncrementer()).build();
    }

    @Bean
    public ApplyLoanBlocksForArrearsTasklet applyLoanBlocksForArrearsTasklet() {
        return new ApplyLoanBlocksForArrearsTasklet(this.rule);
    }
}
