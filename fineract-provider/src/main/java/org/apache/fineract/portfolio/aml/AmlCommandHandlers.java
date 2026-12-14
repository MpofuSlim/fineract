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
package org.apache.fineract.portfolio.aml;

import lombok.RequiredArgsConstructor;
import org.apache.fineract.commands.annotation.CommandType;
import org.apache.fineract.commands.handler.NewCommandSourceHandler;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The AML commands. Each is a permission ({@code ACTION_ENTITY}) and a maker-checker task like any other Fineract
 * command, and each lands in the command audit.
 */
public final class AmlCommandHandlers {

    private AmlCommandHandlers() {}

    @Service
    @CommandType(entity = "AMLRULE", action = "CREATE")
    @RequiredArgsConstructor
    public static class CreateRule implements NewCommandSourceHandler {

        private final AmlService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.createRule(command);
        }
    }

    @Service
    @CommandType(entity = "AMLRULE", action = "UPDATE")
    @RequiredArgsConstructor
    public static class UpdateRule implements NewCommandSourceHandler {

        private final AmlService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.updateRule(command);
        }
    }

    @Service
    @CommandType(entity = "AMLCASE", action = "NOTE")
    @RequiredArgsConstructor
    public static class NoteCase implements NewCommandSourceHandler {

        private final AmlService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.note(command);
        }
    }

    @Service
    @CommandType(entity = "AMLCASE", action = "CLOSE")
    @RequiredArgsConstructor
    public static class CloseCase implements NewCommandSourceHandler {

        private final AmlService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.act(command, "CLOSE");
        }
    }

    @Service
    @CommandType(entity = "AMLCASE", action = "WATCH")
    @RequiredArgsConstructor
    public static class WatchCase implements NewCommandSourceHandler {

        private final AmlService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.act(command, "WATCH");
        }
    }

    @Service
    @CommandType(entity = "AMLCASE", action = "ESCALATE")
    @RequiredArgsConstructor
    public static class EscalateCase implements NewCommandSourceHandler {

        private final AmlService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.act(command, "ESCALATE");
        }
    }

    @Service
    @CommandType(entity = "AMLCASE", action = "APPROVEESCALATION")
    @RequiredArgsConstructor
    public static class ApproveEscalation implements NewCommandSourceHandler {

        private final AmlService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.act(command, "APPROVEESCALATION");
        }
    }

    @Service
    @CommandType(entity = "AMLCASE", action = "REJECTESCALATION")
    @RequiredArgsConstructor
    public static class RejectEscalation implements NewCommandSourceHandler {

        private final AmlService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.act(command, "REJECTESCALATION");
        }
    }

    @Service
    @CommandType(entity = "AMLREPORT", action = "MARKFILED")
    @RequiredArgsConstructor
    public static class MarkReportFiled implements NewCommandSourceHandler {

        private final AmlService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.markFiled(command);
        }
    }

    @Service
    @CommandType(entity = "CLIENTDECLAREDINCOME", action = "UPDATE")
    @RequiredArgsConstructor
    public static class UpdateDeclaredIncome implements NewCommandSourceHandler {

        private final AmlService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.saveDeclaredIncome(command);
        }
    }
}
