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
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.commands.service.CommandWrapperBuilder;
import org.apache.fineract.commands.service.PortfolioCommandSourceWritePlatformService;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.springframework.stereotype.Component;

@Path("/v1/loans/{loanId}/guarantors/{guarantorId}/coveramount")
@Component
@Tag(name = "Guarantor Cover Amount", description = "What a guarantor whose guarantee holds no funds is declared to cover, for the "
        + "loan's security cover.")
@RequiredArgsConstructor
public class GuarantorCoverAmountApiResource {

    private final PlatformSecurityContext context;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;

    @PUT
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Declare what a guarantor covers", operationId = "updateGuarantorCoverAmount", description = "amount (positive, "
            + "in the loan's currency; null clears it), note. Counted on top of any funds Fineract holds from the guarantor's savings, "
            + "while the guarantor is active. Needs UPDATE_GUARANTORCOVERAMOUNT.")
    public String update(@PathParam("loanId") @Parameter(description = "loanId") final Long loanId,
            @PathParam("guarantorId") @Parameter(description = "guarantorId") final Long guarantorId,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService.logCommandSource(
                new CommandWrapperBuilder().updateGuarantorCoverAmount(loanId, guarantorId).withJson(body(apiRequestBodyAsJson)).build()));
    }

    private static String body(final String json) {
        return json == null || json.isBlank() ? "{}" : json;
    }
}
