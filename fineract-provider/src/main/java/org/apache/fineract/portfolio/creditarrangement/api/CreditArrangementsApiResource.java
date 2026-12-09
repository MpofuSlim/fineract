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
package org.apache.fineract.portfolio.creditarrangement.api;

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
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.commands.domain.CommandWrapper;
import org.apache.fineract.commands.service.CommandWrapperBuilder;
import org.apache.fineract.commands.service.PortfolioCommandSourceWritePlatformService;
import org.apache.fineract.infrastructure.core.exception.UnrecognizedQueryParamException;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.infrastructure.security.service.OfficeScope;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.creditarrangement.CreditArrangementNotFoundException;
import org.apache.fineract.portfolio.creditarrangement.CreditArrangementService;
import org.apache.fineract.portfolio.creditarrangement.CreditArrangementStore;
import org.apache.fineract.portfolio.creditarrangement.CreditArrangementUsage;
import org.springframework.stereotype.Component;

@Path("/v1/creditarrangements")
@Component
@Tag(name = "Credit Arrangements", description = "A limit for a client or a group in one currency, from a start date to an expiry date, "
        + "that linked loans and savings overdrafts draw on. REVOLVING: what is repaid can be drawn again (usage = principal outstanding, "
        + "approved loans not yet disbursed, overdraft limits). FIXED: it can't (usage = principal ever disbursed). A linked loan is "
        + "approved or disbursed only while the arrangement is approved, open and has room; an overdraft on a linked account is "
        + "granted or raised only within it.")
@RequiredArgsConstructor
public class CreditArrangementsApiResource {

    private final PlatformSecurityContext context;
    private final CreditArrangementStore store;
    private final OfficeScope officeScope;
    private final CreditArrangementService service;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;

    /** An arrangement, what its accounts use of it, and (for one) each account's share and the changes to its terms. */
    public record View(CreditArrangementStore.Arrangement arrangement, BigDecimal used, BigDecimal available, boolean expired,
            List<CreditArrangementUsage.Contribution> accounts, List<CreditArrangementStore.Change> changes) {
    }

