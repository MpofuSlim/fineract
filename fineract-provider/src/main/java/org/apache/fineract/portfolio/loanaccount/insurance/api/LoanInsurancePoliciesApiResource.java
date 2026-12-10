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
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.commands.domain.CommandWrapper;
import org.apache.fineract.commands.service.CommandWrapperBuilder;
import org.apache.fineract.commands.service.PortfolioCommandSourceWritePlatformService;
import org.apache.fineract.infrastructure.core.exception.UnrecognizedQueryParamException;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.apache.fineract.infrastructure.security.service.OfficeScope;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.loanaccount.insurance.exception.LoanInsuranceNotFoundException;
import org.apache.fineract.portfolio.loanaccount.insurance.service.LoanInsuranceRules;
import org.apache.fineract.portfolio.loanaccount.insurance.service.LoanInsuranceStore;
import org.springframework.stereotype.Component;

@Path("/v1/loaninsurancepolicies")
@Component
@Tag(name = "Loan Insurance Policies", description = "A loan gets a policy when it is disbursed carrying the premium charge of an "
        + "active insurance product its loan product offers. The policy covers what was disbursed (sumInsured, raised by later "
        + "tranches) from disbursal to maturity. status: ACTIVE, CANCELLED, CLAIMED (a claim on it was paid). A claim is LODGED, "
        + "then PAID (the insurer's money arrived as a repayment on the loan, named by transactionId) or REJECTED; a policy has at "
        + "most one open claim. Undoing a disbursal removes its policies, or cancels the ones a claim or a remittance names; it is "
        + "refused while a claim is open. Only policies of loans in the user's offices.")
@RequiredArgsConstructor
public class LoanInsurancePoliciesApiResource {

    private static final String RESOURCE = "LOANINSURANCEPOLICY";
    private static final int MAX_LIMIT = 200;

    private final PlatformSecurityContext context;
    private final LoanInsuranceStore store;
    private final OfficeScope officeScope;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "List policies", operationId = "retrieveLoanInsurancePolicies", description = "Newest first, optionally of one "
            + "loan (loanId), one insurance product (insuranceProductId) or one status. premiumCollected is what the loan has paid of "
            + "the premium charge; premiumRemitted what of it went to the insurer. limit (default 50, at most 200) and offset page. "
            + "Needs READ_LOANINSURANCEPOLICY.")
    public String retrieveAll(@QueryParam("loanId") @Parameter(description = "loanId") final Long loanId,
            @QueryParam("insuranceProductId") @Parameter(description = "insuranceProductId") final Long insuranceProductId,
            @QueryParam("status") @Parameter(description = "ACTIVE, CANCELLED or CLAIMED") final String status,
            @QueryParam("limit") @Parameter(description = "at most 200") final Integer limit,
            @QueryParam("offset") @Parameter(description = "offset") final Integer offset) {
        this.context.authenticatedUser().validateHasReadPermission(RESOURCE);
        String wanted = null;
        if (status != null && !status.isBlank()) {
            wanted = status.trim().toUpperCase(java.util.Locale.ROOT);
            if (!LoanInsuranceRules.POLICY_STATUSES.contains(wanted)) {
                throw new UnrecognizedQueryParamException("status", status, LoanInsuranceRules.POLICY_STATUSES.toArray());
            }
        }
        final int pageSize = limit == null || limit <= 0 ? 50 : Math.min(limit, MAX_LIMIT);
        return this.toApiJsonSerializer.serialize(this.store.policies(this.officeScope.pattern(), loanId, insuranceProductId, wanted,
                pageSize, offset == null || offset < 0 ? 0 : offset));
    }

    @GET
    @Path("{policyId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Retrieve a policy", operationId = "retrieveLoanInsurancePolicy", description = "With its claims. Needs "
            + "READ_LOANINSURANCEPOLICY.")
    public String retrieveOne(@PathParam("policyId") @Parameter(description = "policyId") final Long policyId) {
        this.context.authenticatedUser().validateHasReadPermission(RESOURCE);
        return this.toApiJsonSerializer.serialize(
                this.store.policy(policyId, this.officeScope.pattern()).orElseThrow(() -> LoanInsuranceNotFoundException.policy(policyId)));
    }

    @PUT
    @Path("{policyId}")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Change the policy number", operationId = "updateLoanInsurancePolicy", description = "policyNumber: the "
            + "insurer's number (unique, at most 60, not starting with LI-, which the system's own numbers use). Needs "
            + "UPDATE_LOANINSURANCEPOLICY.")
    public String update(@PathParam("policyId") @Parameter(description = "policyId") final Long policyId,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().updateLoanInsurancePolicy(policyId).withJson(apiRequestBodyAsJson).build()));
    }

    @POST
    @Path("{policyId}")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Cancel the policy", operationId = "cancelLoanInsurancePolicy", description = "command=cancel with reason "
            + "(at most 500). Only an active policy with no open claim. Needs CANCEL_LOANINSURANCEPOLICY.")
    public String command(@PathParam("policyId") @Parameter(description = "policyId") final Long policyId,
            @QueryParam("command") @Parameter(description = "cancel") final String command,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        if (!"cancel".equals(command)) {
            throw new UnrecognizedQueryParamException("command", command, "cancel");
        }
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().cancelLoanInsurancePolicy(policyId).withJson(apiRequestBodyAsJson).build()));
    }

    @POST
    @Path("{policyId}/claims")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Lodge a claim", operationId = "lodgeLoanInsuranceClaim", description = "claimType (DEATH, DISABILITY, "
            + "RETRENCHMENT, CRITICAL_ILLNESS, OTHER), eventDate (with dateFormat and locale; within the cover, not after the business "
            + "date), amount (optional, with locale; default what the loan owes now), note (optional, at most 1000). Only on an active "
            + "policy with no open claim. Needs CREATE_LOANINSURANCECLAIM.")
    public String lodge(@PathParam("policyId") @Parameter(description = "policyId") final Long policyId,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().lodgeLoanInsuranceClaim(policyId).withJson(apiRequestBodyAsJson).build()));
    }

    @POST
    @Path("{policyId}/claims/{claimId}")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Settle or reject a claim", operationId = "decideLoanInsuranceClaim", description = "command=settle with "
            + "transactionId (the repayment on the loan that brought in the insurer's payment: not undone, not before the event, not "
            + "settling another claim) and an optional note; the claim becomes PAID with that repayment's amount and the policy "
            + "CLAIMED. Needs SETTLE_LOANINSURANCECLAIM. command=reject with reason (at most 500); the policy stays active. Needs "
            + "REJECT_LOANINSURANCECLAIM. Only a lodged claim.")
    public String decide(@PathParam("policyId") @Parameter(description = "policyId") final Long policyId,
            @PathParam("claimId") @Parameter(description = "claimId") final Long claimId,
            @QueryParam("command") @Parameter(description = "settle or reject") final String command,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        final CommandWrapperBuilder builder = new CommandWrapperBuilder();
        final CommandWrapper request;
        if ("settle".equals(command)) {
            request = builder.settleLoanInsuranceClaim(policyId, claimId).withJson(apiRequestBodyAsJson).build();
        } else if ("reject".equals(command)) {
            request = builder.rejectLoanInsuranceClaim(policyId, claimId).withJson(apiRequestBodyAsJson).build();
        } else {
            throw new UnrecognizedQueryParamException("command", command, "settle", "reject");
        }
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService.logCommandSource(request));
    }
}
