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
package org.apache.fineract.portfolio.crm.api;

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
import lombok.RequiredArgsConstructor;
import org.apache.fineract.commands.service.CommandWrapperBuilder;
import org.apache.fineract.commands.service.PortfolioCommandSourceWritePlatformService;
import org.apache.fineract.infrastructure.core.exception.UnrecognizedQueryParamException;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.apache.fineract.portfolio.crm.service.CrmService;
import org.apache.fineract.portfolio.crm.service.CrmStore.ActivityFilter;
import org.apache.fineract.portfolio.crm.service.CrmStore.LeadFilter;
import org.springframework.stereotype.Component;

@Path("/v1/crm")
@Component
@Tag(name = "CRM", description = "Leads, contact history and follow-ups. A lead is a prospect who is not a client yet, worked through "
        + "the stages NEW, CONTACTED, QUALIFIED, PROPOSAL, then WON (converted to a client) or LOST (with a reason); every stage change "
        + "is kept. An interaction is one contact with a client or a lead and is never changed once recorded; the first one with a NEW "
        + "lead moves it to CONTACTED. An activity is a follow-up owed to a client or a lead by a date, closed as DONE or CANCELLED. "
        + "Everything belongs to an office: a user sees what is in their office and the offices under it.")
@RequiredArgsConstructor
public class CrmApiResource {

    private static final int MAX_LIMIT = 500;

    private final CrmService service;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;

