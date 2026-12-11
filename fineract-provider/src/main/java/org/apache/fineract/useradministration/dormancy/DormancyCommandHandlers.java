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
package org.apache.fineract.useradministration.dormancy;

import lombok.RequiredArgsConstructor;
import org.apache.fineract.commands.annotation.CommandType;
import org.apache.fineract.commands.handler.NewCommandSourceHandler;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The dormancy and access review commands, each its own permission and maker-checker task. */
public final class DormancyCommandHandlers {

    private DormancyCommandHandlers() {}

    @Service
    @CommandType(entity = "USER", action = "REACTIVATE")
    @RequiredArgsConstructor
    public static class Reactivate implements NewCommandSourceHandler {

        private final DormancyService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.reactivate(command);
        }
    }

    @Service
    @CommandType(entity = "USER", action = "EXEMPTDORMANCY")
    @RequiredArgsConstructor
    public static class Exempt implements NewCommandSourceHandler {

        private final DormancyService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.exempt(command);
        }
    }

    @Service
    @CommandType(entity = "USER", action = "UNEXEMPTDORMANCY")
    @RequiredArgsConstructor
    public static class EndExemption implements NewCommandSourceHandler {

        private final DormancyService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.endExemption(command);
        }
    }

    @Service
    @CommandType(entity = "ACCESSREVIEW", action = "SIGNOFF")
    @RequiredArgsConstructor
    public static class Signoff implements NewCommandSourceHandler {

        private final DormancyService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.signoff(command);
        }
    }
}
