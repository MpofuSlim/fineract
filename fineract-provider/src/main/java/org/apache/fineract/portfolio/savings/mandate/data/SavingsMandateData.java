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
package org.apache.fineract.portfolio.savings.mandate.data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * Who holds a savings account, who may sign for it and how many must (rows 50, 52, 67, 86).
 *
 * @param accountCategory
 *            INDIVIDUAL, JOINT (it has a joint holder), CORPORATE (its client is an entity) or GROUP
 * @param governed
 *            whether debits must say who signed; false for an account with no mandate
 * @param holdersInForce
 *            how many people the mandate counts today
 */
public record SavingsMandateData(Long savingsAccountId, String accountNo, String accountCategory, boolean governed, String rule,
        Integer requiredCount, BigDecimal aboveAmount, int holdersInForce, PrimaryHolder primaryHolder,
        List<SavingsAccountPartyData> parties, String setBy, LocalDate setOnDate) {

    /**
     * The account's own client (or group). {@code signs} is false for a company or a group: their signatories sign.
     */
    public record PrimaryHolder(Long clientId, Long groupId, String name, boolean signs, boolean hasPhoto, Integer signatureDocumentId) {
    }
}
