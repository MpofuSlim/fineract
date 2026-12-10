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
package org.apache.fineract.portfolio.loanaccount.cardrepayment;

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
import java.util.Locale;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.commands.service.CommandWrapperBuilder;
import org.apache.fineract.commands.service.PortfolioCommandSourceWritePlatformService;
import org.apache.fineract.infrastructure.core.exception.UnrecognizedQueryParamException;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.springframework.stereotype.Component;

@Path("/v1/cardloanrepayments")
@Component
@Tag(name = "Card Loan Repayments", description = "A card payment the card processor has settled, posted as a repayment on a loan, "
        + "once per processor reference. The same reference sent again for the same loan and amount answers the first posting "
        + "(replayed: true); for a different loan or amount it is refused. The repayment is an ordinary loan repayment carrying the "
        + "reference as its receipt number and its external id (card:<reference>). A chargeback reverses it.")
@RequiredArgsConstructor
public class CardLoanRepaymentsApiResource {

    private final CardLoanRepaymentService service;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "List card loan repayments", operationId = "retrieveCardLoanRepayments", description = "Newest first, on loans "
            + "in the user's office or under it; by loanId, status (POSTED or REVERSED) and processorReference. Needs "
            + "READ_CARDLOANREPAYMENT.")
    public String list(@QueryParam("loanId") @Parameter(description = "loanId") final Long loanId,
            @QueryParam("status") @Parameter(description = "POSTED or REVERSED") final String status,
            @QueryParam("processorReference") @Parameter(description = "processorReference") final String processorReference) {
        final String wanted = status == null || status.isBlank() ? null : status.trim().toUpperCase(Locale.ROOT);
        if (wanted != null && !CardLoanRepaymentStore.POSTED.equals(wanted) && !CardLoanRepaymentStore.REVERSED.equals(wanted)) {
            throw new UnrecognizedQueryParamException("status", status);
        }
        return this.toApiJsonSerializer.serialize(this.service.list(loanId, wanted,
                processorReference == null || processorReference.isBlank() ? null : processorReference.trim()));
    }

    @GET
    @Path("{repaymentId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Retrieve a card loan repayment", operationId = "retrieveCardLoanRepayment", description = "Needs "
            + "READ_CARDLOANREPAYMENT.")
    public String one(@PathParam("repaymentId") @Parameter(description = "repaymentId") final Long repaymentId) {
        return this.toApiJsonSerializer.serialize(this.service.one(repaymentId));
    }

    @POST
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Post a card payment as a loan repayment", operationId = "createCardLoanRepayment", description = "loanId (an "
            + "active loan), amount, processorReference (1 to 50 characters, once only), paymentTypeId, transactionDate (default "
            + "today; with locale and dateFormat), cardRef, note. Needs CREATE_CARDLOANREPAYMENT.")
    public String create(@Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService.logCommandSource(new CommandWrapperBuilder()
                .cardCommand("CARDLOANREPAYMENT", "CREATE", null, "/cardloanrepayments").withJson(apiRequestBodyAsJson).build()));
    }

    @POST
    @Path("{repaymentId}")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Reverse a card loan repayment", operationId = "cardLoanRepaymentCommand", description = "command=reverse "
            + "{reason}: a chargeback; the repayment is undone (REVERSE_CARDLOANREPAYMENT).")
    public String command(@PathParam("repaymentId") @Parameter(description = "repaymentId") final Long repaymentId,
            @QueryParam("command") @Parameter(description = "reverse") final String command,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        if (command == null || !"reverse".equals(command.trim().toLowerCase(Locale.ROOT))) {
            throw new UnrecognizedQueryParamException("command", command);
        }
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService.logCommandSource(new CommandWrapperBuilder()
                .cardCommand("CARDLOANREPAYMENT", "REVERSE", repaymentId, "/cardloanrepayments/" + repaymentId + "?command=reverse")
                .withJson(apiRequestBodyAsJson).build()));
    }
}
