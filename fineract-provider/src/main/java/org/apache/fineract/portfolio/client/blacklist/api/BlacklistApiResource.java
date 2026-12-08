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
package org.apache.fineract.portfolio.client.blacklist.api;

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
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import java.util.ArrayList;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.commands.domain.CommandWrapper;
import org.apache.fineract.commands.service.CommandWrapperBuilder;
import org.apache.fineract.commands.service.PortfolioCommandSourceWritePlatformService;
import org.apache.fineract.infrastructure.core.exception.UnrecognizedQueryParamException;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.client.blacklist.data.BlacklistEntryData;
import org.apache.fineract.portfolio.client.blacklist.exception.BlacklistEntryNotFoundException;
import org.apache.fineract.portfolio.client.blacklist.service.BlacklistKeys;
import org.apache.fineract.portfolio.client.blacklist.service.BlacklistStore;
import org.apache.fineract.portfolio.client.blacklist.service.BlacklistStore.ClientDocument;
import org.apache.fineract.portfolio.client.exception.ClientNotFoundException;
import org.springframework.stereotype.Component;

/**
 * The bank's own blacklist (BR comparison row 181).
 */
@Path("/v1/blacklist")
@Component
@Tag(name = "Blacklist", description = "People the bank will not lend to. An entry names a person by a client, an identity "
        + "document, a mobile number, or any of them; the person need not be a client. While an entry is active, a loan for a "
        + "client it matches cannot be created, approved or disbursed (403 error.msg.client.blacklisted).")
@RequiredArgsConstructor
public class BlacklistApiResource {

    private static final String RESOURCE = "BLACKLIST";
    private static final int MAX_LIMIT = 500;

    private final PlatformSecurityContext context;
    private final BlacklistStore store;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "List the blacklist", operationId = "retrieveBlacklist", description = "Newest first. active=true or false "
            + "filters by state (default: both). search matches a name containing the text, or a document or mobile number "
            + "compared the way the checks compare them. limit (default 100, at most 500) and offset page the list. Needs "
            + "READ_BLACKLIST.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(array = @ArraySchema(schema = @Schema(implementation = BlacklistApiResourceSwagger.BlacklistEntry.class)))) })
    public String retrieveAll(@QueryParam("active") @Parameter(description = "true or false") final Boolean active,
            @QueryParam("search") @Parameter(description = "a name, document or mobile number") final String search,
            @QueryParam("limit") @Parameter(description = "at most 500") final Integer limit,
            @QueryParam("offset") @Parameter(description = "offset") final Integer offset) {
        this.context.authenticatedUser().validateHasReadPermission(RESOURCE);
        final int pageSize = limit == null || limit <= 0 ? 100 : Math.min(limit, MAX_LIMIT);
        return this.toApiJsonSerializer.serialize(this.store.find(active, search, pageSize, offset == null || offset < 0 ? 0 : offset));
    }

    @GET
    @Path("check")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Check a person against the blacklist", operationId = "checkBlacklist", description = "The active entries "
            + "that match, each with matchedBy (client, document or mobile); an empty list means none. Give a clientId to check "
            + "everything the client is known by (its identity documents and mobile number), the same check a loan makes. Or, "
            + "for someone who is not a client yet, a documentKey (optionally with documentTypeId) and/or a mobileNo. Needs "
            + "READ_BLACKLIST.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(array = @ArraySchema(schema = @Schema(implementation = BlacklistApiResourceSwagger.BlacklistEntry.class)))) })
    public String check(@QueryParam("clientId") @Parameter(description = "clientId") final Long clientId,
            @QueryParam("documentKey") @Parameter(description = "an identity document number") final String documentKey,
            @QueryParam("documentTypeId") @Parameter(description = "the document's type") final Integer documentTypeId,
            @QueryParam("mobileNo") @Parameter(description = "a mobile number") final String mobileNo) {
        this.context.authenticatedUser().validateHasReadPermission(RESOURCE);
        if (clientId == null && documentKey == null && mobileNo == null) {
            throw new UnrecognizedQueryParamException("check", "none", "clientId", "documentKey", "mobileNo");
        }
        final List<BlacklistEntryData> found = new ArrayList<>();
        if (clientId != null) {
            found.addAll(this.store
                    .activeMatchesForClient(this.store.clientFacts(clientId).orElseThrow(() -> new ClientNotFoundException(clientId))));
        }
        if (documentKey != null || mobileNo != null) {
            final List<ClientDocument> documents = BlacklistKeys.documentKey(documentKey) == null ? List.of()
                    : List.of(new ClientDocument(documentTypeId, BlacklistKeys.documentKey(documentKey)));
            for (final BlacklistEntryData entry : this.store.activeMatches(null, documents, BlacklistKeys.mobileKey(mobileNo))) {
                if (found.stream().noneMatch(e -> e.id().equals(entry.id()))) {
                    found.add(entry);
                }
            }
        }
        return this.toApiJsonSerializer.serialize(found);
    }

