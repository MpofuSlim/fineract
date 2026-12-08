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
package org.apache.fineract.accounting.fx.api;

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
import java.util.LinkedHashMap;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.accounting.fx.FxNotFoundException;
import org.apache.fineract.accounting.fx.FxStore;
import org.apache.fineract.accounting.fx.RevaluationService;
import org.apache.fineract.commands.service.CommandWrapperBuilder;
import org.apache.fineract.commands.service.PortfolioCommandSourceWritePlatformService;
import org.apache.fineract.infrastructure.core.exception.UnrecognizedQueryParamException;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.springframework.stereotype.Component;

@Path("/v1/revaluations")
@Component
@Tag(name = "FX Revaluation", description = "Bringing foreign-currency assets and liabilities to the closing accounting rate. Per office, "
        + "account and currency: the balance at the closing rate, less its entries at their historical rates, less what earlier runs "
        + "already adjusted, is posted in the base currency against unrealised gain or loss. Runs move forward in time; only the "
        + "latest can be reversed; nothing is posted into a closed period.")
@RequiredArgsConstructor
public class RevaluationsApiResource {

    private final PlatformSecurityContext context;
    private final FxStore store;
    private final RevaluationService service;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "List revaluation runs", operationId = "retrieveRevaluations", description = "Newest first. Needs "
            + "READ_REVALUATION.")
    public String list(@QueryParam("limit") @Parameter(description = "limit (default 100, at most 500)") final Integer limit) {
        this.context.authenticatedUser().validateHasReadPermission("REVALUATION");
        return this.toApiJsonSerializer.serialize(this.store.runs(FxQueryParams.limit(limit, 100)));
    }

    @GET
    @Path("preview")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "What a run would post", operationId = "previewRevaluation", description = "asOfDate (default today), "
            + "currencyCode (optional). Posts nothing. Needs READ_REVALUATION.")
    public String preview(@QueryParam("asOfDate") @Parameter(description = "asOfDate, yyyy-MM-dd") final String asOfDate,
            @QueryParam("currencyCode") @Parameter(description = "currencyCode") final String currencyCode) {
        this.context.authenticatedUser().validateHasReadPermission("REVALUATION");
        final LocalDate date = FxQueryParams.date("asOfDate", asOfDate);
        return this.toApiJsonSerializer.serialize(
                this.service.preview(date == null ? DateUtils.getBusinessLocalDate() : date, FxQueryParams.currency(currencyCode)));
    }

    @GET
    @Path("{runId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Retrieve a run and its lines", operationId = "retrieveRevaluation", description = "Needs READ_REVALUATION.")
    public String one(@PathParam("runId") @Parameter(description = "runId") final Long runId) {
        this.context.authenticatedUser().validateHasReadPermission("REVALUATION");
        final FxStore.RevaluationRun run = this.store.run(runId).orElseThrow(() -> new FxNotFoundException("revaluation", runId));
        final Map<String, Object> body = new LinkedHashMap<>();
        body.put("run", run);
        body.put("lines", this.store.lines(runId));
        return this.toApiJsonSerializer.serialize(body);
    }

    @POST
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Run a revaluation", operationId = "createRevaluation", description = "asOfDate (yyyy-MM-dd, or dateFormat + "
            + "locale), gainGlAccountId (income), lossGlAccountId (expense), currencyCode (optional), note. Needs CREATE_REVALUATION.")
    public String create(@Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().createRevaluation().withJson(apiRequestBodyAsJson).build()));
    }

    @POST
    @Path("{runId}")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Reverse the latest run", operationId = "reverseRevaluation", description = "?command=reverse. Posts the opposite "
            + "entries on the run's date. Needs REVERSE_REVALUATION.")
    public String reverse(@PathParam("runId") @Parameter(description = "runId") final Long runId,
            @QueryParam("command") @Parameter(description = "command") final String command,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        if (!"reverse".equals(command)) {
            throw new UnrecognizedQueryParamException("command", command);
        }
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().reverseRevaluation(runId).withJson("{}").build()));
    }
}
