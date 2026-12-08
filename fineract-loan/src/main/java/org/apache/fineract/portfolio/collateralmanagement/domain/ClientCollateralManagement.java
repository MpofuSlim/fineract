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
package org.apache.fineract.portfolio.collateralmanagement.domain;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import lombok.Getter;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.domain.AbstractPersistableCustom;
import org.apache.fineract.portfolio.client.domain.Client;
import org.apache.fineract.portfolio.collateralmanagement.api.CollateralManagementJsonInputParams;
import org.apache.fineract.portfolio.loanaccount.domain.LoanCollateralManagement;

@Entity
@Table(name = "m_client_collateral_management")
public class ClientCollateralManagement extends AbstractPersistableCustom<Long> {

    @Column(name = "quantity", nullable = false, scale = 5, precision = 20)
    private BigDecimal quantity;

    @ManyToOne(optional = false)
    @JoinColumn(name = "client_id", nullable = false)
    private Client client;

    @ManyToOne(optional = false)
    @JoinColumn(name = "collateral_id", nullable = false)
    private CollateralManagementDomain collateral;

    @Getter
    @OneToMany(cascade = CascadeType.ALL, mappedBy = "clientCollateralManagement", fetch = FetchType.LAZY)
    private Set<LoanCollateralManagement> loanCollateralManagementSet = new HashSet<>();

    /** Title deed, registration or certificate number, as entered (trimmed). Optional. */
    @Getter
    @Column(name = "reference_number", length = 100)
    private String referenceNumber;

    /** {@link #referenceKeyOf(String)} of the reference number: what the duplicate check compares. */
    @Getter
    @Column(name = "reference_key", length = 100)
    private String referenceKey;

    /** Where the collateral is: an address, a farm, a yard, coordinates. Optional, free text. */
    @Getter
    @Column(name = "location", length = 500)
    private String location;

    public ClientCollateralManagement() {

    }

    public ClientCollateralManagement(final BigDecimal quantity, final Client client) {
        this.client = client;
        this.quantity = quantity;
    }

    public ClientCollateralManagement(final BigDecimal quantity) {
        this.quantity = quantity;
    }

    private ClientCollateralManagement(final BigDecimal quantity, final Client client,
            final CollateralManagementDomain collateralManagementData) {
        this.quantity = quantity;
        this.client = client;
        this.collateral = collateralManagementData;
    }

    public ClientCollateralManagement createNew(JsonCommand jsonCommand) {
        BigDecimal quantity = jsonCommand.bigDecimalValueOfParameterNamed("quantity");
        return new ClientCollateralManagement(quantity);
    }

    public static ClientCollateralManagement createNew(final BigDecimal quantity, final Client client,
            final CollateralManagementDomain collateral) {
        return new ClientCollateralManagement(quantity, client, collateral);
    }

    public static ClientCollateralManagement createNew(final BigDecimal quantity, final Client client,
            final CollateralManagementDomain collateral, final String referenceNumber, final String location) {
        final ClientCollateralManagement item = new ClientCollateralManagement(quantity, client, collateral);
        item.changeReferenceNumber(referenceNumber);
        item.changeLocation(location);
        return item;
    }

    /**
     * The reference number with surrounding and inner whitespace removed and letters upper-cased, or null when there is
     * none. Punctuation is kept: "DT 1234/2019" and "dt1234/2019" are one asset, "DT1234-2019" is another.
     */
    public static String referenceKeyOf(final String referenceNumber) {
        if (referenceNumber == null) {
            return null;
        }
        final String key = referenceNumber.replaceAll("\\s+", "").toUpperCase(Locale.ROOT);
        return key.isEmpty() ? null : key;
    }

    /** Sets the reference number; null or blank clears it. */
    public void changeReferenceNumber(final String referenceNumber) {
        final String trimmed = referenceNumber == null ? null : referenceNumber.trim();
        this.referenceNumber = trimmed == null || trimmed.isEmpty() ? null : trimmed;
        this.referenceKey = referenceKeyOf(this.referenceNumber);
    }

    /** Sets the location; null or blank clears it. */
    public void changeLocation(final String location) {
        final String trimmed = location == null ? null : location.trim();
        this.location = trimmed == null || trimmed.isEmpty() ? null : trimmed;
    }

    public Map<String, Object> update(JsonCommand command) {
        final Map<String, Object> changes = new LinkedHashMap<>(3);
        final String quantity = CollateralManagementJsonInputParams.QUANTITY.getValue();
        if (command.isChangeInBigDecimalParameterNamed(quantity, this.quantity)) {
            final BigDecimal newValue = command.bigDecimalValueOfParameterNamed(quantity);
            this.quantity = newValue;
            changes.put(quantity, this.quantity);
        }
        return changes;
    }

    public BigDecimal getTotal() {
        if (BigDecimal.ZERO.compareTo(this.quantity) == 0) {
            return BigDecimal.ZERO;
        }
        return this.quantity.multiply(getCollaterals().getBasePrice());
    }

    public BigDecimal getTotalCollateral(BigDecimal total) {
        if (BigDecimal.ZERO.compareTo(total) == 0) {
            return BigDecimal.ZERO;
        }
        return total.multiply(getCollaterals().getPctToBase().divide(BigDecimal.valueOf(100)));
    }

    public void updateQuantity(BigDecimal quantity) {
        this.quantity = quantity;
    }

    public void updateQuantityAfterLoanClosed(BigDecimal quantity) {
        this.quantity = this.quantity.add(quantity);
    }

    public BigDecimal getQuantity() {
        return this.quantity;
    }

    public Client getClient() {
        return this.client;
    }

    public CollateralManagementDomain getCollaterals() {
        return this.collateral;
    }
}
