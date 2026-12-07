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
package org.apache.fineract.portfolio.account.bulk.api;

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
import lombok.RequiredArgsConstructor;
import org.apache.fineract.commands.domain.CommandWrapper;
import org.apache.fineract.commands.service.CommandWrapperBuilder;
import org.apache.fineract.commands.service.PortfolioCommandSourceWritePlatformService;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.account.bulk.service.BulkTransferReadPlatformService;
import org.springframework.stereotype.Component;

/**
 * One savings account paying many savings or loan accounts in one instruction.
 */
@Path("/v1/bulktransfers")
@Component
@Tag(name = "Bulk Transfers", description = "One savings account pays many savings or loan accounts in one instruction, such as a "
        + "payroll. Every payment goes through, or none does. Each payment is an ordinary account transfer, so the account rules "
        + "apply to each one and each can be undone on its own afterwards.")
@RequiredArgsConstructor
public class BulkTransfersApiResource {

    static final String RESOURCE_NAME_FOR_PERMISSIONS = "BULKTRANSFER";

    private final PlatformSecurityContext context;
    private final BulkTransferReadPlatformService readPlatformService;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "List bulk transfers", operationId = "retrieveBulkTransfers", description = "The bulk transfers paid from "
            + "accounts of the caller's office and the offices under it, newest first, as a page (totalFilteredRecords, pageItems), "
            + "without their payments. fromAccountId narrows the list to one paying account. limit defaults to 50 and is capped at "
            + "200. Needs READ_BULKTRANSFER.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = BulkTransfersApiResourceSwagger.GetBulkTransfersResponse.class))) })
    public String retrieveAll(@QueryParam("fromAccountId") @Parameter(description = "fromAccountId") final Long fromAccountId,
            @QueryParam("offset") @Parameter(description = "offset") final Integer offset,
            @QueryParam("limit") @Parameter(description = "limit") final Integer limit) {
        this.context.authenticatedUser().validateHasReadPermission(RESOURCE_NAME_FOR_PERMISSIONS);
        return this.toApiJsonSerializer.serialize(this.readPlatformService.retrieveAll(fromAccountId, offset, limit));
    }

    @GET
    @Path("{bulkTransferId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Retrieve a bulk transfer", operationId = "retrieveBulkTransfer", description = "The bulk transfer with each "
            + "of its payments in the order given: the account paid, the amount, the account transfer that carried it "
            + "(accountTransferId) and whether that transfer has since been undone. Needs READ_BULKTRANSFER.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = BulkTransfersApiResourceSwagger.BulkTransfer.class))) })
    public String retrieveOne(@PathParam("bulkTransferId") @Parameter(description = "bulkTransferId") final Long bulkTransferId) {
        this.context.authenticatedUser().validateHasReadPermission(RESOURCE_NAME_FOR_PERMISSIONS);
        return this.toApiJsonSerializer.serialize(this.readPlatformService.retrieveOne(bulkTransferId));
    }

    @POST
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Make a bulk transfer", operationId = "createBulkTransfer", description = "Pays up to 500 savings or loan "
            + "accounts from one savings account of the caller's office or one under it, on transferDate. A loan is paid as a "
            + "repayment. Every account paid must exist, be held by a client and be in the paying account's currency, and is named "
            + "once. The reference is unique per paying account (error.msg.bulk.transfer.reference.already.used), so the same batch "
            + "is not paid twice. Every payment goes through, or none does: a refused payment is named by its place in the request "
            + "(error.msg.bulk.transfer.payment.refused, with the account rule that refused it). Needs CREATE_BULKTRANSFER, and can "
            + "be put under maker-checker.")
    @RequestBody(required = true, content = @Content(schema = @Schema(implementation = BulkTransfersApiResourceSwagger.PostBulkTransferRequest.class)))
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = BulkTransfersApiResourceSwagger.PostBulkTransferResponse.class))) })
    public String create(@Parameter(hidden = true) final String apiRequestBodyAsJson) {
        final CommandWrapper commandRequest = new CommandWrapperBuilder().createBulkTransfer().withJson(apiRequestBodyAsJson).build();
        final CommandProcessingResult result = this.commandsSourceWritePlatformService.logCommandSource(commandRequest);
        return this.toApiJsonSerializer.serialize(result);
    }
}
