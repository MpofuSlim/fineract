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
package org.apache.fineract.portfolio.client.deceased.api;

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
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import java.util.Arrays;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.commands.domain.CommandWrapper;
import org.apache.fineract.commands.service.CommandWrapperBuilder;
import org.apache.fineract.commands.service.PortfolioCommandSourceWritePlatformService;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.exception.UnrecognizedQueryParamException;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.client.deceased.ClientDeceasedCommandType;
import org.apache.fineract.portfolio.client.deceased.data.ClientDeceasedSummaryData;
import org.apache.fineract.portfolio.client.deceased.service.ClientDeceasedReadPlatformService;
import org.springframework.stereotype.Component;

/**
 * The deceased flag on one client: its state and history, and the three commands that place, correct and remove it.
 */
@Path("/v1/clients/{clientId}/deceased")
@Component
@Tag(name = "Client Deceased Flag", description = "Records that a client has died and stops their accounts: every savings, "
        + "fixed deposit and recurring deposit account is fully blocked, every loan is blocked for debits (repayments still "
        + "come in), and no account can be opened, approved, activated or disbursed for the client while the flag stands.")
@RequiredArgsConstructor
public class ClientDeceasedApiResource {

    private static final String RESOURCE_NAME_FOR_PERMISSIONS = "CLIENT";

    private final PlatformSecurityContext context;
    private final ClientDeceasedReadPlatformService readPlatformService;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Retrieve a client's deceased flag and its history", operationId = "retrieveClientDeceasedFlag", description = "Says "
            + "whether the client is flagged as deceased now, and lists every flag they have had: the standing one first, then "
            + "newest first. Each flag lists the accounts it blocked and whether its block is still on each (blockStanding is "
            + "false once a person has unblocked the account, which is how one is released to pay out an estate). Needs "
            + "READ_CLIENT.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = ClientDeceasedApiResourceSwagger.GetClientDeceasedResponse.class))) })
    public String retrieve(@PathParam("clientId") @Parameter(description = "clientId") final Long clientId) {
        this.context.authenticatedUser().validateHasReadPermission(RESOURCE_NAME_FOR_PERMISSIONS);

        final ClientDeceasedSummaryData summary = this.readPlatformService.retrieveForClient(clientId);
        return this.toApiJsonSerializer.serialize(summary);
    }

    @POST
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Flag a client as deceased, correct the flag, or remove it", operationId = "clientDeceasedCommand", description = "command "
            + "is one of flag, update, unflag. flag needs note (what the bank was told or the certificate seen, up to 500 "
            + "characters) and takes an optional dateOfDeath with dateFormat and locale; the date cannot be in the future or "
            + "before the client's date of birth. update changes note, dateOfDeath or both on the standing flag and touches no "
            + "account. unflag needs reasonForUnflag (up to 500 characters) and lifts the blocks the flag placed that still "
            + "stand. Each command has its own permission: FLAGDECEASED_CLIENT, UPDATEDECEASED_CLIENT, UNFLAGDECEASED_CLIENT. "
            + "Flagging a client already flagged, or updating or unflagging one that is not, is refused (403) with "
            + "error.msg.client.deceased.already.flagged or error.msg.client.deceased.not.flagged.")
    @RequestBody(required = true, content = @Content(schema = @Schema(implementation = ClientDeceasedApiResourceSwagger.PostClientDeceasedRequest.class)))
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = ClientDeceasedApiResourceSwagger.PostClientDeceasedResponse.class))) })
    public String command(@PathParam("clientId") @Parameter(description = "clientId") final Long clientId,
            @QueryParam("command") @Parameter(description = "command") final String commandParam,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {

        final ClientDeceasedCommandType type = ClientDeceasedCommandType.fromCommandParam(commandParam);
        if (type == null) {
            throw new UnrecognizedQueryParamException("command", commandParam,
                    Arrays.stream(ClientDeceasedCommandType.values()).map(ClientDeceasedCommandType::getCommandParam).toArray());
        }

        final CommandWrapper commandRequest = new CommandWrapperBuilder() //
                .clientDeceasedCommand(clientId, type.getAction(), type.getCommandParam()) //
                .withJson(apiRequestBodyAsJson) //
                .build();

        final CommandProcessingResult result = this.commandsSourceWritePlatformService.logCommandSource(commandRequest);
        return this.toApiJsonSerializer.serialize(result);
    }
}
