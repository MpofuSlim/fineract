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
package org.apache.fineract.portfolio.collateralmanagement.service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.infrastructure.core.data.DataValidatorBuilder;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.portfolio.client.domain.Client;
import org.apache.fineract.portfolio.client.domain.ClientRepositoryWrapper;
import org.apache.fineract.portfolio.collateralmanagement.data.ClientCollateralCreateRequest;
import org.apache.fineract.portfolio.collateralmanagement.data.ClientCollateralCreateResponse;
import org.apache.fineract.portfolio.collateralmanagement.data.ClientCollateralDeleteRequest;
import org.apache.fineract.portfolio.collateralmanagement.data.ClientCollateralDeleteResponse;
import org.apache.fineract.portfolio.collateralmanagement.data.ClientCollateralUpdateRequest;
import org.apache.fineract.portfolio.collateralmanagement.data.ClientCollateralUpdateResponse;
import org.apache.fineract.portfolio.collateralmanagement.domain.ClientCollateralManagement;
import org.apache.fineract.portfolio.collateralmanagement.domain.ClientCollateralManagementRepositoryWrapper;
import org.apache.fineract.portfolio.collateralmanagement.domain.CollateralManagementDomain;
import org.apache.fineract.portfolio.collateralmanagement.domain.CollateralManagementRepositoryWrapper;
import org.apache.fineract.portfolio.collateralmanagement.exception.ClientCollateralCannotBeDeletedException;
import org.apache.fineract.portfolio.collateralmanagement.exception.CollateralNotFoundException;
import org.apache.fineract.portfolio.loanaccount.domain.LoanCollateralManagement;

@RequiredArgsConstructor
public class ClientCollateralManagementWriteServiceImpl implements ClientCollateralManagementWriteService {

    /** Longest reference number accepted (the column is VARCHAR(100)). */
    static final int REFERENCE_NUMBER_MAX_LENGTH = 100;
    /** Longest location accepted (the column is VARCHAR(500)). */
    static final int LOCATION_MAX_LENGTH = 500;

    private final ClientCollateralManagementRepositoryWrapper clientCollateralManagementRepositoryWrapper;
    private final CollateralManagementRepositoryWrapper collateralManagementRepositoryWrapper;
    private final ClientRepositoryWrapper clientRepositoryWrapper;

    private static final String RESOURCE = "client-collateral";
    private static final String COLLATERAL_ID = "collateralId";
    private static final String QUANTITY = "quantity";
    private static final String REFERENCE_NUMBER = "referenceNumber";
    private static final String LOCATION = "location";

    @Override
    public ClientCollateralCreateResponse createClientCollateralProduct(final ClientCollateralCreateRequest request) {
        validateForCreation(request);

        final Client client = this.clientRepositoryWrapper.findOneWithNotFoundDetection(request.getClientId(), false);
        final CollateralManagementDomain collateralManagementData = this.collateralManagementRepositoryWrapper
                .getCollateral(request.getCollateralId());
        final ClientCollateralManagement clientCollateralManagement = ClientCollateralManagement.createNew(request.getQuantity(), client,
                collateralManagementData, request.getReferenceNumber(), request.getLocation());
        refuseReferenceHeldByAnotherClient(clientCollateralManagement, client.getId());
        this.clientCollateralManagementRepositoryWrapper.saveAndFlush(clientCollateralManagement);

        return ClientCollateralCreateResponse.builder().resourceId(clientCollateralManagement.getId()).clientId(request.getClientId())
                .build();
    }

    @Override
    public ClientCollateralUpdateResponse updateClientCollateralProduct(final ClientCollateralUpdateRequest request) {
        final ClientCollateralManagement collateral = this.clientCollateralManagementRepositoryWrapper
                .getCollateral(request.getCollateralId());
        validateForUpdate(request, collateral);

        final ClientCollateralUpdateResponse.Changes.ChangesBuilder changes = ClientCollateralUpdateResponse.Changes.builder();
        boolean changed = false;

        if (request.getQuantity() != null && request.getQuantity().compareTo(collateral.getQuantity()) != 0) {
            collateral.updateQuantity(request.getQuantity());
            changes.quantity(request.getQuantity()).locale(request.getLocale());
            changed = true;
        }
        if (request.getReferenceNumber() != null
                && !Objects.equals(blankToNull(request.getReferenceNumber()), collateral.getReferenceNumber())) {
            collateral.changeReferenceNumber(request.getReferenceNumber());
            refuseReferenceHeldByAnotherClient(collateral, collateral.getClient().getId());
            changes.referenceNumber(collateral.getReferenceNumber() == null ? "" : collateral.getReferenceNumber());
            changed = true;
        }
        if (request.getLocation() != null && !Objects.equals(blankToNull(request.getLocation()), collateral.getLocation())) {
            collateral.changeLocation(request.getLocation());
            changes.location(collateral.getLocation() == null ? "" : collateral.getLocation());
            changed = true;
        }
        this.clientCollateralManagementRepositoryWrapper.updateClientCollateralProduct(collateral);

        ClientCollateralUpdateResponse.ClientCollateralUpdateResponseBuilder builder = ClientCollateralUpdateResponse.builder()
                .resourceId(request.getCollateralId()).clientId(collateral.getClient().getId());
        if (changed) {
            builder.changes(changes.build());
        }
        return builder.build();
    }

    @Override
    public ClientCollateralDeleteResponse deleteClientCollateralProduct(final ClientCollateralDeleteRequest request) {
        final ClientCollateralManagement clientCollateralManagement = this.clientCollateralManagementRepositoryWrapper
                .getCollateral(request.getCollateralId());
        validateForDeletion(clientCollateralManagement, request.getCollateralId());
        this.clientCollateralManagementRepositoryWrapper.deleteClientCollateralProduct(request.getCollateralId());

        return ClientCollateralDeleteResponse.builder().resourceId(request.getCollateralId()).build();
    }

