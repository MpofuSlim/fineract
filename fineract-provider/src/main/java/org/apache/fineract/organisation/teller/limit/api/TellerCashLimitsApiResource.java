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
package org.apache.fineract.organisation.teller.limit.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.parameters.RequestBody;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.commands.domain.CommandWrapper;
import org.apache.fineract.commands.service.CommandWrapperBuilder;
import org.apache.fineract.commands.service.PortfolioCommandSourceWritePlatformService;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.organisation.teller.limit.service.TellerLimitReadPlatformService;
import org.springframework.stereotype.Component;

/**
 * The cash limits of one till, per currency.
 */
@Path("/v1/tellers/{tellerId}/limits")
@Component
@Tag(name = "Teller Cash Limits", description = "A till's limits in each currency: the most cash it may hold, and the largest "
        + "single cash transaction its cashier may post without an approval.")
@RequiredArgsConstructor
public class TellerCashLimitsApiResource {

    static final String RESOURCE_NAME_FOR_PERMISSIONS = "TELLER";

    private final PlatformSecurityContext context;
    private final TellerLimitReadPlatformService readPlatformService;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Retrieve a till's cash limits", operationId = "retrieveTellerCashLimits", description = "One entry for "
            + "each currency the till has a limit in. cashLimit is the most cash the till may hold; transactionLimit is the "
            + "largest single cash transaction its cashier may post alone. Either is absent when there is no such limit. "
            + "Needs READ_TELLER.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(array = @ArraySchema(schema = @Schema(implementation = TellerLimitsApiResourceSwagger.TellerCashLimit.class)))) })
    public String retrieve(@PathParam("tellerId") @Parameter(description = "tellerId") final Long tellerId) {
        this.context.authenticatedUser().validateHasReadPermission(RESOURCE_NAME_FOR_PERMISSIONS);
        return this.toApiJsonSerializer.serialize(this.readPlatformService.retrieveLimits(tellerId));
    }

    @PUT
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Set a till's cash limits", operationId = "updateTellerCashLimits", description = "Replaces the whole set: "
            + "a currency left out has its limits removed, and an empty list removes them all. Each entry names a currency the "
            + "organisation works in and at least one of cashLimit and transactionLimit, both greater than zero. locale is "
            + "needed to read the amounts. Needs UPDATECASHLIMITS_TELLER.")
    @RequestBody(required = true, content = @Content(schema = @Schema(implementation = TellerLimitsApiResourceSwagger.PutTellerCashLimitsRequest.class)))
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = TellerLimitsApiResourceSwagger.CommandResponse.class))) })
    public String update(@PathParam("tellerId") @Parameter(description = "tellerId") final Long tellerId,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        final CommandWrapper commandRequest = new CommandWrapperBuilder().updateTellerCashLimits(tellerId).withJson(apiRequestBodyAsJson)
                .build();
        final CommandProcessingResult result = this.commandsSourceWritePlatformService.logCommandSource(commandRequest);
        return this.toApiJsonSerializer.serialize(result);
    }
}
