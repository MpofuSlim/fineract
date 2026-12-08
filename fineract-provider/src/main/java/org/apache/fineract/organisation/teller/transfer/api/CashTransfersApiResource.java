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
package org.apache.fineract.organisation.teller.transfer.api;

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
import org.apache.commons.lang3.StringUtils;
import org.apache.fineract.commands.domain.CommandWrapper;
import org.apache.fineract.commands.service.CommandWrapperBuilder;
import org.apache.fineract.commands.service.PortfolioCommandSourceWritePlatformService;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.exception.UnrecognizedQueryParamException;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.apache.fineract.infrastructure.core.service.Page;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.organisation.teller.transfer.CashTransferCommandType;
import org.apache.fineract.organisation.teller.transfer.CashTransferKind;
import org.apache.fineract.organisation.teller.transfer.data.CashTransferData;
import org.apache.fineract.organisation.teller.transfer.service.CashTransferCommandValidator;
import org.apache.fineract.organisation.teller.transfer.service.CashTransferReadPlatformService;
import org.springframework.stereotype.Component;

/**
 * Movements of the bank's own cash: between tills, between vaults, and between a vault and a bank account. The
 * transfers in transit are the cash-in-transit register.
 */
@Path("/v1/cashtransfers")
@Component
@Tag(name = "Cash Transfers", description = "The bank's own cash moved from one place to another in two steps. It is sent, "
        + "and is in transit until someone else, on the side it was sent to, says it arrived, or the sender takes it back.")
@RequiredArgsConstructor
public class CashTransfersApiResource {

    static final String RESOURCE_NAME_FOR_PERMISSIONS = "CASHTRANSFER";

    private final PlatformSecurityContext context;
    private final CashTransferReadPlatformService readPlatformService;
    private final CashTransferCommandValidator validator;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "List cash transfers", operationId = "retrieveCashTransfers", description = "The transfers with a side in "
            + "the caller's office or an office under it, newest first, as a page (totalFilteredRecords, pageItems). status is "
            + "inTransit, received or cancelled; status=inTransit is the cash-in-transit register. kind is tillToTill, "
            + "vaultToVault, bankToVault or vaultToBank. officeId and cashierId match either side. overdue=true keeps those in "
            + "transit for longer than the configuration cash-transfer-overdue-after-hours. limit defaults to 50 and is capped "
            + "at 200. Needs READ_CASHTRANSFER.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = CashTransfersApiResourceSwagger.GetCashTransfersResponse.class))) })
    public String retrieveAll(@QueryParam("status") @Parameter(description = "status") final String status,
            @QueryParam("kind") @Parameter(description = "kind") final String kind,
            @QueryParam("officeId") @Parameter(description = "officeId") final Long officeId,
            @QueryParam("cashierId") @Parameter(description = "cashierId") final Long cashierId,
            @QueryParam("overdue") @Parameter(description = "overdue") final Boolean overdue,
            @QueryParam("offset") @Parameter(description = "offset") final Integer offset,
            @QueryParam("limit") @Parameter(description = "limit") final Integer limit) {
        this.context.authenticatedUser().validateHasReadPermission(RESOURCE_NAME_FOR_PERMISSIONS);

        final Page<CashTransferData> page = this.readPlatformService.retrieveTransfers(StringUtils.trimToNull(status),
                StringUtils.trimToNull(kind), officeId, cashierId, overdue, offset, limit);
        return this.toApiJsonSerializer.serialize(page);
    }

