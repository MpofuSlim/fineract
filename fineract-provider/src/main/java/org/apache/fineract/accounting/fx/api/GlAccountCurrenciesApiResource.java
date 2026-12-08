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
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.accounting.fx.FxRateService;
import org.apache.fineract.accounting.fx.FxStore;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.springframework.stereotype.Component;

@Path("/v1/glaccountcurrencies")
@Component
@Tag(name = "GL Account Currency", description = "Binding a detail GL account to one currency.")
@RequiredArgsConstructor
public class GlAccountCurrenciesApiResource {

    private final PlatformSecurityContext context;
    private final FxStore store;
    private final FxRateService rates;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "GL accounts bound to a currency", operationId = "retrieveGlAccountCurrencies", description = "Needs "
            + "READ_GLACCOUNT.")
    public String list() {
        this.context.authenticatedUser().validateHasReadPermission("GLACCOUNT");
        return this.toApiJsonSerializer.serialize(this.store.glsWithCurrency());
    }

    @GET
    @Path("conflicts")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Bound GL accounts mapped to products in another currency", operationId = "retrieveGlAccountCurrencyConflicts", description = "Postings from those products to them will be refused: remap the product or unbind the account. Needs "
            + "READ_GLACCOUNT.")
    public String conflicts() {
        this.context.authenticatedUser().validateHasReadPermission("GLACCOUNT");
        return this.toApiJsonSerializer.serialize(this.rates.currencyConflicts());
    }
}