    @GET
    @Path("leads")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "List leads", operationId = "retrieveCrmLeads", description = "In the user's offices, most recently moved first. "
            + "Filters: officeId (that office only), stage, staffId, search (name, company, mobile number or email, any part). limit "
            + "(default 50, at most 500) and offset page. Needs READ_CRM.")
    public String leads(@QueryParam("officeId") @Parameter(description = "officeId") final Long officeId,
            @QueryParam("stage") @Parameter(description = "NEW, CONTACTED, QUALIFIED, PROPOSAL, WON or LOST") final String stage,
            @QueryParam("staffId") @Parameter(description = "staffId") final Long staffId,
            @QueryParam("search") @Parameter(description = "search") final String search,
            @QueryParam("limit") @Parameter(description = "limit") final Integer limit,
            @QueryParam("offset") @Parameter(description = "offset") final Integer offset) {
        return this.toApiJsonSerializer.serialize(this.service.leads(
                new LeadFilter(officeId, upper(stage), staffId, search == null || search.isBlank() ? null : search.trim()), page(limit),
                start(offset)));
    }

    @GET
    @Path("leads/{leadId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Retrieve a lead", operationId = "retrieveCrmLead", description = "With its stage history, its latest 50 contacts, "
            + "its activities and, until it is converted, the clients in the user's offices with the same mobile number or email "
            + "(possibleClients: it may already be one). Needs READ_CRM.")
    public String lead(@PathParam("leadId") @Parameter(description = "leadId") final Long leadId) {
        return this.toApiJsonSerializer.serialize(this.service.lead(leadId));
    }

    @POST
    @Path("leads")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Create a lead", operationId = "createCrmLead", description = "officeId (default the user's own), firstname and "
            + "lastname, or companyName (at least one), mobileNo or emailAddress (at least one), source (WALK_IN, REFERRAL, CAMPAIGN, "
            + "WEBSITE, PHONE, SOCIAL_MEDIA, EVENT, OTHER), interest (what they want, e.g. 'SME loan'), expectedAmount and currencyCode "
            + "(together, with locale), staffId (who works it: an active staff member in the user's offices), note (for the stage "
            + "history). Starts at NEW. Needs CREATE_CRMLEAD.")
    public String createLead(@Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().createCrmLead().withJson(apiRequestBodyAsJson).build()));
    }

    @PUT
    @Path("leads/{leadId}")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Change a lead or move it through the pipeline", operationId = "updateCrmLead", description = "Any of the create "
            + "fields, and stage (NEW, CONTACTED, QUALIFIED, PROPOSAL or LOST) with a note. LOST needs lostReason; a lost lead can be "
            + "reopened. WON comes only from convert, and a won lead cannot be changed: it is a client now "
            + "(error.msg.crm.lead.won). Needs UPDATE_CRMLEAD.")
    public String updateLead(@PathParam("leadId") @Parameter(description = "leadId") final Long leadId,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().updateCrmLead(leadId).withJson(apiRequestBodyAsJson).build()));
    }

    @POST
    @Path("leads/{leadId}")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Convert a lead to a client", operationId = "convertCrmLead", description = "command=convert, body clientId (the "
            + "client the lead became, created first through /clients, or an existing client) and note. The lead becomes WON and its "
            + "contacts and activities show on the client's timeline. A lead is converted once "
            + "(error.msg.crm.lead.already.converted). Needs CONVERT_CRMLEAD.")
    public String convertLead(@PathParam("leadId") @Parameter(description = "leadId") final Long leadId,
            @QueryParam("command") @Parameter(description = "convert") final String command,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        if (!"convert".equals(command)) {
            throw new UnrecognizedQueryParamException("command", command, "convert");
        }
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().convertCrmLead(leadId).withJson(apiRequestBodyAsJson).build()));
    }

    @GET
    @Path("pipeline")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "The pipeline", operationId = "retrieveCrmPipeline", description = "Of an office (default the user's own) and the "
            + "offices under it, optionally of one staff member: leads and expected amount (per currency) at each stage, open, won and "
            + "lost leads, the win rate (won out of won and lost, null before any lead closes) and the follow-ups overdue. Needs "
            + "READ_CRM.")
    public String pipeline(@QueryParam("officeId") @Parameter(description = "officeId") final Long officeId,
            @QueryParam("staffId") @Parameter(description = "staffId") final Long staffId) {
        return this.toApiJsonSerializer.serialize(this.service.pipeline(officeId, staffId));
    }

    @GET
    @Path("interactions")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Contact history", operationId = "retrieveCrmInteractions", description = "Of a client (clientId: including what "
            + "was recorded on the leads converted to it) or of a lead (leadId), newest first. limit (default 50, at most 500) and "
            + "offset page. Needs READ_CRM.")
    public String interactions(@QueryParam("clientId") @Parameter(description = "clientId") final Long clientId,
            @QueryParam("leadId") @Parameter(description = "leadId") final Long leadId,
            @QueryParam("limit") @Parameter(description = "limit") final Integer limit,
            @QueryParam("offset") @Parameter(description = "offset") final Integer offset) {
        return this.toApiJsonSerializer.serialize(this.service.interactions(clientId, leadId, page(limit), start(offset)));
    }

    @POST
    @Path("interactions")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Record a contact", operationId = "createCrmInteraction", description = "clientId or leadId (exactly one), channel "
            + "(CALL, VISIT, MEETING, EMAIL, SMS, WHATSAPP, LETTER, OTHER), direction (INBOUND or OUTBOUND), occurredAt "
            + "(yyyy-MM-ddTHH:mm in the bank's time zone, default now, not in the future), summary (required, at most 1000), outcome "
            + "(at most 500), staffId (who made it). Never changed afterwards. Needs CREATE_CRMINTERACTION.")
    public String createInteraction(@Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().createCrmInteraction().withJson(apiRequestBodyAsJson).build()));
    }

    @GET
    @Path("activities")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "List activities", operationId = "retrieveCrmActivities", description = "In the user's offices, earliest due "
            + "first. Filters: officeId, staffId (someone's to-do list), status (OPEN, DONE, CANCELLED), overdue=true (open and due "
            + "before today), clientId (including the leads converted to it), leadId. Each says whether it is overdue. limit (default "
            + "50, at most 500) and offset page. Needs READ_CRM.")
    public String activities(@QueryParam("officeId") @Parameter(description = "officeId") final Long officeId,
            @QueryParam("staffId") @Parameter(description = "staffId") final Long staffId,
            @QueryParam("status") @Parameter(description = "OPEN, DONE or CANCELLED") final String status,
            @QueryParam("overdue") @Parameter(description = "true for overdue only") final Boolean overdue,
            @QueryParam("clientId") @Parameter(description = "clientId") final Long clientId,
            @QueryParam("leadId") @Parameter(description = "leadId") final Long leadId,
            @QueryParam("limit") @Parameter(description = "limit") final Integer limit,
            @QueryParam("offset") @Parameter(description = "offset") final Integer offset) {
        return this.toApiJsonSerializer.serialize(this.service.activities(
                new ActivityFilter(officeId, staffId, upper(status), Boolean.TRUE.equals(overdue), clientId, leadId), page(limit),
                start(offset)));
    }

    @POST
    @Path("activities")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Schedule a follow-up", operationId = "createCrmActivity", description = "clientId or leadId (exactly one), "
            + "subject (at most 200), description (at most 1000), dueDate (today or later, with dateFormat and locale), staffId (who owes "
            + "it). Starts OPEN. Needs CREATE_CRMACTIVITY.")
    public String createActivity(@Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().createCrmActivity().withJson(apiRequestBodyAsJson).build()));
    }

    @PUT
    @Path("activities/{activityId}")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Change or close a follow-up", operationId = "updateCrmActivity", description = "subject, description, dueDate "
            + "(today or later), staffId, and status DONE or CANCELLED with closingNote (required to cancel). A closed activity cannot "
            + "be changed (error.msg.crm.activity.change.invalid). Needs UPDATE_CRMACTIVITY.")
    public String updateActivity(@PathParam("activityId") @Parameter(description = "activityId") final Long activityId,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().updateCrmActivity(activityId).withJson(apiRequestBodyAsJson).build()));
    }

    @GET
    @Path("clients/{clientId}/timeline")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "A client's CRM timeline", operationId = "retrieveCrmClientTimeline", description = "The leads converted to the "
            + "client, its contacts (latest 200, newest first) and its activities (at most 200, earliest due first), including what was "
            + "recorded on those leads before conversion. Needs READ_CRM.")
    public String timeline(@PathParam("clientId") @Parameter(description = "clientId") final Long clientId) {
        return this.toApiJsonSerializer.serialize(this.service.timeline(clientId));
    }

    private static int page(final Integer limit) {
        return limit == null || limit <= 0 ? 50 : Math.min(limit, MAX_LIMIT);
    }

    private static int start(final Integer offset) {
        return offset == null || offset < 0 ? 0 : offset;
    }

    private static String upper(final String value) {
        return value == null || value.isBlank() ? null : value.trim().toUpperCase(Locale.ROOT);
    }
}
