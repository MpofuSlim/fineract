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
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.commands.service.CommandWrapperBuilder;
import org.apache.fineract.commands.service.PortfolioCommandSourceWritePlatformService;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.springframework.stereotype.Component;

@Path("/v1/auditseals")
@Component
@Tag(name = "Audit Seals", description = "The audit trail sealed against tampering. Every final record of the command audit "
        + "(m_portfolio_command_source), the access log and the field changes gets an HMAC seal within about a minute, and each seal is "
        + "chained to the one before. A check recomputes everything: a changed record, a deleted one, a broken chain or a final record "
        + "with no seal is reported. A command is sealed once its row has not been written for two minutes. A CHANGED or DELETED finding "
        + "that was investigated and explained can be acknowledged; it stays listed but no longer fails the check. Needs "
        + "FINERACT_AUDIT_SEAL_SECRET on the cell; without it nothing is sealed and configured is false.")
@RequiredArgsConstructor
public class AuditSealApiResource {

    private final AuditSealService service;
    private final AuditSealAcknowledgementService acknowledgements;
    private final PortfolioCommandSourceWritePlatformService commands;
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
            + "the result and returns it with up to 50 problems (kind CHANGED, DELETED, CHAIN_BROKEN, HEAD_MISMATCH, UNSEALED, UNKNOWN_KEY or "
            + "ACK_INVALID) and up to 50 acknowledgedFindings. tampered and deleted count only findings nobody has acknowledged; "
            + "acknowledged counts the others, which do not fail the check. An acknowledgement whose own seal does not verify is an "
            + "ACK_INVALID problem. The daily job Verify Audit Seals does the same. Needs READ_AUDITSEAL.")
    public String verify() {
        return this.toApiJsonSerializer.serialize(this.service.verifyNow());
    }

    @POST
    @Path("{sealId}/acknowledge")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Acknowledge an investigated finding", operationId = "acknowledgeAuditSealFinding", description = "Body: {kind, "
            + "reason}. kind is CHANGED or DELETED and must be what the seal finds now (400 error.msg.audit.seal.finding.mismatch; a seal "
            + "that verifies is 400 error.msg.audit.seal.nothing.to.acknowledge). reason is what the investigation found, 10 to 1000 "
            + "characters. The acknowledgement covers the record exactly as it is now: if it changes again, the finding is back. It is "
            + "sealed with the audit key. A broken chain or head can never be acknowledged. Acknowledging a finding already acknowledged "
            + "in the same state changes nothing. Needs ACKNOWLEDGE_AUDITSEAL, a maker-checker task by default.")
    public String acknowledge(@PathParam("sealId") @Parameter(description = "sealId") final Long sealId,
            @Parameter(hidden = true) final String apiRequestBodyAsJson) {
        final String body = apiRequestBodyAsJson == null || apiRequestBodyAsJson.isBlank() ? "{}" : apiRequestBodyAsJson;
        return this.toApiJsonSerializer.serialize(
                this.commands.logCommandSource(new CommandWrapperBuilder().acknowledgeAuditSealFinding(sealId).withJson(body).build()));
    }

    @GET
    @Path("acknowledgements")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "List acknowledged findings", operationId = "retrieveAuditSealAcknowledgements", description = "Every "
            + "acknowledgement, oldest first: the seal, the kind, the record, the reason, who and when, and valid (whether its own seal "
            + "verifies). Needs READ_AUDITSEAL.")
    public String listAcknowledgements() {
        return this.toApiJsonSerializer.serialize(this.acknowledgements.list());
    }
}
