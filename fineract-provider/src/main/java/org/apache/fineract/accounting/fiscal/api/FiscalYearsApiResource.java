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
package org.apache.fineract.accounting.fiscal.api;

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
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Locale;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.accounting.fiscal.service.FiscalService;
import org.apache.fineract.commands.service.CommandWrapperBuilder;
import org.apache.fineract.commands.service.PortfolioCommandSourceWritePlatformService;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.infrastructure.core.exception.UnrecognizedQueryParamException;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.springframework.stereotype.Component;

@Path("/v1/fiscalyears")
@Component
@Tag(name = "Fiscal Years", description = "The bank's fiscal years, each split into contiguous periods: calendar months (MONTHLY), "
        + "quarters (QUARTERLY), or periods the bank defines by their last days (CUSTOM). Closing a period closes the books of every "
        + "office up to its last day (an interim GL closure per office), so nothing can be posted into it any more; periods close in "
        + "order and the latest closed one can be reopened. Closing the year posts each office's income and expenses for the year to "
        + "retained earnings, per currency, dated the year's last day, and closes every office at the year end: PRELIMINARY (users "
        + "holding POSTADJUSTMENT_JOURNALENTRY can still post adjusting entries) or FINAL (nothing posts any more). A preliminary "
        + "year is made FINAL later, which first closes what the adjustments added. Period and year closes are made by a head office "
        + "user.")
@RequiredArgsConstructor
public class FiscalYearsApiResource {

    private final FiscalService service;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "List fiscal years", operationId = "retrieveFiscalYears", description = "Earliest first, each with its periods "
            + "and the closing entries posted for it. Needs READ_FISCALYEAR.")
    public String years() {
        return this.toApiJsonSerializer.serialize(this.service.years());
    }

    @GET
    @Path("periods")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "The period a date falls in", operationId = "retrieveFiscalPeriodAt", description = "date (yyyy-MM-dd; "
            + "default the business date). 404 when no fiscal year covers it. Needs READ_FISCALYEAR.")
    public String periodAt(@QueryParam("date") @Parameter(description = "yyyy-MM-dd") final String date) {
        return this.toApiJsonSerializer.serialize(
                this.service.periodAt(date == null || date.isBlank() ? DateUtils.getBusinessLocalDate() : parseDate("date", date)));
    }

    @GET
    @Path("{yearId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Retrieve a fiscal year", operationId = "retrieveFiscalYear", description = "With its periods (each with how "
            + "many offices its close closed) and its closing entries. Needs READ_FISCALYEAR.")
    public String year(@PathParam("yearId") @Parameter(description = "yearId") final Long yearId) {
        return this.toApiJsonSerializer.serialize(this.service.year(yearId));
    }

    @POST
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Create a fiscal year", operationId = "createFiscalYear", description = "name (unique, at most 50), startDate, "
            + "endDate (default a year after startDate, less a day; at most 24 months), periodScheme (MONTHLY or QUARTERLY: the year "
            + "starts on the first of a month and ends on the last day of one; CUSTOM: periods, a list of {name (optional), endDate} in "
            + "order, the last ending on the year's last day; at most 53), with dateFormat and locale. Years follow one another: a new "
            + "year starts the day after the last one ends (or ends the day before the first one starts). Needs CREATE_FISCALYEAR.")
    public String create(@Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().createFiscalYear().withJson(apiRequestBodyAsJson).build()));
    }

    @PUT
    @Path("{yearId}")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Change a fiscal year", operationId = "updateFiscalYear", description = "name at any time; endDate, "
            + "periodScheme and periods only while none of its periods is closed (the periods are then laid out again). The end of a "
            + "year followed by another cannot move. Needs UPDATE_FISCALYEAR.")
    public String update(@PathParam("yearId") @Parameter(description = "yearId") final Long yearId,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().updateFiscalYear(yearId).withJson(apiRequestBodyAsJson).build()));
    }

    @DELETE
    @Path("{yearId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Delete a fiscal year", operationId = "deleteFiscalYear", description = "Only while none of its periods is "
            + "closed, and only the first or the last year. Needs DELETE_FISCALYEAR.")
    public String delete(@PathParam("yearId") @Parameter(description = "yearId") final Long yearId) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().deleteFiscalYear(yearId).withJson("{}").build()));
    }

    @POST
    @Path("{yearId}")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Close a fiscal year", operationId = "closeFiscalYear", description = "command=close. closureType PRELIMINARY "
            + "or FINAL; retainedEarningsAccountId (an enabled equity detail account) and/or retainedEarningsAccounts ([{currencyCode, "
            + "accountId}], for accounts kept in one currency); comments (optional). Every period but the last must be closed, the "
            + "year must have ended, the year before must be closed (FINAL for a final close), and no office may be closed on or after "
            + "the year's last day. Making a preliminary year FINAL reuses its retained earnings accounts unless others are named. "
            + "Needs CLOSE_FISCALYEAR.")
    public String close(@PathParam("yearId") @Parameter(description = "yearId") final Long yearId,
            @QueryParam("command") @Parameter(description = "close") final String command,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        if (!"close".equals(command)) {
            throw new UnrecognizedQueryParamException("command", command);
        }
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().closeFiscalYear(yearId).withJson(body(apiRequestBodyAsJson)).build()));
    }

    @POST
    @Path("{yearId}/periods/{periodNumber}")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Close or reopen a fiscal period", operationId = "fiscalPeriodCommand", description = "command=close: closes "
            + "every office's books up to the period's last day (offices already closed further are left as they are; closing again "
            + "closes offices opened since). Periods close in order, once ended; the year's last period closes with the year. "
            + "command=reopen: the latest closed period of an open year, removing the closures its close made. Body: {} or "
            + "{\"comments\"}. Needs CLOSE_FISCALPERIOD or REOPEN_FISCALPERIOD.")
    public String periodCommand(@PathParam("yearId") @Parameter(description = "yearId") final Long yearId,
            @PathParam("periodNumber") @Parameter(description = "periodNumber, from 1") final Long periodNumber,
            @QueryParam("command") @Parameter(description = "close or reopen") final String command,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        final String action = command == null ? "" : command.toUpperCase(Locale.ROOT);
        if (!List.of("CLOSE", "REOPEN").contains(action)) {
            throw new UnrecognizedQueryParamException("command", command);
        }
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService.logCommandSource(new CommandWrapperBuilder()
                .fiscalPeriodCommand(yearId, periodNumber, action).withJson(body(apiRequestBodyAsJson)).build()));
    }

    private static String body(final String json) {
        return json == null || json.isBlank() ? "{}" : json;
    }

    private static LocalDate parseDate(final String name, final String value) {
        try {
            return LocalDate.parse(value);
        } catch (DateTimeParseException e) {
            throw new PlatformApiDataValidationException(List.of(ApiParameterError
                    .parameterErrorWithValue("validation.msg.fiscalyear." + name + ".invalid", name + ": yyyy-MM-dd.", name, value)), e);
        }
    }
}
