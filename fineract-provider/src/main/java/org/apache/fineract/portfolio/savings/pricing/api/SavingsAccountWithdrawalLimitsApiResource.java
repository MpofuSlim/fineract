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
package org.apache.fineract.portfolio.savings.pricing.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.commands.service.CommandWrapperBuilder;
import org.apache.fineract.commands.service.PortfolioCommandSourceWritePlatformService;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.savings.pricing.WithdrawalLimitService;
import org.springframework.stereotype.Component;

@Path("/v1/savingsaccounts/{savingsId}/withdrawallimits")
@Component
@Tag(name = "Savings Withdrawal Limits")
@RequiredArgsConstructor
public class SavingsAccountWithdrawalLimitsApiResource {

    private final PlatformSecurityContext context;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;
    private final WithdrawalLimitService service;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "The account's withdrawal limits", operationId = "retrieveSavingsAccountWithdrawalLimits", description = "The limits the account is held to (its own, else its product's), what it has withdrawn today and what is left, and every change to its own. "
            + "Needs READ_SAVINGSWITHDRAWALLIMIT.")
    public String get(@PathParam("savingsId") @Parameter(description = "savingsId") final Long id) {
        this.context.authenticatedUser().validateHasReadPermission("SAVINGSWITHDRAWALLIMIT");
        return this.toApiJsonSerializer.serialize(this.service.accountLimits(id));
    }

    @PUT
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Set the account's withdrawal limits", operationId = "updateSavingsAccountWithdrawalLimits", description = "maxPerTransaction, "
            + "maxPerDay, maxCountPerDay (each optional, at least one; one left out has no limit), note. Replaces the limits whole. "
            + "Needs UPDATE_SAVINGSWITHDRAWALLIMIT.")
    public String update(@PathParam("savingsId") @Parameter(description = "savingsId") final Long id,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return this.toApiJsonSerializer.serialize(
                this.commandsSourceWritePlatformService.logCommandSource(new CommandWrapperBuilder().updateSavingsAccountWithdrawalLimit(id)
                        .withJson(apiRequestBodyAsJson == null || apiRequestBodyAsJson.isBlank() ? "{}" : apiRequestBodyAsJson).build()));
    }

    @DELETE
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Remove the account's withdrawal limits", operationId = "deleteSavingsAccountWithdrawalLimits", description = "An optional "
            + "note in the body. Needs DELETE_SAVINGSWITHDRAWALLIMIT.")
    public String delete(@PathParam("savingsId") @Parameter(description = "savingsId") final Long id,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return this.toApiJsonSerializer.serialize(
                this.commandsSourceWritePlatformService.logCommandSource(new CommandWrapperBuilder().deleteSavingsAccountWithdrawalLimit(id)
                        .withJson(apiRequestBodyAsJson == null || apiRequestBodyAsJson.isBlank() ? "{}" : apiRequestBodyAsJson).build()));
    }
}
