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
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.accounting.fx.FxStore;
import org.apache.fineract.commands.service.CommandWrapperBuilder;
import org.apache.fineract.commands.service.PortfolioCommandSourceWritePlatformService;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.springframework.stereotype.Component;

@Path("/v1/exchangerates")
@Component
@Tag(name = "Exchange Rates", description = "What the bank buys and sells a currency at. A rate is quoted base to quote: 1 base = rate "
        + "quote, each pair one way only. Converting base into quote, the bank buys the base at buyRate; converting quote into base, it "
        + "sells the base at sellRate. A rate takes effect at a moment, now or later, after the pair's latest; it is never changed "
        + "or removed.")
@RequiredArgsConstructor
public class ExchangeRatesApiResource {

    private final PlatformSecurityContext context;
    private final FxStore store;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "List exchange rates", operationId = "retrieveExchangeRates", description = "Newest first, optionally for one "
            + "pair. Needs READ_EXCHANGERATE.")
    public String list(@QueryParam("baseCurrency") @Parameter(description = "baseCurrency") final String base,
            @QueryParam("quoteCurrency") @Parameter(description = "quoteCurrency") final String quote,
            @QueryParam("limit") @Parameter(description = "limit (default 200, at most 1000)") final Integer limit) {
        this.context.authenticatedUser().validateHasReadPermission("EXCHANGERATE");
        return this.toApiJsonSerializer.serialize(
                this.store.exchangeRates(FxQueryParams.currency(base), FxQueryParams.currency(quote), FxQueryParams.limit(limit, 200)));
    }

    @GET
    @Path("current")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "The rates in force now", operationId = "retrieveCurrentExchangeRates", description = "One per pair. Needs "
            + "READ_EXCHANGERATE.")
    public String current() {
        this.context.authenticatedUser().validateHasReadPermission("EXCHANGERATE");
        return this.toApiJsonSerializer.serialize(this.store.currentRates(java.time.LocalDateTime.now(java.time.ZoneOffset.UTC)));
    }

    @POST
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Add an exchange rate", operationId = "createExchangeRate", description = "baseCurrency, quoteCurrency, buyRate, "
            + "sellRate, midRate (optional: halfway), effectiveAt (optional, ISO-8601, UTC when no offset: now), source (optional). "
            + "buyRate <= midRate <= sellRate. Needs CREATE_EXCHANGERATE.")
    public String create(@Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().createExchangeRate().withJson(apiRequestBodyAsJson).build()));
    }
}
