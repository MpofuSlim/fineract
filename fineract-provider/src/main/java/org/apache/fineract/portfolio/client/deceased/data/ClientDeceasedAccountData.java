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
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.data.EnumOptionData;

/**
 * One account a deceased flag blocked, and whether that block is still on it. A block that no longer stands was lifted
 * by a person since, which is how an account is released to pay out an estate.
 */
@Getter
@RequiredArgsConstructor
public class ClientDeceasedAccountData implements Serializable {

    private final EnumOptionData accountType;
    private final Long accountId;
    private final String accountNo;
    /** For a savings-type account: savings (100), fixed deposit (200) or recurring deposit (300). Null for a loan. */
    private final EnumOptionData depositType;
    private final boolean blockStanding;
}
