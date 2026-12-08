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
package org.apache.fineract.accounting.fx.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.accounting.fx.TranslatedTrialBalanceService;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.springframework.stereotype.Component;

@Path("/v1/translatedtrialbalance")
@Component
@Tag(name = "FX Revaluation", description = "The trial balance in the base currency.")
@RequiredArgsConstructor
public class TranslatedTrialBalanceApiResource {

    private final PlatformSecurityContext context;
    private final TranslatedTrialBalanceService service;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Trial balance in the base currency", operationId = "retrieveTranslatedTrialBalance", description = "asOfDate "
            + "(default today), officeId (optional). Foreign-currency entries at the accounting rate of the day they were booked "
            + "(before a currency's first rate: its first rate), base-currency entries as they are; assets and liabilities also at "
            + "the closing rate. accounts: per GL account in the base currency; rows: per office, account and currency. Needs "
            + "READ_JOURNALENTRY.")
    public String get(@QueryParam("asOfDate") @Parameter(description = "asOfDate, yyyy-MM-dd") final String asOfDate,
            @QueryParam("officeId") @Parameter(description = "officeId") final Long officeId) {
        this.context.authenticatedUser().validateHasReadPermission("JOURNALENTRY");
        return this.toApiJsonSerializer.serialize(this.service.trialBalance(FxQueryParams.date("asOfDate", asOfDate), officeId));
    }
}
