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
package org.apache.fineract.portfolio.loanaccount.servicing.api;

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
import org.apache.fineract.commands.service.CommandWrapperBuilder;
import org.apache.fineract.commands.service.PortfolioCommandSourceWritePlatformService;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.loanaccount.servicing.LoanCostCapService;
import org.springframework.stereotype.Component;

@Path("/v1/loanproducts/{productId}/costcap")
@Component
@Tag(name = "Loan Product Cost Cap", description = "A cap on what a product's loans may cost their borrowers: interest, fees and "
        + "penalties together, as a percent of the principal.")
@RequiredArgsConstructor
public class LoanProductCostCapApiResource {

    private final PlatformSecurityContext context;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;
    private final LoanCostCapService service;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "The product's cost cap", operationId = "retrieveLoanProductCostCap", description = "cap is null when the product "
            + "has none. Needs READ_LOANCOSTCAP.")
    public String get(@PathParam("productId") @Parameter(description = "productId") final Long productId) {
        this.context.authenticatedUser().validateHasReadPermission("LOANCOSTCAP");
        return this.toApiJsonSerializer.serialize(this.service.capView(productId));
    }

    @PUT
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Set the product's cost cap", operationId = "updateLoanProductCostCap", description = "capPercent (required, above "
            + "0 and at most 1000), note. A loan past the cap is refused approval and disbursement, a charge that takes a loan past it is "
            + "refused (403 error.msg.loan.cost.cap.exceeded), and overdue penalties stop once a loan reaches it. Needs "
            + "UPDATE_LOANCOSTCAP.")
    public String update(@PathParam("productId") @Parameter(description = "productId") final Long productId,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().updateLoanCostCap(productId).withJson(body(apiRequestBodyAsJson)).build()));
    }

    @DELETE
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Remove the product's cost cap", operationId = "deleteLoanProductCostCap", description = "Needs "
            + "DELETE_LOANCOSTCAP.")
    public String delete(@PathParam("productId") @Parameter(description = "productId") final Long productId) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().deleteLoanCostCap(productId).withJson("{}").build()));
    }

    private static String body(final String json) {
        return json == null || json.isBlank() ? "{}" : json;
    }
}
