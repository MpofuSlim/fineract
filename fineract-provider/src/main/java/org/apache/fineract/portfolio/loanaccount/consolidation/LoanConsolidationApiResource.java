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
package org.apache.fineract.portfolio.loanaccount.consolidation;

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
import java.util.Locale;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.commands.service.CommandWrapperBuilder;
import org.apache.fineract.commands.service.PortfolioCommandSourceWritePlatformService;
import org.apache.fineract.infrastructure.core.exception.UnrecognizedQueryParamException;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.springframework.stereotype.Component;

@Path("/v1/loanconsolidations")
@Component
@Tag(name = "Loan Consolidation", description = "Merging two or more of a client's active loans into one new loan. The loan officer "
        + "creates the new loan as usual, for at least what the old loans owe, and asks for the merge (PENDING). The credit committee "
        + "decides: someone other than who asked approves it with the committee's reference (APPROVED), or rejects it (REJECTED). When "
        + "the new loan is disbursed, each old loan is paid off in full from it and only the rest is paid out (EXECUTED). The new loan "
        + "cannot be disbursed while its merge waits for the committee. Undoing the disbursement reopens the old loans and the merge is "
        + "APPROVED again.")
@RequiredArgsConstructor
public class LoanConsolidationApiResource {

    private static final Set<String> STATUSES = Set.of(LoanConsolidationStore.PENDING, LoanConsolidationStore.APPROVED,
            LoanConsolidationStore.REJECTED, LoanConsolidationStore.EXECUTED);
    private static final Set<String> COMMANDS = Set.of("approve", "reject");

    private final LoanConsolidationService service;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "List loan merges", operationId = "retrieveLoanConsolidations", description = "Newest first, for clients in the "
            + "user's office or under it; optionally by status and client. Needs READ_LOANCONSOLIDATION.")
    public String list(@QueryParam("status") @Parameter(description = "PENDING, APPROVED, REJECTED or EXECUTED") final String status,
            @QueryParam("clientId") @Parameter(description = "clientId") final Long clientId) {
        final String wanted = status == null || status.isBlank() ? null : status.trim().toUpperCase(Locale.ROOT);
        if (wanted != null && !STATUSES.contains(wanted)) {
            throw new UnrecognizedQueryParamException("status", status);
        }
        return this.toApiJsonSerializer.serialize(this.service.list(wanted, clientId));
    }

    @GET
    @Path("{consolidationId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Retrieve a loan merge", operationId = "retrieveLoanConsolidation", description = "With each loan it pays off: "
            + "what it owed when asked and, once executed, what was paid off and the transfer that did it. Needs READ_LOANCONSOLIDATION.")
    public String one(@PathParam("consolidationId") @Parameter(description = "consolidationId") final Long consolidationId) {
        return this.toApiJsonSerializer.serialize(this.service.one(consolidationId));
    }

    @POST
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Ask for a loan merge", operationId = "createLoanConsolidation", description = "newLoanId (the client's new loan, "
            + "submitted or approved, not a top-up, whose principal covers what the old loans owe today), loanIds (two to 20 of the "
            + "same client's active loans in the same currency), note. Needs CREATE_LOANCONSOLIDATION.")
    public String create(@Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().createLoanConsolidation().withJson(apiRequestBodyAsJson).build()));
    }

    @POST
    @Path("{consolidationId}")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Approve or reject a loan merge", operationId = "loanConsolidationCommand", description = "command=approve: "
            + "a pending merge, by someone other than who asked, body {committeeReference, note} (APPROVE_LOANCONSOLIDATION). "
            + "command=reject: a pending or approved merge, before the new loan is disbursed, body {note} (REJECT_LOANCONSOLIDATION).")
    public String command(@PathParam("consolidationId") @Parameter(description = "consolidationId") final Long consolidationId,
            @QueryParam("command") @Parameter(description = "approve or reject") final String command,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        final String action = command == null ? "" : command.trim().toLowerCase(Locale.ROOT);
        if (!COMMANDS.contains(action)) {
            throw new UnrecognizedQueryParamException("command", command);
        }
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService.logCommandSource(new CommandWrapperBuilder()
                .loanConsolidationCommand(consolidationId, action.toUpperCase(Locale.ROOT)).withJson(apiRequestBodyAsJson).build()));
    }
}
