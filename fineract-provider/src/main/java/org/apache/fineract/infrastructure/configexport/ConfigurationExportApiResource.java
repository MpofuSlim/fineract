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
package org.apache.fineract.infrastructure.configexport;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.parameters.RequestBody;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.springframework.stereotype.Component;

@Path("/v1/configuration")
@Component
@Tag(name = "Configuration Export", description = "A cell's configuration as one document (products, charges, chart of accounts, "
        + "codes, roles and permissions, settings, rules), written with natural keys instead of ids so two cells can be compared. "
        + "Read only: a difference is applied through the ordinary API, where maker-checker and posting limits hold.")
@RequiredArgsConstructor
public class ConfigurationExportApiResource {

    private static final String PERMISSION = "CONFIGURATIONEXPORT";

    private final PlatformSecurityContext context;
    private final ConfigurationExportService service;

    @GET
    @Path("export")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Export the configuration", operationId = "exportConfiguration", description = "formatVersion, tenant, "
            + "exportedAt, sha256 (of the sections: two exports with the same sha256 hold the same configuration), "
            + "unresolvedReferences (columns left out because they point to a table with no natural key), and sections: currencies, "
            + "offices, codes, codeValues, paymentTypes, funds, glAccounts, charges, loanProducts, loanProductCharges, "
            + "savingsProducts, savingsProductCharges, accountingMappings, roles, rolePermissions, globalConfiguration, holidays, "
            + "clientDuplicateRules, identifierFormats, loanSecurityCover, loanCostCaps, dataTables and jobs. Each row carries a "
            + "_key naming it; a reference is written as what it points to (a GL code, a product's short name, a charge's name, "
            + "'code name/code value'). Never exported: users, passwords, external service settings, hook URLs and secrets, or any "
            + "client or account data. Needs READ_CONFIGURATIONEXPORT.")
    public String export() {
        this.context.authenticatedUser().validateHasReadPermission(PERMISSION);
        return this.service.exportJson();
    }

    @POST
    @Path("compare")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Compare another cell's export with this cell", operationId = "compareConfiguration", description = "The body "
            + "is another cell's GET /configuration/export, as it came. The answer: identical, the counts onlyHere, onlyThere and "
            + "changed, and per section the rows only this cell has, the rows only the other has, and, for a row both have, each "
            + "field that differs with its value there (theirs) and here (ours). Nothing is changed. A body that is not an export "
            + "is 400 validation.msg.configuration.compare.not.an.export. Needs READ_CONFIGURATIONEXPORT.")
    public String compare(@RequestBody(description = "Another cell's export") final String body) {
        this.context.authenticatedUser().validateHasReadPermission(PERMISSION);
        return this.service.compareJson(body);
    }
}
