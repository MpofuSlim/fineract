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
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.commands.service.PortfolioCommandSourceWritePlatformService;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.loanaccount.servicing.LoanCostCapService;
import org.apache.fineract.portfolio.loanaccount.servicing.LoanServicingAccess;
import org.springframework.stereotype.Component;

@Path("/v1/loans/{loanId}/costcap")
@Component
@Tag(name = "Loan Cost Cap", description = "What a loan charges its borrower against its product's cost cap.")
@RequiredArgsConstructor
public class LoanCostApiResource {

    private final PlatformSecurityContext context;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;
    private final LoanCostCapService service;
    private final LoanServicingAccess access;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "The loan's cost against its cap", operationId = "retrieveLoanCost", description = "principal, interest, fees, "
            + "penalties (each net of waivers and write-offs), charged (their total), capPercent, cap, room (what may still be charged) "
            + "and over; the cap fields are null when the product has no cap. Needs READ_LOANCOSTCAP.")
    public String get(@PathParam("loanId") @Parameter(description = "loanId") final Long loanId) {
        this.context.authenticatedUser().validateHasReadPermission("LOANCOSTCAP");
        this.access.requireVisible(loanId);
        return this.toApiJsonSerializer.serialize(this.service.loanView(loanId));
    }
}
