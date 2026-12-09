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
package org.apache.fineract.infrastructure.eventfeed;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.useradministration.domain.AppUser;
import org.springframework.stereotype.Component;

@Path("/v1/eventfeed")
@Component
@Tag(name = "Event Feed", description = "Everything that took effect, in order, read with a cursor: for a system that keeps itself in "
        + "step with the core by polling, where web hooks push.")
@RequiredArgsConstructor
public class EventFeedApiResource {

    private final PlatformSecurityContext context;
    private final EventFeedService service;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Read the event feed", operationId = "retrieveEventFeed", description = "events: every command that took effect "
            + "after the cursor, oldest first (commandId, entityName, actionName, the ids it touched, href to read the record, who "
            + "made and who checked it, processedAt); nextCursor: pass it back next time; hasMore: read again at once. No cursor "
            + "starts at the beginning. limit up to 500 (default 100); entities: a comma-separated filter (e.g. LOAN,SAVINGSACCOUNT). "
            + "Events appear 30 seconds after they take effect, and never ahead of a command still being processed, so a "
            + "consumer that keeps its cursor misses nothing. A user sees their own office and those under it. Needs " + "READ_EVENTFEED.")
    public String read(@QueryParam("cursor") @Parameter(description = "cursor") final String cursor,
            @QueryParam("limit") @Parameter(description = "limit") final Integer limit,
            @QueryParam("entities") @Parameter(description = "entities") final String entities) {
        final AppUser user = this.context.authenticatedUser();
        user.validateHasReadPermission("EVENTFEED");
        return this.toApiJsonSerializer.serialize(this.service.read(cursor, limit, entities, user.getOffice().getHierarchy()));
    }
}
