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
package org.apache.fineract.portfolio.accountalert.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.parameters.RequestBody;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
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
import java.util.Locale;
import java.util.Objects;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.commands.domain.CommandWrapper;
import org.apache.fineract.commands.service.CommandWrapperBuilder;
import org.apache.fineract.commands.service.PortfolioCommandSourceWritePlatformService;
import org.apache.fineract.infrastructure.core.exception.UnrecognizedQueryParamException;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.accountalert.data.AccountAlertData;
import org.apache.fineract.portfolio.accountalert.service.AccountAlertReadService;
import org.apache.fineract.useradministration.domain.AppUser;
import org.springframework.stereotype.Component;

@Path("/v1/accountalerts")
@Component
@Tag(name = "Account Alerts", description = "Alerts the bank puts on a client, a savings account or a loan so that a teller sees them "
        + "BEFORE acting, and the special conditions the system knows about (blocked, dormant, on hold, overdrawn, overdue). An alert "
        + "can require acknowledgement: a cash deposit, withdrawal or loan repayment is then refused (403 "
        + "error.msg.account.alert.acknowledgement.required) until the teller making it has acknowledged every such alert on the "
        + "account, its holder and everyone else on it, within account-alert-acknowledgement-minutes (default 60) before.")
@RequiredArgsConstructor
public class AccountAlertsApiResource {

    private static final String RESOURCE = "ACCOUNTALERT";
    private static final int MAX_LIMIT = 500;

    private final PlatformSecurityContext context;
    private final AccountAlertReadService readService;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "List alerts", operationId = "retrieveAccountAlerts", description = "Newest first, in the user's office and the "
            + "offices under it. clientId, savingsAccountId and loanId each filter to alerts put on exactly that client, account or "
            + "loan (to see everything around an account, use /accountalerts/active). status=ACTIVE or CLOSED. limit (default 100, at "
            + "most 500) and offset page the list. Needs READ_ACCOUNTALERT.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(array = @ArraySchema(schema = @Schema(implementation = AccountAlertsApiResourceSwagger.AccountAlert.class)))) })
    public String retrieveAll(@QueryParam("clientId") @Parameter(description = "clientId") final Long clientId,
            @QueryParam("savingsAccountId") @Parameter(description = "savingsAccountId") final Long savingsAccountId,
            @QueryParam("loanId") @Parameter(description = "loanId") final Long loanId,
            @QueryParam("status") @Parameter(description = "ACTIVE or CLOSED") final String status,
            @QueryParam("limit") @Parameter(description = "at most 500") final Integer limit,
            @QueryParam("offset") @Parameter(description = "offset") final Integer offset) {
        this.context.authenticatedUser().validateHasReadPermission(RESOURCE);
        final String wanted = status == null ? null : status.trim().toUpperCase(Locale.ROOT);
        if (wanted != null && !AccountAlertData.ACTIVE.equals(wanted) && !AccountAlertData.CLOSED.equals(wanted)) {
            throw new UnrecognizedQueryParamException("status", status, AccountAlertData.ACTIVE, AccountAlertData.CLOSED);
        }
        final int pageSize = limit == null || limit <= 0 ? 100 : Math.min(limit, MAX_LIMIT);
        return this.toApiJsonSerializer.serialize(
                this.readService.list(clientId, savingsAccountId, loanId, wanted, pageSize, offset == null || offset < 0 ? 0 : offset));
    }

    @GET
    @Path("active")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "What to see before acting", operationId = "retrieveActiveAccountAlerts", description = "Give exactly one of "
            + "clientId, savingsAccountId and loanId. For a savings account: the alerts in effect on it, on its holder and on everyone "
            + "else on it (joint holders, signatories, attorneys, mandate holders). For a loan: on it and its client. For a client: on "
            + "the client, every savings account they hold or are a party to, and their loans. Each alert says when the user asking last "
            + "acknowledged it and whether they must before a cash posting (needsYourAcknowledgement); acknowledgementRequired is true "
            + "when any must. conditions are the special conditions read live (for a client, only of their active accounts and loans). "
            + "A client or account outside the user's offices is not found. Needs READ_ACCOUNTALERT.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = AccountAlertsApiResourceSwagger.ActiveAlerts.class))) })
    public String retrieveActive(@QueryParam("clientId") @Parameter(description = "clientId") final Long clientId,
            @QueryParam("savingsAccountId") @Parameter(description = "savingsAccountId") final Long savingsAccountId,
            @QueryParam("loanId") @Parameter(description = "loanId") final Long loanId) {
        final AppUser user = this.context.authenticatedUser();
        user.validateHasReadPermission(RESOURCE);
        if (Stream.of(clientId, savingsAccountId, loanId).filter(Objects::nonNull).count() != 1) {
            throw new UnrecognizedQueryParamException("active", "none or several", "clientId", "savingsAccountId", "loanId");
        }
        return this.toApiJsonSerializer.serialize(this.readService.active(clientId, savingsAccountId, loanId, user.getId()));
    }

