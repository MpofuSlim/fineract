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
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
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

@Path("/v1/savingsproducts/{productId}/rateplans")
@Component
@Tag(name = "Savings Rate Plans", description = "Dated rate plans: a FLAT rate, a TIERED rate by balance (SLAB or BAND), an INDEXED "
        + "rate (an interest index's value plus a margin, between a floor and a cap) or NOMINAL (the account's own rate), each from an "
        + "effective date of today or later. A product's plan changes the rate of every account on it that has no plan of its own. "
        + "Plans work on the daily balance method, on plain savings accounts.")
@RequiredArgsConstructor
public class SavingsProductRatePlansApiResource {

    private final PlatformSecurityContext context;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;
    private final RatePlanService service;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "A savings product's rate plans", operationId = "retrieveSavingsProductRatePlans", description = "Every plan, "
            + "FUTURE, IN_FORCE or SUPERSEDED, the nominal rate, and how many open accounts follow the product's plans. "
            + "Needs READ_SAVINGSRATEPLAN.")
    public String get(@PathParam("productId") @Parameter(description = "productId") final Long productId) {
        this.context.authenticatedUser().validateHasReadPermission("SAVINGSRATEPLAN");
        return this.toApiJsonSerializer.serialize(this.service.productPlans(productId));
    }

    @POST
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Add a rate plan to a savings product", operationId = "createSavingsProductRatePlan", description = "effectiveFrom "
            + "(today or later, default today), kind (FLAT, TIERED, INDEXED, NOMINAL); FLAT: rate; TIERED: tierMethod (SLAB, the default, "
            + "or BAND) and tiers [{ fromBalance, rate }], the first from 0; INDEXED: indexId or indexCode, margin (default 0), floor, "
            + "cap; note. Rates are yearly percents. Needs CREATE_SAVINGSRATEPLAN.")
    public String create(@PathParam("productId") @Parameter(description = "productId") final Long productId,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return this.toApiJsonSerializer.serialize(
                this.commandsSourceWritePlatformService.logCommandSource(new CommandWrapperBuilder().createSavingsProductRatePlan(productId)
                        .withJson(apiRequestBodyAsJson == null || apiRequestBodyAsJson.isBlank() ? "{}" : apiRequestBodyAsJson).build()));
    }
}
