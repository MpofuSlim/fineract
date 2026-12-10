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
package org.apache.fineract.organisation.teller.denomination.api;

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
import lombok.RequiredArgsConstructor;
import org.apache.fineract.commands.service.CommandWrapperBuilder;
import org.apache.fineract.commands.service.PortfolioCommandSourceWritePlatformService;
import org.apache.fineract.infrastructure.core.exception.UnrecognizedQueryParamException;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.apache.fineract.organisation.teller.denomination.service.DenominationRules;
import org.apache.fineract.organisation.teller.denomination.service.DenominationService;
import org.springframework.stereotype.Component;

@Path("/v1")
@Component
@Tag(name = "Cash Denominations", description = "The notes and coins of each currency, and how many of each a till or an office's "
        + "vault holds. A count sets what the till or vault holds, note by note, and records its total against the cash the books say "
        + "it holds. An exchange swaps notes and coins of the same total (a customer's 100 for five 20s) and never touches the "
        + "ledger. A movement records the notes and coins of cash that came in or went out with a deposit, a withdrawal or a "
        + "transfer. Holdings can never fall below nothing. A position shows each denomination held, their total, the cash in the "
        + "books and the part of it not broken down. A user sees the tills and vaults of their own office and the offices under it.")
@RequiredArgsConstructor
public class DenominationsApiResource {

    private final DenominationService service;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;

