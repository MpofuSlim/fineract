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
package org.apache.fineract.accounting.fx.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import java.util.Locale;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.accounting.fx.FxDealRules;
import org.apache.fineract.accounting.fx.FxRateOverrideService;
import org.apache.fineract.commands.service.CommandWrapperBuilder;
import org.apache.fineract.commands.service.PortfolioCommandSourceWritePlatformService;
import org.apache.fineract.infrastructure.core.exception.UnrecognizedQueryParamException;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.springframework.stereotype.Component;

@Path("/v1/fxrateoverrides")
@Component
@Tag(name = "FX Rate Overrides", description = "A conversion at a rate given by hand rather than the bank's rate in force: asked for with "
        + "a reason, and made only when someone else approves it, on the day it was asked for. The rate may be at most the tolerance "
        + "(global configuration fx-rate-override-max-deviation-percent, when enabled) from the bank's buy or sell rate.")
@RequiredArgsConstructor
public class FxRateOverridesApiResource {

    private static final Set<String> STATUSES = Set.of(FxDealRules.PENDING, FxDealRules.APPROVED, FxDealRules.REJECTED);
    private static final Set<String> COMMANDS = Set.of("approve", "reject");

    private final FxRateOverrideService service;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "List rate overrides", operationId = "retrieveFxRateOverrides", description = "Newest first, of accounts in the "
            + "user's office or under it; optionally by status (PENDING, APPROVED, REJECTED). Needs READ_FXRATEOVERRIDE.")
    public String list(@QueryParam("status") @Parameter(description = "status") final String status,
            @QueryParam("limit") @Parameter(description = "limit (default 200, at most 1000)") final Integer limit) {
        final String wanted = status == null || status.isBlank() ? null : status.trim().toUpperCase(Locale.ROOT);
        if (wanted != null && !STATUSES.contains(wanted)) {
            throw new UnrecognizedQueryParamException("status", status);
        }
        return this.toApiJsonSerializer.serialize(this.service.list(wanted, FxQueryParams.limit(limit, 200)));
    }

    @GET
    @Path("{overrideId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Retrieve a rate override", operationId = "retrieveFxRateOverride", description = "Needs READ_FXRATEOVERRIDE.")
    public String one(@PathParam("overrideId") @Parameter(description = "overrideId") final Long overrideId) {
        return this.toApiJsonSerializer.serialize(this.service.one(overrideId));
    }

    @POST
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Ask for a conversion at a rate", operationId = "createFxRateOverride", description = "fromSavingsId, toSavingsId, "
            + "amount (paid) or toAmount (received), rate (quoted like the bank's rate for the pair: 1 base = rate quote), reason, note, "
            + "signedBy (for an account with an operating mandate). Nothing moves: the answer is what it would pay, and the rate's "
            + "distance from the bank's rate. Needs CREATE_FXRATEOVERRIDE.")
    public String create(@Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().createFxRateOverride().withJson(apiRequestBodyAsJson).build()));
    }

    @POST
    @Path("{overrideId}")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Approve or reject a rate override", operationId = "decideFxRateOverride", description = "command=approve makes "
            + "the conversion at the rate asked for: by someone other than who asked, the day it was asked for, and only while the rate "
            + "is still within the tolerance of the bank's rate in force (APPROVE_FXRATEOVERRIDE). command=reject turns it down or "
            + "withdraws it, with a note saying why (REJECT_FXRATEOVERRIDE). Body: {note}.")
    public String decide(@PathParam("overrideId") @Parameter(description = "overrideId") final Long overrideId,
            @QueryParam("command") @Parameter(description = "approve or reject") final String command,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        final String action = command == null ? "" : command.trim().toLowerCase(Locale.ROOT);
        if (!COMMANDS.contains(action)) {
            throw new UnrecognizedQueryParamException("command", command);
        }
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService.logCommandSource(new CommandWrapperBuilder()
                .fxRateOverrideCommand(overrideId, action.toUpperCase(Locale.ROOT)).withJson(apiRequestBodyAsJson).build()));
    }
}
