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
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.commands.domain.CommandWrapper;
import org.apache.fineract.commands.service.CommandWrapperBuilder;
import org.apache.fineract.commands.service.PortfolioCommandSourceWritePlatformService;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.creditappraisal.service.CreditScoreService;
import org.springframework.stereotype.Component;

/** A client's credit scores and ratings (rows 235, 236). */
@Path("/v1/clients/{clientId}/creditscores")
@Component
@Tag(name = "Credit Scores", description = "Score a client on a scorecard and rate the score. Every score is kept, with each factor's "
        + "value, band and points.")
@RequiredArgsConstructor
public class CreditScoresApiResource {

    private final PlatformSecurityContext context;
    private final CreditScoreService service;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "List a client's scores", operationId = "retrieveCreditScores", description = "Newest first. Needs "
            + "READ_CREDITSCORE.")
    public String list(@PathParam("clientId") @Parameter(description = "clientId") final Long clientId) {
        this.context.authenticatedUser().validateHasReadPermission("CREDITSCORE");
        return this.toApiJsonSerializer.serialize(this.service.list(clientId));
    }

    @GET
    @Path("{scoreId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Retrieve a score", operationId = "retrieveCreditScore", description = "Needs READ_CREDITSCORE.")
    public String one(@PathParam("clientId") @Parameter(description = "clientId") final Long clientId,
            @PathParam("scoreId") @Parameter(description = "scoreId") final Long scoreId) {
        this.context.authenticatedUser().validateHasReadPermission("CREDITSCORE");
        return this.toApiJsonSerializer.serialize(this.service.one(clientId, scoreId));
    }

    @POST
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Score a client", operationId = "computeCreditScore", description = "scorecardId (an active scorecard); "
            + "statementId (optional: ratio factors read it, else the client's newest active statement); loanId (optional, one of the "
            + "client's loans, for the record); currencyCode (optional: what SAVINGS_BALANCE is summed in, else the statement's). "
            + "changes carries score, maxScore and grade. Needs CREATE_CREDITSCORE.")
    @RequestBody(required = true, content = @Content(schema = @Schema(implementation = CreditAppraisalApiResourceSwagger.PostScore.class)))
    @ApiResponses({ @ApiResponse(responseCode = "200", description = "OK: resourceId is the score's id") })
    public String compute(@PathParam("clientId") @Parameter(description = "clientId") final Long clientId,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        final CommandWrapper request = new CommandWrapperBuilder().computeCreditScore(clientId).withJson(apiRequestBodyAsJson).build();
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService.logCommandSource(request));
    }
}
