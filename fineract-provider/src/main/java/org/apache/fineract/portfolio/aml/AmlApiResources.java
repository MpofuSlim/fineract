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
package org.apache.fineract.portfolio.aml;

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
import jakarta.ws.rs.core.Response;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Locale;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.commands.domain.CommandWrapper;
import org.apache.fineract.commands.service.CommandWrapperBuilder;
import org.apache.fineract.commands.service.PortfolioCommandSourceWritePlatformService;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.springframework.stereotype.Component;

/** The AML screens' endpoints: rules, cases, reports and a client's declared income. */
public final class AmlApiResources {

    private AmlApiResources() {}

    static String body(final String json) {
        return json == null || json.isBlank() ? "{}" : json;
    }

    static ApiParameterError error(final String parameter, final String message, final Object value) {
        return ApiParameterError.parameterError("validation.msg.aml." + parameter + ".invalid", message, parameter, value);
    }

    @Path("/v1/amlrules")
    @Component
    @Tag(name = "AML Rules", description = "The transaction-monitoring rules and their thresholds. Five rules: STRUCTURING (several "
            + "deposits just under a threshold), RAPID_MOVEMENT (money in, then most of it out to several accounts within minutes), "
            + "DORMANT_REACTIVATION (a large movement on an account quiet for months), INCOME_MISMATCH (deposits far above the "
            + "client's declared income) and SHARED_IDENTITY (several clients on one mobile number or ID number). All are off until "
            + "switched on. The first four are per currency: one row per rule and currency. A rule switched on judges transactions "
            + "from then on, never history.")
    @RequiredArgsConstructor
    public static class Rules {

        private final AmlService service;
        private final PortfolioCommandSourceWritePlatformService commands;
        private final DefaultToApiJsonSerializer<Object> json;

        @GET
        @Produces({ MediaType.APPLICATION_JSON })
        @Operation(summary = "List AML rules", operationId = "retrieveAmlRules", description = "Every rule with its currency, whether "
                + "it is on, its settings (defaults filled in) and the names of the settings it takes. Needs READ_AMLRULE.")
        public String list() {
            return this.json.serialize(this.service.rules());
        }

        @GET
        @Path("{ruleId}")
        @Produces({ MediaType.APPLICATION_JSON })
        @Operation(summary = "One AML rule", operationId = "retrieveAmlRule", description = "Needs READ_AMLRULE.")
        public String get(@PathParam("ruleId") @Parameter(description = "ruleId") final Long ruleId) {
            return this.json.serialize(this.service.rule(ruleId));
        }

        @POST
        @Consumes({ MediaType.APPLICATION_JSON })
        @Produces({ MediaType.APPLICATION_JSON })
        @Operation(summary = "Add a rule for another currency", operationId = "createAmlRule", description = "Body: {code, currency, "
                + "enabled?, settings?}. code: STRUCTURING, RAPID_MOVEMENT, DORMANT_REACTIVATION or INCOME_MISMATCH. One rule per "
                + "code and currency. Needs CREATE_AMLRULE; a maker-checker task when switched on.")
        public String create(@Parameter(hidden = true) final String apiRequestBodyAsJson) {
            final CommandWrapper w = new CommandWrapperBuilder().aml("CREATE", "AMLRULE", null, "/amlrules")
                    .withJson(body(apiRequestBodyAsJson)).build();
            return this.json.serialize(this.commands.logCommandSource(w));
        }

        @PUT
        @Path("{ruleId}")
        @Consumes({ MediaType.APPLICATION_JSON })
        @Produces({ MediaType.APPLICATION_JSON })
        @Operation(summary = "Change an AML rule", operationId = "updateAmlRule", description = "Body: {enabled?, currency?, "
                + "settings?}. settings are merged into the current ones; a setting sent as null goes back to its default. Every "
                + "setting is checked (unknown names, wrong types and out-of-range values are refused, each by name), and an amount "
                + "with no default (e.g. STRUCTURING's threshold) is required to switch the rule on. Needs UPDATE_AMLRULE; a "
                + "maker-checker task when switched on. A change raises a HIGH security alert.")
        public String update(@PathParam("ruleId") @Parameter(description = "ruleId") final Long ruleId,
                @Parameter(hidden = true) final String apiRequestBodyAsJson) {
            final CommandWrapper w = new CommandWrapperBuilder().aml("UPDATE", "AMLRULE", ruleId, "/amlrules/" + ruleId)
                    .withJson(body(apiRequestBodyAsJson)).build();
            return this.json.serialize(this.commands.logCommandSource(w));
        }
    }

