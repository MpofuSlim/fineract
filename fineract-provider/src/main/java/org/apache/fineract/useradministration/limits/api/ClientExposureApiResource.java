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
package org.apache.fineract.useradministration.limits.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import java.math.BigDecimal;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.client.exception.ClientNotFoundException;
import org.apache.fineract.useradministration.limits.LimitStore;
import org.springframework.stereotype.Component;

@Path("/v1/clients/{clientId}/exposure")
@Component
@Tag(name = "Client Exposure Limits", description = "A client's exposure per currency, against its limit.")
@RequiredArgsConstructor
public class ClientExposureApiResource {

    /** A client's exposure in one currency, with the limit for clients of their kind (null: none). */
    public record ExposureView(String currencyCode, BigDecimal loansOutstanding, BigDecimal loansApprovedNotDisbursed,
            BigDecimal overdraftLimits, BigDecimal total, BigDecimal limit, BigDecimal headroom) {
    }

    private final PlatformSecurityContext context;
    private final LimitStore store;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "A client's exposure", operationId = "retrieveClientExposure", description = "Per currency: the principal "
            + "outstanding on active loans, loans approved and not yet disbursed, overdraft limits, their total, the limit that applies "
            + "and the headroom under it. Needs READ_CLIENT.")
    public String exposure(@PathParam("clientId") @Parameter(description = "clientId") final Long clientId) {
        this.context.authenticatedUser().validateHasReadPermission("CLIENT");
        if (!this.store.clientExists(clientId)) {
            throw new ClientNotFoundException(clientId);
        }
        final Integer legalForm = this.store.legalFormOrNull(clientId);
        final List<ExposureView> out = this.store.exposure(clientId).stream().map(e -> {
            final BigDecimal limit = this.store.exposureLimitFor(e.currencyCode(), legalForm).orElse(null);
            return new ExposureView(e.currencyCode(), e.loansOutstanding(), e.loansApprovedNotDisbursed(), e.overdraftLimits(), e.total(),
                    limit, limit == null ? null : limit.subtract(e.total()));
        }).toList();
        return this.toApiJsonSerializer.serialize(out);
    }
}
