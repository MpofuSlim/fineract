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
package org.apache.fineract.accounting.moneymarket.api;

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
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.accounting.moneymarket.service.MoneyMarketService;
import org.apache.fineract.accounting.moneymarket.service.MoneyMarketStore.DealFilter;
import org.apache.fineract.commands.service.CommandWrapperBuilder;
import org.apache.fineract.commands.service.PortfolioCommandSourceWritePlatformService;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.infrastructure.core.exception.UnrecognizedQueryParamException;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.springframework.stereotype.Component;

@Path("/v1/moneymarket")
@Component
@Tag(name = "Money Market", description = "Placements with and borrowings from other institutions at a fixed rate. A counterparty "
        + "is who the treasury deals with, with an optional limit on what may be placed with it (in one currency; placements in "
        + "others are not converted). A book is where a currency's deals are accounted: the office that posts them and the ledger "
        + "accounts. A deal is captured by a dealer (CAPTURED), verified by someone else against the counterparty's confirmation "
        + "(VERIFIED), settled on its value date, which moves the principal (SETTLED), accrued by the accrual run, and matured, "
        + "which returns the principal with the interest (MATURED). It can be cancelled before it settles. Interest is simple: "
        + "principal x rate% x days / 365 or 360. Every ledger posting is kept on the deal.")
@RequiredArgsConstructor
public class MoneyMarketApiResource {

    private static final int MAX_LIMIT = 500;
    private static final Map<String, String> DEAL_COMMANDS = Map.of("verify", "VERIFY", "settle", "SETTLE", "mature", "MATURE", "cancel",
            "CANCEL");

    private final MoneyMarketService service;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;

    // ---- counterparties

