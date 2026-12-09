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
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.commands.service.CommandWrapperBuilder;
import org.apache.fineract.commands.service.PortfolioCommandSourceWritePlatformService;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.apache.fineract.infrastructure.security.service.OfficeScope;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.loanaccount.insurance.exception.LoanInsuranceNotFoundException;
import org.apache.fineract.portfolio.loanaccount.insurance.service.LoanInsuranceService;
import org.apache.fineract.portfolio.loanaccount.insurance.service.LoanInsuranceStore;
import org.springframework.stereotype.Component;

@Path("/v1/loaninsuranceremittances")
@Component
@Tag(name = "Loan Insurance Remittances", description = "Premium the loans have paid sits in the insurance product's payable account "
        + "until it is paid to the insurer. A remittance pays what is waiting in the user's offices: one ledger transaction per "
        + "office and currency, debiting the payable account and crediting the bank account the money leaves from. A repayment "
        + "undone after its premium was paid over comes back negative and is netted against the next premium of that office.")
@RequiredArgsConstructor
public class LoanInsuranceRemittancesApiResource {

    private static final String RESOURCE = "LOANINSURANCEREMITTANCE";
    private static final int MAX_LIMIT = 200;

    private final PlatformSecurityContext context;
    private final LoanInsuranceService service;
    private final LoanInsuranceStore store;
    private final OfficeScope officeScope;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;

    @GET
    @Path("pending")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "What a remittance would pay", operationId = "retrievePendingLoanInsurancePremium", description = "Premium of "
            + "the insurance product (insuranceProductId, required) collected and not yet paid to the insurer, per office and "
            + "currency in the user's offices, each with the loan charges it comes from. Needs READ_LOANINSURANCEREMITTANCE.")
    public String pending(@QueryParam("insuranceProductId") @Parameter(description = "insuranceProductId") final Long insuranceProductId) {
        if (insuranceProductId == null) {
            throw new PlatformApiDataValidationException(java.util.List
                    .of(ApiParameterError.parameterError("validation.msg.loaninsuranceremittance.insuranceProductId.cannot.be.blank",
                            "insuranceProductId is required.", "insuranceProductId")));
        }
        return this.toApiJsonSerializer.serialize(this.service.pending(insuranceProductId));
    }

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "List remittances", operationId = "retrieveLoanInsuranceRemittances", description = "Newest first, optionally "
            + "of one insurance product, each with the total of its lines in the user's offices. limit (default 50, at most 200) and "
            + "offset page. Needs READ_LOANINSURANCEREMITTANCE.")
    public String retrieveAll(
            @QueryParam("insuranceProductId") @Parameter(description = "insuranceProductId") final Long insuranceProductId,
            @QueryParam("limit") @Parameter(description = "at most 200") final Integer limit,
            @QueryParam("offset") @Parameter(description = "offset") final Integer offset) {
        this.context.authenticatedUser().validateHasReadPermission(RESOURCE);
        final int pageSize = limit == null || limit <= 0 ? 50 : Math.min(limit, MAX_LIMIT);
        return this.toApiJsonSerializer.serialize(this.store.remittances(this.officeScope.pattern(), insuranceProductId, pageSize,
                offset == null || offset < 0 ? 0 : offset));
    }

    @GET
    @Path("{remittanceId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Retrieve a remittance", operationId = "retrieveLoanInsuranceRemittance", description = "Its lines in the "
            + "user's offices, each with its ledger transaction and the loan charges whose premium it paid. Needs "
            + "READ_LOANINSURANCEREMITTANCE.")
    public String retrieveOne(@PathParam("remittanceId") @Parameter(description = "remittanceId") final Long remittanceId) {
        this.context.authenticatedUser().validateHasReadPermission(RESOURCE);
        return this.toApiJsonSerializer.serialize(this.store.remittance(remittanceId, this.officeScope.pattern())
                .orElseThrow(() -> LoanInsuranceNotFoundException.remittance(remittanceId)));
    }

    @POST
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Pay collected premium to the insurer", operationId = "createLoanInsuranceRemittance", description = ""
            + "insuranceProductId, bankAccountId (an asset account fit to post to, not a vault, till or transit cash account), "
            + "remittanceDate (optional, with dateFormat and locale; default and latest the business date), reference (optional, at "
            + "most 100; the journal entries' reference, default LIR and the remittance id). Refused when nothing is waiting in the "
            + "user's offices, or an office's books are closed for the date. One remittance of an insurance product at a time. Needs "
            + "CREATE_LOANINSURANCEREMITTANCE.")
    public String create(@Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().createLoanInsuranceRemittance().withJson(apiRequestBodyAsJson).build()));
    }
}
