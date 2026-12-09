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
import org.apache.fineract.portfolio.loanaccount.servicing.LoanServicingAccess;
import org.apache.fineract.portfolio.loanaccount.servicing.SecurityCoverService;
import org.springframework.stereotype.Component;

@Path("/v1/loans/{loanId}/securitycover")
@Component
@Tag(name = "Loan Security Cover", description = "How far a loan is secured by guarantees and collateral against its product's rule.")
@RequiredArgsConstructor
public class LoanSecurityCoverApiResource {

    private final PlatformSecurityContext context;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;
    private final SecurityCoverService service;
    private final LoanServicingAccess access;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "The loan's security cover", operationId = "retrieveLoanSecurityCover", description = "Its principal, its "
            + "product's rule (null when none), the assessment (required, guarantees, collateral, covered, coveredPercent, shortfall, "
            + "shortOf: TOTAL, GUARANTEES, COLLATERAL; empty when met), and each guarantee (funds held, amount declared, what counts) "
            + "and piece of collateral (value, currency, whether it counts). Needs READ_LOANSECURITYCOVER.")
    public String get(@PathParam("loanId") @Parameter(description = "loanId") final Long loanId) {
        this.context.authenticatedUser().validateHasReadPermission("LOANSECURITYCOVER");
        this.access.requireVisible(loanId);
        return this.toApiJsonSerializer.serialize(this.service.view(loanId));
    }
}
