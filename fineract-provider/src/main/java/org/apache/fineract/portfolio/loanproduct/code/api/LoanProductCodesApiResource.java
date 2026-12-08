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
package org.apache.fineract.portfolio.loanproduct.code.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.parameters.RequestBody;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.commands.domain.CommandWrapper;
import org.apache.fineract.commands.service.CommandWrapperBuilder;
import org.apache.fineract.commands.service.PortfolioCommandSourceWritePlatformService;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.loanproduct.code.exception.LoanProductCodeNotFoundException;
import org.apache.fineract.portfolio.loanproduct.code.service.LoanProductCodeStore;
import org.apache.fineract.portfolio.loanproduct.exception.LoanProductNotFoundException;
import org.springframework.stereotype.Component;

/**
 * The loan codes of one loan product (BR comparison row 175).
 */
@Path("/v1/loanproducts/{productId}/codes")
@Component
@Tag(name = "Loan Product Codes", description = "Named variants of a loan product. Each code fixes some of the product's terms "
        + "(a rate per period, a number of repayments, a principal range) inside the product's own ranges. A loan application "
        + "names its code in loanProductCodeId; the loan's terms must then be the code's, and the code is shown on the loan.")
@RequiredArgsConstructor
public class LoanProductCodesApiResource {

    private static final String READ_PERMISSION_RESOURCE = "LOANPRODUCT";

    private final PlatformSecurityContext context;
    private final LoanProductCodeStore store;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "List a product's loan codes", operationId = "retrieveLoanProductCodes", description = "Every code of the "
            + "product, active or not, ordered by code. loanCount is how many loans name the code. Needs READ_LOANPRODUCT.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(array = @ArraySchema(schema = @Schema(implementation = LoanProductCodesApiResourceSwagger.LoanProductCode.class)))) })
    public String retrieveAll(@PathParam("productId") @Parameter(description = "productId") final Long productId) {
        this.context.authenticatedUser().validateHasReadPermission(READ_PERMISSION_RESOURCE);
        if (this.store.productRanges(productId).isEmpty()) {
            throw new LoanProductNotFoundException(productId);
        }
        return this.toApiJsonSerializer.serialize(this.store.findByProduct(productId));
    }

    @GET
    @Path("{codeId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Retrieve a loan code", operationId = "retrieveLoanProductCode", description = "Needs READ_LOANPRODUCT.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = LoanProductCodesApiResourceSwagger.LoanProductCode.class))) })
    public String retrieveOne(@PathParam("productId") @Parameter(description = "productId") final Long productId,
            @PathParam("codeId") @Parameter(description = "codeId") final Long codeId) {
        this.context.authenticatedUser().validateHasReadPermission(READ_PERMISSION_RESOURCE);
        return this.toApiJsonSerializer.serialize(
                this.store.findOne(productId, codeId).orElseThrow(() -> new LoanProductCodeNotFoundException(productId, codeId)));
    }

    @POST
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Create a loan code", operationId = "createLoanProductCode", description = "code (1 to 20 letters, digits, "
            + "- or _, unique in the product ignoring case) and name are required. interestRatePerPeriod, numberOfRepayments, "
            + "minPrincipal and maxPrincipal are optional; each one given must sit inside the product's own range. active defaults "
            + "to true. locale is needed to read the numbers. Needs CREATE_LOANPRODUCTCODE.")
    @RequestBody(required = true, content = @Content(schema = @Schema(implementation = LoanProductCodesApiResourceSwagger.PostLoanProductCodeRequest.class)))
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "OK: resourceId is the code's id", content = @Content(schema = @Schema(implementation = LoanProductCodesApiResourceSwagger.CommandResponse.class))) })
    public String create(@PathParam("productId") @Parameter(description = "productId") final Long productId,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        final CommandWrapper request = new CommandWrapperBuilder().createLoanProductCode(productId).withJson(apiRequestBodyAsJson).build();
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService.logCommandSource(request));
    }

    @PUT
    @Path("{codeId}")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Change a loan code", operationId = "updateLoanProductCode", description = "Any of the create fields; a "
            + "field left out is kept, a term sent as null is no longer fixed. Once a loan names the code its terms "
            + "(interestRatePerPeriod, numberOfRepayments, minPrincipal, maxPrincipal) cannot change: switch it off "
            + "(active false) and create a new one. Its code, name and active can always change. Needs UPDATE_LOANPRODUCTCODE.")
    @RequestBody(required = true, content = @Content(schema = @Schema(implementation = LoanProductCodesApiResourceSwagger.PostLoanProductCodeRequest.class)))
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = LoanProductCodesApiResourceSwagger.CommandResponse.class))) })
    public String update(@PathParam("productId") @Parameter(description = "productId") final Long productId,
            @PathParam("codeId") @Parameter(description = "codeId") final Long codeId,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        final CommandWrapper request = new CommandWrapperBuilder().updateLoanProductCode(productId, codeId).withJson(apiRequestBodyAsJson)
                .build();
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService.logCommandSource(request));
    }

    @DELETE
    @Path("{codeId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Delete a loan code", operationId = "deleteLoanProductCode", description = "Refused while any loan names "
            + "the code; switch it off instead. Needs DELETE_LOANPRODUCTCODE.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = LoanProductCodesApiResourceSwagger.CommandResponse.class))) })
    public String delete(@PathParam("productId") @Parameter(description = "productId") final Long productId,
            @PathParam("codeId") @Parameter(description = "codeId") final Long codeId) {
        final CommandWrapper request = new CommandWrapperBuilder().deleteLoanProductCode(productId, codeId).withJson("{}").build();
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService.logCommandSource(request));
    }
}
