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
package org.apache.fineract.infrastructure.regreturns.api;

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
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.UriInfo;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.commands.service.CommandWrapperBuilder;
import org.apache.fineract.commands.service.PortfolioCommandSourceWritePlatformService;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.apache.fineract.infrastructure.regreturns.service.RegulatoryService;
import org.apache.fineract.infrastructure.regreturns.service.RegulatoryService.LayoutRun;
import org.springframework.stereotype.Component;

@Path("/v1/reportlayouts")
@Component
@Tag(name = "Report Layouts", description = "The bank's own arrangement of a table report (one that runs from SQL): which of its "
        + "columns to show and under what headings, rows grouped with subtotals, sorted, and a grand total. Running a layout runs the "
        + "report with the R_ parameters given, exactly as the runreports API does, so it also needs the report's own permission.")
@RequiredArgsConstructor
public class ReportLayoutsApiResource {

    private final RegulatoryService service;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "List layouts", operationId = "retrieveReportLayouts", description = "By name. Needs READ_REPORTLAYOUT.")
    public String retrieveAll() {
        return this.toApiJsonSerializer.serialize(this.service.layouts());
    }

    @GET
    @Path("{layoutId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Retrieve a layout", operationId = "retrieveReportLayout", description = "Needs READ_REPORTLAYOUT.")
    public String retrieveOne(@PathParam("layoutId") @Parameter(description = "layoutId") final Long layoutId) {
        return this.toApiJsonSerializer.serialize(this.service.layout(layoutId));
    }

    @GET
    @Path("{layoutId}/run")
    @Produces({ MediaType.APPLICATION_JSON, "text/csv" })
    @Operation(summary = "Run a layout", operationId = "runReportLayout", description = "Runs the layout's report with the R_ query "
            + "parameters (as /runreports takes them, e.g. R_officeId=1) and returns the headings and the rows. Each row has a type: "
            + "DATA (a report row), SUBTOTAL (after each group, level 1 the outermost, label 'Subtotal <group value>') or TOTAL. Subtotal "
            + "columns are added up; a value that is not a number counts as nothing. format=csv returns a CSV file. Refused with "
            + "error.msg.reportlayout.column.unknown when the report no longer has a column the layout names, and "
            + "error.msg.reportlayout.too.many.rows past 100000 rows. Needs READ_REPORTLAYOUT and the report's permission.")
    public Response run(@PathParam("layoutId") @Parameter(description = "layoutId") final Long layoutId,
            @QueryParam("format") @Parameter(description = "csv for a CSV file") final String format, @Context final UriInfo uriInfo) {
        final LayoutRun run = this.service.runLayout(layoutId, uriInfo.getQueryParameters());
        if (RegulatoryCsv.wanted(format)) {
            return RegulatoryCsv.layoutRun(run);
        }
        return Response.ok(this.toApiJsonSerializer.serialize(run), MediaType.APPLICATION_JSON).build();
    }

    @POST
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Create a layout", operationId = "createReportLayout", description = "name (unique, at most 100), reportName "
            + "(a table report), columns ([{name, label}]: the report columns to show, in order, with their headings; none shows them all "
            + "under their own names), groupBy (report columns, outermost first, at most 5), subtotals (report columns to add up at each "
            + "group and in the total), sort ([{column, descending}], within the groups), grandTotal (true for a total row). Column names "
            + "are checked against the report when it runs. Needs CREATE_REPORTLAYOUT.")
    public String create(@Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().createReportLayout().withJson(apiRequestBodyAsJson).build()));
    }

    @PUT
    @Path("{layoutId}")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Change a layout", operationId = "updateReportLayout", description = "Any of the create fields; each one sent "
            + "replaces what is stored. Needs UPDATE_REPORTLAYOUT.")
    public String update(@PathParam("layoutId") @Parameter(description = "layoutId") final Long layoutId,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().updateReportLayout(layoutId).withJson(apiRequestBodyAsJson).build()));
    }

    @DELETE
    @Path("{layoutId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Delete a layout", operationId = "deleteReportLayout", description = "The report itself is untouched. Needs "
            + "DELETE_REPORTLAYOUT.")
    public String delete(@PathParam("layoutId") @Parameter(description = "layoutId") final Long layoutId) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().deleteReportLayout(layoutId).withJson("{}").build()));
    }
}
