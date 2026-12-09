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
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.commands.service.CommandWrapperBuilder;
import org.apache.fineract.commands.service.PortfolioCommandSourceWritePlatformService;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.apache.fineract.infrastructure.hooks.delivery.HookDeliveryStore;
import org.apache.fineract.infrastructure.hooks.exception.HookNotFoundException;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.springframework.stereotype.Component;

@Path("/v1/hooks/{hookId}/signingsecret")
@Component
@Tag(name = "Hook Signing Secret", description = "A secret shared with a web hook's receiver: every delivery then carries "
        + "X-Fineract-Signature: t=<unix seconds>,v1=<hex HMAC-SHA256 of \"<t>.<body>\">.")
@RequiredArgsConstructor
public class HookSigningSecretApiResource {

    private final PlatformSecurityContext context;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;
    private final HookDeliveryStore store;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Whether the hook signs its deliveries", operationId = "retrieveHookSigningSecret", description = "hasSecret, "
            + "updatedBy and updatedAt. The secret itself is never returned. Needs READ_HOOK.")
    public String get(@PathParam("hookId") @Parameter(description = "hookId") final Long hookId) {
        this.context.authenticatedUser().validateHasReadPermission("HOOK");
        if (!this.store.hookExists(hookId)) {
            throw new HookNotFoundException(hookId);
        }
        return this.toApiJsonSerializer.serialize(this.store.secretInfo(hookId));
    }

    @PUT
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Set or replace the signing secret", operationId = "updateHookSigningSecret", description = "secret: 32 to 200 "
            + "printable characters, no spaces (e.g. openssl rand -hex 32). It is masked in the stored command and never returned. "
            + "Deliveries are signed from the next attempt. Needs UPDATE_HOOKSIGNINGSECRET (it cannot be maker-checker: a masked "
            + "command cannot wait for a checker).")
    public String update(@PathParam("hookId") @Parameter(description = "hookId") final Long hookId,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        final String body = apiRequestBodyAsJson == null || apiRequestBodyAsJson.isBlank() ? "{}" : apiRequestBodyAsJson;
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().updateHookSigningSecret(hookId).withJson(body).build()));
    }

    @DELETE
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Stop signing", operationId = "deleteHookSigningSecret", description = "Needs DELETE_HOOKSIGNINGSECRET.")
    public String delete(@PathParam("hookId") @Parameter(description = "hookId") final Long hookId) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().deleteHookSigningSecret(hookId).withJson("{}").build()));
    }
}
