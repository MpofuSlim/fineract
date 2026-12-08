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
package org.apache.fineract.useradministration.limits.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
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
import org.apache.fineract.useradministration.limits.LimitNotFoundException;
import org.apache.fineract.useradministration.limits.LimitStore;
import org.springframework.stereotype.Component;

@Path("/v1/clientexposurelimits")
@Component
@Tag(name = "Client Exposure Limits", description = "The most a client may owe or draw in a currency: the principal outstanding on "
        + "their active loans, plus loans approved and not yet disbursed, plus the overdraft limits of their active savings accounts. "
        + "A loan approval that would take a client above it is refused, whoever approves it. A limit is for persons (legalFormId 1), "
        + "entities (2), or every client (no legalFormId); one for the client's own form wins.")
@RequiredArgsConstructor
public class ClientExposureLimitsApiResource {

    private final PlatformSecurityContext context;
    private final LimitStore store;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "List exposure limits", operationId = "retrieveClientExposureLimits", description = "Needs "
            + "READ_CLIENTEXPOSURELIMIT.")
    public String list() {
        this.context.authenticatedUser().validateHasReadPermission("CLIENTEXPOSURELIMIT");
        return this.toApiJsonSerializer.serialize(this.store.exposureLimits());
    }

    @GET
    @Path("{limitId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Retrieve an exposure limit", operationId = "retrieveClientExposureLimit", description = "Needs "
            + "READ_CLIENTEXPOSURELIMIT.")
    public String one(@PathParam("limitId") @Parameter(description = "limitId") final Long limitId) {
        this.context.authenticatedUser().validateHasReadPermission("CLIENTEXPOSURELIMIT");
        return this.toApiJsonSerializer
                .serialize(this.store.exposureLimit(limitId).orElseThrow(() -> new LimitNotFoundException("clientexposurelimit", limitId)));
    }

    @POST
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Set an exposure limit", operationId = "createClientExposureLimit", description = "currencyCode, legalFormId "
            + "(optional: 1 persons, 2 entities), maxAmount. One per currency and form. Needs CREATE_CLIENTEXPOSURELIMIT.")
    public String create(@Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().createClientExposureLimit().withJson(apiRequestBodyAsJson).build()));
    }

    @PUT
    @Path("{limitId}")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Change an exposure limit", operationId = "updateClientExposureLimit", description = "maxAmount. Needs "
            + "UPDATE_CLIENTEXPOSURELIMIT.")
    public String update(@PathParam("limitId") @Parameter(description = "limitId") final Long limitId,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().updateClientExposureLimit(limitId).withJson(apiRequestBodyAsJson).build()));
    }

    @DELETE
    @Path("{limitId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Remove an exposure limit", operationId = "deleteClientExposureLimit", description = "Needs "
            + "DELETE_CLIENTEXPOSURELIMIT.")
    public String delete(@PathParam("limitId") @Parameter(description = "limitId") final Long limitId) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().deleteClientExposureLimit(limitId).withJson("{}").build()));
    }
}
