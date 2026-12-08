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
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.commands.service.CommandWrapperBuilder;
import org.apache.fineract.commands.service.PortfolioCommandSourceWritePlatformService;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.savings.pricing.RatePlanService;
import org.springframework.stereotype.Component;

@Path("/v1/savingsaccounts/{savingsId}/rateplans")
@Component
@Tag(name = "Savings Rate Plans")
@RequiredArgsConstructor
public class SavingsAccountRatePlansApiResource {

    private final PlatformSecurityContext context;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;
    private final RatePlanService service;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "A savings account's rate plans", operationId = "retrieveSavingsAccountRatePlans", description = "The account's "
            + "own plans and its product's, what it follows today (ACCOUNT, PRODUCT or NOMINAL), and with ?balance= (and optionally "
            + "?date=yyyy-MM-dd) the yearly rate that balance earns that day. Needs READ_SAVINGSRATEPLAN.")
    public String get(@PathParam("savingsId") @Parameter(description = "savingsId") final Long savingsId,
            @QueryParam("balance") @Parameter(description = "balance") final BigDecimal balance,
            @QueryParam("date") @Parameter(description = "date as yyyy-MM-dd") final String date) {
        this.context.authenticatedUser().validateHasReadPermission("SAVINGSRATEPLAN");
        return this.toApiJsonSerializer.serialize(this.service.accountPlans(savingsId, balance, day(date)));
    }

    @POST
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Add a rate plan to a savings account", operationId = "createSavingsAccountRatePlan", description = "As on a "
            + "product; the account's plan overrides its product's from its date. NOMINAL takes the account back to its own rate. "
            + "Needs CREATE_SAVINGSRATEPLAN.")
    public String create(@PathParam("savingsId") @Parameter(description = "savingsId") final Long savingsId,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return this.toApiJsonSerializer.serialize(
                this.commandsSourceWritePlatformService.logCommandSource(new CommandWrapperBuilder().createSavingsAccountRatePlan(savingsId)
                        .withJson(apiRequestBodyAsJson == null || apiRequestBodyAsJson.isBlank() ? "{}" : apiRequestBodyAsJson).build()));
    }

    static LocalDate day(final String date) {
        if (date == null || date.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(date.trim());
        } catch (DateTimeParseException e) {
            throw new PlatformApiDataValidationException(java.util.List.of(ApiParameterError
                    .parameterError("validation.msg.savingsrateplan.date.invalid", "A date as yyyy-MM-dd.", "date", date)));
        }
    }
}
