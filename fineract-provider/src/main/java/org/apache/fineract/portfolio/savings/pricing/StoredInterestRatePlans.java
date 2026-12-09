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
package org.apache.fineract.portfolio.savings.pricing;

import java.util.List;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.portfolio.savings.domain.InterestRatePlanProvider;
import org.apache.fineract.portfolio.savings.domain.interest.InterestRatePlan;
import org.springframework.stereotype.Component;

/**
 * Hands the interest calculation an account's rate plans: its own and its product's, with the values of any index they
 * follow. An account with no plan anywhere gets none and earns its nominal rate exactly as before.
 */
@Component
@RequiredArgsConstructor
public class StoredInterestRatePlans implements InterestRatePlanProvider {

    private final PricingStore store;

    @Override
    public InterestRatePlan planFor(final Long savingsId, final Long productId) {
        return math(savingsId);
    }

    /** The plan maths for an account, or null when neither it nor its product has a plan. */
    public RatePlanMath math(final Long savingsId) {
        final List<PricingStore.StoredPlan> plans = this.store.plansFor(savingsId);
        if (plans.isEmpty()) {
            return null;
        }
        final List<RatePlanMath.Plan> own = plans.stream().filter(p -> savingsId.equals(p.savingsId())).map(PricingStore.StoredPlan::plan)
                .toList();
        final List<RatePlanMath.Plan> product = plans.stream().filter(p -> p.savingsId() == null).map(PricingStore.StoredPlan::plan)
                .toList();
        final List<Long> indexes = plans.stream().map(PricingStore.StoredPlan::indexId).filter(Objects::nonNull).distinct().toList();
        return new RatePlanMath(own, product, this.store.valuesOf(indexes));
    }
}
