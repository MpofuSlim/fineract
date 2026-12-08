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

import java.time.LocalDate;
import java.util.List;

/** A client's specimen signature now on file, and every one before it (row 86). */
public record ClientSignatureData(Long clientId, Specimen current, List<Specimen> history) {

    public record Specimen(Long id, Integer documentId, String documentName, String fileName, boolean active, LocalDate setOnDate,
            String setBy, LocalDate replacedOnDate, String replacedBy) {
    }
}
