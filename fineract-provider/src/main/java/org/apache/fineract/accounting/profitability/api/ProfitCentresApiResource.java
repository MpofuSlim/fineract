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
package org.apache.fineract.accounting.profitability.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.accounting.profitability.service.ProfitabilityService;
import org.apache.fineract.commands.service.CommandWrapperBuilder;
import org.apache.fineract.commands.service.PortfolioCommandSourceWritePlatformService;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.springframework.stereotype.Component;

@Path("/v1/profitcentres")
@Component
@Tag(name = "Profit Centres", description = "Profit centres are the bank's lines of business beside its offices: Treasury, Head "
        + "Office, Corporate Banking, Retail Banking and so on. Rules, tried in order, put each income and expense entry in a profit "
        + "centre: by the loan or savings product it came from, the client's legal form (1 person, 2 entity), classification or type, "
        + "the GL account, or the office. An entry no rule matches is UNASSIGNED. Rules are applied when the profitability report is "
        + "read, so a change to them also changes how earlier periods report.")
@RequiredArgsConstructor
public class ProfitCentresApiResource {

    private final ProfitabilityService service;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "List profit centres", operationId = "retrieveProfitCentres", description = "By code, each with how many "
            + "rules name it. Needs READ_PROFITABILITY.")
    public String list() {
        return this.toApiJsonSerializer.serialize(this.service.profitCentres());
    }

    @GET
    @Path("rules")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "List the profit centre rules", operationId = "retrieveProfitCentreRules", description = "In the order they "
            + "are tried, each with the name of what it matches and its profit centre. Needs READ_PROFITABILITY.")
    public String rules() {
        return this.toApiJsonSerializer.serialize(this.service.rules());
    }

    @PUT
    @Path("rules")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Replace the profit centre rules", operationId = "updateProfitCentreRules", description = "rules: the whole "
            + "list, in the order they are tried (the first that matches wins), each {matchType (LOAN_PRODUCT, SAVINGS_PRODUCT, "
            + "CLIENT_LEGAL_FORM, CLIENT_CLASSIFICATION, CLIENT_TYPE, GL_ACCOUNT, OFFICE), matchValue (the id of what it matches; 1 or "
            + "2 for a legal form), profitCentreId}; one rule per thing matched; at most 1000. Needs UPDATE_PROFITCENTRERULES.")
    public String replaceRules(@Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().updateProfitCentreRules().withJson(apiRequestBodyAsJson).build()));
    }

    @GET
    @Path("{profitCentreId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Retrieve a profit centre", operationId = "retrieveProfitCentre", description = "Needs READ_PROFITABILITY.")
    public String one(@PathParam("profitCentreId") @Parameter(description = "profitCentreId") final Long profitCentreId) {
        return this.toApiJsonSerializer.serialize(this.service.profitCentre(profitCentreId));
    }

    @POST
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Create a profit centre", operationId = "createProfitCentre", description = "code (unique, at most 20 letters, "
            + "digits, '-' or '_', kept in capitals; UNASSIGNED is reserved), name (unique, at most 100), description (optional, at "
            + "most 500). Needs CREATE_PROFITCENTRE.")
    public String create(@Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().createProfitCentre().withJson(apiRequestBodyAsJson).build()));
    }

    @PUT
    @Path("{profitCentreId}")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Change a profit centre", operationId = "updateProfitCentre", description = "code, name, description; each "
            + "optional. Needs UPDATE_PROFITCENTRE.")
    public String update(@PathParam("profitCentreId") @Parameter(description = "profitCentreId") final Long profitCentreId,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().updateProfitCentre(profitCentreId).withJson(apiRequestBodyAsJson).build()));
    }

    @DELETE
    @Path("{profitCentreId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Delete a profit centre", operationId = "deleteProfitCentre", description = "Only one no profit centre rule "
            + "or cost allocation rule names. Needs DELETE_PROFITCENTRE.")
    public String delete(@PathParam("profitCentreId") @Parameter(description = "profitCentreId") final Long profitCentreId) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().deleteProfitCentre(profitCentreId).withJson("{}").build()));
    }
}
