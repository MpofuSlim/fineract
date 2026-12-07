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
package org.apache.fineract.organisation.teller.transfer;

import java.util.Arrays;
import java.util.List;
import org.apache.fineract.infrastructure.core.data.EnumOptionData;

/**
 * Where a transfer stands. It is in transit from the moment it is sent until the other side says it arrived or the
 * sender takes it back.
 */
public enum CashTransferStatus {

    IN_TRANSIT(100, "inTransit", "In transit"), //
    RECEIVED(200, "received", "Received"), //
    CANCELLED(300, "cancelled", "Cancelled");

    private final int value;
    private final String code;
    private final String description;

    CashTransferStatus(final int value, final String code, final String description) {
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
        return Arrays.stream(values()).map(CashTransferStatus::getCode).toList();
    }

    /**
     * @return the status by its API code, whatever its letter case, or null when the code names none
     */
    public static CashTransferStatus fromCode(final String code) {
        return Arrays.stream(values()).filter(status -> status.code.equalsIgnoreCase(code)).findFirst().orElse(null);
    }

    public static CashTransferStatus fromInt(final int value) {
        return Arrays.stream(values()).filter(status -> status.value == value).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Unknown cash transfer status: " + value));
    }
}
