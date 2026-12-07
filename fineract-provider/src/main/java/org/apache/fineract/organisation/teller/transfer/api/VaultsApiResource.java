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
package org.apache.fineract.organisation.teller.transfer.api;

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
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.commands.domain.CommandWrapper;
import org.apache.fineract.commands.service.CommandWrapperBuilder;
import org.apache.fineract.commands.service.PortfolioCommandSourceWritePlatformService;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.organisation.teller.transfer.service.CashTransferReadPlatformService;
import org.springframework.stereotype.Component;

/**
 * The vaults: one per office and currency.
 */
@Path("/v1/vaults")
@Component
@Tag(name = "Vaults", description = "An office's vault in each currency: what the books say it holds, the most it may hold, "
        + "and the cash on its way to and from it.")
@RequiredArgsConstructor
public class VaultsApiResource {

    static final String RESOURCE_NAME_FOR_PERMISSIONS = "VAULT";

    private final PlatformSecurityContext context;
    private final CashTransferReadPlatformService readPlatformService;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "List vault positions", operationId = "retrieveVaults", description = "One entry per office and currency, "
            + "for the caller's office and the offices under it; officeId narrows it to one. cash is the balance, in that "
            + "office and currency, of the ledger account mapped to the financial activity cashAtMainVault, and is absent "
            + "when no account is mapped. overCashLimitBy is how far the vault is over its cash limit. inTransitIn and "
            + "inTransitOut are cash sent to and from it and not yet received. Needs READ_VAULT.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(array = @ArraySchema(schema = @Schema(implementation = CashTransfersApiResourceSwagger.VaultPosition.class)))) })
    public String retrieveAll(@QueryParam("officeId") @Parameter(description = "officeId") final Long officeId) {
        this.context.authenticatedUser().validateHasReadPermission(RESOURCE_NAME_FOR_PERMISSIONS);
        return this.toApiJsonSerializer.serialize(this.readPlatformService.retrieveVaults(officeId));
    }

    @GET
    @Path("{officeId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Retrieve one office's vault", operationId = "retrieveVault", description = "One entry per currency. An "
            + "office outside the caller's own and those under it is a 404. Needs READ_VAULT.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(array = @ArraySchema(schema = @Schema(implementation = CashTransfersApiResourceSwagger.VaultPosition.class)))) })
    public String retrieveOne(@PathParam("officeId") @Parameter(description = "officeId") final Long officeId) {
        this.context.authenticatedUser().validateHasReadPermission(RESOURCE_NAME_FOR_PERMISSIONS);
        return this.toApiJsonSerializer.serialize(this.readPlatformService.retrieveVaults(officeId));
    }

    @PUT
    @Path("{officeId}/limits")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Set a vault's cash limits", operationId = "updateVaultCashLimits", description = "Replaces the whole set: "
            + "a currency left out has its limit removed, and an empty list removes them all. Each entry names a currency the "
            + "organisation works in and a cashLimit greater than zero. locale is needed to read the amounts. Cash is not "
            + "sent to a vault it would take past its limit; cash settled back from tills is never refused, and shows as "
            + "overCashLimitBy. Needs UPDATECASHLIMITS_VAULT.")
    @RequestBody(required = true, content = @Content(schema = @Schema(implementation = CashTransfersApiResourceSwagger.PutVaultCashLimitsRequest.class)))
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = CashTransfersApiResourceSwagger.CommandResponse.class))) })
    public String updateLimits(@PathParam("officeId") @Parameter(description = "officeId") final Long officeId,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        final CommandWrapper commandRequest = new CommandWrapperBuilder().updateVaultCashLimits(officeId).withJson(apiRequestBodyAsJson)
                .build();
        final CommandProcessingResult result = this.commandsSourceWritePlatformService.logCommandSource(commandRequest);
        return this.toApiJsonSerializer.serialize(result);
    }
}