    @Path("/v1/amlcases")
    @Component
    @Tag(name = "AML Cases", description = "What the rules found. Every hit for the same rule and subject (a client, or a shared "
            + "mobile or ID number) joins the case still live. States: OPEN, UNDER_WATCH, ESCALATION_PENDING, ESCALATED (an STR "
            + "draft exists) and CLOSED. Escalation takes two people: one asks, another approves. Nobody works a case about their "
            + "own account.")
    @RequiredArgsConstructor
    public static class Cases {

        private static final List<String> COMMANDS = List.of("close", "watch", "escalate", "approveescalation", "rejectescalation");

        private final AmlService service;
        private final PortfolioCommandSourceWritePlatformService commands;
        private final DefaultToApiJsonSerializer<Object> json;

        @GET
        @Produces({ MediaType.APPLICATION_JSON })
        @Operation(summary = "List AML cases", operationId = "retrieveAmlCases", description = "Newest hit first. Filters, all "
                + "optional: status (open, the default: OPEN, UNDER_WATCH and ESCALATION_PENDING; all; or one state), ruleCode, "
                + "clientId; offset, limit (default 50, at most 200). Answers {totalFilteredRecords, pageItems}. Needs READ_AMLCASE.")
        public String list(@QueryParam("status") @Parameter(description = "open, all, or a state") final String status,
                @QueryParam("ruleCode") @Parameter(description = "e.g. STRUCTURING") final String ruleCode,
                @QueryParam("clientId") @Parameter(description = "clientId") final Long clientId,
                @QueryParam("offset") @Parameter(description = "offset") final Integer offset,
                @QueryParam("limit") @Parameter(description = "limit") final Integer limit) {
            return this.json.serialize(this.service.cases(status, ruleCode, clientId, offset, limit));
        }

        @GET
        @Path("summary")
        @Produces({ MediaType.APPLICATION_JSON })
        @Operation(summary = "AML at a glance", operationId = "retrieveAmlSummary", description = "Live cases by rule and state, the "
                + "rules, and when the monitoring last ran (lastRuns: TXN and RAPID every five minutes, IDENTITY daily). Needs "
                + "READ_AMLCASE.")
        public String summary() {
            return this.json.serialize(this.service.summary());
        }

        @GET
        @Path("{caseId}")
        @Produces({ MediaType.APPLICATION_JSON })
        @Operation(summary = "One AML case", operationId = "retrieveAmlCase", description = "The case, every hit (account, "
                + "transaction, amount, what the rule saw) and every note and decision. Needs READ_AMLCASE.")
        public String get(@PathParam("caseId") @Parameter(description = "caseId") final Long caseId) {
            return this.json.serialize(this.service.caseDetail(caseId));
        }

        @POST
        @Path("{caseId}")
        @Consumes({ MediaType.APPLICATION_JSON })
        @Produces({ MediaType.APPLICATION_JSON })
        @Operation(summary = "Decide on an AML case", operationId = "actOnAmlCase", description = "command=close: {reason: "
                + "FALSE_POSITIVE or NO_FURTHER_ACTION, note}. command=watch: {note, until?: yyyy-MM-dd}. command=escalate: {note}; "
                + "the case waits for a second person. command=approveescalation: {note?}; never the person who asked; creates "
                + "the STR draft. command=rejectescalation: {note}; back to OPEN. Notes at most 1000 characters. Permission: "
                + "<COMMAND>_AMLCASE, e.g. APPROVEESCALATION_AMLCASE; a maker-checker task when switched on.")
        public String act(@PathParam("caseId") @Parameter(description = "caseId") final Long caseId,
                @QueryParam("command") @Parameter(description = "close, watch, escalate, approveescalation or rejectescalation") final String command,
                @Parameter(hidden = true) final String apiRequestBodyAsJson) {
            final String c = command == null ? "" : command.trim().toLowerCase(Locale.ROOT);
            if (!COMMANDS.contains(c)) {
                throw new PlatformApiDataValidationException(List.of(error("command", "command: one of " + COMMANDS + ".", command)));
            }
            final CommandWrapper w = new CommandWrapperBuilder()
                    .aml(c.toUpperCase(Locale.ROOT), "AMLCASE", caseId, "/amlcases/" + caseId + "?command=" + c)
                    .withJson(body(apiRequestBodyAsJson)).build();
            return this.json.serialize(this.commands.logCommandSource(w));
        }

