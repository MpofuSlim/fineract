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
package org.apache.fineract.organisation.teller.limit.api;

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
import org.apache.fineract.organisation.teller.limit.TellerLimitApprovalCommandType;
import org.apache.fineract.organisation.teller.limit.data.TellerLimitApprovalData;
import org.apache.fineract.organisation.teller.limit.service.TellerLimitReadPlatformService;
import org.springframework.stereotype.Component;

/**
 * The requests for approval of cash transactions above a till's transaction limit: the queue, one request, and the two
 * decisions.
 */
@Path("/v1/tellerlimitapprovals")
@Component
@Tag(name = "Teller Limit Approvals", description = "A cash transaction above a till's transaction limit is posted only after "
        + "someone other than the cashier approved exactly that transaction. One approval lets one transaction through.")
@RequiredArgsConstructor
public class TellerLimitApprovalsApiResource {

    private final PlatformSecurityContext context;
    private final TellerLimitReadPlatformService readPlatformService;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "List approval requests", operationId = "retrieveTellerLimitApprovals", description = "The requests of the "
            + "caller's office and the offices under it, newest first, as a page (totalFilteredRecords, pageItems). status is "
            + "pending, approved, rejected, used or lapsed (approved and not used in time); leave it out for all. officeId, "
            + "tellerId and cashierId narrow the list. limit defaults to 50 and is capped at 200. Needs READ_TELLER.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = TellerLimitsApiResourceSwagger.GetTellerLimitApprovalsResponse.class))) })
    public String retrieveAll(@QueryParam("status") @Parameter(description = "status") final String status,
            @QueryParam("officeId") @Parameter(description = "officeId") final Long officeId,
            @QueryParam("tellerId") @Parameter(description = "tellerId") final Long tellerId,
            @QueryParam("cashierId") @Parameter(description = "cashierId") final Long cashierId,
            @QueryParam("offset") @Parameter(description = "offset") final Integer offset,
            @QueryParam("limit") @Parameter(description = "limit") final Integer limit) {
        this.context.authenticatedUser().validateHasReadPermission(TellerCashLimitsApiResource.RESOURCE_NAME_FOR_PERMISSIONS);

        final Page<TellerLimitApprovalData> page = this.readPlatformService.retrieveApprovals(StringUtils.trimToNull(status), officeId,
                tellerId, cashierId, offset, limit);
        return this.toApiJsonSerializer.serialize(page);
    }

    @GET
    @Path("{approvalId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Retrieve an approval request", operationId = "retrieveTellerLimitApproval", description = "Needs READ_TELLER.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = TellerLimitsApiResourceSwagger.TellerLimitApproval.class))) })
    public String retrieveOne(@PathParam("approvalId") @Parameter(description = "approvalId") final Long approvalId) {
        this.context.authenticatedUser().validateHasReadPermission(TellerCashLimitsApiResource.RESOURCE_NAME_FOR_PERMISSIONS);
        return this.toApiJsonSerializer.serialize(this.readPlatformService.retrieveApproval(approvalId));
    }

    @POST
    @Path("{approvalId}")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Approve or reject an approval request", operationId = "decideTellerLimitApproval", description = "command is "
            + "approve or reject. note is optional when approving and required when rejecting (up to 500 characters). The "
            + "person who made the request cannot decide it (403, error.msg.teller.limit.approval.own.request), and a request "
            + "that is no longer waiting is refused with error.msg.teller.limit.approval.not.pending. An approval is usable "
            + "for the number of minutes in the configuration teller-limit-approval-valid-minutes. Needs "
            + "APPROVELIMITAPPROVAL_TELLER or REJECTLIMITAPPROVAL_TELLER.")
    @RequestBody(content = @Content(schema = @Schema(implementation = TellerLimitsApiResourceSwagger.PostTellerLimitApprovalDecisionRequest.class)))
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = TellerLimitsApiResourceSwagger.CommandResponse.class))) })
    public String decide(@PathParam("approvalId") @Parameter(description = "approvalId") final Long approvalId,
            @QueryParam("command") @Parameter(description = "command") final String commandParam,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        final TellerLimitApprovalCommandType type = TellerLimitApprovalCommandType.fromCommandParam(commandParam);
        if (type == null) {
            throw new UnrecognizedQueryParamException("command", commandParam,
                    Arrays.stream(TellerLimitApprovalCommandType.values()).map(TellerLimitApprovalCommandType::getCommandParam).toArray());
        }
        final CommandWrapper commandRequest = new CommandWrapperBuilder()
                .tellerLimitApprovalCommand(approvalId, type.getAction(), type.getCommandParam())
                .withJson(StringUtils.isBlank(apiRequestBodyAsJson) ? "{}" : apiRequestBodyAsJson).build();
        final CommandProcessingResult result = this.commandsSourceWritePlatformService.logCommandSource(commandRequest);
        return this.toApiJsonSerializer.serialize(result);
    }
}
