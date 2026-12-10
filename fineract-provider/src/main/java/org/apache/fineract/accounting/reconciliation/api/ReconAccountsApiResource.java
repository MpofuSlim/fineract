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
package org.apache.fineract.accounting.reconciliation.api;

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
import lombok.RequiredArgsConstructor;
import org.apache.fineract.accounting.reconciliation.service.ReconService;
import org.apache.fineract.commands.service.CommandWrapperBuilder;
import org.apache.fineract.commands.service.PortfolioCommandSourceWritePlatformService;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.infrastructure.core.exception.UnrecognizedQueryParamException;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.springframework.stereotype.Component;

@Path("/v1/reconaccounts")
@Component
@Tag(name = "Bank Reconciliation", description = "A reconciliation account ties an asset GL account (the bank's account at another "
        + "bank, a nostro, a settlement account) to the outside account it mirrors, in one currency, for one office or for every office, "
        + "from a start date. Statements are imported in order, each continuing from the last one's closing balance, as lines or as "
        + "CSV. Amounts are signed as the GL account sees them: money into the account is positive (a debit to the GL account). Lines "
        + "are matched to the GL account's journal entries automatically (first by reference, then by amount within a number of days, "
        + "only where the pairing is certain), or by hand (any lines and entries whose amounts add up to the same). A line with nothing "
        + "in the ledger, such as a bank charge or interest, can be posted against a contra account and matched in one step. The "
        + "reconciliation as at a date shows the ledger and bank balances, what is not yet matched on each side, and the difference "
        + "left unexplained. Accounts for every office are a head office user's.")
@RequiredArgsConstructor
public class ReconAccountsApiResource {