        @POST
        @Path("{caseId}/notes")
        @Consumes({ MediaType.APPLICATION_JSON })
        @Produces({ MediaType.APPLICATION_JSON })
        @Operation(summary = "Add a note to an AML case", operationId = "addAmlCaseNote", description = "Body: {note}, at most 1000 "
                + "characters. Any state. Needs NOTE_AMLCASE.")
        public String note(@PathParam("caseId") @Parameter(description = "caseId") final Long caseId,
                @Parameter(hidden = true) final String apiRequestBodyAsJson) {
            final CommandWrapper w = new CommandWrapperBuilder().aml("NOTE", "AMLCASE", caseId, "/amlcases/" + caseId + "/notes")
                    .withJson(body(apiRequestBodyAsJson)).build();
            return this.json.serialize(this.commands.logCommandSource(w));
        }
    }

    @Path("/v1/amlreports")
    @Component
    @Tag(name = "AML Reports", description = "STR drafts made when an escalation is approved, marked filed once sent to the FIU, and "
            + "the daily cash transaction report.")
    @RequiredArgsConstructor
    public static class Reports {

        private final AmlService service;
        private final PortfolioCommandSourceWritePlatformService commands;
        private final DefaultToApiJsonSerializer<Object> json;

        @GET
        @Produces({ MediaType.APPLICATION_JSON })
        @Operation(summary = "List STR reports", operationId = "retrieveAmlReports", description = "Newest first; status DRAFT or "
                + "FILED, optional; without the content (read one report for it). Needs READ_AMLREPORT.")
        public String list(@QueryParam("status") @Parameter(description = "DRAFT or FILED") final String status) {
            return this.json.serialize(this.service.reports(status));
        }

        @GET
        @Path("cashtransactions")
        @Produces({ MediaType.APPLICATION_JSON })
        @Operation(summary = "Cash transaction report", operationId = "retrieveAmlCashTransactions", description = "date "
                + "(yyyy-MM-dd) and currency required. Every client whose cash deposits and withdrawals that day, taken together, "
                + "reached the threshold, with each transaction. threshold optional: the STRUCTURING rule's threshold for the "
                + "currency when not given. Needs READ_AMLREPORT.")
        public String cash(@QueryParam("date") @Parameter(description = "yyyy-MM-dd") final String date,
                @QueryParam("currency") @Parameter(description = "e.g. USD") final String currency,
                @QueryParam("threshold") @Parameter(description = "optional") final BigDecimal threshold) {
            return this.json.serialize(this.service.cashReport(day(date), upper(currency), threshold));
        }

        @GET
        @Path("cashtransactions/export")
        @Produces({ "text/csv" })
        @Operation(summary = "Cash transaction report as CSV", operationId = "exportAmlCashTransactions", description = "The same "
                + "report, one row per transaction. Needs READ_AMLREPORT.")
        public Response cashCsv(@QueryParam("date") @Parameter(description = "yyyy-MM-dd") final String date,
                @QueryParam("currency") @Parameter(description = "e.g. USD") final String currency,
                @QueryParam("threshold") @Parameter(description = "optional") final BigDecimal threshold) {
            final AmlService.CashReport r = this.service.cashReport(day(date), upper(currency), threshold);
            return Response.ok(AmlService.cashCsv(r)).type("text/csv")
                    .header("Content-Disposition", "attachment; filename=\"cash-transactions-" + r.date() + "-" + r.currency() + ".csv\"")
                    .build();
        }

