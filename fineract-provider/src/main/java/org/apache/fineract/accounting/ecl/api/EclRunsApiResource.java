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
package org.apache.fineract.accounting.ecl.api;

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
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.accounting.ecl.exception.EclNotFoundException;
import org.apache.fineract.accounting.ecl.service.EclService;
import org.apache.fineract.accounting.ecl.service.EclStore;
import org.apache.fineract.commands.service.CommandWrapperBuilder;
import org.apache.fineract.commands.service.PortfolioCommandSourceWritePlatformService;
import org.apache.fineract.infrastructure.core.exception.UnrecognizedQueryParamException;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.apache.fineract.infrastructure.security.service.OfficeScope;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.springframework.stereotype.Component;

@Path("/v1/eclruns")
@Component
@Tag(name = "Expected Credit Loss Runs", description = "A run stages every active loan in the user's offices (head office runs the "
        + "bank) and works out its expected credit loss: exposure (principal and interest outstanding) x probability of default of its "
        + "stage x loss given default. It then sets the loss allowance of each office and currency to the sum, posting the difference "
        + "from what the allowance account holds: an increase debits the expense account and credits the allowance, a release the "
        + "reverse. Stage reasons: PERFORMING, DAYS_PAST_DUE, CHARGED_OFF, PROBATION (improved, still within the model's probation "
        + "days), OVERRIDE. Balances are read as they are when the run is made; asOfDate is the date the arrears are measured to and the "
        + "postings are dated.")
@RequiredArgsConstructor
public class EclRunsApiResource {

    private static final int MAX_LIMIT = 500;

    private final PlatformSecurityContext context;
    private final EclService service;
    private final EclStore store;
    private final OfficeScope officeScope;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;

    @GET
    @Path("preview")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "What a run would post", operationId = "previewEclRun", description = "asOfDate (yyyy-MM-dd, default the "
            + "business date): loans by currency and stage with their exposure and expected credit loss, and per office and currency "
            + "the allowance held, the allowance needed and the movement. Nothing is written. Needs READ_ECL.")
    public String preview(@QueryParam("asOfDate") @Parameter(description = "yyyy-MM-dd") final String asOfDate) {
        return this.toApiJsonSerializer.serialize(this.service.preview(date(asOfDate)));
    }

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "List runs", operationId = "retrieveEclRuns", description = "Newest first. limit (default 50, at most 500) and "
            + "offset page. Needs READ_ECL.")
    public String retrieveAll(@QueryParam("limit") @Parameter(description = "limit") final Integer limit,
            @QueryParam("offset") @Parameter(description = "offset") final Integer offset) {
        this.context.authenticatedUser().validateHasReadPermission("ECL");
        return this.toApiJsonSerializer.serialize(this.store.runs(page(limit), offset == null || offset < 0 ? 0 : offset));
    }

    @GET
    @Path("{runId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Retrieve a run", operationId = "retrieveEclRun", description = "Its loans by currency and stage, and its "
            + "postings, in the user's offices. Needs READ_ECL.")
    public String retrieveOne(@PathParam("runId") @Parameter(description = "runId") final Long runId) {
        this.context.authenticatedUser().validateHasReadPermission("ECL");
        return this.toApiJsonSerializer
                .serialize(this.store.run(runId, this.officeScope.pattern()).orElseThrow(() -> EclNotFoundException.run(runId)));
    }

    @GET
    @Path("{runId}/loans")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "A run's loans", operationId = "retrieveEclRunLoans", description = "Largest loss first, optionally of one "
            + "stage or office: days past due, the stage the arrears alone give, the stage and why, exposure, probability of default, "
            + "loss given default and expected credit loss. limit (default 50, at most 500) and offset page. Needs READ_ECL.")
    public String loans(@PathParam("runId") @Parameter(description = "runId") final Long runId,
            @QueryParam("stage") @Parameter(description = "1, 2 or 3") final Integer stage,
            @QueryParam("officeId") @Parameter(description = "officeId") final Long officeId,
            @QueryParam("limit") @Parameter(description = "limit") final Integer limit,
            @QueryParam("offset") @Parameter(description = "offset") final Integer offset) {
        this.context.authenticatedUser().validateHasReadPermission("ECL");
        this.store.run(runId, this.officeScope.pattern()).orElseThrow(() -> EclNotFoundException.run(runId));
        return this.toApiJsonSerializer.serialize(this.store.runLoans(runId, this.officeScope.pattern(), stage, officeId, page(limit),
                offset == null || offset < 0 ? 0 : offset));
    }

    @GET
    @Path("loanstage/{loanId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "A loan's stage", operationId = "retrieveEclLoanStage", description = "Where the last run left it (memory: its "
            + "stage before overrides and when it last met that stage's criteria), its overrides, and its line in each run (newest "
            + "first, at most 60). Needs READ_ECL.")
    public String loanStage(@PathParam("loanId") @Parameter(description = "loanId") final Long loanId) {
        return this.toApiJsonSerializer.serialize(this.service.loanStage(loanId));
    }

    @POST
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Make a run", operationId = "runEcl", description = "asOfDate (optional, with dateFormat and locale; default and "
            + "latest the business date, and not before the last run's). Refused when no model exists or an office's books are closed "
            + "for the date. One run at a time. Loans whose product is on no model and with no default model are skipped (counted). "
            + "Needs CREATE_ECLRUN.")
    public String run(@Parameter(hidden = true) final String apiRequestBodyAsJson) {
        final String json = apiRequestBodyAsJson == null || apiRequestBodyAsJson.isBlank() ? "{}" : apiRequestBodyAsJson;
        return this.toApiJsonSerializer.serialize(
                this.commandsSourceWritePlatformService.logCommandSource(new CommandWrapperBuilder().runEcl().withJson(json).build()));
    }

    private static int page(final Integer limit) {
        return limit == null || limit <= 0 ? 50 : Math.min(limit, MAX_LIMIT);
    }

    private static LocalDate date(final String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(value.trim());
        } catch (final DateTimeParseException e) {
            throw new UnrecognizedQueryParamException("asOfDate", value, "yyyy-MM-dd");
        }
    }
}
