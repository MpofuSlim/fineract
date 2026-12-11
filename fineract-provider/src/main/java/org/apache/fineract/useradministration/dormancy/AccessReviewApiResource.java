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
package org.apache.fineract.useradministration.dormancy;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.commands.service.CommandWrapperBuilder;
import org.apache.fineract.commands.service.PortfolioCommandSourceWritePlatformService;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.springframework.stereotype.Component;

@Path("/v1/accessreview")
@Component
@Tag(name = "Access Review", description = "Who can do what: every live staff account in the user's office or under it, with its roles, "
        + "how many permissions they grant and which powerful ones (ALL_FUNCTIONS, ALL_FUNCTIONS_READ, CHECKER_SUPER_USER, "
        + "BYPASS_TWOFACTOR, BYPASS_LOAN_WRITE_PROTECTION), when it was last used, and whether it is disabled, locked, dormant or "
        + "exempt from dormancy. attention lists what a reviewer should look at. A manager records a sign-off with the review's "
        + "fingerprint, which changes only when access changes (not when someone signs in), so a later review shows whether access "
        + "is still what was signed off.")
@RequiredArgsConstructor
public class AccessReviewApiResource {

    private final DormancyService service;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "The access review", operationId = "retrieveAccessReview", description = "officeId: that office and those under "
            + "it (default the user's own). roleId: accounts holding that role. attentionOnly=true: only accounts with something to "
            + "look at. The fingerprint and summary always cover every account in the office, whatever the filters. Needs "
            + "READ_ACCESSREVIEW.")
    public String review(@QueryParam("officeId") @Parameter(description = "officeId") final Long officeId,
            @QueryParam("roleId") @Parameter(description = "roleId") final Long roleId,
            @QueryParam("attentionOnly") @Parameter(description = "attentionOnly") final Boolean attentionOnly) {
        return this.toApiJsonSerializer.serialize(this.service.review(officeId, roleId, Boolean.TRUE.equals(attentionOnly)));
    }

    @GET
    @Path("export")
    @Produces({ "text/csv" })
    @Operation(summary = "The access review as CSV", operationId = "exportAccessReview", description = "The same rows as the review, one "
            + "per account, with the same filters. Needs READ_ACCESSREVIEW.")
    public Response export(@QueryParam("officeId") @Parameter(description = "officeId") final Long officeId,
            @QueryParam("roleId") @Parameter(description = "roleId") final Long roleId,
            @QueryParam("attentionOnly") @Parameter(description = "attentionOnly") final Boolean attentionOnly) {
        final String csv = this.service.reviewCsv(officeId, roleId, Boolean.TRUE.equals(attentionOnly));
        return Response.ok(csv).type("text/csv").header("Content-Disposition", "attachment; filename=\"access-review.csv\"").build();
    }

    @GET
    @Path("signoffs")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Sign-offs", operationId = "retrieveAccessReviewSignoffs", description = "Sign-offs of offices the user can see, "
            + "newest first, at most 100. Needs READ_ACCESSREVIEW.")
    public String signoffs() {
        return this.toApiJsonSerializer.serialize(this.service.signoffs());
    }

    @POST
    @Path("signoffs")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Sign off a review", operationId = "signoffAccessReview", description = "officeId (optional, default the user's "
            + "own), note (optional, at most 1000 characters). Records who signed off, when, the counts and the fingerprint of the "
            + "review as it stands. Needs SIGNOFF_ACCESSREVIEW.")
    public String signoff(@Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService.logCommandSource(new CommandWrapperBuilder()
                .userDormancyCommand("ACCESSREVIEW", "SIGNOFF", null, "/accessreview/signoffs").withJson(apiRequestBodyAsJson).build()));
    }
}
