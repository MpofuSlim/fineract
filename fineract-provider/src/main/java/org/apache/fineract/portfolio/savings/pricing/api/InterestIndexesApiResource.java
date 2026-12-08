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
package org.apache.fineract.portfolio.savings.pricing.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.commands.service.CommandWrapperBuilder;
import org.apache.fineract.commands.service.PortfolioCommandSourceWritePlatformService;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.savings.pricing.InterestIndexService;
import org.springframework.stereotype.Component;

@Path("/v1/interestindexes")
@Component
@Tag(name = "Interest Indexes", description = "Reference rates (a policy rate, an interbank rate) with dated values, which INDEXED "
        + "savings rate plans follow. A value takes effect on its date, today or later, and is kept once in force.")
@RequiredArgsConstructor
public class InterestIndexesApiResource {

    private final PlatformSecurityContext context;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;
    private final InterestIndexService service;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Every interest index", operationId = "retrieveInterestIndexes", description = "With the value in force today, "
            + "the next value and how many rate plans follow it. Needs READ_INTERESTINDEX.")
    public String list() {
        this.context.authenticatedUser().validateHasReadPermission("INTERESTINDEX");
        return this.toApiJsonSerializer.serialize(this.service.indexes());
    }

    @GET
    @Path("{indexId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "One interest index and every value", operationId = "retrieveInterestIndex", description = "Needs "
            + "READ_INTERESTINDEX.")
    public String get(@PathParam("indexId") @Parameter(description = "indexId") final Long indexId) {
        this.context.authenticatedUser().validateHasReadPermission("INTERESTINDEX");
        return this.toApiJsonSerializer.serialize(this.service.index(indexId));
    }

    @POST
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Create an interest index", operationId = "createInterestIndex", description = "code (2 to 32 letters, digits "
            + "or _), name, description. Needs CREATE_INTERESTINDEX.")
    public String create(@Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return this.toApiJsonSerializer
                .serialize(this.commandsSourceWritePlatformService.logCommandSource(new CommandWrapperBuilder().createInterestIndex()
                        .withJson(apiRequestBodyAsJson == null || apiRequestBodyAsJson.isBlank() ? "{}" : apiRequestBodyAsJson).build()));
    }

    @POST
    @Path("{indexId}/values")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Add a dated value", operationId = "createInterestIndexValue", description = "effectiveFrom (today or later, "
            + "default today), value (a yearly percent, -100 to 100), note. Needs CREATE_INTERESTINDEXVALUE.")
    public String addValue(@PathParam("indexId") @Parameter(description = "indexId") final Long indexId,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return this.toApiJsonSerializer.serialize(
                this.commandsSourceWritePlatformService.logCommandSource(new CommandWrapperBuilder().createInterestIndexValue(indexId)
                        .withJson(apiRequestBodyAsJson == null || apiRequestBodyAsJson.isBlank() ? "{}" : apiRequestBodyAsJson).build()));
    }

    @DELETE
    @Path("{indexId}/values/{valueId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Delete a value not yet in force", operationId = "deleteInterestIndexValue", description = "Needs "
            + "DELETE_INTERESTINDEXVALUE.")
    public String deleteValue(@PathParam("indexId") @Parameter(description = "indexId") final Long indexId,
            @PathParam("valueId") @Parameter(description = "valueId") final Long valueId) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().deleteInterestIndexValue(indexId, valueId).withJson("{}").build()));
    }
}
