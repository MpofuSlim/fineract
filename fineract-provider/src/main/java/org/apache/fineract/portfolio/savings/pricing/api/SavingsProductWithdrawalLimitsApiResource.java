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

@Path("/v1/savingsproducts/{productId}/withdrawallimits")
@Component
@Tag(name = "Savings Withdrawal Limits", description = "The most one withdrawal may take, the most a day's withdrawals may take, and how "
        + "many withdrawals a day. A product's limits hold every account on it with none of its own; an account's own replace its "
        + "product's whole. They bind every withdrawal, transfer out and currency conversion a person enters, whoever posts it.")
@RequiredArgsConstructor
public class SavingsProductWithdrawalLimitsApiResource {

    private final PlatformSecurityContext context;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;
    private final WithdrawalLimitService service;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "The product's withdrawal limits", operationId = "retrieveSavingsProductWithdrawalLimits", description = "The product's limits and every change. "
            + "Needs READ_SAVINGSWITHDRAWALLIMIT.")
    public String get(@PathParam("productId") @Parameter(description = "productId") final Long id) {
        this.context.authenticatedUser().validateHasReadPermission("SAVINGSWITHDRAWALLIMIT");
        return this.toApiJsonSerializer.serialize(this.service.productLimits(id));
    }

    @PUT
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Set the product's withdrawal limits", operationId = "updateSavingsProductWithdrawalLimits", description = "maxPerTransaction, "
            + "maxPerDay, maxCountPerDay (each optional, at least one; one left out has no limit), note. Replaces the limits whole. "
            + "Needs UPDATE_SAVINGSWITHDRAWALLIMIT.")
    public String update(@PathParam("productId") @Parameter(description = "productId") final Long id,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return this.toApiJsonSerializer.serialize(
                this.commandsSourceWritePlatformService.logCommandSource(new CommandWrapperBuilder().updateSavingsProductWithdrawalLimit(id)
                        .withJson(apiRequestBodyAsJson == null || apiRequestBodyAsJson.isBlank() ? "{}" : apiRequestBodyAsJson).build()));
    }

    @DELETE
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Remove the product's withdrawal limits", operationId = "deleteSavingsProductWithdrawalLimits", description = "An optional "
            + "note in the body. Needs DELETE_SAVINGSWITHDRAWALLIMIT.")
    public String delete(@PathParam("productId") @Parameter(description = "productId") final Long id,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return this.toApiJsonSerializer.serialize(
                this.commandsSourceWritePlatformService.logCommandSource(new CommandWrapperBuilder().deleteSavingsProductWithdrawalLimit(id)
                        .withJson(apiRequestBodyAsJson == null || apiRequestBodyAsJson.isBlank() ? "{}" : apiRequestBodyAsJson).build()));
    }
}
