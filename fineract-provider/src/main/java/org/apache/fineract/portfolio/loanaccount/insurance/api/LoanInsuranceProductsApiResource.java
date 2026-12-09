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
package org.apache.fineract.portfolio.loanaccount.insurance.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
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
import org.apache.fineract.commands.service.CommandWrapperBuilder;
import org.apache.fineract.commands.service.PortfolioCommandSourceWritePlatformService;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.loanaccount.insurance.exception.LoanInsuranceNotFoundException;
import org.apache.fineract.portfolio.loanaccount.insurance.service.LoanInsuranceStore;
import org.springframework.stereotype.Component;

@Path("/v1/loaninsuranceproducts")
@Component
@Tag(name = "Loan Insurance Products", description = "An insurance product names the insurer, the loan fee that collects its premium "
        + "(chargeId, one insurance product per charge) and the liability account the premium is held in until it is paid to the "
        + "insurer (premiumPayableAccountId). Linking it to a loan product offers it on that product's loans, optionally as required. "
        + "A loan carrying the premium charge gets a policy when it is disbursed (see /loaninsurancepolicies), and the collected "
        + "premium is paid to the insurer through /loaninsuranceremittances.")
@RequiredArgsConstructor
public class LoanInsuranceProductsApiResource {

    private static final String RESOURCE = "LOANINSURANCEPRODUCT";

    private final PlatformSecurityContext context;
    private final LoanInsuranceStore store;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "List insurance products", operationId = "retrieveLoanInsuranceProducts", description = "Each with its premium "
            + "charge, payable account and the loan products that offer it. Needs READ_LOANINSURANCEPRODUCT.")
    public String retrieveAll() {
        this.context.authenticatedUser().validateHasReadPermission(RESOURCE);
        return this.toApiJsonSerializer.serialize(this.store.products());
    }

    @GET
    @Path("{insuranceProductId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Retrieve an insurance product", operationId = "retrieveLoanInsuranceProduct", description = "Needs "
            + "READ_LOANINSURANCEPRODUCT.")
    public String retrieveOne(@PathParam("insuranceProductId") @Parameter(description = "insuranceProductId") final Long id) {
        this.context.authenticatedUser().validateHasReadPermission(RESOURCE);
        return this.toApiJsonSerializer.serialize(this.store.product(id).orElseThrow(() -> LoanInsuranceNotFoundException.product(id)));
    }

    @POST
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Create an insurance product", operationId = "createLoanInsuranceProduct", description = "name (unique, at "
            + "most 100), insurerName (at most 150), description (optional, at most 500), chargeId (an active loan fee, not a penalty, "
            + "not already used by another insurance product), premiumPayableAccountId (an enabled liability detail account), active "
            + "(optional, default true). Needs CREATE_LOANINSURANCEPRODUCT.")
    public String create(@Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().createLoanInsuranceProduct().withJson(apiRequestBodyAsJson).build()));
    }

    @PUT
    @Path("{insuranceProductId}")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Update an insurance product", operationId = "updateLoanInsuranceProduct", description = "Any of name, "
            + "insurerName, description, active. The charge and payable account cannot change: premium already collected sits in "
            + "that account. An inactive product opens no new policies and is required on no loan. Needs UPDATE_LOANINSURANCEPRODUCT.")
    public String update(@PathParam("insuranceProductId") @Parameter(description = "insuranceProductId") final Long id,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().updateLoanInsuranceProduct(id).withJson(apiRequestBodyAsJson).build()));
    }

    @POST
    @Path("{insuranceProductId}/loanproducts")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Offer it on a loan product", operationId = "linkLoanInsuranceProduct", description = "loanProductId and "
            + "mandatory (true: the loan product's loans cannot be disbursed without the premium charge). Sending it again changes "
            + "mandatory. Refused when the loan product lends in another currency than the charge, keeps no accounts, or does not "
            + "book the charge to the payable account (map it in the loan product's feeToIncomeAccountMappings first). Needs "
            + "CREATE_LOANPRODUCTINSURANCE.")
    public String link(@PathParam("insuranceProductId") @Parameter(description = "insuranceProductId") final Long id,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().linkLoanInsuranceProduct(id).withJson(apiRequestBodyAsJson).build()));
    }

    @DELETE
    @Path("{insuranceProductId}/loanproducts/{loanProductId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Stop offering it on a loan product", operationId = "unlinkLoanInsuranceProduct", description = "Loans "
            + "disbursed from then on get no policy from it; policies already opened stay. Needs DELETE_LOANPRODUCTINSURANCE.")
    public String unlink(@PathParam("insuranceProductId") @Parameter(description = "insuranceProductId") final Long id,
            @PathParam("loanProductId") @Parameter(description = "loanProductId") final Long loanProductId) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().unlinkLoanInsuranceProduct(id, loanProductId).withJson("{}").build()));
    }
}