    private View view(final CreditArrangementStore.Arrangement a, final boolean full) {
        final CreditArrangementUsage.Usage usage = this.service.usage(a);
        final LocalDate today = DateUtils.getBusinessLocalDate();
        return new View(a, usage.used(), a.amount().subtract(usage.used()).max(BigDecimal.ZERO), today.isAfter(a.expiryDate()),
                full ? usage.contributions() : null, full ? this.store.changes(a.id()) : null);
    }

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "List credit arrangements", operationId = "retrieveCreditArrangements", description = "Newest first; by clientId, "
            + "groupId or status (PENDING, APPROVED, REJECTED, WITHDRAWN, CLOSED). Each with used and available. Needs "
            + "READ_CREDITARRANGEMENT. Only clients and groups of the user's office and those under it.")
    public String list(@QueryParam("clientId") @Parameter(description = "clientId") final Long clientId,
            @QueryParam("groupId") @Parameter(description = "groupId") final Long groupId,
            @QueryParam("status") @Parameter(description = "status") final String status,
            @QueryParam("limit") @Parameter(description = "limit (default 200, at most 1000)") final Integer limit) {
        this.context.authenticatedUser().validateHasReadPermission("CREDITARRANGEMENT");
        return this.toApiJsonSerializer
                .serialize(
                        this.store
                                .arrangements(clientId, groupId, status == null ? null : status.trim().toUpperCase(Locale.ROOT),
                                        limit == null ? 200 : limit, this.officeScope.pattern())
                                .stream().map(a -> view(a, false)).toList());
    }

    @GET
    @Path("{arrangementId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Retrieve a credit arrangement", operationId = "retrieveCreditArrangement", description = "With each linked "
            + "account's share of the usage and every change to the terms. Needs READ_CREDITARRANGEMENT.")
    public String one(@PathParam("arrangementId") @Parameter(description = "arrangementId") final Long arrangementId) {
        this.context.authenticatedUser().validateHasReadPermission("CREDITARRANGEMENT");
        final CreditArrangementStore.Arrangement arrangement = this.store.arrangement(arrangementId)
                .filter(a -> this.officeScope.sees(a.officeId()))
                .orElseThrow(() -> new CreditArrangementNotFoundException("creditarrangement", arrangementId));
        return this.toApiJsonSerializer.serialize(view(arrangement, true));
    }

    @POST
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Submit a credit arrangement", operationId = "createCreditArrangement", description = "clientId or groupId, "
            + "currencyCode, amount, exposureType (REVOLVING, the default, or FIXED), startDate (default today), expiryDate, notes; dates "
            + "yyyy-MM-dd or in dateFormat + locale. It starts PENDING. Needs CREATE_CREDITARRANGEMENT.")
    public String create(@Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return submit(new CommandWrapperBuilder().createCreditArrangement().withJson(apiRequestBodyAsJson).build());
    }

    @PUT
    @Path("{arrangementId}")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Adjust the terms", operationId = "updateCreditArrangement", description = "amount, expiryDate, notes, note (why). "
            + "While PENDING or APPROVED; the amount never below what is used. Every change is kept. Needs UPDATE_CREDITARRANGEMENT.")
    public String update(@PathParam("arrangementId") @Parameter(description = "arrangementId") final Long arrangementId,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return submit(new CommandWrapperBuilder().updateCreditArrangement(arrangementId).withJson(apiRequestBodyAsJson).build());
    }

    @POST
    @Path("{arrangementId}")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Approve, reject, withdraw or close", operationId = "decideCreditArrangement", description = "?command=approve, "
            + "reject (note required), withdraw (PENDING only) or close (APPROVED, once no linked account draws on it). Body: note. "
            + "Needs APPROVE_, REJECT_, WITHDRAW_ or CLOSE_CREDITARRANGEMENT.")
    public String decide(@PathParam("arrangementId") @Parameter(description = "arrangementId") final Long arrangementId,
            @QueryParam("command") @Parameter(description = "command") final String command,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        final CommandWrapperBuilder builder = new CommandWrapperBuilder();
        final String json = apiRequestBodyAsJson == null || apiRequestBodyAsJson.isBlank() ? "{}" : apiRequestBodyAsJson;
        switch (command == null ? "" : command) {
            case "approve" -> builder.approveCreditArrangement(arrangementId);
            case "reject" -> builder.rejectCreditArrangement(arrangementId);
            case "withdraw" -> builder.withdrawCreditArrangement(arrangementId);
            case "close" -> builder.closeCreditArrangement(arrangementId);
            default -> throw new UnrecognizedQueryParamException("command", command);
        }
        return submit(builder.withJson(json).build());
    }

    @POST
    @Path("{arrangementId}/accounts")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Link an account", operationId = "linkCreditArrangementAccount", description = "loanId or savingsId: the holder's "
            + "(for a group, the group's or a member's), in the arrangement's currency, not closed and not linked elsewhere. Refused if "
            + "it takes usage above the amount. Needs LINKACCOUNT_CREDITARRANGEMENT.")
    public String link(@PathParam("arrangementId") @Parameter(description = "arrangementId") final Long arrangementId,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return submit(new CommandWrapperBuilder().linkCreditArrangementAccount(arrangementId).withJson(apiRequestBodyAsJson).build());
    }

    @DELETE
    @Path("{arrangementId}/accounts/{linkId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Unlink an account", operationId = "unlinkCreditArrangementAccount", description = "Only an account that no longer "
            + "draws on it (and, under FIXED, a loan never disbursed). Needs UNLINKACCOUNT_CREDITARRANGEMENT.")
    public String unlink(@PathParam("arrangementId") @Parameter(description = "arrangementId") final Long arrangementId,
            @PathParam("linkId") @Parameter(description = "linkId") final Long linkId) {
        return submit(new CommandWrapperBuilder().unlinkCreditArrangementAccount(arrangementId, linkId)
                .withJson("{\"linkId\":" + linkId + "}").build());
    }

    private String submit(final CommandWrapper wrapper) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService.logCommandSource(wrapper));
    }
}
