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
package org.apache.fineract.infrastructure.security.alert;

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
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.commands.service.CommandWrapperBuilder;
import org.apache.fineract.commands.service.PortfolioCommandSourceWritePlatformService;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.springframework.stereotype.Component;

@Path("/v1/securityalerts")
@Component
@Tag(name = "Security Alerts", description = "Alerts raised every two minutes from the command audit, the access log and the audit-seal "
        + "checks: role and permission changes, user roles, dual control switched off, security settings, IP rules, API keys, report SQL, "
        + "security jobs changed, administrators signing in from a new address, addresses auto-blocked, a failed seal check. HIGH and "
        + "MEDIUM alerts are emailed to the users whose roles grant RECEIVE_SECURITYALERT. An alert stays open until someone other than "
        + "the person whose action raised it acknowledges it.")
@RequiredArgsConstructor
public class SecurityAlertApiResource {

    private final SecurityAlertService service;
    private final PortfolioCommandSourceWritePlatformService commands;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "List security alerts", operationId = "retrieveSecurityAlerts", description = "Newest first. Filters, all "
            + "optional: status (open, the default; acknowledged; all), severity (HIGH, MEDIUM, LOW), kind, fromDate and toDate "
            + "(yyyy-MM-dd, the day the alert was raised, UTC, inclusive); offset, limit (default 50, at most 200). Needs "
            + "READ_SECURITYALERT.")
    public String list(@QueryParam("status") @Parameter(description = "open, acknowledged or all") final String status,
            @QueryParam("severity") @Parameter(description = "HIGH, MEDIUM or LOW") final String severity,
            @QueryParam("kind") @Parameter(description = "e.g. ROLE_PERMISSIONS_CHANGED") final String kind,
            @QueryParam("fromDate") @Parameter(description = "yyyy-MM-dd") final String fromDate,
            @QueryParam("toDate") @Parameter(description = "yyyy-MM-dd") final String toDate,
            @QueryParam("offset") @Parameter(description = "offset") final Integer offset,
            @QueryParam("limit") @Parameter(description = "limit") final Integer limit) {
        return this.toApiJsonSerializer
                .serialize(this.service.list(status, severity, kind, date("fromDate", fromDate), date("toDate", toDate), offset, limit));
    }

    @GET
    @Path("summary")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Open alerts at a glance", operationId = "retrieveSecurityAlertSummary", description = "Open alerts by severity; "
            + "when the scanner last read every source (scannerStale is true when that is more than ten minutes ago, or the job has "
            + "never run: alerts are then not being raised); how many users receive the emails; how many alerts wait to be emailed; "
            + "and the working-hours setting. Needs READ_SECURITYALERT.")
    public String summary() {
        return this.toApiJsonSerializer.serialize(this.service.summary());
    }

    @GET
    @Path("{alertId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "One security alert", operationId = "retrieveSecurityAlert", description = "Needs READ_SECURITYALERT.")
    public String get(@PathParam("alertId") @Parameter(description = "alertId") final Long alertId) {
        return this.toApiJsonSerializer.serialize(this.service.get(alertId));
    }

    @POST
    @Path("{alertId}/acknowledge")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Acknowledge a security alert", operationId = "acknowledgeSecurityAlert", description = "Body optional: {note} "
            + "(at most 500 characters), e.g. what was checked. Never an alert about your own action "
            + "(403 error.msg.security.alert.acknowledge.own). Acknowledging one already acknowledged changes nothing. Needs "
            + "ACKNOWLEDGE_SECURITYALERT; a maker-checker task when switched on.")
    public String acknowledge(@PathParam("alertId") @Parameter(description = "alertId") final Long alertId,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        final String body = apiRequestBodyAsJson == null || apiRequestBodyAsJson.isBlank() ? "{}" : apiRequestBodyAsJson;
        return this.toApiJsonSerializer.serialize(
                this.commands.logCommandSource(new CommandWrapperBuilder().acknowledgeSecurityAlert(alertId).withJson(body).build()));
    }

    private static LocalDate date(final String name, final String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(value.trim());
        } catch (DateTimeParseException e) {
            throw new PlatformApiDataValidationException(List.of(ApiParameterError
                    .parameterError("validation.msg.security.alert." + name + ".invalid", name + ": yyyy-MM-dd.", name, value)));
        }
    }
}
