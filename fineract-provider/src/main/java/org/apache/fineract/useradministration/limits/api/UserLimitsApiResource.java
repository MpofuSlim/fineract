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
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import java.util.Locale;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.commands.service.CommandWrapperBuilder;
import org.apache.fineract.commands.service.PortfolioCommandSourceWritePlatformService;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.useradministration.limits.LimitNotFoundException;
import org.apache.fineract.useradministration.limits.LimitStore;
import org.apache.fineract.useradministration.limits.LimitType;
import org.springframework.stereotype.Component;

@Path("/v1/userlimits")
@Component
@Tag(name = "User Limits", description = "The most a user may post in one go, per kind of posting and currency, set on a role or on a "
        + "user. A user's own limit wins; otherwise the highest any of their roles sets; no limit when neither sets one. A posting "
        + "above the limit of whoever makes it take effect waits for a checker whose limit covers it (as under maker-checker), or is "
        + "refused when it cannot wait. A checker approves only within their own limit. Nobody sets a limit that binds themselves.")
@RequiredArgsConstructor
public class UserLimitsApiResource {

    private final PlatformSecurityContext context;
    private final LimitStore store;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "List limits", operationId = "retrieveUserLimits", description = "Filters: scope (ROLE or USER) with scopeId, "
            + "limitType, currencyCode. Needs READ_USERLIMIT.")
    public String list(@QueryParam("scope") @Parameter(description = "ROLE or USER") final String scope,
            @QueryParam("scopeId") @Parameter(description = "scopeId") final Long scopeId,
            @QueryParam("limitType") @Parameter(description = "limitType") final String limitType,
            @QueryParam("currencyCode") @Parameter(description = "currencyCode") final String currencyCode) {
        this.context.authenticatedUser().validateHasReadPermission("USERLIMIT");
        return this.toApiJsonSerializer.serialize(this.store.limits(upper(scope), scopeId, upper(limitType), upper(currencyCode)));
    }

    @GET
    @Path("template")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "The kinds of posting a limit can bound", operationId = "retrieveUserLimitTemplate", description = "Needs "
            + "READ_USERLIMIT.")
    public String template() {
        this.context.authenticatedUser().validateHasReadPermission("USERLIMIT");
        return this.toApiJsonSerializer.serialize(Map.of("limitTypes", LimitType.CODES, "scopes", java.util.List.of("ROLE", "USER")));
    }

    @GET
    @Path("{limitId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Retrieve a limit", operationId = "retrieveUserLimit", description = "Needs READ_USERLIMIT.")
    public String one(@PathParam("limitId") @Parameter(description = "limitId") final Long limitId) {
        this.context.authenticatedUser().validateHasReadPermission("USERLIMIT");
        return this.toApiJsonSerializer
                .serialize(this.store.limit(limitId).orElseThrow(() -> new LimitNotFoundException("userlimit", limitId)));
    }

    @POST
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Set a limit", operationId = "createUserLimit", description = "scope (ROLE with roleId, or USER with userId), "
            + "limitType (DEPOSIT, WITHDRAWAL, TRANSFER, LOAN_APPROVAL, LOAN_DISBURSEMENT, LOAN_REPAYMENT, LOAN_WRITE_OFF, "
            + "JOURNAL_ENTRY), currencyCode, maxAmount (0 or more; 0 means nothing without a checker). One per scope, kind and "
            + "currency. Needs CREATE_USERLIMIT.")
    public String create(@Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().createUserLimit().withJson(apiRequestBodyAsJson).build()));
    }

    @PUT
    @Path("{limitId}")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Change a limit", operationId = "updateUserLimit", description = "maxAmount. Needs UPDATE_USERLIMIT.")
    public String update(@PathParam("limitId") @Parameter(description = "limitId") final Long limitId,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().updateUserLimit(limitId).withJson(apiRequestBodyAsJson).build()));
    }

    @DELETE
    @Path("{limitId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Remove a limit", operationId = "deleteUserLimit", description = "Needs DELETE_USERLIMIT.")
    public String delete(@PathParam("limitId") @Parameter(description = "limitId") final Long limitId) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().deleteUserLimit(limitId).withJson("{}").build()));
    }

    private static String upper(final String value) {
        return value == null || value.isBlank() ? null : value.trim().toUpperCase(Locale.ROOT);
    }
}
