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
package org.apache.fineract.portfolio.savings.card.register;

import lombok.RequiredArgsConstructor;
import org.apache.fineract.commands.annotation.CommandType;
import org.apache.fineract.commands.handler.NewCommandSourceHandler;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The card register commands (row 87), one handler each. */
public final class CardRegisterCommandHandlers {

    private CardRegisterCommandHandlers() {}

    @Service
    @CommandType(entity = "CARD", action = "CREATE")
    @RequiredArgsConstructor
    public static class Register implements NewCommandSourceHandler {

        private final CardRegisterService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.register(command);
        }
    }

    @Service
    @CommandType(entity = "CARD", action = "BLOCK")
    @RequiredArgsConstructor
    public static class Block implements NewCommandSourceHandler {

        private final CardRegisterService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.command("block", command);
        }
    }

    @Service
    @CommandType(entity = "CARD", action = "UNBLOCK")
    @RequiredArgsConstructor
    public static class Unblock implements NewCommandSourceHandler {

        private final CardRegisterService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.command("unblock", command);
        }
    }

    @Service
    @CommandType(entity = "CARD", action = "REPORTLOST")
    @RequiredArgsConstructor
    public static class ReportLost implements NewCommandSourceHandler {

        private final CardRegisterService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.command("reportlost", command);
        }
    }

    @Service
    @CommandType(entity = "CARD", action = "REPLACE")
    @RequiredArgsConstructor
    public static class Replace implements NewCommandSourceHandler {

        private final CardRegisterService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.command("replace", command);
        }
    }

    @Service
    @CommandType(entity = "CARD", action = "CLOSE")
    @RequiredArgsConstructor
    public static class Close implements NewCommandSourceHandler {

        private final CardRegisterService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.command("close", command);
        }
    }
}