    /**
     * One asset cannot be recorded for two clients: a reference number another client already holds under the same
     * collateral type is refused (the same title deed pledged by two borrowers). The same client may record it again,
     * for example for a second charge on a property. Only the reference key is compared, so letter case and spaces do
     * not matter. A reference under a different collateral type is a different asset.
     */
    private void refuseReferenceHeldByAnotherClient(final ClientCollateralManagement item, final Long clientId) {
        if (item.getReferenceKey() == null || item.getCollaterals() == null) {
            return;
        }
        final List<ClientCollateralManagement> holders = this.clientCollateralManagementRepositoryWrapper
                .findByCollateralAndReferenceKey(item.getCollaterals().getId(), item.getReferenceKey());
        for (final ClientCollateralManagement holder : holders) {
            if (!Objects.equals(holder.getId(), item.getId()) && !Objects.equals(holder.getClient().getId(), clientId)) {
                final String message = "Reference number " + item.getReferenceNumber() + " is already recorded on collateral "
                        + holder.getId() + " of client " + holder.getClient().getId()
                        + " for the same collateral type. If the asset changed hands, delete that record first.";
                // Five arguments on purpose: with four strings Java picks the overload whose third string is the
                // user message and fourth the parameter name.
                throw new PlatformApiDataValidationException(List.of(ApiParameterError.parameterError(
                        "validation.msg.client-collateral.referenceNumber.already.held.by.another.client", message, message,
                        REFERENCE_NUMBER, item.getReferenceNumber(), holder.getId(), holder.getClient().getId())));
            }
        }
    }

    private void validateForCreation(final ClientCollateralCreateRequest request) {
        final List<ApiParameterError> dataValidationErrors = new ArrayList<>();
        final DataValidatorBuilder baseDataValidator = new DataValidatorBuilder(dataValidationErrors).resource(RESOURCE);

        if (request.getCollateralId() == null) {
            baseDataValidator.reset().parameter(COLLATERAL_ID).failWithCode("parameter.collateralId.not.exists");
        }

        if (request.getQuantity() == null) {
            baseDataValidator.reset().parameter(QUANTITY).failWithCode("parameter.quantity.not.exists");
        } else {
            baseDataValidator.reset().parameter(QUANTITY).value(request.getQuantity()).notNull().positiveAmount();
        }
        validateLengths(baseDataValidator, request.getReferenceNumber(), request.getLocation());

        if (!dataValidationErrors.isEmpty()) {
            throw new PlatformApiDataValidationException(dataValidationErrors);
        }
    }

    private void validateForUpdate(final ClientCollateralUpdateRequest request,
            final ClientCollateralManagement clientCollateralManagement) {
        final List<ApiParameterError> dataValidationErrors = new ArrayList<>();
        final DataValidatorBuilder baseDataValidator = new DataValidatorBuilder(dataValidationErrors).resource(RESOURCE);

        if (request.getQuantity() == null && request.getReferenceNumber() == null && request.getLocation() == null) {
            // Nothing to change. Upstream required quantity on every update; it is now one of three.
            baseDataValidator.reset().parameter(QUANTITY).failWithCode("parameter.quantity.not.exists");
        }

        if (request.getQuantity() != null) {
            baseDataValidator.reset().parameter(QUANTITY).value(request.getQuantity()).notNull().positiveAmount();

            BigDecimal totalQuantity = BigDecimal.ZERO;
            if (!clientCollateralManagement.getLoanCollateralManagementSet().isEmpty()) {
                for (LoanCollateralManagement loanCollateralManagement : clientCollateralManagement.getLoanCollateralManagementSet()) {
                    totalQuantity = totalQuantity.add(loanCollateralManagement.getQuantity());
                }
            }

            if (totalQuantity.compareTo(request.getQuantity()) >= 0) {
                baseDataValidator.reset().parameter(QUANTITY).value(request.getQuantity()).notLessThanMin(totalQuantity);
            }
        }
        validateLengths(baseDataValidator, request.getReferenceNumber(), request.getLocation());

        if (!dataValidationErrors.isEmpty()) {
            throw new PlatformApiDataValidationException(dataValidationErrors);
        }
    }

    private static void validateLengths(final DataValidatorBuilder baseDataValidator, final String referenceNumber, final String location) {
        baseDataValidator.reset().parameter(REFERENCE_NUMBER).value(referenceNumber).ignoreIfNull()
                .notExceedingLengthOf(REFERENCE_NUMBER_MAX_LENGTH);
        baseDataValidator.reset().parameter(LOCATION).value(location).ignoreIfNull().notExceedingLengthOf(LOCATION_MAX_LENGTH);
    }

    private static String blankToNull(final String value) {
        final String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private void validateForDeletion(final ClientCollateralManagement clientCollateralManagement, final Long clientCollateralId) {
        if (clientCollateralManagement == null) {
            throw new CollateralNotFoundException(clientCollateralId);
        }

        if (!clientCollateralManagement.getLoanCollateralManagementSet().isEmpty()) {
            for (LoanCollateralManagement loanCollateralManagement : clientCollateralManagement.getLoanCollateralManagementSet()) {
                if (!loanCollateralManagement.isReleased()) {
                    throw new ClientCollateralCannotBeDeletedException(
                            ClientCollateralCannotBeDeletedException.ClientCollateralCannotBeDeletedReason.CLIENT_COLLATERAL_IS_ALREADY_ATTACHED,
                            clientCollateralId);
                }
            }
        }
    }
}
