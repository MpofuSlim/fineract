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
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.commands.service.CommandWrapperBuilder;
import org.apache.fineract.commands.service.PortfolioCommandSourceWritePlatformService;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.client.identity.ClientIdentityService;
import org.apache.fineract.useradministration.domain.AppUser;
import org.springframework.stereotype.Component;

@Path("/v1/clientduplicates")
@Component
@Tag(name = "Client Duplicates", description = "Who a client may be confused with: by email, by mobile number however it is written, "
        + "by name and date of birth, and by document number under any document type. Each has an outcome: NONE, WARNING or ERROR.")
@RequiredArgsConstructor
public class ClientDuplicatesApiResource {

    private final PlatformSecurityContext context;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;
    private final ClientIdentityService service;

    @POST
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Check for duplicates before creating or changing a client", operationId = "checkClientDuplicates", description = "Body (all optional): clientId (the client being changed, left out of the matches), firstname, lastname, "
            + "dateOfBirth (yyyy-MM-dd, or in dateFormat and locale), mobileNo, emailAddress, documentKeys (an array). "
            + "Answers outcome (NONE, WARNING or ERROR: an ERROR would be refused on create) and matches: clientId, "
            + "displayName and accountNo (only for a client in your office or under it), officeName, matchedOn and outcome. "
            + "Only the rules not set to NONE are looked at. The details ride the body, never the URL. Needs READ_CLIENT.")
    public String check(@Parameter(hidden = true) final String apiRequestBodyAsJson) {
        final AppUser user = this.context.authenticatedUser();
        user.validateHasReadPermission("CLIENT");
        return this.toApiJsonSerializer.serialize(this.service.check(apiRequestBodyAsJson, user.getOffice().getHierarchy()));
    }

    @GET
    @Path("rules")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "The duplicate rules", operationId = "retrieveClientDuplicateRules", description = "One per field (EMAIL, MOBILE, "
            + "NAME_DOB, DOCUMENT) with its outcome. Needs READ_CLIENTDUPLICATERULE.")
    public String rules() {
        this.context.authenticatedUser().validateHasReadPermission("CLIENTDUPLICATERULE");
        return this.toApiJsonSerializer.serialize(this.service.rules());
    }

    @PUT
    @Path("rules")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Set the duplicate rules", operationId = "updateClientDuplicateRules", description = "Any of EMAIL, MOBILE, "
            + "NAME_DOB, DOCUMENT, each NONE, WARNING or ERROR; fields left out keep their outcome. ERROR refuses a client created or "
            + "changed into a duplicate (403 error.msg.client.duplicate). Needs UPDATE_CLIENTDUPLICATERULE.")
    public String updateRules(@Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().updateClientDuplicateRules().withJson(apiRequestBodyAsJson).build()));
    }
}
