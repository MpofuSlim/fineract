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
package org.apache.fineract.useradministration.limits.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.useradministration.domain.AppUser;
import org.apache.fineract.useradministration.limits.LimitStore;
import org.springframework.stereotype.Component;

@Path("/v1/users/{userId}/limits")
@Component
@Tag(name = "User Limits", description = "The most a user may post in one go, per kind of posting and currency.")
@RequiredArgsConstructor
public class UserEffectiveLimitsApiResource {

    private final PlatformSecurityContext context;
    private final LimitStore store;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "A user's limits", operationId = "retrieveUserEffectiveLimits", description = "Each kind of posting and currency "
            + "that binds the user, with the limit that applies and where it comes from (source USER, or ROLE with sourceName). Any user "
            + "may read their own; anyone else's needs READ_USERLIMIT.")
    public String effective(@PathParam("userId") @Parameter(description = "userId") final Long userId) {
        final AppUser me = this.context.authenticatedUser();
        if (!userId.equals(me.getId())) {
            me.validateHasReadPermission("USERLIMIT");
        }
        return this.toApiJsonSerializer.serialize(this.store.effectiveLimits(userId));
    }
}
