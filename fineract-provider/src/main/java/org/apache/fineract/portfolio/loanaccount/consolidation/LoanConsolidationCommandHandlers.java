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
package org.apache.fineract.portfolio.loanaccount.consolidation;

import lombok.RequiredArgsConstructor;
import org.apache.fineract.commands.annotation.CommandType;
import org.apache.fineract.commands.handler.NewCommandSourceHandler;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The loan merge commands (row 218), one handler each. */
public final class LoanConsolidationCommandHandlers {

    private LoanConsolidationCommandHandlers() {}

    @Service
    @CommandType(entity = "LOANCONSOLIDATION", action = "CREATE")
    @RequiredArgsConstructor
    public static class Request implements NewCommandSourceHandler {

        private final LoanConsolidationService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.request(command);
        }
    }

    @Service
    @CommandType(entity = "LOANCONSOLIDATION", action = "APPROVE")
    @RequiredArgsConstructor
    public static class Approve implements NewCommandSourceHandler {

        private final LoanConsolidationService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.approve(command);
        }
    }

    @Service
    @CommandType(entity = "LOANCONSOLIDATION", action = "REJECT")
    @RequiredArgsConstructor
    public static class Reject implements NewCommandSourceHandler {

        private final LoanConsolidationService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.reject(command);
        }
    }
}