    @GET
    @Path("denominations")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "List denominations", operationId = "retrieveDenominations", description = "currencyCode (optional). "
            + "Largest first. Needs READ_DENOMINATION.")
    public String denominations(@QueryParam("currencyCode") @Parameter(description = "currencyCode") final String currencyCode) {
        return this.toApiJsonSerializer.serialize(this.service.denominations(currencyCode));
    }

    @POST
    @Path("denominations")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Add a denomination", operationId = "createDenomination", description = "currencyCode, value (what one is "
            + "worth, a plain number such as 20 or 0.50), kind (NOTE or COIN), name (optional, at most 50). One of each value and kind "
            + "per currency. Needs CREATE_DENOMINATION.")
    public String create(@Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().createDenomination().withJson(apiRequestBodyAsJson).build()));
    }

    @PUT
    @Path("denominations/{denominationId}")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Change a denomination", operationId = "updateDenomination", description = "name; active (false: withdrawn, "
            + "no longer taken in, still counted and paid out while held). Needs UPDATE_DENOMINATION.")
    public String update(@PathParam("denominationId") @Parameter(description = "denominationId") final Long denominationId,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().updateDenomination(denominationId).withJson(apiRequestBodyAsJson).build()));
    }

    @DELETE
    @Path("denominations/{denominationId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Delete a denomination", operationId = "deleteDenomination", description = "Only one never held or counted. "
            + "Needs DELETE_DENOMINATION.")
    public String delete(@PathParam("denominationId") @Parameter(description = "denominationId") final Long denominationId) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().deleteDenomination(denominationId).withJson("{}").build()));
    }

    @GET
    @Path("cashdenominations/tills/{cashierId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "A till's notes and coins", operationId = "retrieveTillDenominations", description = "cashierId is the till "
            + "allocation. currencyCode (optional). Per currency: each denomination held, the total, the till's cash in the books, the "
            + "part not broken down, and the last count. Needs READ_CASHDENOMINATION.")
    public String till(@PathParam("cashierId") @Parameter(description = "cashierId") final Long cashierId,
            @QueryParam("currencyCode") @Parameter(description = "currencyCode") final String currencyCode) {
        return this.toApiJsonSerializer.serialize(this.service.position(DenominationRules.TILL, cashierId, currencyCode));
    }

    @GET
    @Path("cashdenominations/vaults/{officeId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "A vault's notes and coins", operationId = "retrieveVaultDenominations", description = "As for a till; the "
            + "vault's cash is the balance of the account mapped to cash at main vault (none when unmapped). Needs "
            + "READ_CASHDENOMINATION.")
    public String vault(@PathParam("officeId") @Parameter(description = "officeId") final Long officeId,
            @QueryParam("currencyCode") @Parameter(description = "currencyCode") final String currencyCode) {
        return this.toApiJsonSerializer.serialize(this.service.position(DenominationRules.VAULT, officeId, currencyCode));
    }

    @GET
    @Path("cashdenominations/tills/{cashierId}/events")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "A till's counts, exchanges and movements", operationId = "retrieveTillDenominationEvents", description = "Newest "
            + "first, at most 200; currencyCode (optional). Quantities are positive for what came in, negative for what went out; a "
            + "count lists what was counted. Needs READ_CASHDENOMINATION.")
    public String tillEvents(@PathParam("cashierId") @Parameter(description = "cashierId") final Long cashierId,
            @QueryParam("currencyCode") @Parameter(description = "currencyCode") final String currencyCode) {
        return this.toApiJsonSerializer.serialize(this.service.events(DenominationRules.TILL, cashierId, currencyCode));
    }

    @GET
    @Path("cashdenominations/vaults/{officeId}/events")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "A vault's counts, exchanges and movements", operationId = "retrieveVaultDenominationEvents", description = "As "
            + "for a till. Needs READ_CASHDENOMINATION.")
    public String vaultEvents(@PathParam("officeId") @Parameter(description = "officeId") final Long officeId,
            @QueryParam("currencyCode") @Parameter(description = "currencyCode") final String currencyCode) {
        return this.toApiJsonSerializer.serialize(this.service.events(DenominationRules.VAULT, officeId, currencyCode));
    }

    @POST
    @Path("cashdenominations/tills/{cashierId}")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Count, exchange or move a till's notes and coins", operationId = "tillDenominationCommand", description = "command="
            + "count: {currencyCode, counts [{denominationId, quantity}], note}; sets every denomination of the currency (one not named "
            + "is none) and answers the total, the cash in the books and the difference. command=exchange: {currencyCode, received "
            + "[...], paidOut [...], reference, note}; the two sides are of equal total and share no denomination, and the till must "
            + "hold what it pays out. command=move: {currencyCode, direction (IN or OUT), quantities [...], reference, note}. "
            + "Quantities are whole numbers. Needs COUNT_TILLDENOMINATION, EXCHANGE_TILLDENOMINATION or MOVE_TILLDENOMINATION.")
    public String tillCommand(@PathParam("cashierId") @Parameter(description = "cashierId") final Long cashierId,
            @QueryParam("command") @Parameter(description = "count, exchange or move") final String command,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return command("TILLDENOMINATION", "tills", cashierId, command, apiRequestBodyAsJson);
    }

    @POST
    @Path("cashdenominations/vaults/{officeId}")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Count, exchange or move a vault's notes and coins", operationId = "vaultDenominationCommand", description = "As "
            + "for a till. Needs COUNT_VAULTDENOMINATION, EXCHANGE_VAULTDENOMINATION or MOVE_VAULTDENOMINATION.")
    public String vaultCommand(@PathParam("officeId") @Parameter(description = "officeId") final Long officeId,
            @QueryParam("command") @Parameter(description = "count, exchange or move") final String command,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return command("VAULTDENOMINATION", "vaults", officeId, command, apiRequestBodyAsJson);
    }

    private String command(final String entity, final String path, final Long holderId, final String command, final String json) {
        final String action = command == null ? "" : command.toUpperCase(Locale.ROOT);
        if (!"COUNT".equals(action) && !"EXCHANGE".equals(action) && !"MOVE".equals(action)) {
            throw new UnrecognizedQueryParamException("command", command);
        }
        final String href = "/cashdenominations/" + path + "/" + holderId + "?command=" + action.toLowerCase(Locale.ROOT);
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService.logCommandSource(new CommandWrapperBuilder()
                .cashDenominationCommand(entity, holderId, action, href).withJson(json == null || json.isBlank() ? "{}" : json).build()));
    }
}
