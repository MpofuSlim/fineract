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
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.commands.service.CommandWrapperBuilder;
import org.apache.fineract.commands.service.PortfolioCommandSourceWritePlatformService;
import org.apache.fineract.infrastructure.core.exception.UnrecognizedQueryParamException;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.apache.fineract.infrastructure.hooks.delivery.HookDeliveryNotFoundException;
import org.apache.fineract.infrastructure.hooks.delivery.HookDeliveryStore;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.springframework.stereotype.Component;

@Path("/v1/hookdeliveries")
@Component
@Tag(name = "Hook Deliveries", description = "Every delivery a web hook made, with its attempts and the receiver's last answer.")
@RequiredArgsConstructor
public class HookDeliveryApiResource {

    private final PlatformSecurityContext context;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;
    private final HookDeliveryStore store;

    @GET
    @Path("{deliveryId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "One delivery, with its payload", operationId = "retrieveHookDelivery", description = "Needs "
            + "READ_HOOKDELIVERY.")
    public String get(@PathParam("deliveryId") @Parameter(description = "deliveryId") final Long deliveryId) {
        this.context.authenticatedUser().validateHasReadPermission("HOOKDELIVERY");
        return this.toApiJsonSerializer
                .serialize(this.store.byId(deliveryId).orElseThrow(() -> new HookDeliveryNotFoundException(deliveryId)));
    }

    @POST
    @Path("{deliveryId}")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Send a delivery again", operationId = "redeliverHookDelivery", description = "?command=redeliver: sends it "
            + "now, to wherever its hook points now, whatever became of it before (failed, abandoned, or delivered and lost by the "
            + "receiver), and answers with the outcome: status, lastStatusCode, lastError, attempts. A failure is tried again on the "
            + "schedule. Needs REDELIVER_HOOKDELIVERY.")
    public String command(@PathParam("deliveryId") @Parameter(description = "deliveryId") final Long deliveryId,
            @QueryParam("command") @Parameter(description = "command") final String command,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        if (!"redeliver".equals(command)) {
            throw new UnrecognizedQueryParamException("command", command);
        }
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().redeliverHookDelivery(deliveryId).withJson("{}").build()));
    }
}
