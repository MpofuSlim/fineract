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
package org.apache.fineract.portfolio.creditappraisal.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.parameters.RequestBody;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.commands.domain.CommandWrapper;
import org.apache.fineract.commands.service.CommandWrapperBuilder;
import org.apache.fineract.commands.service.PortfolioCommandSourceWritePlatformService;
import org.apache.fineract.infrastructure.core.exception.UnrecognizedQueryParamException;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.creditappraisal.exception.ScorecardNotFoundException;
import org.apache.fineract.portfolio.creditappraisal.service.CreditAppraisalStore;
import org.springframework.stereotype.Component;

/** The scorecards the bank defines (rows 235, 236). */
@Path("/v1/creditscorecards")
@Component
@Tag(name = "Credit Scorecards", description = "Scorecards: factors (financial ratios or facts about the client), the points each band "
        + "of a factor gives, and the rating grades by minimum score. A scorecard that has scored anyone no longer changes.")
@RequiredArgsConstructor
public class CreditScorecardsApiResource {

    private final PlatformSecurityContext context;
    private final CreditAppraisalStore store;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "List scorecards", operationId = "retrieveCreditScorecards", description = "active=true or false filters. Needs "
            + "READ_CREDITSCORECARD.")
    public String list(@QueryParam("active") @Parameter(description = "active") final Boolean active) {
        this.context.authenticatedUser().validateHasReadPermission("CREDITSCORECARD");
        return this.toApiJsonSerializer.serialize(this.store.scorecards(active));
    }

    @GET
    @Path("{scorecardId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Retrieve a scorecard", operationId = "retrieveCreditScorecard", description = "Needs READ_CREDITSCORECARD.")
    public String one(@PathParam("scorecardId") @Parameter(description = "scorecardId") final Long scorecardId) {
        this.context.authenticatedUser().validateHasReadPermission("CREDITSCORECARD");
        return this.toApiJsonSerializer
                .serialize(this.store.scorecard(scorecardId).orElseThrow(() -> new ScorecardNotFoundException(scorecardId)));
    }

    @POST
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Define a scorecard", operationId = "createCreditScorecard", description = "name (unique), description, factors "
            + "(1 to 30: code, a ratio or client factor from GET /creditappraisal/vocabulary; label; missingPoints, the points when "
            + "the value is unknown, default 0; bands, 1 to 20, each with min (inclusive) and max (exclusive), either open, and "
            + "points, never overlapping) and grades (1 to 20: grade, minScore, description). Needs CREATE_CREDITSCORECARD.")
    @RequestBody(required = true, content = @Content(schema = @Schema(implementation = CreditAppraisalApiResourceSwagger.PostScorecard.class)))
    @ApiResponses({ @ApiResponse(responseCode = "200", description = "OK: resourceId is the scorecard's id") })
    public String create(@Parameter(hidden = true) final String apiRequestBodyAsJson) {
        final CommandWrapper request = new CommandWrapperBuilder().createCreditScorecard().withJson(apiRequestBodyAsJson).build();
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService.logCommandSource(request));
    }

    @PUT
    @Path("{scorecardId}")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Change a scorecard", operationId = "updateCreditScorecard", description = "Any of the create fields; factors "
            + "or grades, when sent, replace them all. Refused once the scorecard has scored anyone (in.use). Needs "
            + "UPDATE_CREDITSCORECARD.")
    public String update(@PathParam("scorecardId") @Parameter(description = "scorecardId") final Long scorecardId,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        final CommandWrapper request = new CommandWrapperBuilder().updateCreditScorecard(scorecardId).withJson(apiRequestBodyAsJson)
                .build();
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService.logCommandSource(request));
    }

    @POST
    @Path("{scorecardId}")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Activate or deactivate a scorecard", operationId = "activateCreditScorecard", description = "command=deactivate "
            + "(it scores no one until activated) or command=activate. Needs DEACTIVATE_ or ACTIVATE_CREDITSCORECARD.")
    public String activate(@PathParam("scorecardId") @Parameter(description = "scorecardId") final Long scorecardId,
            @QueryParam("command") @Parameter(description = "activate or deactivate") final String command,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        final CommandWrapperBuilder builder = new CommandWrapperBuilder();
        if ("deactivate".equalsIgnoreCase(command)) {
            builder.deactivateCreditScorecard(scorecardId);
        } else if ("activate".equalsIgnoreCase(command)) {
            builder.activateCreditScorecard(scorecardId);
        } else {
            throw new UnrecognizedQueryParamException("command", command, "activate", "deactivate");
        }
        final String json = apiRequestBodyAsJson == null || apiRequestBodyAsJson.isBlank() ? "{}" : apiRequestBodyAsJson;
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService.logCommandSource(builder.withJson(json).build()));
    }
}
