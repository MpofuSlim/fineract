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
package org.apache.fineract.organisation.teller.limit.service;

import java.util.List;
import org.apache.fineract.infrastructure.core.service.Page;
import org.apache.fineract.organisation.teller.limit.data.TellerCashLimitData;
import org.apache.fineract.organisation.teller.limit.data.TellerCashPositionData;
import org.apache.fineract.organisation.teller.limit.data.TellerLimitApprovalData;

public interface TellerLimitReadPlatformService {

    List<TellerCashLimitData> retrieveLimits(Long tellerId);

    /** What a cashier's till holds in each currency, against its limits. */
    List<TellerCashPositionData> retrievePosition(Long tellerId, Long cashierId);

    TellerLimitApprovalData retrieveApproval(Long approvalId);

    /**
     * @param statusCode
     *            pending, approved, rejected, used or lapsed; null for all
     */
    Page<TellerLimitApprovalData> retrieveApprovals(String statusCode, Long officeId, Long tellerId, Long cashierId, Integer offset,
            Integer limit);
}
