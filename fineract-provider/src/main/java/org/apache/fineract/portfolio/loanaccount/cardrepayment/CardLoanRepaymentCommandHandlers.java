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
package org.apache.fineract.portfolio.loanaccount.cardrepayment;

import lombok.RequiredArgsConstructor;
import org.apache.fineract.commands.annotation.CommandType;
import org.apache.fineract.commands.handler.NewCommandSourceHandler;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Card payments as loan repayments (row 224), one handler each. */
public final class CardLoanRepaymentCommandHandlers {

    private CardLoanRepaymentCommandHandlers() {}

    @Service
    @CommandType(entity = "CARDLOANREPAYMENT", action = "CREATE")
    @RequiredArgsConstructor
    public static class Post implements NewCommandSourceHandler {

        private final CardLoanRepaymentService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.post(command);
        }
    }

    @Service
    @CommandType(entity = "CARDLOANREPAYMENT", action = "REVERSE")
    @RequiredArgsConstructor
    public static class Reverse implements NewCommandSourceHandler {

        private final CardLoanRepaymentService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.reverse(command);
        }
    }
}
