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
package org.apache.fineract.accounting.reconciliation.handler;

import lombok.RequiredArgsConstructor;
import org.apache.fineract.accounting.reconciliation.service.ReconService;
import org.apache.fineract.commands.annotation.CommandType;
import org.apache.fineract.commands.handler.NewCommandSourceHandler;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The bank reconciliation commands (row 8), one handler each. */
public final class ReconCommandHandlers {

    private ReconCommandHandlers() {}

    @Service
    @CommandType(entity = "RECONACCOUNT", action = "CREATE")
    @RequiredArgsConstructor
    public static class CreateAccount implements NewCommandSourceHandler {

        private final ReconService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.createAccount(command);
        }
    }

    @Service
    @CommandType(entity = "RECONACCOUNT", action = "UPDATE")
    @RequiredArgsConstructor
    public static class UpdateAccount implements NewCommandSourceHandler {

        private final ReconService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.updateAccount(command);
        }
    }

    @Service
    @CommandType(entity = "RECONACCOUNT", action = "DELETE")
    @RequiredArgsConstructor
    public static class DeleteAccount implements NewCommandSourceHandler {

        private final ReconService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.deleteAccount(command);
        }
    }

    @Service
    @CommandType(entity = "RECONACCOUNT", action = "AUTOMATCH")
    @RequiredArgsConstructor
    public static class AutoMatch implements NewCommandSourceHandler {

        private final ReconService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.autoMatch(command);
        }
    }

    @Service
    @CommandType(entity = "RECONSTATEMENT", action = "IMPORT")
    @RequiredArgsConstructor
    public static class ImportStatement implements NewCommandSourceHandler {

        private final ReconService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.importStatement(command);
        }
    }

    @Service
    @CommandType(entity = "RECONSTATEMENT", action = "DELETE")
    @RequiredArgsConstructor
    public static class DeleteStatement implements NewCommandSourceHandler {

        private final ReconService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.deleteStatement(command);
        }
    }

    @Service
    @CommandType(entity = "RECONMATCH", action = "CREATE")
    @RequiredArgsConstructor
    public static class CreateMatch implements NewCommandSourceHandler {

        private final ReconService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.createMatch(command);
        }
    }

    @Service
    @CommandType(entity = "RECONMATCH", action = "DELETE")
    @RequiredArgsConstructor
    public static class DeleteMatch implements NewCommandSourceHandler {

        private final ReconService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.deleteMatch(command);
        }
    }

    @Service
    @CommandType(entity = "RECONLINE", action = "POST")
    @RequiredArgsConstructor
    public static class PostLine implements NewCommandSourceHandler {

        private final ReconService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.postLine(command);
        }
    }
}
