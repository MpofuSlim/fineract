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
package org.apache.fineract.accounting.profitability.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.accounting.profitability.service.ProfitabilityService;
import org.apache.fineract.commands.service.CommandWrapperBuilder;
import org.apache.fineract.commands.service.PortfolioCommandSourceWritePlatformService;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.springframework.stereotype.Component;

@Path("/v1/profitability")
@Component
@Tag(name = "Profitability", description = "Income, expenses and net profit from the ledger, by office, by profit centre (see "
        + "Profit Centres) or by both, between two dates in one currency. Cost allocation rules move shared costs, such as head "
        + "office costs, from a source office or profit centre to targets: equally, in proportion to the targets' income, or by fixed "
        + "percentages. Each rule moves only the source's own costs, never costs moved into it. Nothing is posted to the ledger. The "
        + "fiscal year-end closing entries are left out. A user sees the offices under their own; cost allocation is shown to a head "
        + "office user only.")
@RequiredArgsConstructor
public class ProfitabilityApiResource {

    private final ProfitabilityService service;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Profitability report", operationId = "retrieveProfitability", description = "fromDate and toDate "
            + "(yyyy-MM-dd, at most ten years apart), currencyCode, groupBy (OFFICE, the default; PROFIT_CENTRE; or "
            + "OFFICE_AND_PROFIT_CENTRE), detail (true: each group's income and expense per GL account), allocate (default true; costs "
            + "are allocated by office or by profit centre, not both at once). Per group: income, expense, allocatedIn, allocatedOut, "
            + "netProfit (income less expense less allocatedIn plus allocatedOut) and costToIncomePercent. Needs READ_PROFITABILITY.")
    public String report(@QueryParam("fromDate") @Parameter(description = "yyyy-MM-dd") final String fromDate,
            @QueryParam("toDate") @Parameter(description = "yyyy-MM-dd") final String toDate,
            @QueryParam("currencyCode") @Parameter(description = "currencyCode") final String currencyCode,
            @QueryParam("groupBy") @Parameter(description = "OFFICE, PROFIT_CENTRE or OFFICE_AND_PROFIT_CENTRE") final String groupBy,
            @QueryParam("detail") @DefaultValue("false") @Parameter(description = "detail") final boolean detail,
            @QueryParam("allocate") @DefaultValue("true") @Parameter(description = "allocate") final boolean allocate) {
        return this.toApiJsonSerializer.serialize(
                this.service.report(date("fromDate", fromDate), date("toDate", toDate), currencyCode, groupBy, detail, allocate));
    }

    @GET
    @Path("allocationrules")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "List the cost allocation rules", operationId = "retrieveCostAllocationRules", description = "In order, with "
            + "the names of sources and targets. Needs READ_PROFITABILITY.")
    public String allocationRules() {
        return this.toApiJsonSerializer.serialize(this.service.allocationRules());
    }

    @PUT
    @Path("allocationrules")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Replace the cost allocation rules", operationId = "updateCostAllocationRules", description = "rules: the "
            + "whole list, each {name, dimension (OFFICE or PROFIT_CENTRE), sourceId, basis (EQUAL, INCOME or FIXED), targets [{id, "
            + "percent (FIXED only; they add up to 100)}], glAccountIds (expense accounts to move; none: every expense)}. A source's "
            + "costs are moved by one rule for all its expenses, or by rules naming different accounts. At most 200 rules. Needs "
            + "UPDATE_COSTALLOCATIONRULES.")
    public String replaceAllocationRules(@Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().updateCostAllocationRules().withJson(apiRequestBodyAsJson).build()));
    }

    private static LocalDate date(final String name, final String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(value.trim());
        } catch (DateTimeParseException e) {
            throw new PlatformApiDataValidationException(List.of(ApiParameterError
                    .parameterErrorWithValue("validation.msg.profitability." + name + ".invalid", name + ": yyyy-MM-dd.", name, value)), e);
        }
    }
}
