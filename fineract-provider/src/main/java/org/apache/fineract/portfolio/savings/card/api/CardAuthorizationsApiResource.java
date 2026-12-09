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
package org.apache.fineract.portfolio.savings.card.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.ws.rs.Consumes;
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
import org.apache.fineract.infrastructure.security.service.OfficeScope;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.creditarrangement.CreditArrangementNotFoundException;
import org.apache.fineract.portfolio.savings.card.CardAuthorizationService;
import org.apache.fineract.portfolio.savings.card.CardStore;
import org.springframework.stereotype.Component;

@Path("/v1/cardauthorizations")
@Component
@Tag(name = "Card Authorizations", description = "Card authorizations on savings accounts: approved with a hold on the amount, or "
        + "declined with a reason (INSUFFICIENT_FUNDS, LIMIT_EXCEEDED, ACCOUNT_BLOCKED, ACCOUNT_NOT_ACTIVE, ACCOUNT_NOT_ELIGIBLE, "
        + "CURRENCY_MISMATCH); a decline is a 200 with decision DECLINED, never an error. A pending authorization is adjusted, reversed, "
        + "expired by the Expire Card Authorizations job after its hold days, or settled. A settlement is posted whatever the balance: "
        + "taking the account past what it may be overdrawn is a technical overdraft. A settlement with no authorization is a force post. "
        + "A card number is never sent or stored: cardRef is the processor's token or the last four digits.")
@RequiredArgsConstructor
public class CardAuthorizationsApiResource {

    private final PlatformSecurityContext context;
    private final CardAuthorizationService service;
    private final CardStore store;
    private final OfficeScope officeScope;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Card authorizations", operationId = "retrieveCardAuthorizations", description = "Newest first; filter by "
            + "savingsId and status (PENDING, DECLINED, SETTLED, REVERSED, EXPIRED); limit up to 500 (default 100). Needs "
            + "READ_CARDAUTHORIZATION. Only accounts of the user's office and the offices under it.")
    public String list(@QueryParam("savingsId") @Parameter(description = "savingsId") final Long savingsId,
            @QueryParam("status") @Parameter(description = "status") final String status,
            @QueryParam("limit") @Parameter(description = "limit") final Integer limit) {
        this.context.authenticatedUser().validateHasReadPermission("CARDAUTHORIZATION");
        return this.toApiJsonSerializer.serialize(this.store.list(savingsId, status == null ? null : status.toUpperCase(Locale.ROOT),
                limit == null ? 100 : limit, this.officeScope.pattern()));
    }

    @GET
    @Path("{authorizationId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "One card authorization and its events", operationId = "retrieveCardAuthorization", description = "Needs "
            + "READ_CARDAUTHORIZATION.")
    public String get(@PathParam("authorizationId") @Parameter(description = "authorizationId") final Long authorizationId) {
        this.context.authenticatedUser().validateHasReadPermission("CARDAUTHORIZATION");
        return this.toApiJsonSerializer.serialize(visible(this.service.view(authorizationId), authorizationId));
    }

    @GET
    @Path("external/{externalRef}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "One card authorization by the processor's reference", operationId = "retrieveCardAuthorizationByExternalRef", description = "Needs READ_CARDAUTHORIZATION.")
    public String getByExternalRef(@PathParam("externalRef") @Parameter(description = "externalRef") final String externalRef) {
        this.context.authenticatedUser().validateHasReadPermission("CARDAUTHORIZATION");
        return this.toApiJsonSerializer.serialize(visible(this.service.viewByExternalRef(externalRef), externalRef));
    }

    @POST
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Authorize, or force-post a settlement", operationId = "authorizeCard", description = "Authorize: savingsId or "
            + "accountNo, externalRef (the processor's, unique: the same request sent again gets the same decision), amount, currencyCode, "
            + "cardRef, merchantName, merchantCategory (4 digits), merchantCountry, holdDays (1-30, default the global configuration "
            + "card-authorization-hold-days), note. Needs CREATE_CARDAUTHORIZATION. ?command=settle with the same fields (no holdDays, "
            + "an optional paymentTypeId) posts a settlement with no authorization. Needs SETTLE_CARDAUTHORIZATION.")
    public String authorize(@QueryParam("command") @Parameter(description = "command") final String command,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        final CommandWrapperBuilder builder = new CommandWrapperBuilder();
        if (command == null || command.isBlank()) {
            builder.authorizeCard();
        } else if ("settle".equals(command)) {
            builder.settleCardAuthorization(null);
        } else {
            throw new UnrecognizedQueryParamException("command", command);
        }
        return this.toApiJsonSerializer
                .serialize(this.commandsSourceWritePlatformService.logCommandSource(builder.withJson(body(apiRequestBodyAsJson)).build()));
    }

    @PUT
    @Path("{authorizationId}")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Adjust a pending authorization", operationId = "adjustCardAuthorization", description = "amount (the new "
            + "total held), note. An increase the account cannot cover is DECLINED and the hold stays as it was. Needs "
            + "UPDATE_CARDAUTHORIZATION.")
    public String adjust(@PathParam("authorizationId") @Parameter(description = "authorizationId") final Long authorizationId,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService.logCommandSource(
                new CommandWrapperBuilder().adjustCardAuthorization(authorizationId).withJson(body(apiRequestBodyAsJson)).build()));
    }

    @POST
    @Path("{authorizationId}")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Settle, reverse or refund", operationId = "commandCardAuthorization", description = "?command=settle: amount "
            + "(default what is held; more or less is fine), paymentTypeId, note; a pending or expired authorization; Needs "
            + "SETTLE_CARDAUTHORIZATION. ?command=reverse: note; a pending one; releases the hold; Needs REVERSE_CARDAUTHORIZATION. "
            + "?command=refund: amount (up to what is settled and not yet refunded), paymentTypeId, note; credits the account; Needs "
            + "REFUND_CARDAUTHORIZATION.")
    public String command(@PathParam("authorizationId") @Parameter(description = "authorizationId") final Long authorizationId,
            @QueryParam("command") @Parameter(description = "command") final String command,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        final CommandWrapperBuilder builder = new CommandWrapperBuilder();
        if ("settle".equals(command)) {
            builder.settleCardAuthorization(authorizationId);
        } else if ("reverse".equals(command)) {
            builder.reverseCardAuthorization(authorizationId);
        } else if ("refund".equals(command)) {
            builder.refundCardAuthorization(authorizationId);
        } else {
            throw new UnrecognizedQueryParamException("command", command);
        }
        return this.toApiJsonSerializer
                .serialize(this.commandsSourceWritePlatformService.logCommandSource(builder.withJson(body(apiRequestBodyAsJson)).build()));
    }

    private static String body(final String json) {
        return json == null || json.isBlank() ? "{}" : json;
    }

    /**
     * The authorization, if its account is in the user's office or one under it; else not found, as if it did not
     * exist.
     */
    private CardAuthorizationService.View visible(final CardAuthorizationService.View view, final Object id) {
        final Long officeId = this.store.account(view.authorization().savingsId()).map(CardStore.Account::officeId).orElse(null);
        if (!this.officeScope.sees(officeId)) {
            throw new CreditArrangementNotFoundException("cardauthorization", id);
        }
        return view;
    }
}
