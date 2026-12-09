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
import org.apache.fineract.portfolio.loanaccount.servicing.SecurityCoverService;
import org.springframework.stereotype.Component;

@Path("/v1/loanproducts/{productId}/securitycover")
@Component
@Tag(name = "Loan Product Security Cover", description = "The security cover a product's loans must have to be approved and disbursed.")
@RequiredArgsConstructor
public class LoanProductSecurityCoverApiResource {

    private final PlatformSecurityContext context;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;
    private final SecurityCoverService service;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "The product's security cover rule", operationId = "retrieveLoanProductSecurityCover", description = "rule is "
            + "null when the product has none. Needs READ_LOANSECURITYCOVER.")
    public String get(@PathParam("productId") @Parameter(description = "productId") final Long productId) {
        this.context.authenticatedUser().validateHasReadPermission("LOANSECURITYCOVER");
        return this.toApiJsonSerializer.serialize(this.service.ruleView(productId));
    }

    @PUT
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Set the product's security cover rule", operationId = "updateLoanProductSecurityCover", description = "coverPercent "
            + "(required, above 0 and at most 1000: guarantees and collateral together, as a percent of the principal), "
            + "minGuaranteePercent and minCollateralPercent (optional minimums for each; together at most coverPercent), note. A loan "
            + "short of cover is refused approval and disbursement (403 error.msg.loan.security.cover.short). Needs "
            + "UPDATE_LOANSECURITYCOVER.")
    public String update(@PathParam("productId") @Parameter(description = "productId") final Long productId,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService.logCommandSource(
                new CommandWrapperBuilder().updateLoanSecurityCover(productId).withJson(body(apiRequestBodyAsJson)).build()));
    }

    @DELETE
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Remove the product's security cover rule", operationId = "deleteLoanProductSecurityCover", description = "Needs "
            + "DELETE_LOANSECURITYCOVER.")
    public String delete(@PathParam("productId") @Parameter(description = "productId") final Long productId) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().deleteLoanSecurityCover(productId).withJson("{}").build()));
    }

    private static String body(final String json) {
        return json == null || json.isBlank() ? "{}" : json;
    }
}
