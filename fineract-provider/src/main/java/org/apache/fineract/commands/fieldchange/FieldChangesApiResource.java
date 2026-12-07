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
package org.apache.fineract.commands.fieldchange;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.commands.service.AuditReadPlatformService;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.stereotype.Component;

/**
 * The before and after of one audit entry.
 */
@Path("/v1/audits/{auditId}/fieldchanges")
@Component
@Tag(name = "Audits")
@RequiredArgsConstructor
public class FieldChangesApiResource {

    private static final String RESOURCE_NAME_FOR_PERMISSIONS = "AUDIT";

    private final PlatformSecurityContext context;
    private final AuditReadPlatformService auditReadPlatformService;
    private final FieldChangeReadService readService;
    private final DefaultToApiJsonSerializer<FieldChangeData> toApiJsonSerializer;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "List the field changes of an audit entry", operationId = "retrieveAuditFieldChanges", description = "Every "
            + "field the command changed on a record it updated, with the value before and after, in the order the changes were "
            + "made. A field of an embedded part is named part.field; a reference to another record gives the two ids; a "
            + "collection gives the ids taken out (oldValue) and put in (newValue). A secret reads (hidden) on both sides. "
            + "A number is given without trailing zeros (12.5, not 12.500000). A record the command itself created is not "
            + "listed: it has no before, and what it was created with is the audit entry's own content. So the list is empty "
            + "for a command that only created or deleted records, for one made before the record was switched on, and while "
            + "the configuration audit-field-changes is disabled. Needs READ_AUDIT, and answers 404 for an audit entry that "
            + "does not exist or that the caller cannot read.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(array = @ArraySchema(schema = @Schema(implementation = FieldChangesApiResource.GetAuditFieldChange.class)))),
            @ApiResponse(responseCode = "404", description = "No audit entry by this id that the caller may read") })
    public String retrieve(@PathParam("auditId") @Parameter(description = "auditId") final Long auditId) {
        this.context.authenticatedUser().validateHasReadPermission(RESOURCE_NAME_FOR_PERMISSIONS);
        // the audit read applies the caller's office scope; an entry outside it, or none at all, is not found
        try {
            this.auditReadPlatformService.retrieveAuditEntry(auditId);
        } catch (final EmptyResultDataAccessException e) {
            throw new AuditEntryNotFoundException(auditId, e);
        }

        final List<FieldChangeData> changes = this.readService.retrieveForCommand(auditId);
        return this.toApiJsonSerializer.serialize(changes);
    }

    @Schema(description = "GetAuditFieldChange")
    public static final class GetAuditFieldChange {

        private GetAuditFieldChange() {}

        @Schema(example = "41")
        public Long id;
        @Schema(example = "Client")
        public String entityName;
        @Schema(example = "12")
        public String entityId;
        @Schema(example = "mobileNo")
        public String fieldName;
        @Schema(example = "+263771234567")
        public String oldValue;
        @Schema(example = "+263777654321")
        public String newValue;
    }
}