        @GET
        @Path("{reportId}")
        @Produces({ MediaType.APPLICATION_JSON })
        @Operation(summary = "One STR report", operationId = "retrieveAmlReport", description = "With content: the draft as a JSON string (subjects, identifiers, transactions, notes). Needs READ_AMLREPORT.")
        public String get(@PathParam("reportId") @Parameter(description = "reportId") final Long reportId) {
            return this.json.serialize(this.service.report(reportId));
        }

        @POST
        @Path("{reportId}")
        @Consumes({ MediaType.APPLICATION_JSON })
        @Produces({ MediaType.APPLICATION_JSON })
        @Operation(summary = "Mark an STR filed", operationId = "markAmlReportFiled", description = "command=markfiled, body "
                + "{fiuReference, filedOn: yyyy-MM-dd}. Needs MARKFILED_AMLREPORT; a maker-checker task when switched on.")
        public String markFiled(@PathParam("reportId") @Parameter(description = "reportId") final Long reportId,
                @QueryParam("command") @Parameter(description = "markfiled") final String command,
                @Parameter(hidden = true) final String apiRequestBodyAsJson) {
            if (!"markfiled".equalsIgnoreCase(command == null ? "" : command.trim())) {
                throw new PlatformApiDataValidationException(List.of(error("command", "command: markfiled.", command)));
            }
            final CommandWrapper w = new CommandWrapperBuilder()
                    .aml("MARKFILED", "AMLREPORT", reportId, "/amlreports/" + reportId + "?command=markfiled")
                    .withJson(body(apiRequestBodyAsJson)).build();
            return this.json.serialize(this.commands.logCommandSource(w));
        }

        private static LocalDate day(final String value) {
            if (value == null || value.isBlank()) {
                return null;
            }
            try {
                return LocalDate.parse(value.trim());
            } catch (DateTimeParseException e) {
                throw new PlatformApiDataValidationException(List.of(error("date", "date: yyyy-MM-dd.", value)));
            }
        }

        private static String upper(final String s) {
            return s == null ? null : s.trim().toUpperCase(Locale.ROOT);
        }
    }

    @Path("/v1/clients/{clientId}/declaredincome")
    @Component
    @Tag(name = "Client Declared Income", description = "What the client says they earn a month. The INCOME_MISMATCH rule compares "
            + "deposits with it.")
    @RequiredArgsConstructor
    public static class DeclaredIncomes {

        private final AmlService service;
        private final PortfolioCommandSourceWritePlatformService commands;
        private final DefaultToApiJsonSerializer<Object> json;

        @GET
        @Produces({ MediaType.APPLICATION_JSON })
        @Operation(summary = "A client's declared income", operationId = "retrieveClientDeclaredIncome", description = "404 when none "
                + "was recorded. Needs READ_CLIENT, and the client in the user's office or below.")
        public String get(@PathParam("clientId") @Parameter(description = "clientId") final Long clientId) {
            return this.json.serialize(this.service.declaredIncome(clientId));
        }

        @PUT
        @Consumes({ MediaType.APPLICATION_JSON })
        @Produces({ MediaType.APPLICATION_JSON })
        @Operation(summary = "Record a client's declared income", operationId = "updateClientDeclaredIncome", description = "Body: "
                + "{monthlyAmount, currency, source? (at most 100, e.g. Salary), declaredOn? (yyyy-MM-dd, default today)}. Replaces "
                + "what was recorded. Needs UPDATE_CLIENTDECLAREDINCOME; a maker-checker task when switched on.")
        public String put(@PathParam("clientId") @Parameter(description = "clientId") final Long clientId,
                @Parameter(hidden = true) final String apiRequestBodyAsJson) {
            final CommandWrapper w = new CommandWrapperBuilder()
                    .aml("UPDATE", "CLIENTDECLAREDINCOME", clientId, "/clients/" + clientId + "/declaredincome").withClientId(clientId)
                    .withJson(body(apiRequestBodyAsJson)).build();
            return this.json.serialize(this.commands.logCommandSource(w));
        }
    }
}
