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
package org.apache.fineract.infrastructure.regreturns.handler;

import lombok.RequiredArgsConstructor;
import org.apache.fineract.commands.annotation.CommandType;
import org.apache.fineract.commands.handler.NewCommandSourceHandler;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.regreturns.service.RegulatoryService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The report layout and regulatory return commands (rows 280 and 271), one handler each. */
public final class RegulatoryCommandHandlers {

    private RegulatoryCommandHandlers() {}

    @Service
    @CommandType(entity = "REPORTLAYOUT", action = "CREATE")
    @RequiredArgsConstructor
    public static class CreateLayout implements NewCommandSourceHandler {

        private final RegulatoryService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.createLayout(command);
        }
    }

    @Service
    @CommandType(entity = "REPORTLAYOUT", action = "UPDATE")
    @RequiredArgsConstructor
    public static class UpdateLayout implements NewCommandSourceHandler {

        private final RegulatoryService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.updateLayout(command);
        }
    }

    @Service
    @CommandType(entity = "REPORTLAYOUT", action = "DELETE")
    @RequiredArgsConstructor
    public static class DeleteLayout implements NewCommandSourceHandler {

        private final RegulatoryService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.deleteLayout(command);
        }
    }

    @Service
    @CommandType(entity = "REGULATORYRETURN", action = "CREATE")
    @RequiredArgsConstructor
    public static class CreateReturn implements NewCommandSourceHandler {

        private final RegulatoryService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.createReturn(command);
        }
    }

    @Service
    @CommandType(entity = "REGULATORYRETURN", action = "UPDATE")
    @RequiredArgsConstructor
    public static class UpdateReturn implements NewCommandSourceHandler {

        private final RegulatoryService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.updateReturn(command);
        }
    }

    @Service
    @CommandType(entity = "REGULATORYRETURNSUBMISSION", action = "CREATE")
    @RequiredArgsConstructor
    public static class Submit implements NewCommandSourceHandler {

        private final RegulatoryService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.submit(command);
        }
    }
}
