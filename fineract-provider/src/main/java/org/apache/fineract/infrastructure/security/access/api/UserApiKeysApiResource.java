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
import jakarta.ws.rs.core.MediaType;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.commands.domain.CommandWrapper;
import org.apache.fineract.commands.service.CommandWrapperBuilder;
import org.apache.fineract.commands.service.PortfolioCommandSourceWritePlatformService;
import org.apache.fineract.commands.service.SynchronousCommandProcessingService;
import org.apache.fineract.infrastructure.core.domain.FineractRequestContextHolder;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.apache.fineract.infrastructure.security.access.ApiKeyStore;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.springframework.stereotype.Component;

@Path("/v1/users/{userId}/apikeys")
@Component
@Tag(name = "API Keys", description = "Keys a system signs in with instead of a password: header Fineract-Api-Key. A key acts as its "
        + "user, with that user's permissions and address ranges; it has its own expiry, and is shown once, when issued.")
@RequiredArgsConstructor
public class UserApiKeysApiResource {

    private final PlatformSecurityContext context;
    private final ApiKeyStore store;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;
    private final FineractRequestContextHolder fineractRequestContextHolder;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "A user's API keys", operationId = "retrieveApiKeys", description = "Newest first: name, keyPrefix (the first "
            + "11 characters, enough to recognise a key, never to use it), status (ACTIVE, EXPIRED, REVOKED), expiry, last use and the "
            + "address it came from, and the key that replaced it. Needs READ_APIKEY.")
    public String list(@PathParam("userId") @Parameter(description = "userId") final Long userId) {
        this.context.authenticatedUser().validateHasReadPermission("APIKEY");
        return this.toApiJsonSerializer.serialize(this.store.forUser(userId));
    }

    @POST
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Issue an API key", operationId = "createApiKey", description = "name (what uses it, up to 100), expiresInDays "
            + "(1 to the global configuration api-key-max-days, 365 by default). The response's key is the only time the key is "
            + "shown: only its hash is kept. Refused for a user holding a permission the caller does not. Under maker-checker the key "
            + "works once approved. Needs CREATE_APIKEY.")
    public String create(@PathParam("userId") @Parameter(description = "userId") final Long userId,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        final ApiKeyIssue issue = ApiKeyIssue.of(apiRequestBodyAsJson);
        final CommandWrapper request = new CommandWrapperBuilder().createApiKey(userId).withJson(issue.commandJson()).build();
        final JsonObject out = JsonParser
                .parseString(this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService.logCommandSource(request)))
                .getAsJsonObject();
        // the response carries the key: it must not be kept as the command's stored result for idempotent replays
        this.fineractRequestContextHolder.setAttribute(SynchronousCommandProcessingService.IDEMPOTENCY_KEY_STORE_FLAG, false);
        out.addProperty("key", issue.key());
        return out.toString();
    }
}
