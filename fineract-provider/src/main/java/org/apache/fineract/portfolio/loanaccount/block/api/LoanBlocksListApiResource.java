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
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.exception.UnrecognizedQueryParamException;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.apache.fineract.infrastructure.core.service.Page;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.loanaccount.block.LoanBlockSide;
import org.apache.fineract.portfolio.loanaccount.block.data.LoanBlockData;
import org.apache.fineract.portfolio.loanaccount.block.service.LoanBlockReadPlatformService;
import org.springframework.stereotype.Component;

/**
 * The standing loan blocks across the caller's offices: the list a credit control desk works from.
 */
@Path("/v1/loanblocks")
@Component
@Tag(name = "Loan Blocks")
@RequiredArgsConstructor
public class LoanBlocksListApiResource {

    private static final String RESOURCE_NAME_FOR_PERMISSIONS = "LOAN";

    private final PlatformSecurityContext context;
    private final LoanBlockReadPlatformService readPlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "List standing loan blocks", operationId = "retrieveStandingLoanBlocks", description = "The blocks standing "
            + "now on loans of the caller's office and the offices under it, most recent first, as a page (totalFilteredRecords, "
            + "pageItems). side is debit or credit; automatic is true for blocks the arrears rule placed and false for blocks a "
            + "person placed. limit defaults to 50 and is capped at 200. Needs READ_LOAN.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = LoanBlocksApiResourceSwagger.GetLoanBlocksListResponse.class))) })
    public String retrieveStanding(@QueryParam("side") @Parameter(description = "side") final String sideParam,
            @QueryParam("automatic") @Parameter(description = "automatic") final Boolean automatic,
            @QueryParam("offset") @Parameter(description = "offset") final Integer offset,
            @QueryParam("limit") @Parameter(description = "limit") final Integer limit) {
        this.context.authenticatedUser().validateHasReadPermission(RESOURCE_NAME_FOR_PERMISSIONS);

        final Page<LoanBlockData> page = this.readPlatformService.retrieveStandingBlocks(side(sideParam), automatic, offset, limit);
        return this.toApiJsonSerializer.serialize(page);
    }

    private static LoanBlockSide side(final String sideParam) {
        if (sideParam == null || sideParam.isBlank()) {
            return null;
        }
        if ("debit".equalsIgnoreCase(sideParam)) {
            return LoanBlockSide.DEBIT;
        }
        if ("credit".equalsIgnoreCase(sideParam)) {
            return LoanBlockSide.CREDIT;
        }
        throw new UnrecognizedQueryParamException("side", sideParam, "debit", "credit");
    }
}
