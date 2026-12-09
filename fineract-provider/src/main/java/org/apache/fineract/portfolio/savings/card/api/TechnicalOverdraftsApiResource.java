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
package org.apache.fineract.portfolio.savings.card.api;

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
import org.apache.fineract.infrastructure.security.service.OfficeScope;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.savings.card.CardStore;
import org.springframework.stereotype.Component;

@Path("/v1/technicaloverdrafts")
@Component
@Tag(name = "Technical Overdrafts", description = "Active savings accounts below what they may be overdrawn to (zero, or their overdraft "
        + "limit): mostly card settlements the bank had to honour. The collections list, deepest first.")
@RequiredArgsConstructor
public class TechnicalOverdraftsApiResource {

    private final PlatformSecurityContext context;
    private final CardStore store;
    private final OfficeScope officeScope;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Accounts in technical overdraft", operationId = "retrieveTechnicalOverdrafts", description = "Each with its "
            + "balance, what it may be overdrawn to, how far past that it is, and the latest card settlement that took it past. Filter by "
            + "officeId (that office and those under it); limit up to 500 (default 100). Only the user's office and those under it. "
            + "Needs READ_TECHNICALOVERDRAFT.")
    public String list(@QueryParam("officeId") @Parameter(description = "officeId") final Long officeId,
            @QueryParam("limit") @Parameter(description = "limit") final Integer limit) {
        this.context.authenticatedUser().validateHasReadPermission("TECHNICALOVERDRAFT");
        return this.toApiJsonSerializer
                .serialize(this.store.technicalOverdrafts(officeId, limit == null ? 100 : limit, this.officeScope.pattern()));
    }
}
