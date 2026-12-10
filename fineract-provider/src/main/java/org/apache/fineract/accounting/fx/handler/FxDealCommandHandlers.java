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
package org.apache.fineract.accounting.fx.handler;

import lombok.RequiredArgsConstructor;
import org.apache.fineract.accounting.fx.FxDealService;
import org.apache.fineract.accounting.fx.FxRateOverrideService;
import org.apache.fineract.commands.annotation.CommandType;
import org.apache.fineract.commands.handler.NewCommandSourceHandler;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Command handlers for rate overrides on conversions (row 139) and forex deals (row 167). */
public final class FxDealCommandHandlers {

    private FxDealCommandHandlers() {}

    @Service
    @CommandType(entity = "FXRATEOVERRIDE", action = "CREATE")
    @RequiredArgsConstructor
    public static class RequestRateOverride implements NewCommandSourceHandler {

        private final FxRateOverrideService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.request(command);
        }
    }

    @Service
    @CommandType(entity = "FXRATEOVERRIDE", action = "APPROVE")
    @RequiredArgsConstructor
    public static class ApproveRateOverride implements NewCommandSourceHandler {

        private final FxRateOverrideService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.approve(command);
        }
    }

    @Service
    @CommandType(entity = "FXRATEOVERRIDE", action = "REJECT")
    @RequiredArgsConstructor
    public static class RejectRateOverride implements NewCommandSourceHandler {

        private final FxRateOverrideService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.reject(command);
        }
    }

    @Service
    @CommandType(entity = "FXDEAL", action = "CREATE")
    @RequiredArgsConstructor
    public static class CaptureDeal implements NewCommandSourceHandler {

        private final FxDealService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.capture(command);
        }
    }

    @Service
    @CommandType(entity = "FXDEAL", action = "VERIFY")
    @RequiredArgsConstructor
    public static class VerifyDeal implements NewCommandSourceHandler {

        private final FxDealService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.verify(command);
        }
    }

    @Service
    @CommandType(entity = "FXDEAL", action = "SETTLE")
    @RequiredArgsConstructor
    public static class SettleDeal implements NewCommandSourceHandler {

        private final FxDealService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.settle(command);
        }
    }

    @Service
    @CommandType(entity = "FXDEAL", action = "CANCEL")
    @RequiredArgsConstructor
    public static class CancelDeal implements NewCommandSourceHandler {

        private final FxDealService service;

        @Transactional
        @Override
        public CommandProcessingResult processCommand(final JsonCommand command) {
            return this.service.cancel(command);
        }
    }
}
