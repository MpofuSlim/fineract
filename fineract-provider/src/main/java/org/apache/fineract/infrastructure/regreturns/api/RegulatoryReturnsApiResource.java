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
package org.apache.fineract.infrastructure.regreturns.api;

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
import jakarta.ws.rs.core.Response;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.commands.service.CommandWrapperBuilder;
import org.apache.fineract.commands.service.PortfolioCommandSourceWritePlatformService;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.apache.fineract.infrastructure.regreturns.service.RegulatoryService;
import org.apache.fineract.infrastructure.regreturns.service.RegulatoryService.Generated;
import org.apache.fineract.infrastructure.regreturns.service.RegulatoryService.SubmissionData;
import org.springframework.stereotype.Component;

@Path("/v1/regulatoryreturns")
@Component
@Tag(name = "Regulatory Returns", description = "A return the regulator asks for, defined once and worked out from the ledger for an "
        + "office and the offices under it, in one currency. Lines: HEADING (a title, no value), GL (the sum of GL accounts by code, a "
        + "trailing * for every code that starts with it; side DEBIT for accounts with a debit balance such as assets and expenses, CREDIT "
        + "for the others, so each shows positive; basis BALANCE as at the date or MOVEMENT over the period, for income and expenses) and "
        + "SUM (earlier lines added up, a leading - to subtract). Checks: two sums of lines that must agree, e.g. assets against "
        + "liabilities plus equity. A submission freezes the figures handed in and is refused while a check fails.")
@RequiredArgsConstructor
public class RegulatoryReturnsApiResource {

    private static final int MAX_LIMIT = 500;