    @GET
    @Path("counterparties")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "List counterparties", operationId = "retrieveMoneyMarketCounterparties", description = "By name, each with "
            + "what is placed with and borrowed from it per currency (captured, verified and settled deals) and, when it has a limit, "
            + "the headroom left in the limit's currency. Needs READ_MMDEAL.")
    public String counterparties() {
        return this.toApiJsonSerializer.serialize(this.service.counterparties());
    }

    @GET
    @Path("counterparties/{counterpartyId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Retrieve a counterparty", operationId = "retrieveMoneyMarketCounterparty", description = "Needs READ_MMDEAL.")
    public String counterparty(@PathParam("counterpartyId") @Parameter(description = "counterpartyId") final Long counterpartyId) {
        return this.toApiJsonSerializer.serialize(this.service.counterparty(counterpartyId));
    }

    @POST
    @Path("counterparties")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Create a counterparty", operationId = "createMoneyMarketCounterparty", description = "name (unique, at most "
            + "100), shortName (at most 20), counterpartyType (BANK, CENTRAL_BANK, FINANCIAL_INSTITUTION, CORPORATE, GOVERNMENT), "
            + "limitAmount and limitCurrency (together, with locale; none means no limit). Needs CREATE_MMCOUNTERPARTY.")
    public String createCounterparty(@Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().createMoneyMarketCounterparty().withJson(apiRequestBodyAsJson).build()));
    }

    @PUT
    @Path("counterparties/{counterpartyId}")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Change a counterparty", operationId = "updateMoneyMarketCounterparty", description = "Any of the create fields, "
            + "and isActive (false: no new deals with it; its open deals run to maturity). A limit lowered below what is placed stops new "
            + "placements until deals mature. Needs UPDATE_MMCOUNTERPARTY.")
    public String updateCounterparty(@PathParam("counterpartyId") @Parameter(description = "counterpartyId") final Long counterpartyId,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService.logCommandSource(
                new CommandWrapperBuilder().updateMoneyMarketCounterparty(counterpartyId).withJson(apiRequestBodyAsJson).build()));
    }

    // ---- books

    @GET
    @Path("books")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "List books", operationId = "retrieveMoneyMarketBooks", description = "In the user's offices. Needs READ_MMDEAL.")
    public String books() {
        return this.toApiJsonSerializer.serialize(this.service.books());
    }

    @GET
    @Path("books/{bookId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Retrieve a book", operationId = "retrieveMoneyMarketBook", description = "Needs READ_MMDEAL.")
    public String book(@PathParam("bookId") @Parameter(description = "bookId") final Long bookId) {
        return this.toApiJsonSerializer.serialize(this.service.book(bookId));
    }

    @POST
    @Path("books")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Create a book", operationId = "createMoneyMarketBook", description = "name (unique), officeId (default the "
            + "user's own: the office that posts the deals), currencyCode (one the bank has set up), and the enabled detail accounts: "
            + "placementAccountId (asset), borrowingAccountId (liability), interestIncomeAccountId (income), interestExpenseAccountId "
            + "(expense), interestReceivableAccountId (asset), interestPayableAccountId (liability), settlementAccountId (the bank "
            + "account deals settle through: an asset account, not a vault or till account). An account bound to a currency must be "
            + "bound to the book's. Needs CREATE_MMBOOK.")
    public String createBook(@Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().createMoneyMarketBook().withJson(apiRequestBodyAsJson).build()));
    }

    @PUT
    @Path("books/{bookId}")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Change a book", operationId = "updateMoneyMarketBook", description = "Any of the create fields. While the book "
            + "has open deals only its name and settlement account can change (error.msg.mmbook.in.use). Needs UPDATE_MMBOOK.")
    public String updateBook(@PathParam("bookId") @Parameter(description = "bookId") final Long bookId,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().updateMoneyMarketBook(bookId).withJson(apiRequestBodyAsJson).build()));
    }

    // ---- deals

    @GET
    @Path("deals")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "List deals", operationId = "retrieveMoneyMarketDeals", description = "In the user's offices, earliest maturity "
            + "first. Filters: status, bookId, counterpartyId, dealType, maturingBy (yyyy-MM-dd: maturing on or before). limit (default "
            + "50, at most 500) and offset page. Needs READ_MMDEAL.")
    public String deals(
            @QueryParam("status") @Parameter(description = "CAPTURED, VERIFIED, SETTLED, MATURED or CANCELLED") final String status,
            @QueryParam("bookId") @Parameter(description = "bookId") final Long bookId,
            @QueryParam("counterpartyId") @Parameter(description = "counterpartyId") final Long counterpartyId,
            @QueryParam("dealType") @Parameter(description = "PLACEMENT or BORROWING") final String dealType,
            @QueryParam("maturingBy") @Parameter(description = "yyyy-MM-dd") final String maturingBy,
            @QueryParam("limit") @Parameter(description = "limit") final Integer limit,
            @QueryParam("offset") @Parameter(description = "offset") final Integer offset) {
        return this.toApiJsonSerializer.serialize(
                this.service.deals(new DealFilter(upper(status), bookId, counterpartyId, upper(dealType), date("maturingBy", maturingBy)),
                        limit == null || limit <= 0 ? 50 : Math.min(limit, MAX_LIMIT), offset == null || offset < 0 ? 0 : offset));
    }

    @GET
    @Path("deals/{dealId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Retrieve a deal (the deal ticket)", operationId = "retrieveMoneyMarketDeal", description = "Its reference, "
            + "counterparty, type, principal, rate, day count, dates and days, interest, what comes back at maturity, who captured and "
            + "verified it, and every ledger posting. A settled deal also shows the interest earned or owed to the business date "
            + "(accruedToday) and what is not yet accrued. Needs READ_MMDEAL.")
    public String deal(@PathParam("dealId") @Parameter(description = "dealId") final Long dealId) {
        return this.toApiJsonSerializer.serialize(this.service.deal(dealId));
    }

    @POST
    @Path("deals")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Capture a deal", operationId = "captureMoneyMarketDeal", description = "bookId, counterpartyId (active), "
            + "dealType (PLACEMENT or BORROWING), principal, rate (annual %, at most 1000), dayCount (ACT_365, the default, or ACT_360), "
            + "tradeDate (default and latest the business date), valueDate (on or after the trade date), maturityDate (after the value "
            + "date), settlementAccountId (default the book's), note; amounts with locale, dates with dateFormat and locale. A placement "
            + "beyond the counterparty's limit is refused (error.msg.mmdeal.limit.exceeded). resourceIdentifier is the deal reference. "
            + "Needs CREATE_MMDEAL.")
    public String capture(@Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().captureMoneyMarketDeal().withJson(apiRequestBodyAsJson).build()));
    }

    @POST
    @Path("deals/{dealId}")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Verify, settle, mature or cancel a deal", operationId = "actOnMoneyMarketDeal", description = "command=verify: "
            + "by someone other than the dealer (error.msg.mmdeal.verify.own); the limit is checked again. Needs VERIFY_MMDEAL. "
            + "command=settle: on or after the value date, posted on the value date. Needs SETTLE_MMDEAL. command=mature: on or after "
            + "the maturity date, posted on the maturity date. Needs MATURE_MMDEAL. command=cancel, body reason: before it settles. "
            + "Needs CANCEL_MMDEAL. A step out of order is error.msg.mmdeal.status.invalid; a posting into closed books is refused.")
    public String act(@PathParam("dealId") @Parameter(description = "dealId") final Long dealId,
            @QueryParam("command") @Parameter(description = "verify, settle, mature or cancel") final String command,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        final String action = command == null ? null : DEAL_COMMANDS.get(command);
        if (action == null) {
            throw new UnrecognizedQueryParamException("command", command, "verify", "settle", "mature", "cancel");
        }
        final String json = apiRequestBodyAsJson == null || apiRequestBodyAsJson.isBlank() ? "{}" : apiRequestBodyAsJson;
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().moneyMarketDealCommand(dealId, action).withJson(json).build()));
    }

    @POST
    @Path("accruals")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Accrue interest", operationId = "accrueMoneyMarket", description = "asOfDate (optional, with dateFormat and "
            + "locale; default and latest the business date). Recognises the interest earned or owed by the date on every settled deal "
            + "in the user's offices, posted on the date: a placement debits interest receivable and credits income, a borrowing debits "
            + "expense and credits interest payable. A deal already accrued to the date posts nothing, so the run can be repeated. "
            + "changes: dealsAccrued and accruedByCurrency. Needs CREATE_MMACCRUAL.")
    public String accrue(@Parameter(hidden = true) final String apiRequestBodyAsJson) {
        final String json = apiRequestBodyAsJson == null || apiRequestBodyAsJson.isBlank() ? "{}" : apiRequestBodyAsJson;
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().accrueMoneyMarket().withJson(json).build()));
    }

    @GET
    @Path("positions")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Positions", operationId = "retrieveMoneyMarketPositions", description = "Settled deals with a value date by "
            + "asOfDate (yyyy-MM-dd, default the business date), optionally of one book, per currency: placements, borrowings, net, "
            + "interest receivable and payable earned to the date, the maturity ladder from the date (PAST_DUE, OVERNIGHT, UP_TO_7_DAYS, "
            + "UP_TO_1_MONTH, UP_TO_3_MONTHS, UP_TO_6_MONTHS, UP_TO_1_YEAR, OVER_1_YEAR, with the gap and the running gap) and the "
            + "exposure to each counterparty against its limit. Needs READ_MMDEAL.")
    public String positions(@QueryParam("asOfDate") @Parameter(description = "yyyy-MM-dd") final String asOfDate,
            @QueryParam("bookId") @Parameter(description = "bookId") final Long bookId) {
        return this.toApiJsonSerializer.serialize(this.service.positions(date("asOfDate", asOfDate), bookId));
    }

    private static String upper(final String value) {
        return value == null || value.isBlank() ? null : value.trim().toUpperCase(Locale.ROOT);
    }

    private static LocalDate date(final String name, final String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(value.trim());
        } catch (final DateTimeParseException e) {
            throw new PlatformApiDataValidationException(List.of(ApiParameterError.parameterError("validation.msg." + name + ".invalid",
                    name + " must be a date like 2026-12-31.", name + " must be a date like 2026-12-31.", name, value)), e);
        }
    }
}
