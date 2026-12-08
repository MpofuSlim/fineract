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
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.commands.service.CommandWrapperBuilder;
import org.apache.fineract.commands.service.PortfolioCommandSourceWritePlatformService;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.savings.pricing.RatePlanService;
import org.springframework.stereotype.Component;

@Path("/v1/savingsrateplans")
@Component
@Tag(name = "Savings Rate Plans")
@RequiredArgsConstructor
public class SavingsRatePlansApiResource {

    private final PlatformSecurityContext context;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;
    private final RatePlanService service;

    @GET
    @Path("{planId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "One rate plan", operationId = "retrieveSavingsRatePlan", description = "Needs READ_SAVINGSRATEPLAN.")
    public String get(@PathParam("planId") @Parameter(description = "planId") final Long planId) {
        this.context.authenticatedUser().validateHasReadPermission("SAVINGSRATEPLAN");
        return this.toApiJsonSerializer.serialize(this.service.plan(planId));
    }

    @DELETE
    @Path("{planId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Delete a rate plan not yet in force", operationId = "deleteSavingsRatePlan", description = "A plan in force "
            + "is the record of the rate earned and is kept: add a newer plan instead. Needs DELETE_SAVINGSRATEPLAN.")
    public String delete(@PathParam("planId") @Parameter(description = "planId") final Long planId) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().deleteSavingsRatePlan(planId).withJson("{}").build()));
    }
}
