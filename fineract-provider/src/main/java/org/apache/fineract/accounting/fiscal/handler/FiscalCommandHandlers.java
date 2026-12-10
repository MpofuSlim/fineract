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
package org.apache.fineract.accounting.fiscal.handler;

import lombok.RequiredArgsConstructor;
import org.apache.fineract.accounting.fiscal.service.FiscalService;
import org.apache.fineract.commands.annotation.CommandType;
import org.apache.fineract.commands.handler.NewCommandSourceHandler;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The fiscal year and period commands (row 30), one handler each. */
public final class FiscalCommandHandlers {

    private FiscalCommandHandlers() {}

    @Service
    @CommandType(entity = "FISCALYEAR", action = "CREATE")
    @RequiredArgsConstructor
    public static class CreateYear implements NewCommandSourceHandler {

        private final FiscalService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.createYear(command);
        }
    }

    @Service
    @CommandType(entity = "FISCALYEAR", action = "UPDATE")
    @RequiredArgsConstructor
    public static class UpdateYear implements NewCommandSourceHandler {

        private final FiscalService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.updateYear(command);
        }
    }

    @Service
    @CommandType(entity = "FISCALYEAR", action = "DELETE")
    @RequiredArgsConstructor
    public static class DeleteYear implements NewCommandSourceHandler {

        private final FiscalService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.deleteYear(command);
        }
    }

    @Service
    @CommandType(entity = "FISCALYEAR", action = "CLOSE")
    @RequiredArgsConstructor
    public static class CloseYear implements NewCommandSourceHandler {

        private final FiscalService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.closeYear(command);
        }
    }

    @Service
    @CommandType(entity = "FISCALPERIOD", action = "CLOSE")
    @RequiredArgsConstructor
    public static class ClosePeriod implements NewCommandSourceHandler {

        private final FiscalService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.closePeriod(command);
        }
    }

    @Service
    @CommandType(entity = "FISCALPERIOD", action = "REOPEN")
    @RequiredArgsConstructor
    public static class ReopenPeriod implements NewCommandSourceHandler {

        private final FiscalService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.reopenPeriod(command);
        }
    }
}
