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
package org.apache.fineract.portfolio.printout.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.parameters.RequestBody;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.commands.domain.CommandWrapper;
import org.apache.fineract.commands.service.CommandWrapperBuilder;
import org.apache.fineract.commands.service.PortfolioCommandSourceWritePlatformService;
import org.apache.fineract.infrastructure.core.exception.UnrecognizedQueryParamException;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.printout.exception.PrintTemplateNotFoundException;
import org.apache.fineract.portfolio.printout.service.PrintKind;
import org.apache.fineract.portfolio.printout.service.PrintoutStore;
import org.springframework.stereotype.Component;

@Path("/v1/printtemplates")
@Component
@Tag(name = "Print Templates", description = "The bank's layouts for printouts: receipt slips (SAVINGS_RECEIPT, LOAN_RECEIPT), "
        + "accounting vouchers (VOUCHER) and deposit certificates (DEPOSIT_CERTIFICATE). A layout is HTML with Mustache placeholders "
        + "({{transaction.amount}}, {{#holders}}...{{/holders}}); {{name}} is HTML-escaped. It cannot include other files. One "
        + "template of a kind is its default; with none, the built-in layout is used.")
@RequiredArgsConstructor
public class PrintTemplatesApiResource {

    private static final String RESOURCE = "PRINTTEMPLATE";

    private final PlatformSecurityContext context;
    private final PrintoutStore store;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "List print templates", operationId = "retrievePrintTemplates", description = "By kind, then name; kind filters. "
            + "Needs READ_PRINTTEMPLATE.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(array = @ArraySchema(schema = @Schema(implementation = PrintoutsApiResourceSwagger.PrintTemplate.class)))) })
    public String retrieveAll(
            @QueryParam("kind") @Parameter(description = "SAVINGS_RECEIPT, LOAN_RECEIPT, VOUCHER or DEPOSIT_CERTIFICATE") final String kind) {
        this.context.authenticatedUser().validateHasReadPermission(RESOURCE);
        return this.toApiJsonSerializer.serialize(this.store.templates(kind == null ? null : kindOf(kind).name()));
    }

    @GET
    @Path("builtin/{kind}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "The built-in layout of a kind", operationId = "retrieveBuiltInPrintTemplate", description = "The layout used "
            + "while the bank has no default template of the kind: a starting point for its own. Needs READ_PRINTTEMPLATE.")
    public String builtIn(@PathParam("kind") @Parameter(description = "kind") final String kind) {
        this.context.authenticatedUser().validateHasReadPermission(RESOURCE);
        final PrintKind found = kindOf(kind);
        return this.toApiJsonSerializer.serialize(Map.of("kind", found.name(), "body", found.builtIn()));
    }

    @GET
    @Path("{templateId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Retrieve a print template", operationId = "retrievePrintTemplate", description = "Needs READ_PRINTTEMPLATE.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = PrintoutsApiResourceSwagger.PrintTemplate.class))) })
    public String retrieveOne(@PathParam("templateId") @Parameter(description = "templateId") final Long templateId) {
        this.context.authenticatedUser().validateHasReadPermission(RESOURCE);
        return this.toApiJsonSerializer
                .serialize(this.store.template(templateId).orElseThrow(() -> new PrintTemplateNotFoundException(templateId)));
    }

    @POST
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Add a print template", operationId = "createPrintTemplate", description = "name (unique, at most 100 "
            + "characters), kind, body (the layout, at most 200,000 characters; it must compile) and isDefault (default false; true "
            + "takes the default from the kind's other template). Needs CREATE_PRINTTEMPLATE.")
    @RequestBody(required = true, content = @Content(schema = @Schema(implementation = PrintoutsApiResourceSwagger.PostPrintTemplateRequest.class)))
    public String create(@Parameter(hidden = true) final String apiRequestBodyAsJson) {
        final CommandWrapper request = new CommandWrapperBuilder().createPrintTemplate().withJson(apiRequestBodyAsJson).build();
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService.logCommandSource(request));
    }

    @PUT
    @Path("{templateId}")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Change a print template", operationId = "updatePrintTemplate", description = "name, body and isDefault; what "
            + "is left out stays. The kind cannot change. Needs UPDATE_PRINTTEMPLATE.")
    public String update(@PathParam("templateId") @Parameter(description = "templateId") final Long templateId,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        final CommandWrapper request = new CommandWrapperBuilder().updatePrintTemplate(templateId).withJson(apiRequestBodyAsJson).build();
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService.logCommandSource(request));
    }

    @DELETE
    @Path("{templateId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Delete a print template", operationId = "deletePrintTemplate", description = "The print register keeps its "
            + "name. Deleting the default puts the kind back on its built-in layout. Needs DELETE_PRINTTEMPLATE.")
    public String delete(@PathParam("templateId") @Parameter(description = "templateId") final Long templateId) {
        final CommandWrapper request = new CommandWrapperBuilder().deletePrintTemplate(templateId).withJson("{}").build();
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService.logCommandSource(request));
    }

    private static PrintKind kindOf(final String kind) {
        final PrintKind found = PrintKind.of(kind);
        if (found == null) {
            throw new UnrecognizedQueryParamException("kind", kind, (Object[]) PrintKind.values());
        }
        return found;
    }
}
