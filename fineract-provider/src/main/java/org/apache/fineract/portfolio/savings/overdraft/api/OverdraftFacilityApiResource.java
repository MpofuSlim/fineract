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
package org.apache.fineract.portfolio.savings.overdraft.api;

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
import org.apache.fineract.commands.service.CommandWrapperBuilder;
import org.apache.fineract.commands.service.PortfolioCommandSourceWritePlatformService;
import org.apache.fineract.infrastructure.core.exception.UnrecognizedQueryParamException;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.apache.fineract.infrastructure.security.service.OfficeScope;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.creditarrangement.CreditArrangementNotFoundException;
import org.apache.fineract.portfolio.savings.overdraft.OverdraftFacilityService;
import org.apache.fineract.portfolio.savings.overdraft.OverdraftFacilityStore;
import org.springframework.stereotype.Component;

@Path("/v1/savingsaccounts/{savingsId}/overdraftfacility")
@Component
@Tag(name = "Overdraft Facilities", description = "An overdraft limit on an active savings account, from a start date to an expiry date, "
        + "at an overdraft rate, with a review date. OVERDRAFT is drawn and repaid freely; REVOLVING also owes a minimum repayment after "
        + "each monthly statement (the larger of a percent of what is drawn and an amount, due paymentDueDays after the statement). "
        + "After the expiry date the account may no longer be overdrawn; the nightly Expire Overdraft Facilities job takes the "
        + "overdraft away.")
@RequiredArgsConstructor
public class OverdraftFacilityApiResource {

    private final PlatformSecurityContext context;
    private final OverdraftFacilityService service;
    private final OverdraftFacilityStore store;
    private final OfficeScope officeScope;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "The facility and where the account stands", operationId = "retrieveOverdraftFacility", description = "Terms, what "
            + "is drawn and available, days overdrawn, days over the limit (after the facility ends, any overdrawn amount is over it), "
            + "the latest statement of a revolving facility, and every change. Needs READ_SAVINGSOVERDRAFT.")
    public String get(@PathParam("savingsId") @Parameter(description = "savingsId") final Long savingsId) {
        this.context.authenticatedUser().validateHasReadPermission("SAVINGSOVERDRAFT");
        if (!this.officeScope.sees(this.store.account(savingsId).map(OverdraftFacilityStore.Account::officeId).orElse(null))) {
            throw new CreditArrangementNotFoundException("savingsoverdraft", savingsId);
        }
        return this.toApiJsonSerializer.serialize(this.service.view(savingsId, true)
                .orElseThrow(() -> new CreditArrangementNotFoundException("savingsoverdraft", savingsId)));
    }

    @POST
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Grant, or cancel, a facility", operationId = "grantOverdraftFacility", description = "Grant: facilityType "
            + "(OVERDRAFT, the default, or REVOLVING), limit, interestRate (optional: the product's), startDate (default today), "
            + "expiryDate, reviewDate, and for REVOLVING minRepaymentPercent and/or minRepaymentAmount, billingDay (1-28), "
            + "paymentDueDays (default 14); note. Needs CREATE_SAVINGSOVERDRAFT. ?command=cancel with a reason: the account may no "
            + "longer be overdrawn. Needs CANCEL_SAVINGSOVERDRAFT.")
    public String grant(@PathParam("savingsId") @Parameter(description = "savingsId") final Long savingsId,
            @QueryParam("command") @Parameter(description = "command") final String command,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        final CommandWrapperBuilder builder = new CommandWrapperBuilder();
        if (command == null || command.isBlank()) {
            builder.grantOverdraftFacility(savingsId);
        } else if ("cancel".equals(command)) {
            builder.cancelOverdraftFacility(savingsId);
        } else {
            throw new UnrecognizedQueryParamException("command", command);
        }
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService.logCommandSource(
                builder.withJson(apiRequestBodyAsJson == null || apiRequestBodyAsJson.isBlank() ? "{}" : apiRequestBodyAsJson).build()));
    }

    @PUT
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Adjust the terms", operationId = "adjustOverdraftFacility", description = "limit, interestRate, expiryDate, "
            + "reviewDate, and for REVOLVING the minimum repayment, billingDay and paymentDueDays; note. Lowering the limit below what "
            + "is drawn puts the account in arrears. Every change is kept. Needs UPDATE_SAVINGSOVERDRAFT.")
    public String adjust(@PathParam("savingsId") @Parameter(description = "savingsId") final Long savingsId,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().adjustOverdraftFacility(savingsId).withJson(apiRequestBodyAsJson).build()));
    }
}
