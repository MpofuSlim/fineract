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
package org.apache.fineract.organisation.teller.day;

import java.util.Arrays;
import java.util.List;
import org.apache.fineract.infrastructure.core.data.EnumOptionData;

/**
 * Where a till's day stands. It is open until the cashier counts the cash; a count that does not agree with what the
 * till should hold waits for someone else to authorise the difference.
 */
public enum TillDayStatus {

    OPEN(100, "open", "Open"), //
    AWAITING_AUTHORISATION(200, "awaitingAuthorisation", "Awaiting authorisation"), //
    CLOSED(300, "closed", "Closed");

    private final int value;
    private final String code;
    private final String description;

    TillDayStatus(final int value, final String code, final String description) {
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

    public static List<String> codes() {
        return Arrays.stream(values()).map(TillDayStatus::getCode).toList();
    }

    /**
     * @return the status by its API code, whatever its letter case, or null when the code names none
     */
    public static TillDayStatus fromCode(final String code) {
        return Arrays.stream(values()).filter(status -> status.code.equalsIgnoreCase(code)).findFirst().orElse(null);
    }

    public static TillDayStatus fromInt(final int value) {
        return Arrays.stream(values()).filter(status -> status.value == value).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Unknown till day status: " + value));
    }
}
