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
package org.apache.fineract.portfolio.savings.card.register;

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
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.commands.service.CommandWrapperBuilder;
import org.apache.fineract.commands.service.PortfolioCommandSourceWritePlatformService;
import org.apache.fineract.infrastructure.core.exception.UnrecognizedQueryParamException;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.springframework.stereotype.Component;

@Path("/v1/cards")
@Component
@Tag(name = "Card Register", description = "The cards on a savings account. A card is the card processor's token for it (cardRef), "
        + "with the masked number the processor prints; the full card number is never stored or accepted. A card is ACTIVE, BLOCKED "
        + "(temporarily, and can be unblocked), LOST or STOLEN (final), REPLACED or CLOSED; an active card past its expiry month reads "
        + "EXPIRED. Replacing a card issues a new one on the same account, which stays open, and links the two. Card authorizations "
        + "on a card the register knows are declined while it is not active (CARD_BLOCKED, CARD_LOST, CARD_STOLEN, CARD_REPLACED, "
        + "CARD_CLOSED, CARD_EXPIRED) or when it is on another account (CARD_NOT_ON_ACCOUNT).")
@RequiredArgsConstructor
public class CardRegisterApiResource {

    private static final Map<String, String> COMMANDS = Map.of("block", "BLOCK", "unblock", "UNBLOCK", "reportlost", "REPORTLOST",
            "replace", "REPLACE", "close", "CLOSE");

    private final CardRegisterService service;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "List cards", operationId = "retrieveCards", description = "Newest first, on accounts in the user's office or "
            + "under it; by savingsId, clientId and status (ACTIVE, BLOCKED, LOST, STOLEN, REPLACED, CLOSED). Needs READ_CARD.")
    public String list(@QueryParam("savingsId") @Parameter(description = "savingsId") final Long savingsId,
            @QueryParam("clientId") @Parameter(description = "clientId") final Long clientId,
            @QueryParam("status") @Parameter(description = "status") final String status) {
        final String wanted = status == null || status.isBlank() ? null : status.trim().toUpperCase(Locale.ROOT);
        if (wanted != null && !CardRules.STATUSES.contains(wanted)) {
            throw new UnrecognizedQueryParamException("status", status);
        }
        return this.toApiJsonSerializer.serialize(this.service.list(savingsId, clientId, wanted));
    }

    @GET
    @Path("{cardId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Retrieve a card", operationId = "retrieveCard", description = "With its history. Needs READ_CARD.")
    public String one(@PathParam("cardId") @Parameter(description = "cardId") final Long cardId) {
        return this.toApiJsonSerializer.serialize(this.service.one(cardId));
    }

    @POST
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Register a card", operationId = "createCard", description = "savingsId (an active savings account), cardRef "
            + "(the processor's token, unique), maskedPan (optional; at most the first six and last four digits), cardType (DEBIT or "
            + "PREPAID, default DEBIT), expiryMonth (yyyy-MM), holderName, note. Needs CREATE_CARD.")
    public String create(@Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService.logCommandSource(
                new CommandWrapperBuilder().cardCommand("CARD", "CREATE", null, "/cards").withJson(apiRequestBodyAsJson).build()));
    }

    @POST
    @Path("{cardId}")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Block, unblock, report lost, replace or close a card", operationId = "cardCommand", description = "command=block "
            + "{reason}: an active card (BLOCK_CARD). command=unblock {reason}: a blocked one (UNBLOCK_CARD). command=reportlost "
            + "{lostOrStolen: LOST or STOLEN, reason}: an active or blocked card, final (REPORTLOST_CARD). command=replace {cardRef, "
            + "maskedPan, expiryMonth, holderName, reason}: a new card on the same account; the old one reads REPLACED unless it was "
            + "lost or stolen (REPLACE_CARD). command=close {reason}: an active or blocked card (CLOSE_CARD).")
    public String command(@PathParam("cardId") @Parameter(description = "cardId") final Long cardId,
            @QueryParam("command") @Parameter(description = "block, unblock, reportlost, replace or close") final String command,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        final String action = command == null ? "" : command.trim().toLowerCase(Locale.ROOT);
        if (!COMMANDS.containsKey(action)) {
            throw new UnrecognizedQueryParamException("command", command);
        }
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService.logCommandSource(
                new CommandWrapperBuilder().cardCommand("CARD", COMMANDS.get(action), cardId, "/cards/" + cardId + "?command=" + action)
                        .withJson(apiRequestBodyAsJson).build()));
    }
}
