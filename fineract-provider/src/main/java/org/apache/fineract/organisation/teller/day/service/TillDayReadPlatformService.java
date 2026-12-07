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
package org.apache.fineract.organisation.teller.day.service;

import org.apache.fineract.infrastructure.core.service.Page;
import org.apache.fineract.organisation.teller.day.data.TillDayData;

public interface TillDayReadPlatformService {

    /**
     * One day with its cash in each currency. While the day is open, what the till should hold is worked out as it is
     * read, and what stands in the way of closing it is counted.
     */
    TillDayData retrieveDay(Long dayId);

    /**
     * The days of the tills of the caller's office and the offices under it, newest first, without their balances.
     *
     * @param statusCode
     *            open, awaitingAuthorisation or closed; null for all
     */
    Page<TillDayData> retrieveDays(String statusCode, Long officeId, Long tellerId, Long cashierId, Integer offset, Integer limit);
}
