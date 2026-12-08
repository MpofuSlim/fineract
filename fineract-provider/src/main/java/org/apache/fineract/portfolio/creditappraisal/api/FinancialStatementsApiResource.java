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
package org.apache.fineract.portfolio.creditappraisal.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.parameters.RequestBody;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.commands.domain.CommandWrapper;
import org.apache.fineract.commands.service.CommandWrapperBuilder;
import org.apache.fineract.commands.service.PortfolioCommandSourceWritePlatformService;
import org.apache.fineract.infrastructure.core.exception.UnrecognizedQueryParamException;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.creditappraisal.service.FinancialStatementService;
import org.springframework.stereotype.Component;

/** A client's financial statements (rows 233, 234, 187). */
@Path("/v1/clients/{clientId}/financialstatements")
@Component
@Tag(name = "Financial Statements", description = "A client's balance sheets, income statements and cash flows for credit appraisal. "
        + "Lines are captured under fixed heads (GET /creditappraisal/vocabulary); totals and ratios are worked out from them when "
        + "a statement is read.")
@RequiredArgsConstructor
public class FinancialStatementsApiResource {

    private final PlatformSecurityContext context;
    private final FinancialStatementService service;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "List a client's financial statements", operationId = "retrieveFinancialStatements", description = "Active "
            + "first, newest period first; without lines. Needs READ_FINANCIALSTATEMENT.")
    public String list(@PathParam("clientId") @Parameter(description = "clientId") final Long clientId) {
        this.context.authenticatedUser().validateHasReadPermission("FINANCIALSTATEMENT");
        return this.toApiJsonSerializer.serialize(this.service.list(clientId));
    }

    @GET
    @Path("{statementId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Retrieve a financial statement with its totals and ratios", operationId = "retrieveFinancialStatement", description = "lines as captured; totals (current assets, EBITDA, net profit and so on) and ratios (current ratio, debt to "
            + "equity, margins, coverage and so on), each absent when a figure it needs was not captured; balanced says whether "
            + "assets equal liabilities plus equity. Needs READ_FINANCIALSTATEMENT.")
    public String one(@PathParam("clientId") @Parameter(description = "clientId") final Long clientId,
            @PathParam("statementId") @Parameter(description = "statementId") final Long statementId) {
        this.context.authenticatedUser().validateHasReadPermission("FINANCIALSTATEMENT");
        return this.toApiJsonSerializer.serialize(this.service.one(clientId, statementId));
    }

    @POST
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Capture a financial statement", operationId = "createFinancialStatement", description = "periodEnd (with "
            + "dateFormat and locale), periodMonths (1 to 36, default 12), basis (AUDITED, MANAGEMENT, PROJECTED or TAX_RETURN; only "
            + "PROJECTED can end after today), currencyCode, lines (an object of head codes and amounts), optional loanId (one of the "
            + "client's loans) and notes. One active statement per period, basis and currency. Needs CREATE_FINANCIALSTATEMENT.")
    @RequestBody(required = true, content = @Content(schema = @Schema(implementation = CreditAppraisalApiResourceSwagger.PostStatement.class)))
    @ApiResponses({ @ApiResponse(responseCode = "200", description = "OK: resourceId is the statement's id") })
    public String create(@PathParam("clientId") @Parameter(description = "clientId") final Long clientId,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        final CommandWrapper request = new CommandWrapperBuilder().createFinancialStatement(clientId).withJson(apiRequestBodyAsJson)
                .build();
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService.logCommandSource(request));
    }

    @PUT
    @Path("{statementId}")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Change a financial statement", operationId = "updateFinancialStatement", description = "Any of the create "
            + "fields; lines, when sent, replace every line. A voided statement cannot change. Needs UPDATE_FINANCIALSTATEMENT.")
    public String update(@PathParam("clientId") @Parameter(description = "clientId") final Long clientId,
            @PathParam("statementId") @Parameter(description = "statementId") final Long statementId,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        final CommandWrapper request = new CommandWrapperBuilder().updateFinancialStatement(clientId, statementId)
                .withJson(apiRequestBodyAsJson).build();
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService.logCommandSource(request));
    }

    @POST
    @Path("{statementId}")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Void a financial statement", operationId = "voidFinancialStatement", description = "command=void, with "
            + "voidReason. The statement stays as history; scores that used it keep pointing at it. Needs VOID_FINANCIALSTATEMENT.")
    public String voidStatement(@PathParam("clientId") @Parameter(description = "clientId") final Long clientId,
            @PathParam("statementId") @Parameter(description = "statementId") final Long statementId,
            @QueryParam("command") @Parameter(description = "void") final String command,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        if (!"void".equalsIgnoreCase(command)) {
            throw new UnrecognizedQueryParamException("command", command, "void");
        }
        final CommandWrapper request = new CommandWrapperBuilder().voidFinancialStatement(clientId, statementId)
                .withJson(apiRequestBodyAsJson).build();
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService.logCommandSource(request));
    }
}
