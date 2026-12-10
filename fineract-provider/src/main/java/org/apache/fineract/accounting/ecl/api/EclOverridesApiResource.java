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
package org.apache.fineract.accounting.ecl.api;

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
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.accounting.ecl.service.EclStore;
import org.apache.fineract.commands.service.CommandWrapperBuilder;
import org.apache.fineract.commands.service.PortfolioCommandSourceWritePlatformService;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.infrastructure.security.service.OfficeScope;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.springframework.stereotype.Component;

@Path("/v1/ecloverrides")
@Component
@Tag(name = "Expected Credit Loss Stage Overrides", description = "A credit officer's judgement that a loan's credit risk has "
        + "increased (stage 2) or that it is credit-impaired (stage 3) though its arrears do not show it. An override only ever puts a "
        + "loan in a worse stage than its arrears give, and lasts until it is removed or until its untilDate.")
@RequiredArgsConstructor
public class EclOverridesApiResource {

    private final PlatformSecurityContext context;
    private final EclStore store;
    private final OfficeScope officeScope;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "List overrides", operationId = "retrieveEclOverrides", description = "Newest first (at most 500), optionally of "
            + "one loan, and only those in force with active=true. Loans in the user's offices. Needs READ_ECL.")
    public String retrieveAll(@QueryParam("loanId") @Parameter(description = "loanId") final Long loanId,
            @QueryParam("active") @Parameter(description = "true: only overrides in force") final Boolean active) {
        this.context.authenticatedUser().validateHasReadPermission("ECL");
        return this.toApiJsonSerializer.serialize(
                this.store.overrides(this.officeScope.pattern(), loanId, Boolean.TRUE.equals(active), DateUtils.getBusinessLocalDate()));
    }

    @POST
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Override a loan's stage", operationId = "createEclOverride", description = "loanId, stage (2 or 3), reason (at "
            + "most 500), untilDate (optional, with dateFormat and locale; not in the past). Needs CREATE_ECLOVERRIDE.")
    public String create(@Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().createEclOverride().withJson(apiRequestBodyAsJson).build()));
    }

    @DELETE
    @Path("{overrideId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Remove an override", operationId = "deleteEclOverride", description = "It stays on record as removed. Needs "
            + "DELETE_ECLOVERRIDE.")
    public String delete(@PathParam("overrideId") @Parameter(description = "overrideId") final Long overrideId) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().deleteEclOverride(overrideId).withJson("{}").build()));
    }
}
