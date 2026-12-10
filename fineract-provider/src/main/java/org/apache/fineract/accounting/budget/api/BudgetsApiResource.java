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
package org.apache.fineract.accounting.budget.api;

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
import java.util.Locale;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.accounting.budget.service.BudgetService;
import org.apache.fineract.commands.service.CommandWrapperBuilder;
import org.apache.fineract.commands.service.PortfolioCommandSourceWritePlatformService;
import org.apache.fineract.infrastructure.core.exception.UnrecognizedQueryParamException;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.springframework.stereotype.Component;

@Path("/v1/budgets")
@Component
@Tag(name = "Budgets", description = "A budget for a fiscal year and currency: a line per GL account and office (or per account for "
        + "the whole bank, never both for one account), each with an amount for every period of the year. A budget is drafted, then "
        + "approved; an approved budget is changed by revising it, which makes a new draft version, and approving that version "
        + "supersedes the one before. Actuals come from the ledger: each account's movement per period, the way its balance runs "
        + "(debits less credits for assets and expenses, credits less debits otherwise), leaving out the year-end closing entries. A "
        + "user sees the lines of their own office and the offices under it; whole-bank lines are a head office user's.")
@RequiredArgsConstructor
public class BudgetsApiResource {

    private final BudgetService service;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "List budgets", operationId = "retrieveBudgets", description = "Optional fiscalYearId, status (DRAFT, "
            + "APPROVED, SUPERSEDED) and name (exact, any case). Newest fiscal year first, then name and version. Needs READ_BUDGET.")
    public String budgets(@QueryParam("fiscalYearId") @Parameter(description = "fiscalYearId") final Long fiscalYearId,
            @QueryParam("status") @Parameter(description = "DRAFT, APPROVED or SUPERSEDED") final String status,
            @QueryParam("name") @Parameter(description = "name") final String name) {
        return this.toApiJsonSerializer.serialize(this.service.budgets(fiscalYearId, status, name));
    }

    @GET
    @Path("{budgetId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Retrieve a budget", operationId = "retrieveBudget", description = "With the fiscal year's periods and the "
            + "lines the user may see, each with its amount per period and its total. Needs READ_BUDGET.")
    public String budget(@PathParam("budgetId") @Parameter(description = "budgetId") final Long budgetId) {
        return this.toApiJsonSerializer.serialize(this.service.budget(budgetId));
    }

    @GET
    @Path("{budgetId}/actuals")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Budget against actual", operationId = "retrieveBudgetActuals", description = "fromPeriod and toPeriod "
            + "(period numbers, default the whole year) and officeId (only that office's lines). Per line and period: budget, actual "
            + "and variance (actual less budget); per line over the range also variancePercent, favourable (income above budget, or "
            + "expenses below it; null for other account types) and attention (the variance is beyond the budget's "
            + "varianceThresholdPercent and not favourable). Totals for income, expenses and net profit. Needs READ_BUDGET.")
    public String actuals(@PathParam("budgetId") @Parameter(description = "budgetId") final Long budgetId,
            @QueryParam("fromPeriod") @Parameter(description = "fromPeriod") final Integer fromPeriod,
            @QueryParam("toPeriod") @Parameter(description = "toPeriod") final Integer toPeriod,
            @QueryParam("officeId") @Parameter(description = "officeId") final Long officeId) {
        return this.toApiJsonSerializer.serialize(this.service.actuals(budgetId, fromPeriod, toPeriod, officeId));
    }

    @POST
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Create a budget", operationId = "createBudget", description = "name (unique, at most 100), fiscalYearId, "
            + "currencyCode, varianceThresholdPercent (optional, 0 to 1000), note (optional, at most 500). It starts as a draft with "
            + "no lines: add them with PUT. Needs CREATE_BUDGET.")
    public String create(@Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().createBudget().withJson(apiRequestBodyAsJson).build()));
    }

    @PUT
    @Path("{budgetId}")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Change a draft budget", operationId = "updateBudget", description = "varianceThresholdPercent, note and "
            + "lines, each optional. lines replaces every line: [{glAccountId, officeId (none: the whole bank, head office only), "
            + "amounts (one per period, in order) or annualAmount (spread evenly, the remainder in the last period), note}]. "
            + "Accounts must be on-balance-sheet detail accounts in the budget's currency (or in no set currency); amounts are plain "
            + "numbers of 0 or more, at most the currency's decimals. Only a draft changes. Needs UPDATE_BUDGET.")
    public String update(@PathParam("budgetId") @Parameter(description = "budgetId") final Long budgetId,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().updateBudget(budgetId).withJson(apiRequestBodyAsJson).build()));
    }

    @DELETE
    @Path("{budgetId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Delete a draft budget", operationId = "deleteBudget", description = "Only a draft. Needs DELETE_BUDGET.")
    public String delete(@PathParam("budgetId") @Parameter(description = "budgetId") final Long budgetId) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().deleteBudget(budgetId).withJson("{}").build()));
    }

    @POST
    @Path("{budgetId}")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Approve or revise a budget", operationId = "budgetCommand", description = "command=approve: a draft with "
            + "at least one line; approving a revision supersedes the version it revises (APPROVE_BUDGET). command=revise: an "
            + "approved budget, copied into a new draft version with its lines; one draft at a time (REVISE_BUDGET). Body: {}.")
    public String command(@PathParam("budgetId") @Parameter(description = "budgetId") final Long budgetId,
            @QueryParam("command") @Parameter(description = "approve or revise") final String command) {
        final String action = command == null ? "" : command.toLowerCase(Locale.ROOT);
        final CommandWrapperBuilder builder = switch (action) {
            case "approve" -> new CommandWrapperBuilder().approveBudget(budgetId);
            case "revise" -> new CommandWrapperBuilder().reviseBudget(budgetId);
            default -> throw new UnrecognizedQueryParamException("command", command);
        };
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService.logCommandSource(builder.withJson("{}").build()));
    }
}
