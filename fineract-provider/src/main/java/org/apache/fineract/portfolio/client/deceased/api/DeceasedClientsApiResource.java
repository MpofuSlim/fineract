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
package org.apache.fineract.portfolio.client.deceased.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.apache.fineract.infrastructure.core.service.Page;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.client.deceased.data.ClientDeceasedFlagData;
import org.apache.fineract.portfolio.client.deceased.service.ClientDeceasedReadPlatformService;
import org.springframework.stereotype.Component;

/**
 * The clients flagged as deceased across the caller's offices: the list an estates desk works from.
 */
@Path("/v1/deceasedclients")
@Component
@Tag(name = "Client Deceased Flag")
@RequiredArgsConstructor
public class DeceasedClientsApiResource {

    private static final String RESOURCE_NAME_FOR_PERMISSIONS = "CLIENT";

    private final PlatformSecurityContext context;
    private final ClientDeceasedReadPlatformService readPlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "List clients flagged as deceased", operationId = "retrieveDeceasedClients", description = "The deceased flags "
            + "standing now on clients of the caller's office and the offices under it, most recent first, as a page "
            + "(totalFilteredRecords, pageItems). A row names the client and office and does not list accounts; read the client's "
            + "own flag for those. limit defaults to 50 and is capped at 200. Needs READ_CLIENT.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = ClientDeceasedApiResourceSwagger.GetDeceasedClientsResponse.class))) })
    public String retrieveStanding(@QueryParam("offset") @Parameter(description = "offset") final Integer offset,
            @QueryParam("limit") @Parameter(description = "limit") final Integer limit) {
        this.context.authenticatedUser().validateHasReadPermission(RESOURCE_NAME_FOR_PERMISSIONS);

        final Page<ClientDeceasedFlagData> page = this.readPlatformService.retrieveStandingFlags(offset, limit);
        return this.toApiJsonSerializer.serialize(page);
    }
}