    private final ReconService service;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "List reconciliation accounts", operationId = "retrieveReconAccounts", description = "Each with its last "
            + "statement and how many lines are unmatched. Needs READ_RECONACCOUNT.")
    public String accounts() {
        return this.toApiJsonSerializer.serialize(this.service.accounts());
    }

    @GET
    @Path("{accountId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Retrieve a reconciliation account", operationId = "retrieveReconAccount", description = "Needs READ_RECONACCOUNT.")
    public String account(@PathParam("accountId") @Parameter(description = "accountId") final Long accountId) {
        return this.toApiJsonSerializer.serialize(this.service.account(accountId));
    }

    @POST
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Create a reconciliation account", operationId = "createReconAccount", description = "name (unique, at most "
            + "100), glAccountId (an enabled asset detail account), officeId (optional: none reconciles the entries of every office), "
            + "currencyCode, startDate (yyyy-MM-dd: journal entries before it are taken as agreed), bankName, bankAccountNumber, "
            + "dateToleranceDays (0 to 31, default 3: how far apart a line and an entry may be dated to match by amount). Needs "
            + "CREATE_RECONACCOUNT.")
    public String create(@Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().createReconAccount().withJson(apiRequestBodyAsJson).build()));
    }

    @PUT
    @Path("{accountId}")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Change a reconciliation account", operationId = "updateReconAccount", description = "Any of the create "
            + "fields; the GL account, office, currency and start date only while it has no statement. Needs UPDATE_RECONACCOUNT.")
    public String update(@PathParam("accountId") @Parameter(description = "accountId") final Long accountId,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().updateReconAccount(accountId).withJson(apiRequestBodyAsJson).build()));
    }

    @DELETE
    @Path("{accountId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Delete a reconciliation account", operationId = "deleteReconAccount", description = "Only one with no "
            + "statement. Needs DELETE_RECONACCOUNT.")
    public String delete(@PathParam("accountId") @Parameter(description = "accountId") final Long accountId) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().deleteReconAccount(accountId).withJson("{}").build()));
    }

    @POST
    @Path("{accountId}")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Match automatically", operationId = "autoMatchReconAccount", description = "command=automatch: matches what "
            + "it can be certain of among the unmatched lines and entries, and says how many it matched. Needs AUTOMATCH_RECONACCOUNT.")
    public String command(@PathParam("accountId") @Parameter(description = "accountId") final Long accountId,
            @QueryParam("command") @Parameter(description = "automatch") final String command) {
        if (!"automatch".equalsIgnoreCase(command)) {
            throw new UnrecognizedQueryParamException("command", command);
        }
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().autoMatchReconAccount(accountId).withJson("{}").build()));
    }

    @GET
    @Path("{accountId}/reconciliation")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "The reconciliation as at a date", operationId = "retrieveReconciliation", description = "asOf (yyyy-MM-dd, "
            + "default the business date). ledgerBalance (the GL account up to then), bankBalance (the last statement on or before then), "
            + "unmatchedLedger (in the books, not yet at the bank) and unmatchedBank (at the bank, not yet in the books) with their "
            + "totals, adjustedBankBalance (bank plus unmatched ledger), adjustedLedgerBalance (ledger plus unmatched bank), and "
            + "difference (adjusted bank less adjusted ledger): nothing when the account reconciles. Needs READ_RECONACCOUNT.")
    public String reconciliation(@PathParam("accountId") @Parameter(description = "accountId") final Long accountId,
            @QueryParam("asOf") @Parameter(description = "yyyy-MM-dd") final String asOf) {
        return this.toApiJsonSerializer.serialize(this.service.reconciliation(accountId, date("asOf", asOf)));
    }

    @GET
    @Path("{accountId}/statements")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "List statements", operationId = "retrieveReconStatements", description = "Oldest first, each with how many "
            + "of its lines are matched. Needs READ_RECONACCOUNT.")
    public String statements(@PathParam("accountId") @Parameter(description = "accountId") final Long accountId) {
        return this.toApiJsonSerializer.serialize(this.service.statements(accountId));
    }

    @GET
    @Path("{accountId}/statements/{statementId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Retrieve a statement", operationId = "retrieveReconStatement", description = "With its lines, each with "
            + "the match it is in (none when unmatched). Needs READ_RECONACCOUNT.")
    public String statement(@PathParam("accountId") @Parameter(description = "accountId") final Long accountId,
            @PathParam("statementId") @Parameter(description = "statementId") final Long statementId) {
        return this.toApiJsonSerializer.serialize(this.service.statement(accountId, statementId));
    }

    @POST
    @Path("{accountId}/statements")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Import a statement", operationId = "importReconStatement", description = "statementDate (yyyy-MM-dd, not "
            + "before the last statement), reference (optional; a reference is imported once), openingBalance (the last statement's "
            + "closing balance, when there is one), closingBalance (the opening balance plus the lines), and the lines: lines [{valueDate, "
            + "amount (positive: money in), reference, description}] or csv (text whose first line names valueDate and amount, and "
            + "optionally reference and description; dates yyyy-MM-dd, amounts plain numbers). autoMatch (default true) matches what it "
            + "can at once. Needs IMPORT_RECONSTATEMENT.")
    public String importStatement(@PathParam("accountId") @Parameter(description = "accountId") final Long accountId,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().importReconStatement(accountId).withJson(apiRequestBodyAsJson).build()));
    }

    @DELETE
    @Path("{accountId}/statements/{statementId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Delete a statement", operationId = "deleteReconStatement", description = "Only the last one, and only while "
            + "none of its lines is matched. Needs DELETE_RECONSTATEMENT.")
    public String deleteStatement(@PathParam("accountId") @Parameter(description = "accountId") final Long accountId,
            @PathParam("statementId") @Parameter(description = "statementId") final Long statementId) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().deleteReconStatement(accountId, statementId).withJson("{}").build()));
    }

    @GET
    @Path("{accountId}/matches")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "List matches", operationId = "retrieveReconMatches", description = "Newest first, at most 500; fromDate and "
            + "toDate (yyyy-MM-dd) filter on when they were made. Each with its lines and journal entries and its kind: AUTO, MANUAL or "
            + "POSTED. Needs READ_RECONACCOUNT.")
    public String matches(@PathParam("accountId") @Parameter(description = "accountId") final Long accountId,
            @QueryParam("fromDate") @Parameter(description = "yyyy-MM-dd") final String fromDate,
            @QueryParam("toDate") @Parameter(description = "yyyy-MM-dd") final String toDate) {
        return this.toApiJsonSerializer.serialize(this.service.matches(accountId, date("fromDate", fromDate), date("toDate", toDate)));
    }

    @GET
    @Path("{accountId}/matches/{matchId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Retrieve a match", operationId = "retrieveReconMatch", description = "Needs READ_RECONACCOUNT.")
    public String match(@PathParam("accountId") @Parameter(description = "accountId") final Long accountId,
            @PathParam("matchId") @Parameter(description = "matchId") final Long matchId) {
        return this.toApiJsonSerializer.serialize(this.service.match(accountId, matchId));
    }

    @POST
    @Path("{accountId}/matches")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Match by hand", operationId = "createReconMatch", description = "statementLineIds and journalEntryIds, at "
            + "least two items in all, whose amounts add up to the same (a line and its correcting line, or two entries that cancel, "
            + "match on their own); note (optional). Needs CREATE_RECONMATCH.")
    public String createMatch(@PathParam("accountId") @Parameter(description = "accountId") final Long accountId,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().createReconMatch(accountId).withJson(apiRequestBodyAsJson).build()));
    }

    @DELETE
    @Path("{accountId}/matches/{matchId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Undo a match", operationId = "deleteReconMatch", description = "Its lines and entries are unmatched again. "
            + "A journal entry posted from a line stays in the books. Needs DELETE_RECONMATCH.")
    public String deleteMatch(@PathParam("accountId") @Parameter(description = "accountId") final Long accountId,
            @PathParam("matchId") @Parameter(description = "matchId") final Long matchId) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().deleteReconMatch(accountId, matchId).withJson("{}").build()));
    }

    @POST
    @Path("{accountId}/lines/{lineId}")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Post a line and match it", operationId = "postReconLine", description = "command=post: for a line the books "
            + "do not have. glAccountId (the contra account: an enabled detail account taking manual entries), officeId (required when "
            + "the account is for every office), comments. Posts the journal entry on the line's value date (refused when the office's "
            + "books are closed then) and matches it. Needs POST_RECONLINE.")
    public String postLine(@PathParam("accountId") @Parameter(description = "accountId") final Long accountId,
            @PathParam("lineId") @Parameter(description = "lineId") final Long lineId,
            @QueryParam("command") @Parameter(description = "post") final String command,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        if (!"post".equalsIgnoreCase(command)) {
            throw new UnrecognizedQueryParamException("command", command);
        }
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService.logCommandSource(
                new CommandWrapperBuilder().postReconLine(accountId, lineId).withJson(body(apiRequestBodyAsJson)).build()));
    }

    private static String body(final String json) {
        return json == null || json.isBlank() ? "{}" : json;
    }

    private static LocalDate date(final String name, final String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(value.trim());
        } catch (DateTimeParseException e) {
            throw new PlatformApiDataValidationException(List.of(ApiParameterError
                    .parameterErrorWithValue("validation.msg.recon." + name + ".invalid", name + ": yyyy-MM-dd.", name, value)), e);
        }
    }
}
