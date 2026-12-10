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
package org.apache.fineract.organisation.teller.denomination.handler;

import lombok.RequiredArgsConstructor;
import org.apache.fineract.commands.annotation.CommandType;
import org.apache.fineract.commands.handler.NewCommandSourceHandler;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.organisation.teller.denomination.service.DenominationRules;
import org.apache.fineract.organisation.teller.denomination.service.DenominationService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The cash denomination commands (rows 122, 133), one handler each. */
public final class DenominationCommandHandlers {

    private DenominationCommandHandlers() {}

    @Service
    @CommandType(entity = "DENOMINATION", action = "CREATE")
    @RequiredArgsConstructor
    public static class CreateDenomination implements NewCommandSourceHandler {

        private final DenominationService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.createDenomination(command);
        }
    }

    @Service
    @CommandType(entity = "DENOMINATION", action = "UPDATE")
    @RequiredArgsConstructor
    public static class UpdateDenomination implements NewCommandSourceHandler {

        private final DenominationService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.updateDenomination(command);
        }
    }

    @Service
    @CommandType(entity = "DENOMINATION", action = "DELETE")
    @RequiredArgsConstructor
    public static class DeleteDenomination implements NewCommandSourceHandler {

        private final DenominationService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.deleteDenomination(command);
        }
    }

    @Service
    @CommandType(entity = "TILLDENOMINATION", action = "COUNT")
    @RequiredArgsConstructor
    public static class CountTill implements NewCommandSourceHandler {

        private final DenominationService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.count(DenominationRules.TILL, command);
        }
    }

    @Service
    @CommandType(entity = "TILLDENOMINATION", action = "EXCHANGE")
    @RequiredArgsConstructor
    public static class ExchangeTill implements NewCommandSourceHandler {

        private final DenominationService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.exchange(DenominationRules.TILL, command);
        }
    }

    @Service
    @CommandType(entity = "TILLDENOMINATION", action = "MOVE")
    @RequiredArgsConstructor
    public static class MoveTill implements NewCommandSourceHandler {

        private final DenominationService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.move(DenominationRules.TILL, command);
        }
    }

    @Service
    @CommandType(entity = "VAULTDENOMINATION", action = "COUNT")
    @RequiredArgsConstructor
    public static class CountVault implements NewCommandSourceHandler {

        private final DenominationService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.count(DenominationRules.VAULT, command);
        }
    }

    @Service
    @CommandType(entity = "VAULTDENOMINATION", action = "EXCHANGE")
    @RequiredArgsConstructor
    public static class ExchangeVault implements NewCommandSourceHandler {

        private final DenominationService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.exchange(DenominationRules.VAULT, command);
        }
    }

    @Service
    @CommandType(entity = "VAULTDENOMINATION", action = "MOVE")
    @RequiredArgsConstructor
    public static class MoveVault implements NewCommandSourceHandler {

        private final DenominationService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.move(DenominationRules.VAULT, command);
        }
    }
}
