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
package org.apache.fineract.accounting.ecl.handler;

import lombok.RequiredArgsConstructor;
import org.apache.fineract.accounting.ecl.service.EclService;
import org.apache.fineract.commands.annotation.CommandType;
import org.apache.fineract.commands.handler.NewCommandSourceHandler;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The expected credit loss commands (row 45), one handler each. */
public final class EclCommandHandlers {

    private EclCommandHandlers() {}

    @Service
    @CommandType(entity = "ECLMODEL", action = "CREATE")
    @RequiredArgsConstructor
    public static class CreateModel implements NewCommandSourceHandler {

        private final EclService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.createModel(command);
        }
    }

    @Service
    @CommandType(entity = "ECLMODEL", action = "UPDATE")
    @RequiredArgsConstructor
    public static class UpdateModel implements NewCommandSourceHandler {

        private final EclService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.updateModel(command);
        }
    }

    @Service
    @CommandType(entity = "ECLMODELPRODUCT", action = "CREATE")
    @RequiredArgsConstructor
    public static class LinkProduct implements NewCommandSourceHandler {

        private final EclService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.link(command);
        }
    }

    @Service
    @CommandType(entity = "ECLMODELPRODUCT", action = "DELETE")
    @RequiredArgsConstructor
    public static class UnlinkProduct implements NewCommandSourceHandler {

        private final EclService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.unlink(command);
        }
    }

    @Service
    @CommandType(entity = "ECLOVERRIDE", action = "CREATE")
    @RequiredArgsConstructor
    public static class CreateOverride implements NewCommandSourceHandler {

        private final EclService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.createOverride(command);
        }
    }

    @Service
    @CommandType(entity = "ECLOVERRIDE", action = "DELETE")
    @RequiredArgsConstructor
    public static class RemoveOverride implements NewCommandSourceHandler {

        private final EclService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.removeOverride(command);
        }
    }

    @Service
    @CommandType(entity = "ECLRUN", action = "CREATE")
    @RequiredArgsConstructor
    public static class Run implements NewCommandSourceHandler {

        private final EclService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.run(command);
        }
    }
}
