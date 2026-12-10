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
package org.apache.fineract.accounting.ecl.api;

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
import org.apache.fineract.accounting.ecl.exception.EclNotFoundException;
import org.apache.fineract.accounting.ecl.service.EclStore;
import org.apache.fineract.commands.service.CommandWrapperBuilder;
import org.apache.fineract.commands.service.PortfolioCommandSourceWritePlatformService;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.springframework.stereotype.Component;

@Path("/v1/eclmodels")
@Component
@Tag(name = "Expected Credit Loss Models", description = "IFRS 9 parameters for a group of loan products: the days past due beyond "
        + "which a loan is in stage 2 (stage2DaysPastDue, default 30) and stage 3 (stage3DaysPastDue, default 90), the days a loan that "
        + "improves waits before leaving a higher stage (probationDays, default 0), the probability of default of each stage in percent "
        + "(pdStage1 the 12-month one, pdStage2 and pdStage3 lifetime; pdStage3 default 100), the loss given default in percent (lgd), "
        + "the asset account the loss allowance is kept on (allowanceAccountId) and the expense account it is charged to "
        + "(expenseAccountId). A loan product uses the model it is put on, else the default model (isDefault).")
@RequiredArgsConstructor
public class EclModelsApiResource {

    private final PlatformSecurityContext context;
    private final EclStore store;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "List models", operationId = "retrieveEclModels", description = "Each with its loan products. Needs READ_ECL.")
    public String retrieveAll() {
        this.context.authenticatedUser().validateHasReadPermission("ECL");
        return this.toApiJsonSerializer.serialize(this.store.models());
    }

    @GET
    @Path("{modelId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Retrieve a model", operationId = "retrieveEclModel", description = "Needs READ_ECL.")
    public String retrieveOne(@PathParam("modelId") @Parameter(description = "modelId") final Long modelId) {
        this.context.authenticatedUser().validateHasReadPermission("ECL");
        return this.toApiJsonSerializer.serialize(this.store.model(modelId).orElseThrow(() -> EclNotFoundException.model(modelId)));
    }

    @POST
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Create a model", operationId = "createEclModel", description = "name (unique), pdStage1, pdStage2, lgd, "
            + "allowanceAccountId (an enabled asset detail account), expenseAccountId (an enabled expense detail account); optional "
            + "stage2DaysPastDue, stage3DaysPastDue, probationDays, pdStage3, isDefault. Percentages from 0 to 100, sent with locale "
            + "(like every decimal in Fineract), pdStage1 <= pdStage2 "
            + "<= pdStage3; stage3DaysPastDue more than stage2DaysPastDue. Models sharing an allowance account share the expense account. "
            + "Making a model the default takes it off the others. Needs CREATE_ECLMODEL.")
    public String create(@Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().createEclModel().withJson(apiRequestBodyAsJson).build()));
    }

    @PUT
    @Path("{modelId}")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Update a model", operationId = "updateEclModel", description = "Any of the create parameters; the next run uses "
            + "them. Needs UPDATE_ECLMODEL.")
    public String update(@PathParam("modelId") @Parameter(description = "modelId") final Long modelId,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().updateEclModel(modelId).withJson(apiRequestBodyAsJson).build()));
    }

    @POST
    @Path("{modelId}/loanproducts")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Put a loan product on the model", operationId = "linkEclModelProduct", description = "loanProductId; a "
            + "product on another model moves to this one. Needs CREATE_ECLMODELPRODUCT.")
    public String link(@PathParam("modelId") @Parameter(description = "modelId") final Long modelId,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().linkEclModelProduct(modelId).withJson(apiRequestBodyAsJson).build()));
    }

    @DELETE
    @Path("{modelId}/loanproducts/{loanProductId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Take a loan product off the model", operationId = "unlinkEclModelProduct", description = "Its loans fall back "
            + "to the default model. Needs DELETE_ECLMODELPRODUCT.")
    public String unlink(@PathParam("modelId") @Parameter(description = "modelId") final Long modelId,
            @PathParam("loanProductId") @Parameter(description = "loanProductId") final Long loanProductId) {
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService
                .logCommandSource(new CommandWrapperBuilder().unlinkEclModelProduct(modelId, loanProductId).withJson("{}").build()));
    }
}
