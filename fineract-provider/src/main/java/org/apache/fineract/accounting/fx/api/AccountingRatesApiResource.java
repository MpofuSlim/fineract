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
import java.util.LinkedHashMap;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.accounting.fx.FxSettings;
import org.apache.fineract.accounting.fx.FxStore;
import org.apache.fineract.commands.service.CommandWrapperBuilder;
import org.apache.fineract.commands.service.PortfolioCommandSourceWritePlatformService;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.springframework.stereotype.Component;

@Path("/v1/accountingrates")
@Component
@Tag(name = "Accounting Rates", description = "What the books translate a currency into the base currency at: 1 unit of the currency "
        + "= rate units of the base currency, from a date until the next rate. Append-only, never in a closed period. The base "
        + "currency is the global configuration accounting-base-currency.")
@RequiredArgsConstructor
public class AccountingRatesApiResource {

    private final PlatformSecurityContext context;
    private final FxStore store;
    private final FxSettings settings;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "List accounting rates", operationId = "retrieveAccountingRates", description = "baseCurrency and the rates, "
            + "newest first per currency. Needs READ_ACCOUNTINGRATE.")
    public String list(@QueryParam("currencyCode") @Parameter(description = "currencyCode") final String currency,
            @QueryParam("limit") @Parameter(description = "limit (default 500, at most 2000)") final Integer limit) {
        this.context.authenticatedUser().validateHasReadPermission("ACCOUNTINGRATE");
        final Map<String, Object> body = new LinkedHashMap<>();
        body.put("baseCurrency", this.settings.baseCurrency().orElse(null));
        body.put("rates", this.store.accountingRates(FxQueryParams.currency(currency), FxQueryParams.limit(limit, 500)));
        return this.toApiJsonSerializer.serialize(body);
    }

    @POST
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Add an accounting rate", operationId = "createAccountingRate", description = "currencyCode, rateDate "
            + "(yyyy-MM-dd, or dateFormat + locale), rate. After the currency's latest rate and the latest closure. Needs "
            + "CREATE_ACCOUNTINGRATE.")
    public String create(@Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().createAccountingRate().withJson(apiRequestBodyAsJson).build()));
    }
}
