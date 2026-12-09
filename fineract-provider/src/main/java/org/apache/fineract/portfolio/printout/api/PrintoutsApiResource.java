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
package org.apache.fineract.portfolio.printout.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.exception.UnrecognizedQueryParamException;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.apache.fineract.portfolio.printout.service.PrintKind;
import org.apache.fineract.portfolio.printout.service.PrintoutService;
import org.springframework.stereotype.Component;

@Path("/v1/printouts")
@Component
@Tag(name = "Printouts", description = "A record printed on the bank's layout, as HTML ready for the browser to print: a receipt slip "
        + "for a savings or loan transaction, a voucher for a journal posting (a teller's cash posting included), a certificate for a "
        + "fixed or recurring deposit. POST, because each printout is registered: the first is the original, each later one a numbered "
        + "copy the layout can mark (duplicate, copy). Printing needs the right to read the record, in the user's offices. templateId "
        + "picks a layout of the kind; without it, the kind's default, else the built-in one.")
@RequiredArgsConstructor
public class PrintoutsApiResource {

    private static final int MAX_LIMIT = 500;

    private final PrintoutService service;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;

    @POST
    @Path("savingstransactions/{transactionId}")
    @Produces({ MediaType.TEXT_HTML })
    @Operation(summary = "A savings transaction's receipt slip", operationId = "printSavingsReceipt", description = "Needs READ_SAVINGSACCOUNT.")
    public String savingsReceipt(@PathParam("transactionId") @Parameter(description = "transactionId") final Long transactionId,
            @QueryParam("templateId") @Parameter(description = "a SAVINGS_RECEIPT template") final Long templateId) {
        return this.service.savingsReceipt(transactionId, templateId);
    }

    @POST
    @Path("loantransactions/{transactionId}")
    @Produces({ MediaType.TEXT_HTML })
    @Operation(summary = "A loan transaction's receipt slip", operationId = "printLoanReceipt", description = "Needs READ_LOAN.")
    public String loanReceipt(@PathParam("transactionId") @Parameter(description = "transactionId") final Long transactionId,
            @QueryParam("templateId") @Parameter(description = "a LOAN_RECEIPT template") final Long templateId) {
        return this.service.loanReceipt(transactionId, templateId);
    }

    @POST
    @Path("vouchers/{transactionId}")
    @Produces({ MediaType.TEXT_HTML })
    @Operation(summary = "A journal posting's voucher", operationId = "printVoucher", description = "Every journal entry line with this "
            + "transaction id (as the journal entries endpoint shows it, e.g. S12 or L7), with debit and credit totals. Needs "
            + "READ_JOURNALENTRY.")
    public String voucher(@PathParam("transactionId") @Parameter(description = "the journal transaction id") final String transactionId,
            @QueryParam("templateId") @Parameter(description = "a VOUCHER template") final Long templateId) {
        return this.service.voucher(transactionId, templateId);
    }

    @POST
    @Path("depositcertificates/{savingsAccountId}")
    @Produces({ MediaType.TEXT_HTML })
    @Operation(summary = "A fixed or recurring deposit's certificate", operationId = "printDepositCertificate", description = "Only for "
            + "an activated fixed or recurring deposit (403 otherwise). Needs READ_FIXEDDEPOSITACCOUNT or READ_RECURRINGDEPOSITACCOUNT.")
    public String depositCertificate(
            @PathParam("savingsAccountId") @Parameter(description = "savingsAccountId") final Long savingsAccountId,
            @QueryParam("templateId") @Parameter(description = "a DEPOSIT_CERTIFICATE template") final Long templateId) {
        return this.service.depositCertificate(savingsAccountId, templateId);
    }

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "The print register", operationId = "retrievePrintouts", description = "Newest first, in the user's offices. "
            + "kind and recordRef (the id printed) filter; limit (default 100, at most 500) and offset page. Needs READ_PRINTOUT.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(array = @ArraySchema(schema = @Schema(implementation = PrintoutsApiResourceSwagger.Printout.class)))) })
    public String register(@QueryParam("kind") @Parameter(description = "kind") final String kind,
            @QueryParam("recordRef") @Parameter(description = "the id printed") final String recordRef,
            @QueryParam("limit") @Parameter(description = "at most 500") final Integer limit,
            @QueryParam("offset") @Parameter(description = "offset") final Integer offset) {
        PrintKind found = null;
        if (kind != null) {
            found = PrintKind.of(kind);
            if (found == null) {
                throw new UnrecognizedQueryParamException("kind", kind, (Object[]) PrintKind.values());
            }
        }
        final int pageSize = limit == null || limit <= 0 ? 100 : Math.min(limit, MAX_LIMIT);
        return this.toApiJsonSerializer.serialize(
                this.service.register(found == null ? null : found.name(), recordRef, pageSize, offset == null || offset < 0 ? 0 : offset));
    }
}