    @GET
    @Path("{transferId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Retrieve a cash transfer", operationId = "retrieveCashTransfer", description = "Needs READ_CASHTRANSFER. A "
            + "transfer neither of whose sides is in an office of the caller's is a 404.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = CashTransfersApiResourceSwagger.CashTransfer.class))) })
    public String retrieveOne(@PathParam("transferId") @Parameter(description = "transferId") final Long transferId) {
        this.context.authenticatedUser().validateHasReadPermission(RESOURCE_NAME_FOR_PERMISSIONS);
        return this.toApiJsonSerializer.serialize(this.readPlatformService.retrieveTransfer(transferId));
    }

    @POST
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Send cash", operationId = "dispatchCashTransfer", description = "kind decides the two sides. tillToTill: "
            + "fromCashierId and toCashierId, two till allocations of one office; the caller must be working the sending till, "
            + "which must hold the cash. vaultToVault: fromOfficeId and toOfficeId. bankToVault: toOfficeId and "
            + "bankGlAccountId. vaultToBank: fromOfficeId and bankGlAccountId. A vault must hold what leaves it, by the books. "
            + "Cash is not sent to a till or vault it would take past its cash limit, counting what is already on its way "
            + "there. currencyCode, amount and locale are needed; reference, carrier and note are optional. Needs "
            + "DISPATCH_TILLTRANSFER for tillToTill and DISPATCH_VAULTTRANSFER for the others.")
    @RequestBody(required = true, content = @Content(schema = @Schema(implementation = CashTransfersApiResourceSwagger.PostCashTransferRequest.class)))
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = CashTransfersApiResourceSwagger.CommandResponse.class))) })
    public String dispatch(@Parameter(hidden = true) final String apiRequestBodyAsJson) {
        // the kind is read first: it decides which permission the command needs
        final CashTransferKind kind = this.validator.kindOf(apiRequestBodyAsJson);
        final CommandWrapper commandRequest = new CommandWrapperBuilder().dispatchCashTransfer(kind.entity()).withJson(apiRequestBodyAsJson)
                .build();
        final CommandProcessingResult result = this.commandsSourceWritePlatformService.logCommandSource(commandRequest);
        return this.toApiJsonSerializer.serialize(result);
    }

    @POST
    @Path("{transferId}")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Receive or cancel a cash transfer", operationId = "closeCashTransfer", description = "command is receive "
            + "or cancel, and the transfer must be in transit (403, error.msg.cash.transfer.not.in.transit). receive: by someone "
            + "other than the sender (error.msg.cash.transfer.own.transfer), on the side the cash was sent to: the cashier "
            + "working the receiving till, or a user of the receiving office. receivedAmount may differ from the amount sent "
            + "for a transfer that is not between tills; a note is then required and the difference is booked as a cash "
            + "shortage or excess. cancel: by the side that sent it, with a note; the cash goes back where it came from. "
            + "Needs RECEIVE_ or CANCEL_ on TILLTRANSFER or VAULTTRANSFER, by the transfer's kind.")
    @RequestBody(content = @Content(schema = @Schema(implementation = CashTransfersApiResourceSwagger.PostCashTransferCommandRequest.class)))
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = CashTransfersApiResourceSwagger.CommandResponse.class))) })
    public String close(@PathParam("transferId") @Parameter(description = "transferId") final Long transferId,
            @QueryParam("command") @Parameter(description = "command") final String commandParam,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        final CashTransferCommandType type = CashTransferCommandType.fromCommandParam(commandParam);
        if (type == null) {
            throw new UnrecognizedQueryParamException("command", commandParam,
                    Arrays.stream(CashTransferCommandType.values()).map(CashTransferCommandType::getCommandParam).toArray());
        }
        // the transfer's kind decides which permission the command needs; one the caller may not see is a 404
        final CashTransferKind kind = this.readPlatformService.kindOf(transferId);
        final CommandWrapper commandRequest = new CommandWrapperBuilder()
                .cashTransferCommand(kind.entity(), transferId, type.getAction(), type.getCommandParam())
                .withJson(StringUtils.isBlank(apiRequestBodyAsJson) ? "{}" : apiRequestBodyAsJson).build();
        final CommandProcessingResult result = this.commandsSourceWritePlatformService.logCommandSource(commandRequest);
        return this.toApiJsonSerializer.serialize(result);
    }
}
