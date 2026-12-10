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
package org.apache.fineract.accounting.securities.handler;

import lombok.RequiredArgsConstructor;
import org.apache.fineract.accounting.securities.service.SecurityService;
import org.apache.fineract.commands.annotation.CommandType;
import org.apache.fineract.commands.handler.NewCommandSourceHandler;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Command handlers for treasury bills and bonds (row 168). */
public final class SecurityCommandHandlers {

    private SecurityCommandHandlers() {}

    @Service
    @CommandType(entity = "SECURITY", action = "CREATE")
    @RequiredArgsConstructor
    public static class CreateSecurity implements NewCommandSourceHandler {

        private final SecurityService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.createSecurity(command);
        }
    }

    @Service
    @CommandType(entity = "SECURITY", action = "UPDATE")
    @RequiredArgsConstructor
    public static class UpdateSecurity implements NewCommandSourceHandler {

        private final SecurityService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.updateSecurity(command);
        }
    }

    @Service
    @CommandType(entity = "SECURITYBOOK", action = "CREATE")
    @RequiredArgsConstructor
    public static class CreateBook implements NewCommandSourceHandler {

        private final SecurityService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.createBook(command);
        }
    }

    @Service
    @CommandType(entity = "SECURITYBOOK", action = "UPDATE")
    @RequiredArgsConstructor
    public static class UpdateBook implements NewCommandSourceHandler {

        private final SecurityService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.updateBook(command);
        }
    }

    @Service
    @CommandType(entity = "SECURITYTRADE", action = "CREATE")
    @RequiredArgsConstructor
    public static class CaptureTrade implements NewCommandSourceHandler {

        private final SecurityService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.captureTrade(command);
        }
    }

    @Service
    @CommandType(entity = "SECURITYTRADE", action = "VERIFY")
    @RequiredArgsConstructor
    public static class VerifyTrade implements NewCommandSourceHandler {

        private final SecurityService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.verifyTrade(command);
        }
    }

    @Service
    @CommandType(entity = "SECURITYTRADE", action = "SETTLE")
    @RequiredArgsConstructor
    public static class SettleTrade implements NewCommandSourceHandler {

        private final SecurityService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.settleTrade(command);
        }
    }

    @Service
    @CommandType(entity = "SECURITYTRADE", action = "CANCEL")
    @RequiredArgsConstructor
    public static class CancelTrade implements NewCommandSourceHandler {

        private final SecurityService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.cancelTrade(command);
        }
    }

    @Service
    @CommandType(entity = "SECURITYACCRUAL", action = "CREATE")
    @RequiredArgsConstructor
    public static class Accrue implements NewCommandSourceHandler {

        private final SecurityService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.accrue(command);
        }
    }

    @Service
    @CommandType(entity = "SECURITYPOSITION", action = "COUPON")
    @RequiredArgsConstructor
    public static class ReceiveCoupon implements NewCommandSourceHandler {

        private final SecurityService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.coupon(command);
        }
    }

    @Service
    @CommandType(entity = "SECURITYPOSITION", action = "MATURE")
    @RequiredArgsConstructor
    public static class Mature implements NewCommandSourceHandler {

        private final SecurityService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.mature(command);
        }
    }
}
