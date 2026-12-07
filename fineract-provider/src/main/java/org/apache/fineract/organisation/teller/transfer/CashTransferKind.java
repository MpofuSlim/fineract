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
 * Where cash is moved from and to. A transfer between tills stays inside one office and moves no ledger balance; the
 * other three move the vault's cash and are booked through the cash-in-transit account.
 */
public enum CashTransferKind {

    TILL_TO_TILL(1, "tillToTill", "Till to till"), //
    VAULT_TO_VAULT(2, "vaultToVault", "Vault to vault"), //
    BANK_TO_VAULT(3, "bankToVault", "Bank to vault"), //
    VAULT_TO_BANK(4, "vaultToBank", "Vault to bank");

    /** The permission entity of a transfer between tills. */
    public static final String ENTITY_TILL_TRANSFER = "TILLTRANSFER";
    /** The permission entity of a transfer between vaults, or between a vault and a bank account. */
    public static final String ENTITY_VAULT_TRANSFER = "VAULTTRANSFER";

    private final int value;
    private final String code;
    private final String description;

    CashTransferKind(final int value, final String code, final String description) {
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

    public boolean isTill() {
        return this == TILL_TO_TILL;
    }

    /** Whether the cash leaves a vault: the vault must hold it. */
    public boolean leavesVault() {
        return this == VAULT_TO_VAULT || this == VAULT_TO_BANK;
    }

    /** Whether the cash ends in a vault: the vault's cash limit applies. */
    public boolean entersVault() {
        return this == VAULT_TO_VAULT || this == BANK_TO_VAULT;
    }

    public boolean hasBankAccount() {
        return this == BANK_TO_VAULT || this == VAULT_TO_BANK;
    }

    /** The entity its commands are permissions on. */
    public String entity() {
        return isTill() ? ENTITY_TILL_TRANSFER : ENTITY_VAULT_TRANSFER;
    }

    public EnumOptionData toData() {
        return new EnumOptionData((long) this.value, this.code, this.description);
    }

    public static List<String> codes() {
        return Arrays.stream(values()).map(CashTransferKind::getCode).toList();
    }

    /**
     * @return the kind by its API code, whatever its letter case, or null when the code names none
     */
    public static CashTransferKind fromCode(final String code) {
        return Arrays.stream(values()).filter(kind -> kind.code.equalsIgnoreCase(code)).findFirst().orElse(null);
    }

    public static CashTransferKind fromInt(final int value) {
        return Arrays.stream(values()).filter(kind -> kind.value == value).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Unknown cash transfer kind: " + value));
    }
}
