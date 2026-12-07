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
package org.apache.fineract.portfolio.account.bulk.service;

import org.apache.fineract.infrastructure.core.service.Page;
import org.apache.fineract.portfolio.account.bulk.data.BulkTransferData;

public interface BulkTransferReadPlatformService {

    /** One bulk transfer with each of its payments. */
    BulkTransferData retrieveOne(Long bulkTransferId);

    /**
     * The bulk transfers paid from the caller's offices, newest first, without their payments.
     *
     * @param fromAccountId
     *            only those paid from this savings account; null for all
     */
    Page<BulkTransferData> retrieveAll(Long fromAccountId, Integer offset, Integer limit);
}
