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
package org.apache.fineract.portfolio.creditappraisal.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.creditappraisal.domain.ClientFactor;
import org.apache.fineract.portfolio.creditappraisal.domain.StatementFigures.Ratio;
import org.apache.fineract.portfolio.creditappraisal.domain.StatementFigures.Total;
import org.apache.fineract.portfolio.creditappraisal.domain.StatementHead;
import org.apache.fineract.portfolio.creditappraisal.service.FinancialStatementService.Basis;
import org.springframework.stereotype.Component;

/** What a statement is captured under and what a scorecard can score (rows 233-236). */
@Path("/v1/creditappraisal/vocabulary")
@Component
@Tag(name = "Credit Appraisal Vocabulary", description = "The fixed lists the appraisal forms are built from.")
@RequiredArgsConstructor
public class CreditAppraisalVocabularyApiResource {

    private final PlatformSecurityContext context;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;

    record Head(String code, String statement, String group, String label, boolean negativeAllowed) {
    }

    record Item(String code, String label) {
    }

    record RatioItem(String code, String label, String unit, String formula) {
    }

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "The statement heads, totals, ratios, client factors and bases", operationId = "retrieveCreditAppraisalVocabulary", description = "heads: what a statement's lines are captured under; totals and ratios: what is worked out from them; "
            + "clientFactors: the facts about a client a scorecard can also score; a scorecard factor's code is a ratio or a "
            + "client factor. Any signed-in user.")
    public String retrieve() {
        this.context.authenticatedUser();
        final List<Head> heads = new ArrayList<>();
        for (final StatementHead head : StatementHead.values()) {
            heads.add(new Head(head.name(), head.statement().name(), head.group().name(), head.label(), head.negativeAllowed()));
        }
        final List<Item> totals = new ArrayList<>();
        for (final Total total : Total.values()) {
            totals.add(new Item(total.name(), total.label()));
        }
        final List<RatioItem> ratios = new ArrayList<>();
        for (final Ratio ratio : Ratio.values()) {
            ratios.add(new RatioItem(ratio.name(), ratio.label(), ratio.unit().name(), ratio.formula()));
        }
        final List<Item> factors = new ArrayList<>();
        for (final ClientFactor factor : ClientFactor.values()) {
            factors.add(new Item(factor.name(), factor.label()));
        }
        final List<String> bases = new ArrayList<>();
        for (final Basis basis : Basis.values()) {
            bases.add(basis.name());
        }
        final Map<String, Object> vocabulary = new LinkedHashMap<>();
        vocabulary.put("heads", heads);
        vocabulary.put("totals", totals);
        vocabulary.put("ratios", ratios);
        vocabulary.put("clientFactors", factors);
        vocabulary.put("bases", bases);
        return this.toApiJsonSerializer.serialize(vocabulary);
    }
}
