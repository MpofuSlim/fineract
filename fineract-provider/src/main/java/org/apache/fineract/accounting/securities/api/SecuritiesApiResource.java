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
package org.apache.fineract.accounting.securities.api;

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
import java.util.Locale;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.accounting.securities.service.SecurityRules;
import org.apache.fineract.accounting.securities.service.SecurityService;
import org.apache.fineract.accounting.securities.service.SecurityStore;
import org.apache.fineract.commands.service.CommandWrapperBuilder;
import org.apache.fineract.commands.service.PortfolioCommandSourceWritePlatformService;
import org.apache.fineract.infrastructure.core.exception.UnrecognizedQueryParamException;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.springframework.stereotype.Component;

@Path("/v1/securities")
@Component
@Tag(name = "Securities", description = "Treasury bills and bonds: the securities the treasury deals in, the books it holds them in, "
        + "trades captured by a dealer and verified by someone else, and positions held at amortised cost with the coupon accrued, "
        + "through coupons and sales to maturity. Counterparties are the money market's. Reads need READ_SECURITY.")
@RequiredArgsConstructor
public class SecuritiesApiResource {

    private static final Set<String> TRADE_STATUSES = Set.of(SecurityRules.CAPTURED, SecurityRules.VERIFIED, SecurityRules.SETTLED,
            SecurityRules.CANCELLED);
    private static final Set<String> TRADE_COMMANDS = Set.of("verify", "settle", "cancel");
    private static final Set<String> POSITION_COMMANDS = Set.of("coupon", "mature");