    @GET
    @Path("{entryId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Retrieve a blacklist entry", operationId = "retrieveBlacklistEntry", description = "Needs READ_BLACKLIST.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = BlacklistApiResourceSwagger.BlacklistEntry.class))) })
    public String retrieveOne(@PathParam("entryId") @Parameter(description = "entryId") final Long entryId) {
        this.context.authenticatedUser().validateHasReadPermission(RESOURCE);
        return this.toApiJsonSerializer
                .serialize(this.store.findOne(entryId).orElseThrow(() -> new BlacklistEntryNotFoundException(entryId)));
    }

    @POST
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Add a person to the blacklist", operationId = "createBlacklistEntry", description = "Name the person by "
            + "at least one of clientId, documentKey (with an optional documentTypeId, a value of the Customer Identifier code) "
            + "and mobileNo. fullName is required unless a clientId is given (it then defaults to the client's name). reason is "
            + "required (at most 500 characters); source (at most 100) and dateOfBirth (with dateFormat and locale) are "
            + "optional. A person already listed is refused (already.listed). Needs CREATE_BLACKLIST.")
    @RequestBody(required = true, content = @Content(schema = @Schema(implementation = BlacklistApiResourceSwagger.PostBlacklistRequest.class)))
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "OK: resourceId is the entry's id", content = @Content(schema = @Schema(implementation = BlacklistApiResourceSwagger.CommandResponse.class))) })
    public String create(@Parameter(hidden = true) final String apiRequestBodyAsJson) {
        final CommandWrapper request = new CommandWrapperBuilder().createBlacklistEntry().withJson(apiRequestBodyAsJson).build();
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService.logCommandSource(request));
    }

    @PUT
    @Path("{entryId}")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Change an entry's details", operationId = "updateBlacklistEntry", description = "fullName, dateOfBirth, "
            + "reason and source. Who the entry names (client, document, mobile) cannot change: remove it and add a new one. A "
            + "removed entry cannot change. Needs UPDATE_BLACKLIST.")
    @RequestBody(required = true, content = @Content(schema = @Schema(implementation = BlacklistApiResourceSwagger.PutBlacklistRequest.class)))
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = BlacklistApiResourceSwagger.CommandResponse.class))) })
    public String update(@PathParam("entryId") @Parameter(description = "entryId") final Long entryId,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        final CommandWrapper request = new CommandWrapperBuilder().updateBlacklistEntry(entryId).withJson(apiRequestBodyAsJson).build();
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService.logCommandSource(request));
    }

    @POST
    @Path("{entryId}")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Take an entry off the blacklist", operationId = "removeBlacklistEntry", description = "command=remove, "
            + "with removalReason (required, at most 500 characters). The entry is kept as history, inactive, with who removed it "
            + "and when; lending to the person is possible again unless another entry matches. Needs REMOVE_BLACKLIST.")
    @RequestBody(required = true, content = @Content(schema = @Schema(implementation = BlacklistApiResourceSwagger.RemoveBlacklistRequest.class)))
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = BlacklistApiResourceSwagger.CommandResponse.class))) })
    public String remove(@PathParam("entryId") @Parameter(description = "entryId") final Long entryId,
            @QueryParam("command") @Parameter(description = "remove") final String command,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        if (!"remove".equalsIgnoreCase(command)) {
            throw new UnrecognizedQueryParamException("command", command, "remove");
        }
        final CommandWrapper request = new CommandWrapperBuilder().removeBlacklistEntry(entryId).withJson(apiRequestBodyAsJson).build();
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService.logCommandSource(request));
    }
}
