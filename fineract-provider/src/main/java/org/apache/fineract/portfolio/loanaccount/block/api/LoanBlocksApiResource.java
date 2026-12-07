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
package org.apache.fineract.portfolio.loanaccount.block.api;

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
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import java.util.Arrays;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.commands.domain.CommandWrapper;
import org.apache.fineract.commands.service.CommandWrapperBuilder;
import org.apache.fineract.commands.service.PortfolioCommandSourceWritePlatformService;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.exception.UnrecognizedQueryParamException;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.loanaccount.block.LoanBlockCommandType;
import org.apache.fineract.portfolio.loanaccount.block.data.LoanBlockSummaryData;
import org.apache.fineract.portfolio.loanaccount.block.service.LoanBlockReadPlatformService;
import org.springframework.stereotype.Component;

/**
 * Blocks on one loan account: its state and history, and the six commands that place and lift them.
 */
@Path("/v1/loans/{loanId}/blocks")
@Component
@Tag(name = "Loan Blocks", description = "Blocks a loan account's debits (disbursement and refunds), its credits (repayments), or both, "
        + "and lifts those blocks. A block stops money moving on the loan; entries that move no money (waivers, write-off, "
        + "rescheduling, accruals) go on.")
@RequiredArgsConstructor
public class LoanBlocksApiResource {

    private static final String RESOURCE_NAME_FOR_PERMISSIONS = "LOAN";

    private final PlatformSecurityContext context;
    private final LoanBlockReadPlatformService readPlatformService;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Retrieve a loan's block state and history", operationId = "retrieveLoanBlocks", description = "Says whether "
            + "the loan's debits and credits are blocked now, and lists every block it has had: standing ones first, then newest "
            + "first. Needs READ_LOAN.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = LoanBlocksApiResourceSwagger.GetLoanBlocksResponse.class))) })
    public String retrieve(@PathParam("loanId") @Parameter(description = "loanId") final Long loanId) {
        this.context.authenticatedUser().validateHasReadPermission(RESOURCE_NAME_FOR_PERMISSIONS);

        final LoanBlockSummaryData summary = this.readPlatformService.retrieveForLoan(loanId);
        return this.toApiJsonSerializer.serialize(summary);
    }

    @POST
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Block or unblock a loan", operationId = "blockOrUnblockLoan", description = "command is one of block, unblock, "
            + "blockDebit, unblockDebit, blockCredit, unblockCredit. block and unblock act on both sides. A block command needs "
            + "reasonForBlock and an unblock command needs reasonForUnblock (up to 500 characters); nothing else is accepted. "
            + "Each command has its own permission: BLOCK_LOAN, UNBLOCK_LOAN, BLOCKDEBIT_LOAN, UNBLOCKDEBIT_LOAN, BLOCKCREDIT_LOAN, "
            + "UNBLOCKCREDIT_LOAN. A command that would change nothing is refused (403) with "
            + "error.msg.loan.block.already.blocked or error.msg.loan.block.not.blocked.")
    @RequestBody(required = true, content = @Content(schema = @Schema(implementation = LoanBlocksApiResourceSwagger.PostLoanBlocksRequest.class)))
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = LoanBlocksApiResourceSwagger.PostLoanBlocksResponse.class))) })
    public String command(@PathParam("loanId") @Parameter(description = "loanId") final Long loanId,
            @QueryParam("command") @Parameter(description = "command") final String commandParam,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {

        final LoanBlockCommandType type = LoanBlockCommandType.fromCommandParam(commandParam);
        if (type == null) {
            throw new UnrecognizedQueryParamException("command", commandParam,
                    Arrays.stream(LoanBlockCommandType.values()).map(LoanBlockCommandType::getCommandParam).toArray());
        }

        final CommandWrapper commandRequest = new CommandWrapperBuilder() //
                .loanBlockCommand(loanId, type.getAction(), type.getCommandParam()) //
                .withJson(apiRequestBodyAsJson) //
                .build();

        final CommandProcessingResult result = this.commandsSourceWritePlatformService.logCommandSource(commandRequest);
        return this.toApiJsonSerializer.serialize(result);
    }
}