    private final SecurityService service;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "List securities", operationId = "retrieveSecurities", description = "Optionally by securityType (TREASURY_BILL, "
            + "BOND), currencyCode and active; soonest maturity first.")
    public String list(@QueryParam("securityType") @Parameter(description = "securityType") final String securityType,
            @QueryParam("currencyCode") @Parameter(description = "currencyCode") final String currencyCode,
            @QueryParam("active") @Parameter(description = "active") final Boolean active) {
        final String type = upperOrNull(securityType);
        if (type != null && !SecurityRules.TYPES.contains(type)) {
            throw new UnrecognizedQueryParamException("securityType", securityType);
        }
        return this.toApiJsonSerializer.serialize(this.service.securities(type, upperOrNull(currencyCode), active));
    }

    @POST
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Set up a security", operationId = "createSecurity", description = "code (unique, e.g. the ISIN), name, "
            + "securityType (TREASURY_BILL: bought at a discount, no coupon; BOND: pays a coupon), issuer, currencyCode, issueDate, "
            + "maturityDate, couponRate (annual %, bonds) and couponFrequency (coupons a year: 1, 2, 4 or 12, bonds), dayCount (ACT_365 "
            + "default, or ACT_360), active, locale, dateFormat. Coupon dates run back from maturity. Needs CREATE_SECURITY.")
    public String create(@Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return command("SECURITY", "CREATE", null, "/securities", apiRequestBodyAsJson);
    }

    @GET
    @Path("books")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "List securities books", operationId = "retrieveSecurityBooks", description = "Books of the user's office and "
            + "the offices under it.")
    public String books() {
        return this.toApiJsonSerializer.serialize(this.service.books());
    }

    @GET
    @Path("books/{bookId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Retrieve a securities book", operationId = "retrieveSecurityBook")
    public String book(@PathParam("bookId") @Parameter(description = "bookId") final Long bookId) {
        return this.toApiJsonSerializer.serialize(this.service.book(bookId));
    }

    @POST
    @Path("books")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Open a securities book", operationId = "createSecurityBook", description = "name, officeId (default the user's), "
            + "currencyCode, and its GL accounts: investmentAccountId and interestReceivableAccountId (asset), interestIncomeAccountId and "
            + "gainAccountId (income), lossAccountId (expense), settlementAccountId (the bank account trades, coupons and maturities move "
            + "through). Needs CREATE_SECURITYBOOK.")
    public String createBook(@Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return command("SECURITYBOOK", "CREATE", null, "/securities/books", apiRequestBodyAsJson);
    }

    @PUT
    @Path("books/{bookId}")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Change a securities book", operationId = "updateSecurityBook", description = "Its name and settlement account "
            + "always; its other accounts only while it holds nothing and has no trade pending. Office and currency never. Needs "
            + "UPDATE_SECURITYBOOK.")
    public String updateBook(@PathParam("bookId") @Parameter(description = "bookId") final Long bookId,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return command("SECURITYBOOK", "UPDATE", bookId, "/securities/books/" + bookId, apiRequestBodyAsJson);
    }

    @GET
    @Path("trades")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "List trades", operationId = "retrieveSecurityTrades", description = "Newest first; optionally by status, bookId, "
            + "securityId and side (BUY, SELL).")
    public String trades(@QueryParam("status") @Parameter(description = "status") final String status,
            @QueryParam("bookId") @Parameter(description = "bookId") final Long bookId,
            @QueryParam("securityId") @Parameter(description = "securityId") final Long securityId,
            @QueryParam("side") @Parameter(description = "side") final String side,
            @QueryParam("limit") @Parameter(description = "limit (default 200, at most 1000)") final Integer limit) {
        final String wanted = upperOrNull(status);
        if (wanted != null && !TRADE_STATUSES.contains(wanted)) {
            throw new UnrecognizedQueryParamException("status", status);
        }
        final String wantedSide = upperOrNull(side);
        if (wantedSide != null && !SecurityRules.SIDES.contains(wantedSide)) {
            throw new UnrecognizedQueryParamException("side", side);
        }
        return this.toApiJsonSerializer.serialize(
                this.service.trades(new SecurityStore.TradeFilter(wanted, bookId, securityId, wantedSide), limit == null ? 200 : limit));
    }

    @GET
    @Path("trades/{tradeId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Retrieve a trade", operationId = "retrieveSecurityTrade")
    public String trade(@PathParam("tradeId") @Parameter(description = "tradeId") final Long tradeId) {
        return this.toApiJsonSerializer.serialize(this.service.trade(tradeId));
    }

    @POST
    @Path("trades")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Capture a trade", operationId = "createSecurityTrade", description = "bookId, securityId, counterpartyId "
            + "(optional), side (BUY or SELL), nominal (face value), price (clean, in percent of face value), accruedInterest (bonds: "
            + "the coupon bought or sold; worked out from the last coupon date when left out), tradeDate (default today), "
            + "settlementDate (default the trade date), settlementAccountId (default the book's), note, locale, dateFormat. A sale is "
            + "limited to what the book holds less sales already pending. Needs CREATE_SECURITYTRADE.")
    public String createTrade(@Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return command("SECURITYTRADE", "CREATE", null, "/securities/trades", apiRequestBodyAsJson);
    }

    @POST
    @Path("trades/{tradeId}")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Verify, settle or cancel a trade", operationId = "securityTradeCommand", description = "command=verify: someone "
            + "other than the dealer (VERIFY_SECURITYTRADE). command=settle: a verified trade, on or after its settlement date; it "
            + "accrues the position to today first, then moves the money and the security (SETTLE_SECURITYTRADE). command=cancel: "
            + "before settlement, body {reason} (CANCEL_SECURITYTRADE).")
    public String tradeCommand(@PathParam("tradeId") @Parameter(description = "tradeId") final Long tradeId,
            @QueryParam("command") @Parameter(description = "verify, settle or cancel") final String command,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        final String action = action(command, TRADE_COMMANDS);
        return command("SECURITYTRADE", action, tradeId,
                "/securities/trades/" + tradeId + "?command=" + command.trim().toLowerCase(Locale.ROOT), apiRequestBodyAsJson);
    }

    @GET
    @Path("positions")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "List positions", operationId = "retrieveSecurityPositions", description = "Optionally by status (OPEN, CLOSED) "
            + "and bookId.")
    public String positions(@QueryParam("status") @Parameter(description = "status") final String status,
            @QueryParam("bookId") @Parameter(description = "bookId") final Long bookId) {
        final String wanted = upperOrNull(status);
        if (wanted != null && !Set.of(SecurityRules.OPEN, SecurityRules.CLOSED).contains(wanted)) {
            throw new UnrecognizedQueryParamException("status", status);
        }
        return this.toApiJsonSerializer.serialize(this.service.positions(wanted, bookId));
    }

    @GET
    @Path("positions/{positionId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Retrieve a position", operationId = "retrieveSecurityPosition", description = "With what is left to amortise, "
            + "days to maturity, the next coupon, and every posting.")
    public String position(@PathParam("positionId") @Parameter(description = "positionId") final Long positionId) {
        return this.toApiJsonSerializer.serialize(this.service.position(positionId));
    }

    @POST
    @Path("positions/{positionId}")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Receive a coupon, or the maturity", operationId = "securityPositionCommand", description = "command=coupon: a "
            + "bond's next coupon, on or after its date, body {couponDate} optional (COUPON_SECURITYPOSITION). command=mature: the nominal "
            + "and the last coupon, on or after maturity, once every earlier coupon is in (MATURE_SECURITYPOSITION).")
    public String positionCommand(@PathParam("positionId") @Parameter(description = "positionId") final Long positionId,
            @QueryParam("command") @Parameter(description = "coupon or mature") final String command,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        final String action = action(command, POSITION_COMMANDS);
        return command("SECURITYPOSITION", action, positionId,
                "/securities/positions/" + positionId + "?command=" + command.trim().toLowerCase(Locale.ROOT), apiRequestBodyAsJson);
    }

    @GET
    @Path("portfolio")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "The portfolio", operationId = "retrieveSecurityPortfolio", description = "Open positions per currency: nominal, "
            + "carrying amount, what is left to amortise, accrued coupon, days and bucket to maturity.")
    public String portfolio() {
        return this.toApiJsonSerializer.serialize(this.service.portfolio());
    }

    @POST
    @Path("accruals")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Accrue the positions", operationId = "createSecurityAccrual", description = "Brings every open position in the "
            + "user's offices up to asOfDate (default today): amortisation towards the nominal and the coupon earned. Running it twice "
            + "for a date posts nothing more. Needs CREATE_SECURITYACCRUAL.")
    public String accrue(@Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return command("SECURITYACCRUAL", "CREATE", null, "/securities/accruals", apiRequestBodyAsJson);
    }

    @GET
    @Path("{securityId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Retrieve a security", operationId = "retrieveSecurity", description = "With its coupon dates and the coupon per "
            + "100 of face value.")
    public String one(@PathParam("securityId") @Parameter(description = "securityId") final Long securityId) {
        return this.toApiJsonSerializer.serialize(this.service.security(securityId));
    }

    @PUT
    @Path("{securityId}")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Change a security", operationId = "updateSecurity", description = "name, issuer, active (false: no more "
            + "purchases). Its terms never change. Needs UPDATE_SECURITY.")
    public String update(@PathParam("securityId") @Parameter(description = "securityId") final Long securityId,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return command("SECURITY", "UPDATE", securityId, "/securities/" + securityId, apiRequestBodyAsJson);
    }

    private String command(final String entity, final String action, final Long id, final String href, final String json) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().securityCommand(entity, action, id, href).withJson(json).build()));
    }

    private static String action(final String command, final Set<String> allowed) {
        final String action = command == null ? "" : command.trim().toLowerCase(Locale.ROOT);
        if (!allowed.contains(action)) {
            throw new UnrecognizedQueryParamException("command", command);
        }
        return action.toUpperCase(Locale.ROOT);
    }

    private static String upperOrNull(final String value) {
        return value == null || value.isBlank() ? null : value.trim().toUpperCase(Locale.ROOT);
    }
}
