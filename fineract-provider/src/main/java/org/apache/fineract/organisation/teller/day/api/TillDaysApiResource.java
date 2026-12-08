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
package org.apache.fineract.organisation.teller.day.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.parameters.RequestBody;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import java.util.Arrays;
import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.apache.fineract.commands.domain.CommandWrapper;
import org.apache.fineract.commands.service.CommandWrapperBuilder;
import org.apache.fineract.commands.service.PortfolioCommandSourceWritePlatformService;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.exception.UnrecognizedQueryParamException;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.apache.fineract.infrastructure.core.service.Page;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.organisation.teller.day.TillDayCommandType;
import org.apache.fineract.organisation.teller.day.data.TillDayData;
import org.apache.fineract.organisation.teller.day.service.TillDayReadPlatformService;
import org.springframework.stereotype.Component;

/**
 * A till's working day: opened by its cashier, and closed by counting the cash.
 */
@Path("/v1/tilldays")
@Component
@Tag(name = "Till Days", description = "A cashier opens the day of the till they work and closes it by counting the cash. A "
        + "count that agrees with what the till should hold closes the day; one that does not waits for someone else to "
        + "authorise the shortage or excess, or to send the count back.")
@RequiredArgsConstructor
public class TillDaysApiResource {

    static final String RESOURCE_NAME_FOR_PERMISSIONS = "TILLDAY";

    private final PlatformSecurityContext context;
    private final TillDayReadPlatformService readPlatformService;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "List till days", operationId = "retrieveTillDays", description = "The days of the tills of the caller's "
            + "office and the offices under it, newest first, as a page (totalFilteredRecords, pageItems), without their "
            + "balances. status is open, awaitingAuthorisation or closed; status=awaitingAuthorisation is the queue of "
            + "differences to decide on. officeId, tellerId and cashierId narrow the list. limit defaults to 50 and is "
            + "capped at 200. Needs READ_TILLDAY.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = TillDaysApiResourceSwagger.GetTillDaysResponse.class))) })
    public String retrieveAll(@QueryParam("status") @Parameter(description = "status") final String status,
            @QueryParam("officeId") @Parameter(description = "officeId") final Long officeId,
            @QueryParam("tellerId") @Parameter(description = "tellerId") final Long tellerId,
            @QueryParam("cashierId") @Parameter(description = "cashierId") final Long cashierId,
            @QueryParam("offset") @Parameter(description = "offset") final Integer offset,
            @QueryParam("limit") @Parameter(description = "limit") final Integer limit) {
        this.context.authenticatedUser().validateHasReadPermission(RESOURCE_NAME_FOR_PERMISSIONS);

        final Page<TillDayData> page = this.readPlatformService.retrieveDays(StringUtils.trimToNull(status), officeId, tellerId, cashierId,
                offset, limit);
        return this.toApiJsonSerializer.serialize(page);
    }

    @GET
    @Path("{dayId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Retrieve a till day", operationId = "retrieveTillDay", description = "The day with its cash in each "
            + "currency. While the day is open, expectedCash is what the till should hold now, and transfersInTransit, "
            + "pendingLimitApprovals and commandsAwaitingApproval count what stands in the way of closing it. Once the cash "
            + "is counted, expectedCash, declaredCash and difference are the count as it was taken. Needs READ_TILLDAY.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = TillDaysApiResourceSwagger.TillDay.class))) })
    public String retrieveOne(@PathParam("dayId") @Parameter(description = "dayId") final Long dayId) {
        this.context.authenticatedUser().validateHasReadPermission(RESOURCE_NAME_FOR_PERMISSIONS);
        return this.toApiJsonSerializer.serialize(this.readPlatformService.retrieveDay(dayId));
    }

    @POST
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Open a till's day", operationId = "openTillDay", description = "cashierId is the till allocation, and the "
            + "caller must be working it now. The day is today's business date. Refused when the till already has a day today "
            + "(error.msg.till.day.already.exists) or the cashier has an earlier day that is not closed "
            + "(error.msg.till.day.previous.not.closed). What the till holds in each currency is recorded as the day's "
            + "opening cash. Needs OPEN_TILLDAY.")
    @RequestBody(required = true, content = @Content(schema = @Schema(implementation = TillDaysApiResourceSwagger.PostTillDayRequest.class)))
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = TillDaysApiResourceSwagger.CommandResponse.class))) })
    public String open(@Parameter(hidden = true) final String apiRequestBodyAsJson) {
        final CommandWrapper commandRequest = new CommandWrapperBuilder().openTillDay().withJson(apiRequestBodyAsJson).build();
        final CommandProcessingResult result = this.commandsSourceWritePlatformService.logCommandSource(commandRequest);
        return this.toApiJsonSerializer.serialize(result);
    }

    @POST
    @Path("{dayId}")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Close a till's day, or decide on its difference", operationId = "tillDayCommand", description = "command "
            + "is close, authorise or reject. close: by the cashier working the till (or someone who may authorise, on their "
            + "behalf), with declared, the cash counted in each currency the till holds. Refused while the till has cash "
            + "transfers in transit, limit approval requests waiting or transactions awaiting approval "
            + "(error.msg.till.day.unfinished.business). When every currency agrees the day is closed; otherwise it is "
            + "awaitingAuthorisation and the answer lists the differences. authorise: by someone other than the person who "
            + "counted and the till's cashier; books each shortage or excess and closes the day. reject: the same person may "
            + "instead send the count back, with a note; the day is open again. Needs CLOSE_TILLDAY, AUTHORISE_TILLDAY or "
            + "REJECT_TILLDAY.")
    @RequestBody(content = @Content(schema = @Schema(implementation = TillDaysApiResourceSwagger.PostTillDayCommandRequest.class)))
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = TillDaysApiResourceSwagger.CommandResponse.class))) })
    public String command(@PathParam("dayId") @Parameter(description = "dayId") final Long dayId,
            @QueryParam("command") @Parameter(description = "command") final String commandParam,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        final TillDayCommandType type = TillDayCommandType.fromCommandParam(commandParam);
        if (type == null) {
            throw new UnrecognizedQueryParamException("command", commandParam,
                    Arrays.stream(TillDayCommandType.values()).map(TillDayCommandType::getCommandParam).toArray());
        }
        final CommandWrapper commandRequest = new CommandWrapperBuilder().tillDayCommand(dayId, type.getAction(), type.getCommandParam())
                .withJson(StringUtils.isBlank(apiRequestBodyAsJson) ? "{}" : apiRequestBodyAsJson).build();
        final CommandProcessingResult result = this.commandsSourceWritePlatformService.logCommandSource(commandRequest);
        return this.toApiJsonSerializer.serialize(result);
    }
}
