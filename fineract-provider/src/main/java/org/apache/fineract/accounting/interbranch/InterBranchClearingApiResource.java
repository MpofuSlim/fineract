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
package org.apache.fineract.accounting.interbranch;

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
import org.apache.fineract.commands.domain.CommandWrapper;
import org.apache.fineract.commands.service.CommandWrapperBuilder;
import org.apache.fineract.commands.service.PortfolioCommandSourceWritePlatformService;
import org.apache.fineract.infrastructure.core.exception.UnrecognizedQueryParamException;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.apache.fineract.infrastructure.security.service.OfficeScope;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.springframework.stereotype.Component;

@Path("/v1/interbranchclearing")
@Component
@Tag(name = "Inter-branch Clearing", description = "Fineract books a posting in the office that holds the account, whoever makes it. When "
        + "a teller in one office takes in or pays out cash for an account of another office (a cash deposit or withdrawal, a cash loan "
        + "disbursement or repayment), a clearing run moves that cash, as booked on the product's fund source account, to the office "
        + "where it was handled, through the account mapped to the financial activity interBranchClearing (105). Each office's cash "
        + "account then shows the cash it holds, and the clearing account shows what offices owe each other (it nets to zero across "
        + "the bank). A posting undone after it was cleared is cleared back by the next run.")
@RequiredArgsConstructor
public class InterBranchClearingApiResource {

    private static final String RESOURCE = "INTERBRANCHCLEARING";
    private static final int MAX_LIMIT = 200;

    private final PlatformSecurityContext context;
    private final InterBranchClearingService service;
    private final InterBranchClearingStore store;
    private final OfficeScope officeScope;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;

    @GET
    @Path("pending")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "What a run would clear", operationId = "retrievePendingInterBranchClearing", description = "Postings dated up "
            + "to upTo (yyyy-MM-dd, default the business date) not yet cleared, grouped by cash office, account office, currency and fund "
            + "source account, each group with its net amount (positive: cash taken in at the cash office; negative: paid out) and its "
            + "postings. Only groups touching the user's offices. Needs READ_INTERBRANCHCLEARING.")
    public String pending(@QueryParam("upTo") @Parameter(description = "yyyy-MM-dd") final String upTo) {
        return this.toApiJsonSerializer.serialize(this.service.pending(date(upTo)));
    }

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "List clearing runs", operationId = "retrieveInterBranchClearings", description = "Newest first, each with the "
            + "number of its lines touching the user's offices. limit (default 50, at most 200) and offset page. Needs "
            + "READ_INTERBRANCHCLEARING.")
    public String retrieveAll(@QueryParam("limit") @Parameter(description = "at most 200") final Integer limit,
            @QueryParam("offset") @Parameter(description = "offset") final Integer offset) {
        this.context.authenticatedUser().validateHasReadPermission(RESOURCE);
        final int pageSize = limit == null || limit <= 0 ? 50 : Math.min(limit, MAX_LIMIT);
        return this.toApiJsonSerializer
                .serialize(this.store.clearings(this.officeScope.pattern(), pageSize, offset == null || offset < 0 ? 0 : offset));
    }

    @GET
    @Path("{clearingId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Retrieve a clearing run", operationId = "retrieveInterBranchClearing", description = "Its lines touching the "
            + "user's offices, each with the two ledger transactions it posted (cash office, account office; empty when its postings "
            + "cancelled out) and the postings it cleared. Needs READ_INTERBRANCHCLEARING.")
    public String retrieveOne(@PathParam("clearingId") @Parameter(description = "clearingId") final Long clearingId) {
        this.context.authenticatedUser().validateHasReadPermission(RESOURCE);
        return this.toApiJsonSerializer.serialize(this.store.clearing(clearingId, this.officeScope.pattern())
                .orElseThrow(() -> new InterBranchClearingNotFoundException(clearingId)));
    }

    @POST
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Run clearing", operationId = "runInterBranchClearing", description = "Clears every pending posting dated up "
            + "to clearingDate (optional, with dateFormat and locale; default and latest the business date) whose two offices are the "
            + "user's or under it, and posts on clearingDate. Refused while no account is mapped to interBranchClearing, when there is "
            + "nothing to clear, or when an office's books are closed for the date. One run at a time. Needs CREATE_INTERBRANCHCLEARING.")
    public String run(@Parameter(hidden = true) final String apiRequestBodyAsJson) {
        final String json = apiRequestBodyAsJson == null || apiRequestBodyAsJson.isBlank() ? "{}" : apiRequestBodyAsJson;
        final CommandWrapper request = new CommandWrapperBuilder().runInterBranchClearing().withJson(json).build();
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService.logCommandSource(request));
    }

    private static LocalDate date(final String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(value.trim());
        } catch (final DateTimeParseException e) {
            throw new UnrecognizedQueryParamException("upTo", value, "yyyy-MM-dd");
        }
    }
}
