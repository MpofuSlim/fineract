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
package org.apache.fineract.portfolio.client.identity.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.commands.service.CommandWrapperBuilder;
import org.apache.fineract.commands.service.PortfolioCommandSourceWritePlatformService;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.client.identity.ClientIdentityService;
import org.springframework.stereotype.Component;

@Path("/v1/identifierformats")
@Component
@Tag(name = "Identifier Formats", description = "The format an identity document number must have, per document type (a value of "
        + "the Customer Identifier code).")
@RequiredArgsConstructor
public class IdentifierFormatsApiResource {

    private final PlatformSecurityContext context;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;
    private final ClientIdentityService service;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Every identity document type with its format", operationId = "retrieveIdentifierFormats", description = "pattern, "
            + "example and description are null for a type with no format. Needs READ_IDENTIFIERFORMAT.")
    public String list() {
        this.context.authenticatedUser().validateHasReadPermission("IDENTIFIERFORMAT");
        return this.toApiJsonSerializer.serialize(this.service.formats());
    }

    @PUT
    @Path("{documentTypeId}")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Set a document type's format", operationId = "updateIdentifierFormat", description = "pattern (required: a "
            + "regular expression the whole number must match, at most 200 characters), example (must match), description (shown when "
            + "a number is refused). From then on a document of this type whose number does not match is refused when it is added or "
            + "changed (400 validation.msg.clientIdentifier.documentKey.format); documents already on file are not touched. Needs "
            + "UPDATE_IDENTIFIERFORMAT.")
    public String update(@PathParam("documentTypeId") @Parameter(description = "documentTypeId") final Long documentTypeId,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService.logCommandSource(
                new CommandWrapperBuilder().updateIdentifierFormat(documentTypeId).withJson(apiRequestBodyAsJson).build()));
    }

    @DELETE
    @Path("{documentTypeId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Remove a document type's format", operationId = "deleteIdentifierFormat", description = "Needs "
            + "DELETE_IDENTIFIERFORMAT.")
    public String delete(@PathParam("documentTypeId") @Parameter(description = "documentTypeId") final Long documentTypeId) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().deleteIdentifierFormat(documentTypeId).withJson("{}").build()));
    }
}