    private final RegulatoryService service;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "List returns", operationId = "retrieveRegulatoryReturns", description = "By code. Needs READ_REGULATORYRETURN.")
    public String retrieveAll() {
        return this.toApiJsonSerializer.serialize(this.service.returns());
    }

    @GET
    @Path("{returnId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Retrieve a return", operationId = "retrieveRegulatoryReturn", description = "With its lines and checks. Needs "
            + "READ_REGULATORYRETURN.")
    public String retrieveOne(@PathParam("returnId") @Parameter(description = "returnId") final Long returnId) {
        return this.toApiJsonSerializer.serialize(this.service.regulatoryReturn(returnId));
    }

    @GET
    @Path("{returnId}/generate")
    @Produces({ MediaType.APPLICATION_JSON, "text/csv" })
    @Operation(summary = "Work a return out", operationId = "generateRegulatoryReturn", description = "officeId (default the user's own; "
            + "the office and every office under it, so head office gives the bank), currencyCode (required), asOfDate (yyyy-MM-dd, "
            + "default and latest the business date), fromDate (yyyy-MM-dd, default 1 January of the as-of year: where MOVEMENT lines "
            + "start). Each line's value, each check with its difference, and passed. Nothing is written. format=csv returns a CSV file. "
            + "Needs READ_REGULATORYRETURN.")
    public Response generate(@PathParam("returnId") @Parameter(description = "returnId") final Long returnId,
            @QueryParam("officeId") @Parameter(description = "officeId") final Long officeId,
            @QueryParam("currencyCode") @Parameter(description = "currencyCode") final String currencyCode,
            @QueryParam("asOfDate") @Parameter(description = "yyyy-MM-dd") final String asOfDate,
            @QueryParam("fromDate") @Parameter(description = "yyyy-MM-dd") final String fromDate,
            @QueryParam("format") @Parameter(description = "csv for a CSV file") final String format) {
        final Generated generated = this.service.generate(returnId, officeId, currencyCode, date("asOfDate", asOfDate),
                date("fromDate", fromDate));
        if (RegulatoryCsv.wanted(format)) {
            return RegulatoryCsv.generated(generated);
        }
        return Response.ok(this.toApiJsonSerializer.serialize(generated), MediaType.APPLICATION_JSON).build();
    }

    @GET
    @Path("{returnId}/submissions")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "A return's submissions", operationId = "retrieveRegulatoryReturnSubmissions", description = "Newest first, in "
            + "the user's offices, without their figures (retrieve one for those). limit (default 50, at most 500) and offset page. Needs "
            + "READ_REGULATORYRETURN.")
    public String submissions(@PathParam("returnId") @Parameter(description = "returnId") final Long returnId,
            @QueryParam("limit") @Parameter(description = "limit") final Integer limit,
            @QueryParam("offset") @Parameter(description = "offset") final Integer offset) {
        return this.toApiJsonSerializer.serialize(this.service.submissions(returnId,
                limit == null || limit <= 0 ? 50 : Math.min(limit, MAX_LIMIT), offset == null || offset < 0 ? 0 : offset));
    }

    @GET
    @Path("submissions/{submissionId}")
    @Produces({ MediaType.APPLICATION_JSON, "text/csv" })
    @Operation(summary = "Retrieve a submission", operationId = "retrieveRegulatoryReturnSubmission", description = "With the figures "
            + "as they were handed in (result), whatever has been posted since. format=csv returns them as a CSV file. Needs "
            + "READ_REGULATORYRETURN.")
    public Response submission(@PathParam("submissionId") @Parameter(description = "submissionId") final Long submissionId,
            @QueryParam("format") @Parameter(description = "csv for a CSV file") final String format) {
        final SubmissionData submission = this.service.submission(submissionId);
        if (RegulatoryCsv.wanted(format)) {
            return RegulatoryCsv.generated(submission.result());
        }
        return Response.ok(this.toApiJsonSerializer.serialize(submission), MediaType.APPLICATION_JSON).build();
    }

    @POST
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Define a return", operationId = "createRegulatoryReturn", description = "code (unique, letters, digits, . _ -, "
            + "at most 30), name (at most 150), description (at most 500), frequency (DAILY, WEEKLY, MONTHLY, QUARTERLY, "
            + "SEMI_ANNUAL, ANNUAL, AD_HOC), lines ([{code, label, type, glCodes, side, basis, sumOf}]: a SUM line adds up lines above it) and checks ([{name, left, right}], each side "
            + "a list of line codes, a leading - to subtract; agreement within half a cent). Every problem in the definition comes back "
            + "at once. Needs CREATE_REGULATORYRETURN.")
    public String create(@Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().createRegulatoryReturn().withJson(apiRequestBodyAsJson).build()));
    }

    @PUT
    @Path("{returnId}")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Change a return", operationId = "updateRegulatoryReturn", description = "Any of the create fields; lines and "
            + "checks are each replaced whole. Submissions already made keep their figures. Needs UPDATE_REGULATORYRETURN.")
    public String update(@PathParam("returnId") @Parameter(description = "returnId") final Long returnId,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().updateRegulatoryReturn(returnId).withJson(apiRequestBodyAsJson).build()));
    }

    @POST
    @Path("{returnId}/submissions")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Submit a return", operationId = "submitRegulatoryReturn", description = "officeId, currencyCode, asOfDate and "
            + "fromDate as for generate (dates with dateFormat and locale), reference (e.g. the regulator's acknowledgement, at most "
            + "100) and note (at most 1000). Works the return out and freezes it; refused with "
            + "error.msg.regulatoryreturn.checks.failed while a check fails. resourceId is the submission. Needs "
            + "CREATE_REGULATORYRETURNSUBMISSION.")
    public String submit(@PathParam("returnId") @Parameter(description = "returnId") final Long returnId,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().submitRegulatoryReturn(returnId).withJson(apiRequestBodyAsJson).build()));
    }

    private static LocalDate date(final String name, final String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(value.trim());
        } catch (final DateTimeParseException e) {
            throw new PlatformApiDataValidationException(
                    List.of(ApiParameterError.parameterError("validation.msg." + name + ".invalid", name + ": yyyy-MM-dd", name, value)),
                    e);
        }
    }
}
