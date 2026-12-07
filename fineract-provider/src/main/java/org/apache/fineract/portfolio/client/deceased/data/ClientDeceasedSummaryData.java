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
package org.apache.fineract.portfolio.client.deceased.data;

import java.io.Serializable;
import java.time.LocalDate;
import java.util.List;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * Whether a client is flagged as deceased now, and every flag they have had: the standing one first, then newest first.
 */
@Getter
@RequiredArgsConstructor
public class ClientDeceasedSummaryData implements Serializable {

    private final Long clientId;
    private final boolean deceased;
    /** The standing flag's date of death; null when there is no standing flag or the date is not yet known. */
    private final LocalDate dateOfDeath;
    private final List<ClientDeceasedFlagData> flags;
}
