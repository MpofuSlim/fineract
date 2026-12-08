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
package org.apache.fineract.portfolio.savings.mandate.api;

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
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.savings.mandate.exception.SavingsAccountPartyNotFoundException;
import org.apache.fineract.portfolio.savings.mandate.service.SavingsMandateReadService;
import org.apache.fineract.portfolio.savings.mandate.service.SavingsMandateStore;
import org.apache.fineract.portfolio.savings.mandate.service.SavingsMandateWriteService;
import org.springframework.stereotype.Component;

/** The people on a savings account besides its client (rows 50, 52, 67). */
@Path("/v1/savingsaccounts/{accountId}/parties")
@Component
@Tag(name = "Savings Account Parties", description = "Joint holders, signatories, attorneys and mandate holders on a savings account. "
        + "Once anyone is on an account it has an operating mandate (ANY_ONE unless set otherwise), and every debit must say who "
        + "signed for it (signedBy on a withdrawal, a transfer or a closure that pays the balance out).")
@RequiredArgsConstructor
public class SavingsAccountPartiesApiResource {

    private final PlatformSecurityContext context;
    private final SavingsMandateStore store;
    private final SavingsMandateReadService readService;
    private final SavingsMandateWriteService writeService;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "List the people on a savings account", operationId = "retrieveSavingsAccountParties", description = "Active "
            + "first. includeRevoked=true adds the parties taken off, with who did it, when and why. Needs READ_SAVINGSACCOUNT.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(array = @ArraySchema(schema = @Schema(implementation = SavingsMandateApiResourceSwagger.Party.class)))) })
    public String retrieveAll(@PathParam("accountId") @Parameter(description = "accountId") final Long accountId,
            @QueryParam("includeRevoked") @Parameter(description = "includeRevoked") final boolean includeRevoked) {
        this.context.authenticatedUser().validateHasReadPermission("SAVINGSACCOUNT");
        return this.toApiJsonSerializer.serialize(this.readService.mandate(accountId, includeRevoked).parties());
    }

    @GET
    @Path("{partyId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Retrieve a party", operationId = "retrieveSavingsAccountParty", description = "Needs READ_SAVINGSACCOUNT.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = SavingsMandateApiResourceSwagger.Party.class))) })
    public String retrieveOne(@PathParam("accountId") @Parameter(description = "accountId") final Long accountId,
            @PathParam("partyId") @Parameter(description = "partyId") final Long partyId) {
        this.context.authenticatedUser().validateHasReadPermission("SAVINGSACCOUNT");
        this.writeService.visibleAccount(accountId);
        return this.toApiJsonSerializer.serialize(this.store.party(accountId, partyId, DateUtils.getBusinessLocalDate())
                .orElseThrow(() -> new SavingsAccountPartyNotFoundException(accountId, partyId)));
    }

    @POST
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Put someone on a savings account", operationId = "addSavingsAccountParty", description = "role JOINT_HOLDER "
            + "(a person's account only), SIGNATORY, ATTORNEY (signs for one holder, forClientId) or MANDATE (may transact alone up to "
            + "maxAmount). ATTORNEY and MANDATE need documentReference, the signed instrument. validFrom and validTo are optional. "
            + "The client must be active and, except for a mandate holder, a person. Needs CREATE_SAVINGSACCOUNTPARTY.")
    @RequestBody(required = true, content = @Content(schema = @Schema(implementation = SavingsMandateApiResourceSwagger.PostPartyRequest.class)))
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "OK: resourceId is the party's id", content = @Content(schema = @Schema(implementation = SavingsMandateApiResourceSwagger.CommandResponse.class))) })
    public String add(@PathParam("accountId") @Parameter(description = "accountId") final Long accountId,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        final CommandWrapper request = new CommandWrapperBuilder().addSavingsAccountParty(accountId).withJson(apiRequestBodyAsJson).build();
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService.logCommandSource(request));
    }

    @PUT
    @Path("{partyId}")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Change a party's limit, dates or document", operationId = "updateSavingsAccountParty", description = "maxAmount, "
            + "validFrom, validTo and documentReference. Who the party is, its role and whom an attorney signs for cannot change: "
            + "revoke it and add a new one. Needs UPDATE_SAVINGSACCOUNTPARTY.")
    @RequestBody(required = true, content = @Content(schema = @Schema(implementation = SavingsMandateApiResourceSwagger.PutPartyRequest.class)))
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = SavingsMandateApiResourceSwagger.CommandResponse.class))) })
    public String update(@PathParam("accountId") @Parameter(description = "accountId") final Long accountId,
            @PathParam("partyId") @Parameter(description = "partyId") final Long partyId,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        final CommandWrapper request = new CommandWrapperBuilder().updateSavingsAccountParty(accountId, partyId)
                .withJson(apiRequestBodyAsJson).build();
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService.logCommandSource(request));
    }

    @POST
    @Path("{partyId}")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Take someone off a savings account", operationId = "revokeSavingsAccountParty", description = "command=revoke, "
            + "with revokeReason (required). The party is kept as history. Taking off a holder also revokes the attorneys who sign "
            + "for them. Refused when it would leave fewer people able to sign than the mandate needs. Needs "
            + "REVOKE_SAVINGSACCOUNTPARTY.")
    @RequestBody(required = true, content = @Content(schema = @Schema(implementation = SavingsMandateApiResourceSwagger.RevokePartyRequest.class)))
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = SavingsMandateApiResourceSwagger.CommandResponse.class))) })
    public String revoke(@PathParam("accountId") @Parameter(description = "accountId") final Long accountId,
            @PathParam("partyId") @Parameter(description = "partyId") final Long partyId,
            @QueryParam("command") @Parameter(description = "revoke") final String command,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        if (!"revoke".equalsIgnoreCase(command)) {
            throw new UnrecognizedQueryParamException("command", command, "revoke");
        }
        final CommandWrapper request = new CommandWrapperBuilder().revokeSavingsAccountParty(accountId, partyId)
                .withJson(apiRequestBodyAsJson).build();
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService.logCommandSource(request));
    }
}
