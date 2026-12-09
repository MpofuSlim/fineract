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
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.commands.service.CommandWrapperBuilder;
import org.apache.fineract.commands.service.PortfolioCommandSourceWritePlatformService;
import org.apache.fineract.infrastructure.core.exception.UnrecognizedQueryParamException;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.loanaccount.servicing.LoanIncomeLockService;
import org.apache.fineract.portfolio.loanaccount.servicing.LoanServicingAccess;
import org.springframework.stereotype.Component;

@Path("/v1/loans/{loanId}/incomelock")
@Component
@Tag(name = "Loan Income Lock", description = "Stop a loan earning income an officer judges will not be collected: the loan is marked "
        + "non-performing, so no more interest or charges accrue on it, and stays so until it is unlocked, whatever its arrears do.")
@RequiredArgsConstructor
public class LoanIncomeLockApiResource {

    private final PlatformSecurityContext context;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;
    private final LoanIncomeLockService service;
    private final LoanServicingAccess access;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "The loan's income lock", operationId = "retrieveLoanIncomeLock", description = "Whether its income is locked, "
            + "whether it is non-performing, and every lock and unlock with who did it and why, newest first. Needs READ_LOANINCOMELOCK.")
    public String get(@PathParam("loanId") @Parameter(description = "loanId") final Long loanId) {
        this.context.authenticatedUser().validateHasReadPermission("LOANINCOMELOCK");
        this.access.requireVisible(loanId);
        return this.toApiJsonSerializer.serialize(this.service.view(loanId));
    }

    @POST
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Lock or unlock the loan's income", operationId = "commandLoanIncomeLock", description = "?command=lock: "
            + "reason (required); an active loan whose income is not locked; Needs LOCK_LOANINCOMELOCK. ?command=unlock: reason "
            + "(required); Needs UNLOCK_LOANINCOMELOCK. A loan still in arrears past its product's non-performing days is marked "
            + "non-performing again by the next run of that job.")
    public String command(@PathParam("loanId") @Parameter(description = "loanId") final Long loanId,
            @QueryParam("command") @Parameter(description = "command") final String command,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        this.access.requireVisible(loanId);
        final CommandWrapperBuilder builder = new CommandWrapperBuilder();
        if ("lock".equals(command)) {
            builder.lockLoanIncome(loanId);
        } else if ("unlock".equals(command)) {
            builder.unlockLoanIncome(loanId);
        } else {
            throw new UnrecognizedQueryParamException("command", command);
        }
        return this.toApiJsonSerializer
                .serialize(this.commandsSourceWritePlatformService.logCommandSource(builder.withJson(body(apiRequestBodyAsJson)).build()));
    }

    private static String body(final String json) {
        return json == null || json.isBlank() ? "{}" : json;
    }
}
