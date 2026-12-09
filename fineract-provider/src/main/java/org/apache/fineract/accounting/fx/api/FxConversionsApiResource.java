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
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.accounting.fx.FxConversionService;
import org.apache.fineract.accounting.fx.FxNotFoundException;
import org.apache.fineract.accounting.fx.FxStore;
import org.apache.fineract.commands.service.CommandWrapperBuilder;
import org.apache.fineract.commands.service.PortfolioCommandSourceWritePlatformService;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.infrastructure.security.exception.NoAuthorizationException;
import org.apache.fineract.infrastructure.security.service.OfficeScope;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.springframework.stereotype.Component;

@Path("/v1/fxconversions")
@Component
@Tag(name = "FX Conversions", description = "Converting money between two savings accounts in different currencies at the bank's buy or "
        + "sell rate. Give the amount paid (amount) or the amount received (toAmount). What the customer receives is rounded down and "
        + "what they pay for a fixed amount received is rounded up. The spread is what they receive less than at the mid rate.")
@RequiredArgsConstructor
public class FxConversionsApiResource {

    private final PlatformSecurityContext context;
    private final FxStore store;
    private final OfficeScope officeScope;
    private final FxConversionService service;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "List conversions", operationId = "retrieveFxConversions", description = "Newest first; optionally of one "
            + "savings account (either side) and a date range. Only conversions with an account of the user's office or one under "
            + "it. Needs READ_FXCONVERSION.")
    public String list(@QueryParam("savingsId") @Parameter(description = "savingsId") final Long savingsId,
            @QueryParam("fromDate") @Parameter(description = "fromDate, yyyy-MM-dd") final String fromDate,
            @QueryParam("toDate") @Parameter(description = "toDate, yyyy-MM-dd") final String toDate,
            @QueryParam("limit") @Parameter(description = "limit (default 200, at most 1000)") final Integer limit) {
        this.context.authenticatedUser().validateHasReadPermission("FXCONVERSION");
        return this.toApiJsonSerializer.serialize(this.store.conversions(savingsId, FxQueryParams.date("fromDate", fromDate),
                FxQueryParams.date("toDate", toDate), FxQueryParams.limit(limit, 200), this.officeScope.pattern()));
    }

    @GET
    @Path("quote")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Quote a conversion", operationId = "quoteFxConversion", description = "fromCurrency, toCurrency, and amount "
            + "(paid) or toAmount (received). What it would pay at the rate in force now; rateId can be passed to the conversion so it "
            + "is refused if the rate changes first. Needs READ_EXCHANGERATE or CREATE_FXCONVERSION.")
    public String quote(@QueryParam("fromCurrency") @Parameter(description = "fromCurrency") final String fromCurrency,
            @QueryParam("toCurrency") @Parameter(description = "toCurrency") final String toCurrency,
            @QueryParam("amount") @Parameter(description = "amount paid") final String amount,
            @QueryParam("toAmount") @Parameter(description = "amount received") final String toAmount) {
        if (!this.context.authenticatedUser().hasAnyPermission("ALL_FUNCTIONS", "ALL_FUNCTIONS_READ", "READ_EXCHANGERATE",
                "CREATE_FXCONVERSION")) {
            throw new NoAuthorizationException("User has no authority to quote FX conversions");
        }
        return this.toApiJsonSerializer.serialize(this.service.quote(FxQueryParams.currency(fromCurrency),
                FxQueryParams.currency(toCurrency), FxQueryParams.amount("amount", amount), FxQueryParams.amount("toAmount", toAmount)));
    }

    @GET
    @Path("spread")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Spread earned", operationId = "retrieveFxSpread", description = "Per pair and side over a period (default: this "
            + "month to date): conversions, amounts, spread in the currency received and in the base currency. Needs READ_FXCONVERSION.")
    public String spread(@QueryParam("fromDate") @Parameter(description = "fromDate, yyyy-MM-dd") final String fromDate,
            @QueryParam("toDate") @Parameter(description = "toDate, yyyy-MM-dd") final String toDate) {
        this.context.authenticatedUser().validateHasReadPermission("FXCONVERSION");
        final LocalDate today = DateUtils.getBusinessLocalDate();
        final LocalDate to = FxQueryParams.date("toDate", toDate) == null ? today : FxQueryParams.date("toDate", toDate);
        final LocalDate from = FxQueryParams.date("fromDate", fromDate) == null ? to.withDayOfMonth(1)
                : FxQueryParams.date("fromDate", fromDate);
        final Map<String, Object> body = new LinkedHashMap<>();
        body.put("fromDate", from.toString());
        body.put("toDate", to.toString());
        body.put("pairs", this.store.spreadSummary(from, to));
        return this.toApiJsonSerializer.serialize(body);
    }

    @GET
    @Path("{conversionId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Retrieve a conversion", operationId = "retrieveFxConversion", description = "Needs READ_FXCONVERSION.")
    public String one(@PathParam("conversionId") @Parameter(description = "conversionId") final Long conversionId) {
        this.context.authenticatedUser().validateHasReadPermission("FXCONVERSION");
        return this.toApiJsonSerializer.serialize(
                this.store.conversion(conversionId).filter(c -> this.store.conversionOffices(c).stream().anyMatch(this.officeScope::sees))
                        .orElseThrow(() -> new FxNotFoundException("fxconversion", conversionId)));
    }

    @POST
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Convert", operationId = "createFxConversion", description = "fromSavingsId, toSavingsId, amount (paid) or "
            + "toAmount (received), rateId (optional: refuse if the rate in force is no longer this one), note, signedBy (for an "
            + "account with an operating mandate). Converts at the rate in force when it takes effect: a conversion waiting for a "
            + "checker converts at the rate when approved. Needs CREATE_FXCONVERSION.")
    public String create(@Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().createFxConversion().withJson(apiRequestBodyAsJson).build()));
    }
}
