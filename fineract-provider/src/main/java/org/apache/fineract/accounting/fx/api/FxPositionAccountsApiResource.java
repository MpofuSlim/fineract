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

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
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
import org.apache.fineract.accounting.fx.FxStore;
import org.apache.fineract.commands.service.CommandWrapperBuilder;
import org.apache.fineract.commands.service.PortfolioCommandSourceWritePlatformService;
import org.apache.fineract.infrastructure.core.exception.InvalidJsonException;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.springframework.stereotype.Component;

@Path("/v1/fxpositionaccounts")
@Component
@Tag(name = "FX Position Accounts", description = "Per currency, the asset or liability GL account a conversion moves that currency in "
        + "and out of. Needed for conversions between accounts whose products keep books.")
@RequiredArgsConstructor
public class FxPositionAccountsApiResource {

    private final PlatformSecurityContext context;
    private final FxStore store;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "List FX position accounts", operationId = "retrieveFxPositionAccounts", description = "Needs READ_FXPOSITION.")
    public String list() {
        this.context.authenticatedUser().validateHasReadPermission("FXPOSITION");
        return this.toApiJsonSerializer.serialize(this.store.positionAccounts());
    }

    @PUT
    @Path("{currencyCode}")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Set a currency's FX position account", operationId = "updateFxPositionAccount", description = "glAccountId. "
            + "Needs UPDATE_FXPOSITION.")
    public String update(@PathParam("currencyCode") @Parameter(description = "currencyCode") final String currencyCode,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        final String currency = FxQueryParams.currency(currencyCode);
        final JsonObject body;
        try {
            body = JsonParser.parseString(apiRequestBodyAsJson == null ? "" : apiRequestBodyAsJson).getAsJsonObject();
        } catch (RuntimeException e) {
            throw new InvalidJsonException();
        }
        body.addProperty("currencyCode", currency);
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().updateFxPositionAccount(currency).withJson(body.toString()).build()));
    }

    @DELETE
    @Path("{currencyCode}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Remove a currency's FX position account", operationId = "deleteFxPositionAccount", description = "Needs "
            + "DELETE_FXPOSITION.")
    public String delete(@PathParam("currencyCode") @Parameter(description = "currencyCode") final String currencyCode) {
        final String currency = FxQueryParams.currency(currencyCode);
        final JsonObject body = new JsonObject();
        body.addProperty("currencyCode", currency);
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().deleteFxPositionAccount(currency).withJson(body.toString()).build()));
    }
}
