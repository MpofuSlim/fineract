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
package org.apache.fineract.infrastructure.security.seal;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.springframework.stereotype.Component;

@Path("/v1/auditseals")
@Component
@Tag(name = "Audit Seals", description = "The audit trail sealed against tampering. Every final record of the command audit "
        + "(m_portfolio_command_source), the access log and the field changes gets an HMAC seal within about a minute, and each seal is "
        + "chained to the one before. A check recomputes everything: a changed record, a deleted one, a broken chain or a final record "
        + "with no seal is reported. Needs FINERACT_AUDIT_SEAL_SECRET on the cell; without it nothing is sealed and configured is false.")
@RequiredArgsConstructor
public class AuditSealApiResource {

    private final AuditSealService service;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Sealing status", operationId = "retrieveAuditSealStatus", description = "Whether sealing is configured, the key "
            + "id (never the key), how many records are sealed per source, and the last check. Needs READ_AUDITSEAL.")
    public String status() {
        return this.toApiJsonSerializer.serialize(this.service.status());
    }

    @POST
    @Path("verify")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Check the seals now", operationId = "verifyAuditSeals", description = "Recomputes every seal and the chain, records "
            + "the result and returns it with up to 50 problems (kind CHANGED, DELETED, CHAIN_BROKEN, HEAD_MISMATCH, UNSEALED or UNKNOWN_KEY). The daily "
            + "job Verify Audit Seals does the same. Needs READ_AUDITSEAL.")
    public String verify() {
        return this.toApiJsonSerializer.serialize(this.service.verifyNow());
    }
}
