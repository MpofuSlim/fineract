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
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.commands.service.PortfolioCommandSourceWritePlatformService;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.loanaccount.servicing.LoanCostCapService;
import org.apache.fineract.portfolio.loanaccount.servicing.LoanIncomeLockService;
import org.apache.fineract.portfolio.loanaccount.servicing.LoanServicingAccess;
import org.springframework.stereotype.Component;

@Path("/v1/loanservicing")
@Component
@Tag(name = "Loan Servicing", description = "Work lists: loans whose income is locked, and loans past their product's cost cap.")
@RequiredArgsConstructor
public class LoanServicingApiResource {

    private final PlatformSecurityContext context;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;
    private final LoanIncomeLockService incomeLocks;
    private final LoanCostCapService costCaps;
    private final LoanServicingAccess access;

    @GET
    @Path("incomelocks")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Loans whose income is locked", operationId = "retrieveLoanIncomeLocks", description = "Oldest lock first. Filter "
            + "by officeId (that office and those under it); limit up to 500 (default 200). Only loans of the user's office and those "
            + "under it. Needs READ_LOANINCOMELOCK.")
    public String incomeLocks(@QueryParam("officeId") @Parameter(description = "officeId") final Long officeId,
            @QueryParam("limit") @Parameter(description = "limit") final Integer limit) {
        this.context.authenticatedUser().validateHasReadPermission("LOANINCOMELOCK");
        return this.toApiJsonSerializer.serialize(this.incomeLocks.openLocks(officeId, limit, this.access.officePattern()));
    }

    @GET
    @Path("overcostcap")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Active loans past their cost cap", operationId = "retrieveLoansOverCostCap", description = "Each with its "
            + "principal, interest, fees, penalties (net of waivers), the cap and how far over it is, to be waived. Filter by productId; "
            + "limit up to 500 (default 200). Only loans of the user's office and those under it. Needs READ_LOANCOSTCAP.")
    public String overCostCap(@QueryParam("productId") @Parameter(description = "productId") final Long productId,
            @QueryParam("limit") @Parameter(description = "limit") final Integer limit) {
        this.context.authenticatedUser().validateHasReadPermission("LOANCOSTCAP");
        return this.toApiJsonSerializer.serialize(this.costCaps.overCap(productId, limit, this.access.officePattern()));
    }
}