    @GET
    @Path("{alertId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Retrieve an alert", operationId = "retrieveAccountAlert", description = "Needs READ_ACCOUNTALERT.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = AccountAlertsApiResourceSwagger.AccountAlert.class))) })
    public String retrieveOne(@PathParam("alertId") @Parameter(description = "alertId") final Long alertId) {
        this.context.authenticatedUser().validateHasReadPermission(RESOURCE);
        return this.toApiJsonSerializer.serialize(this.readService.visible(alertId));
    }

    @POST
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Put an alert on a client, account or loan", operationId = "createAccountAlert", description = "Exactly one of "
            + "clientId, savingsAccountId and loanId (in the user's offices). alertTypeId (required) is a value of the AccountAlertType "
            + "code. message is required (at most 500 characters). severity is INFO (the default) or WARNING. startDate and endDate "
            + "(with dateFormat and locale) are optional; the alert is in effect between them. requiresAcknowledgement (default false) "
            + "holds cash postings until the teller acknowledges it. Needs CREATE_ACCOUNTALERT.")
    @RequestBody(required = true, content = @Content(schema = @Schema(implementation = AccountAlertsApiResourceSwagger.PostAccountAlertRequest.class)))
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "OK: resourceId is the alert's id", content = @Content(schema = @Schema(implementation = AccountAlertsApiResourceSwagger.CommandResponse.class))) })
    public String create(@Parameter(hidden = true) final String apiRequestBodyAsJson) {
        final CommandWrapper request = new CommandWrapperBuilder().createAccountAlert().withJson(apiRequestBodyAsJson).build();
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService.logCommandSource(request));
    }

    @PUT
    @Path("{alertId}")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Change an alert", operationId = "updateAccountAlert", description = "alertTypeId, severity, message, startDate, "
            + "endDate and requiresAcknowledgement; what is left out stays. What the alert is on cannot change: close it and put a new "
            + "one on. A change to the type, severity, message or requiresAcknowledgement starts a new revision, so everyone must "
            + "acknowledge it again. A closed alert cannot change. Needs UPDATE_ACCOUNTALERT.")
    @RequestBody(required = true, content = @Content(schema = @Schema(implementation = AccountAlertsApiResourceSwagger.PutAccountAlertRequest.class)))
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = AccountAlertsApiResourceSwagger.CommandResponse.class))) })
    public String update(@PathParam("alertId") @Parameter(description = "alertId") final Long alertId,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        final CommandWrapper request = new CommandWrapperBuilder().updateAccountAlert(alertId).withJson(apiRequestBodyAsJson).build();
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService.logCommandSource(request));
    }

    @POST
    @Path("{alertId}")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Close or acknowledge an alert", operationId = "actOnAccountAlert", description = "command=close, with "
            + "closeReason (required, at most 500 characters): the alert is kept as history with who closed it, when and why. Needs "
            + "CLOSE_ACCOUNTALERT. command=acknowledge (body {} or none): the user sending it has read the alert; it counts for the "
            + "alert's current revision. Only an alert in effect today can be acknowledged. Needs ACKNOWLEDGE_ACCOUNTALERT, which can "
            + "never be put under maker-checker.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = AccountAlertsApiResourceSwagger.CommandResponse.class))) })
    public String act(@PathParam("alertId") @Parameter(description = "alertId") final Long alertId,
            @QueryParam("command") @Parameter(description = "close or acknowledge") final String command,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        final CommandWrapperBuilder builder;
        if ("close".equalsIgnoreCase(command)) {
            builder = new CommandWrapperBuilder().closeAccountAlert(alertId);
        } else if ("acknowledge".equalsIgnoreCase(command)) {
            builder = new CommandWrapperBuilder().acknowledgeAccountAlert(alertId);
        } else {
            throw new UnrecognizedQueryParamException("command", command, "close", "acknowledge");
        }
        final String json = apiRequestBodyAsJson == null || apiRequestBodyAsJson.isBlank() ? "{}" : apiRequestBodyAsJson;
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService.logCommandSource(builder.withJson(json).build()));
    }
}
