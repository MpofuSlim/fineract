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
package org.apache.fineract.infrastructure.security.access.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.apache.fineract.infrastructure.security.access.AccessLogStore;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.springframework.stereotype.Component;

@Path("/v1/accesslog")
@Component
@Tag(name = "Access Log", description = "Sign-ins and failed sign-ins, refused and blocked addresses, rejected API keys, and who read "
        + "which client, group, account or loan, ran which report or searched for what. Reads are logged once per user and record "
        + "within the global configuration access-log-read-dedup-minutes, and only while access-log-reads is enabled.")
@RequiredArgsConstructor
public class AccessLogApiResource {

    private final PlatformSecurityContext context;
    private final AccessLogStore store;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Search the access log", operationId = "retrieveAccessLog", description = "Newest first. Filters, all "
            + "optional: eventType (LOGIN_SUCCESS, LOGIN_FAILURE, IP_REFUSED, IP_BLOCKED, APIKEY_REJECTED, RECORD_VIEWED, LIST_VIEWED, "
            + "REPORT_RUN, SEARCH), userId, username, ip, entityType (CLIENT, GROUP, CENTER, SAVINGSACCOUNT, FIXEDDEPOSITACCOUNT, "
            + "RECURRINGDEPOSITACCOUNT, SHAREACCOUNT, LOAN, REPORT) with entityRef (the record's id, or external-id:<id>), fromDate and "
            + "toDate (yyyy-MM-dd, UTC days, inclusive); offset, limit (default 100, at most 500). Needs READ_ACCESSLOG.")
    public String search(@QueryParam("eventType") @Parameter(description = "eventType") final String eventType,
            @QueryParam("userId") @Parameter(description = "userId") final Long userId,
            @QueryParam("username") @Parameter(description = "username") final String username,
            @QueryParam("ip") @Parameter(description = "ip") final String ip,
            @QueryParam("entityType") @Parameter(description = "entityType") final String entityType,
            @QueryParam("entityRef") @Parameter(description = "entityRef") final String entityRef,
            @QueryParam("fromDate") @Parameter(description = "fromDate, yyyy-MM-dd") final String fromDate,
            @QueryParam("toDate") @Parameter(description = "toDate, yyyy-MM-dd") final String toDate,
            @QueryParam("offset") @Parameter(description = "offset") final Integer offset,
            @QueryParam("limit") @Parameter(description = "limit") final Integer limit) {
        this.context.authenticatedUser().validateHasReadPermission("ACCESSLOG");
        if (eventType != null && !AccessLogStore.EVENT_TYPES.contains(eventType)) {
            throw invalid("eventType", "One of " + AccessLogStore.EVENT_TYPES + ".", eventType);
        }
        final AccessLogStore.Filter filter = new AccessLogStore.Filter(blank(eventType), userId, blank(username), blank(ip),
                blank(entityType), blank(entityRef), date("fromDate", fromDate), date("toDate", toDate));
        return this.toApiJsonSerializer.serialize(this.store.search(filter, offset == null ? 0 : offset, limit == null ? 100 : limit));
    }

    private static String blank(final String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static LocalDate date(final String name, final String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(value.trim());
        } catch (DateTimeParseException e) {
            throw invalid(name, "A date like 2026-12-31.", value);
        }
    }

    private static PlatformApiDataValidationException invalid(final String name, final String message, final Object value) {
        return new PlatformApiDataValidationException(
                List.of(ApiParameterError.parameterError("validation.msg.accesslog." + name + ".invalid", message, message, name, value)));
    }
}
