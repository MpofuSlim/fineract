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
package org.apache.fineract.accounting.moneymarket.handler;

import lombok.RequiredArgsConstructor;
import org.apache.fineract.accounting.moneymarket.service.MoneyMarketService;
import org.apache.fineract.commands.annotation.CommandType;
import org.apache.fineract.commands.handler.NewCommandSourceHandler;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The money market commands (row 166), one handler each. */
public final class MoneyMarketCommandHandlers {

    private MoneyMarketCommandHandlers() {}

    @Service
    @CommandType(entity = "MMCOUNTERPARTY", action = "CREATE")
    @RequiredArgsConstructor
    public static class CreateCounterparty implements NewCommandSourceHandler {

        private final MoneyMarketService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.createCounterparty(command);
        }
    }

    @Service
    @CommandType(entity = "MMCOUNTERPARTY", action = "UPDATE")
    @RequiredArgsConstructor
    public static class UpdateCounterparty implements NewCommandSourceHandler {

        private final MoneyMarketService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.updateCounterparty(command);
        }
    }

    @Service
    @CommandType(entity = "MMBOOK", action = "CREATE")
    @RequiredArgsConstructor
    public static class CreateBook implements NewCommandSourceHandler {

        private final MoneyMarketService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.createBook(command);
        }
    }

    @Service
    @CommandType(entity = "MMBOOK", action = "UPDATE")
    @RequiredArgsConstructor
    public static class UpdateBook implements NewCommandSourceHandler {

        private final MoneyMarketService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.updateBook(command);
        }
    }

    @Service
    @CommandType(entity = "MMDEAL", action = "CREATE")
    @RequiredArgsConstructor
    public static class CaptureDeal implements NewCommandSourceHandler {

        private final MoneyMarketService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.captureDeal(command);
        }
    }

    @Service
    @CommandType(entity = "MMDEAL", action = "VERIFY")
    @RequiredArgsConstructor
    public static class VerifyDeal implements NewCommandSourceHandler {

        private final MoneyMarketService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.verifyDeal(command);
        }
    }

    @Service
    @CommandType(entity = "MMDEAL", action = "SETTLE")
    @RequiredArgsConstructor
    public static class SettleDeal implements NewCommandSourceHandler {

        private final MoneyMarketService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.settleDeal(command);
        }
    }

    @Service
    @CommandType(entity = "MMDEAL", action = "MATURE")
    @RequiredArgsConstructor
    public static class MatureDeal implements NewCommandSourceHandler {

        private final MoneyMarketService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.matureDeal(command);
        }
    }

    @Service
    @CommandType(entity = "MMDEAL", action = "CANCEL")
    @RequiredArgsConstructor
    public static class CancelDeal implements NewCommandSourceHandler {

        private final MoneyMarketService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.cancelDeal(command);
        }
    }

    @Service
    @CommandType(entity = "MMACCRUAL", action = "CREATE")
    @RequiredArgsConstructor
    public static class Accrue implements NewCommandSourceHandler {

        private final MoneyMarketService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.accrue(command);
        }
    }
}
