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
package org.apache.fineract.infrastructure.hooks.delivery.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import java.util.Locale;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.commands.service.PortfolioCommandSourceWritePlatformService;
import org.apache.fineract.infrastructure.core.exception.UnrecognizedQueryParamException;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.apache.fineract.infrastructure.hooks.delivery.HookDeliveryStore;
import org.apache.fineract.infrastructure.hooks.exception.HookNotFoundException;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.springframework.stereotype.Component;

@Path("/v1/hooks/{hookId}/deliveries")
@Component
@Tag(name = "Hook Deliveries", description = "Every delivery a web hook made, with its attempts and the receiver's last answer.")
@RequiredArgsConstructor
public class HookDeliveriesApiResource {

    private static final Set<String> STATUSES = Set.of("SENDING", "DELIVERED", "FAILED", "ABANDONED");

    private final PlatformSecurityContext context;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;
    private final HookDeliveryStore store;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "A hook's deliveries", operationId = "retrieveHookDeliveries", description = "Newest first, without the "
            + "payload. status: SENDING, DELIVERED, FAILED (tried again later: nextAttemptAt), ABANDONED (no more attempts). Filter by "
            + "status; limit up to 500 (default 100). Needs READ_HOOKDELIVERY.")
    public String list(@PathParam("hookId") @Parameter(description = "hookId") final Long hookId,
            @QueryParam("status") @Parameter(description = "status") final String status,
            @QueryParam("limit") @Parameter(description = "limit") final Integer limit) {
        this.context.authenticatedUser().validateHasReadPermission("HOOKDELIVERY");
        if (!this.store.hookExists(hookId)) {
            throw new HookNotFoundException(hookId);
        }
        final String wanted = status == null || status.isBlank() ? null : status.trim().toUpperCase(Locale.ROOT);
        if (wanted != null && !STATUSES.contains(wanted)) {
            throw new UnrecognizedQueryParamException("status", status);
        }
        return this.toApiJsonSerializer.serialize(this.store.list(hookId, wanted, limit == null ? 100 : limit));
    }
}
