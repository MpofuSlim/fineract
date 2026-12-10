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
import org.apache.fineract.accounting.fx.FxDealService;
import org.apache.fineract.accounting.fx.FxDealStore;
import org.apache.fineract.commands.service.CommandWrapperBuilder;
import org.apache.fineract.commands.service.PortfolioCommandSourceWritePlatformService;
import org.apache.fineract.infrastructure.core.exception.UnrecognizedQueryParamException;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.springframework.stereotype.Component;

@Path("/v1/fxdeals")
@Component
@Tag(name = "Forex Deals", description = "The treasury's forex deals: buying one currency from a counterparty and selling it another, "
        + "at an agreed rate, for value on a date. A dealer captures the ticket, someone else verifies it, and it settles on or after "
        + "its value date through each currency's FX position account. Counterparties are the money market's.")
@RequiredArgsConstructor
public class FxDealsApiResource {

    private static final Set<String> STATUSES = Set.of(FxDealRules.CAPTURED, FxDealRules.VERIFIED, FxDealRules.SETTLED,
            FxDealRules.CANCELLED);
    private static final Set<String> COMMANDS = Set.of("verify", "settle", "cancel");

    private final FxDealService service;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "List forex deals", operationId = "retrieveFxDeals", description = "Newest first, booked in the user's office or "
            + "under it; optionally by status, counterparty, a currency on either side, and value date range. Needs READ_FXDEAL.")
    public String list(@QueryParam("status") @Parameter(description = "CAPTURED, VERIFIED, SETTLED or CANCELLED") final String status,
            @QueryParam("counterpartyId") @Parameter(description = "counterpartyId") final Long counterpartyId,
            @QueryParam("currencyCode") @Parameter(description = "currencyCode") final String currencyCode,
            @QueryParam("valueDateFrom") @Parameter(description = "valueDateFrom, yyyy-MM-dd") final String valueDateFrom,
            @QueryParam("valueDateTo") @Parameter(description = "valueDateTo, yyyy-MM-dd") final String valueDateTo,
            @QueryParam("limit") @Parameter(description = "limit (default 200, at most 1000)") final Integer limit) {
        final String wanted = status == null || status.isBlank() ? null : status.trim().toUpperCase(Locale.ROOT);
        if (wanted != null && !STATUSES.contains(wanted)) {
            throw new UnrecognizedQueryParamException("status", status);
        }
        final String currency = currencyCode == null || currencyCode.isBlank() ? null : FxQueryParams.currency(currencyCode);
        return this.toApiJsonSerializer
                .serialize(
                        this.service.list(
                                new FxDealStore.DealFilter(wanted, counterpartyId, currency,
                                        FxQueryParams.date("valueDateFrom", valueDateFrom), FxQueryParams.date("valueDateTo", valueDateTo)),
                                FxQueryParams.limit(limit, 200)));
    }

    @GET
    @Path("positions")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Open forex positions", operationId = "retrieveFxDealPositions", description = "What deals captured or verified "
            + "and not yet settled will receive and pay, per currency and per value date. Needs READ_FXDEAL.")
    public String positions() {
        return this.toApiJsonSerializer.serialize(this.service.positions());
    }

    @GET
    @Path("{dealId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Retrieve a forex deal", operationId = "retrieveFxDeal", description = "Needs READ_FXDEAL.")
    public String one(@PathParam("dealId") @Parameter(description = "dealId") final Long dealId) {
        return this.toApiJsonSerializer.serialize(this.service.one(dealId));
    }

    @POST
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Capture a forex deal", operationId = "createFxDeal", description = "counterpartyId, officeId (default the user's), "
            + "dealType (SPOT: value date at most 2 days after the trade; FORWARD: later), boughtCurrency, soldCurrency, boughtAmount or "
            + "soldAmount, rate (quoted like the bank's rate for the pair: 1 base = rate quote), tradeDate (default today), valueDate, "
            + "receiveAccountId and payAccountId (asset GL accounts: where the bought currency arrives and the sold currency leaves), "
            + "offMarketReason (needed when the rate is beyond the tolerance from the mid rate), note, locale, dateFormat. "
            + "Needs CREATE_FXDEAL.")
    public String create(@Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().createFxDeal().withJson(apiRequestBodyAsJson).build()));
    }

    @POST
    @Path("{dealId}")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Verify, settle or cancel a forex deal", operationId = "fxDealCommand", description = "command=verify: someone "
            + "other than the dealer (VERIFY_FXDEAL). command=settle: a verified deal, on or after its value date (SETTLE_FXDEAL). "
            + "command=cancel: a deal not yet settled, body {reason} (CANCEL_FXDEAL).")
    public String command(@PathParam("dealId") @Parameter(description = "dealId") final Long dealId,
            @QueryParam("command") @Parameter(description = "verify, settle or cancel") final String command,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        final String action = command == null ? "" : command.trim().toLowerCase(Locale.ROOT);
        if (!COMMANDS.contains(action)) {
            throw new UnrecognizedQueryParamException("command", command);
        }
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService.logCommandSource(
                new CommandWrapperBuilder().fxDealCommand(dealId, action.toUpperCase(Locale.ROOT)).withJson(apiRequestBodyAsJson).build()));
    }
}
