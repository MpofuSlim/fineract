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

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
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
import org.apache.fineract.commands.service.SynchronousCommandProcessingService;
import org.apache.fineract.infrastructure.core.domain.FineractRequestContextHolder;
import org.apache.fineract.infrastructure.core.exception.UnrecognizedQueryParamException;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.apache.fineract.infrastructure.security.access.ApiKeyNotFoundException;
import org.apache.fineract.infrastructure.security.access.ApiKeyStore;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.springframework.stereotype.Component;

@Path("/v1/apikeys")
@Component
@Tag(name = "API Keys", description = "Keys a system signs in with instead of a password: header Fineract-Api-Key.")
@RequiredArgsConstructor
public class ApiKeysApiResource {

    private final PlatformSecurityContext context;
    private final ApiKeyStore store;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;
    private final FineractRequestContextHolder fineractRequestContextHolder;

    @GET
    @Path("{apiKeyId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Retrieve an API key", operationId = "retrieveApiKey", description = "Never the key itself. Needs READ_APIKEY.")
    public String one(@PathParam("apiKeyId") @Parameter(description = "apiKeyId") final Long apiKeyId) {
        this.context.authenticatedUser().validateHasReadPermission("APIKEY");
        return this.toApiJsonSerializer.serialize(this.store.one(apiKeyId).orElseThrow(() -> new ApiKeyNotFoundException(apiKeyId)));
    }

    @POST
    @Path("{apiKeyId}")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Rotate or revoke an API key", operationId = "actOnApiKey", description = "command=rotate: a new key replaces "
            + "this one, shown once as key; graceHours (0 to 72, default 24) is how long the old key keeps working, expiresInDays the "
            + "new key's life (default the old key's). Needs ROTATE_APIKEY, and every permission the key's user holds. "
            + "command=revoke: the key stops at once; reason (optional, up to 200). Needs REVOKE_APIKEY.")
    public String act(@PathParam("apiKeyId") @Parameter(description = "apiKeyId") final Long apiKeyId,
            @QueryParam("command") @Parameter(description = "rotate or revoke") final String command,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        if ("rotate".equalsIgnoreCase(command)) {
            final ApiKeyIssue issue = ApiKeyIssue.of(apiRequestBodyAsJson);
            final JsonObject out = JsonParser
                    .parseString(this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                            .logCommandSource(new CommandWrapperBuilder().rotateApiKey(apiKeyId).withJson(issue.commandJson()).build())))
                    .getAsJsonObject();
            // the response carries the key: it must not be kept as the command's stored result for idempotent replays
            this.fineractRequestContextHolder.setAttribute(SynchronousCommandProcessingService.IDEMPOTENCY_KEY_STORE_FLAG, false);
            out.addProperty("key", issue.key());
            return out.toString();
        }
        if ("revoke".equalsIgnoreCase(command)) {
            final String json = apiRequestBodyAsJson == null || apiRequestBodyAsJson.isBlank() ? "{}" : apiRequestBodyAsJson;
            return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                    .logCommandSource(new CommandWrapperBuilder().revokeApiKey(apiKeyId).withJson(json).build()));
        }
        throw new UnrecognizedQueryParamException("command", command, "rotate", "revoke");
    }
}
