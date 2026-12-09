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
package org.apache.fineract.portfolio.client.blacklist.data;

import java.time.LocalDate;

/**
 * One entry of the bank's blacklist. A person is named by a client, an identity document, a mobile number, or any of
 * them.
 *
 * @param matchedBy
 *            set only on a check's answer: how the entry matched ("client", "document" or "mobile")
 */
public record BlacklistEntryData(Long id, Long clientId, String clientName, Integer documentTypeId, String documentTypeName,
        String documentKey, String mobileNo, String fullName, LocalDate dateOfBirth, String reason, String source, boolean active,
        String addedBy, LocalDate addedOnDate, String removedBy, LocalDate removedOnDate, String removalReason, String matchedBy,
        String scope) {

    /** Lending only (loans), or all new business. */
    public static final String LENDING = "LENDING";
    public static final String ALL = "ALL";

    public boolean freezesAllNewBusiness() {
        return ALL.equals(this.scope);
    }

    public BlacklistEntryData withMatchedBy(final String how) {
        return new BlacklistEntryData(id, clientId, clientName, documentTypeId, documentTypeName, documentKey, mobileNo, fullName,
                dateOfBirth, reason, source, active, addedBy, addedOnDate, removedBy, removedOnDate, removalReason, how, scope);
    }
}
