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
package org.apache.fineract.portfolio.account.handler;

import org.apache.fineract.commands.annotation.CommandType;
import org.apache.fineract.commands.handler.NewCommandSourceHandler;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.portfolio.account.PortfolioAccountType;
import org.apache.fineract.portfolio.account.service.StandingInstructionWritePlatformService;
import org.apache.fineract.portfolio.savings.mandate.service.SavingsMandateGuard;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

@Service
@CommandType(entity = "STANDINGINSTRUCTION", action = "CREATE")
public class CreateStandingInstructionCommandHandler implements NewCommandSourceHandler {

    private StandingInstructionWritePlatformService standingInstructionWritePlatformService;
    private final SavingsMandateGuard mandateGuard;

    @Autowired
    public CreateStandingInstructionCommandHandler(StandingInstructionWritePlatformService standingInstructionWritePlatformService,
            final SavingsMandateGuard mandateGuard) {
        this.standingInstructionWritePlatformService = standingInstructionWritePlatformService;
        this.mandateGuard = mandateGuard;
    }

    @Override
    public CommandProcessingResult processCommand(JsonCommand command) {
        // a standing instruction debits with no one signing: never from an account with an operating mandate
        final Integer fromAccountType = command.integerValueOfParameterNamed("fromAccountType");
        final Long fromAccountId = command.longValueOfParameterNamed("fromAccountId");
        if (fromAccountId != null && fromAccountType != null
                && PortfolioAccountType.fromInt(fromAccountType) == PortfolioAccountType.SAVINGS) {
            this.mandateGuard.refuseStandingInstruction(fromAccountId);
        }
        return this.standingInstructionWritePlatformService.create(command);
    }

}
