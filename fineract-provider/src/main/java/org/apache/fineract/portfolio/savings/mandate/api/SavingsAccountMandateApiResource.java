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
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.savings.mandate.service.SavingsMandateReadService;
import org.springframework.stereotype.Component;

/** How many must sign for a debit of a savings account (rows 50, 52, 67). */
@Path("/v1/savingsaccounts/{accountId}/mandate")
@Component
@Tag(name = "Savings Account Mandate", description = "The operating mandate of a savings account: who holds it, who may sign and how "
        + "many must. A debit of a governed account names its signers (signedBy, client ids) or is refused with 403 "
        + "error.msg.savingsaccount.mandate.*.")
@RequiredArgsConstructor
public class SavingsAccountMandateApiResource {

    private final PlatformSecurityContext context;
    private final SavingsMandateReadService readService;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Retrieve an account's mandate and the people on it", operationId = "retrieveSavingsAccountMandate", description = ""
            + "accountCategory (INDIVIDUAL, JOINT, CORPORATE or GROUP), the rule, the primary holder and every party, each with whether "
            + "the client has a photo and the document of its specimen signature. governed=false means debits need no signatures. "
            + "includeRevoked=true adds parties taken off. Needs READ_SAVINGSACCOUNT.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = SavingsMandateApiResourceSwagger.Mandate.class))) })
    public String retrieve(@PathParam("accountId") @Parameter(description = "accountId") final Long accountId,
            @QueryParam("includeRevoked") @Parameter(description = "includeRevoked") final boolean includeRevoked) {
        this.context.authenticatedUser().validateHasReadPermission("SAVINGSACCOUNT");
        return this.toApiJsonSerializer.serialize(this.readService.mandate(accountId, includeRevoked));
    }

    @PUT
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Set how many must sign", operationId = "updateSavingsAccountMandate", description = "rule ANY_ONE, ANY_N (with "
            + "requiredCount, 2 or more) or ALL; with aboveAmount (ANY_N or ALL), one holder's signature is enough at or below it. "
            + "NONE removes the mandate, once no one else is on the account. Needs UPDATE_SAVINGSACCOUNTMANDATE.")
    @RequestBody(required = true, content = @Content(schema = @Schema(implementation = SavingsMandateApiResourceSwagger.PutMandateRequest.class)))
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = SavingsMandateApiResourceSwagger.CommandResponse.class))) })
    public String update(@PathParam("accountId") @Parameter(description = "accountId") final Long accountId,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        final CommandWrapper request = new CommandWrapperBuilder().updateSavingsAccountMandate(accountId).withJson(apiRequestBodyAsJson)
                .build();
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService.logCommandSource(request));
    }
}
