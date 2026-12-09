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
package org.apache.fineract.portfolio.savings.overdraft.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import java.util.Locale;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.apache.fineract.infrastructure.security.service.OfficeScope;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.savings.overdraft.OverdraftFacilityService;
import org.springframework.stereotype.Component;

@Path("/v1/overdraftfacilities")
@Component
@Tag(name = "Overdraft Facilities", description = "Overdraft facilities across accounts.")
@RequiredArgsConstructor
public class OverdraftFacilitiesApiResource {

    private final PlatformSecurityContext context;
    private final OverdraftFacilityService service;
    private final OfficeScope officeScope;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "List facilities", operationId = "retrieveOverdraftFacilities", description = "Soonest expiry first; by status "
            + "(ACTIVE, EXPIRED, CANCELLED), officeId (that office and those under it), and inArrears=true for the collections list. "
            + "Each with where its account stands. Only accounts of the user's office and those under it. "
            + "Needs READ_SAVINGSOVERDRAFT.")
    public String list(@QueryParam("status") @Parameter(description = "status") final String status,
            @QueryParam("officeId") @Parameter(description = "officeId") final Long officeId,
            @QueryParam("inArrears") @Parameter(description = "inArrears") final Boolean inArrears,
            @QueryParam("limit") @Parameter(description = "limit (default 200, at most 500)") final Integer limit) {
        this.context.authenticatedUser().validateHasReadPermission("SAVINGSOVERDRAFT");
        return this.toApiJsonSerializer.serialize(this.service.portfolio(status == null ? null : status.trim().toUpperCase(Locale.ROOT),
                officeId, Boolean.TRUE.equals(inArrears), limit == null ? 200 : limit, this.officeScope.pattern()));
    }
}
