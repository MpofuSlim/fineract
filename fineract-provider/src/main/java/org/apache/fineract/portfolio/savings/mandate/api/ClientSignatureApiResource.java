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
import jakarta.ws.rs.core.MediaType;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.commands.domain.CommandWrapper;
import org.apache.fineract.commands.service.CommandWrapperBuilder;
import org.apache.fineract.commands.service.PortfolioCommandSourceWritePlatformService;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.savings.mandate.service.SavingsMandateReadService;
import org.springframework.stereotype.Component;

/** A client's specimen signature (row 86). */
@Path("/v1/clients/{clientId}/signature")
@Component
@Tag(name = "Client Signature", description = "Which of a client's documents is its specimen signature, the one tellers compare against. "
        + "Upload the image with POST /clients/{clientId}/documents first. The photo is the client image (/clients/{clientId}/images).")
@RequiredArgsConstructor
public class ClientSignatureApiResource {

    private final PlatformSecurityContext context;
    private final SavingsMandateReadService readService;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Retrieve a client's specimen signature", operationId = "retrieveClientSignature", description = "current (absent "
            + "when none is on file) and history, newest first. Download the image with GET "
            + "/clients/{clientId}/documents/{documentId}/attachment. Needs READ_CLIENT.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = SavingsMandateApiResourceSwagger.Signature.class))) })
    public String retrieve(@PathParam("clientId") @Parameter(description = "clientId") final Long clientId) {
        this.context.authenticatedUser().validateHasReadPermission("CLIENT");
        return this.toApiJsonSerializer.serialize(this.readService.signature(clientId));
    }

    @PUT
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Change a client's specimen signature", operationId = "updateClientSignature", description = "documentId: one of "
            + "the client's documents. The one before stays in the history as replaced. Needs UPDATE_CLIENTSIGNATURE.")
    @RequestBody(required = true, content = @Content(schema = @Schema(implementation = SavingsMandateApiResourceSwagger.PutSignatureRequest.class)))
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = SavingsMandateApiResourceSwagger.CommandResponse.class))) })
    public String update(@PathParam("clientId") @Parameter(description = "clientId") final Long clientId,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        final CommandWrapper request = new CommandWrapperBuilder().updateClientSignature(clientId).withJson(apiRequestBodyAsJson).build();
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService.logCommandSource(request));
    }
}
