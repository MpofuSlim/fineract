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
package org.apache.fineract.organisation.teller.limit;

import java.util.Arrays;
import org.apache.fineract.infrastructure.core.data.EnumOptionData;

/**
 * Where an approval stands. LAPSED is never stored: it is what an APPROVED one is called once the time it may be used
 * in has passed.
 */
public enum TellerLimitApprovalStatus {

    PENDING(100, "pending", "Pending"), //
    APPROVED(200, "approved", "Approved"), //
    REJECTED(300, "rejected", "Rejected"), //
    USED(400, "used", "Used"), //
    LAPSED(500, "lapsed", "Lapsed");

    private final int value;
    private final String code;
    private final String description;

    TellerLimitApprovalStatus(final int value, final String code, final String description) {
        this.value = value;
        this.code = code;
        this.description = description;
    }

    public int getValue() {
        return this.value;
    }

    public String getCode() {
        return this.code;
    }

    public EnumOptionData toData() {
        return new EnumOptionData((long) this.value, this.code, this.description);
    }

    /**
     * @return the status by its API code, or null when the code names none
     */
    public static TellerLimitApprovalStatus fromCode(final String code) {
        return Arrays.stream(values()).filter(status -> status.code.equals(code)).findFirst().orElse(null);
    }

    public static TellerLimitApprovalStatus fromInt(final int value) {
        return Arrays.stream(values()).filter(status -> status.value == value).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Unknown teller limit approval status: " + value));
    }
}
