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
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.commands.domain.CommandWrapper;
import org.apache.fineract.commands.service.CommandWrapperBuilder;
import org.apache.fineract.commands.service.PortfolioCommandSourceWritePlatformService;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.springframework.stereotype.Component;

/**
 * Where a cashier asks for a cash transaction above the till's transaction limit to be approved.
 */
@Path("/v1/tellers/{tellerId}/cashiers/{cashierId}/limitapprovals")
@Component
@Tag(name = "Teller Limit Approvals")
@RequiredArgsConstructor
public class TellerLimitApprovalRequestsApiResource {

    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;

    @POST
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Ask for approval of a cash transaction above the till's transaction limit", operationId = "requestTellerLimitApproval", description = "Made by "
            + "the cashier working the till now. transactionType is savingsDeposit, savingsWithdrawal, loanRepayment or "
            + "loanDisbursement; accountId is the savings (or fixed or recurring deposit) account or the loan; amount is the "
            + "exact amount to be posted; note says why. The currency is the account's. Refused (403) with "
            + "error.msg.teller.limit.approval.not.own.till when the caller is not working that till, "
            + "error.msg.teller.limit.approval.not.needed when the amount is within the limit, and "
            + "error.msg.teller.limit.approval.already.requested when the same request is already waiting. The answer's "
            + "resourceId is the request's id. Needs REQUESTLIMITAPPROVAL_TELLER.")
    @RequestBody(required = true, content = @Content(schema = @Schema(implementation = TellerLimitsApiResourceSwagger.PostTellerLimitApprovalRequest.class)))
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = TellerLimitsApiResourceSwagger.CommandResponse.class))) })
    public String request(@PathParam("tellerId") @Parameter(description = "tellerId") final Long tellerId,
            @PathParam("cashierId") @Parameter(description = "cashierId") final Long cashierId,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        final CommandWrapper commandRequest = new CommandWrapperBuilder().requestTellerLimitApproval(tellerId, cashierId)
                .withJson(apiRequestBodyAsJson).build();
        final CommandProcessingResult result = this.commandsSourceWritePlatformService.logCommandSource(commandRequest);
        return this.toApiJsonSerializer.serialize(result);
    }
}
