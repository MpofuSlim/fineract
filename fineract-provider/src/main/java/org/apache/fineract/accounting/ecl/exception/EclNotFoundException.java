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
package org.apache.fineract.accounting.ecl.exception;

import org.apache.fineract.infrastructure.core.exception.AbstractPlatformResourceNotFoundException;

/** An expected credit loss record that does not exist, or that lies outside the user's offices. */
public final class EclNotFoundException extends AbstractPlatformResourceNotFoundException {

    private EclNotFoundException(final String code, final String message, final Object... args) {
        super(code, message, args);
    }

    public static EclNotFoundException model(final Long id) {
        return new EclNotFoundException("error.msg.ecl.model.id.invalid", "Expected credit loss model " + id + " does not exist", id);
    }

    public static EclNotFoundException run(final Long id) {
        return new EclNotFoundException("error.msg.ecl.run.id.invalid", "Expected credit loss run " + id + " does not exist", id);
    }

    public static EclNotFoundException override(final Long id) {
        return new EclNotFoundException("error.msg.ecl.override.id.invalid", "Stage override " + id + " does not exist", id);
    }

    public static EclNotFoundException loan(final Long id) {
        return new EclNotFoundException("error.msg.loan.id.invalid", "Loan with identifier " + id + " does not exist", id);
    }

    public static EclNotFoundException loanProduct(final Long id) {
        return new EclNotFoundException("error.msg.loanproduct.id.invalid", "Loan product with identifier " + id + " does not exist", id);
    }

    public static EclNotFoundException notOnModel(final Long modelId, final Long loanProductId) {
        return new EclNotFoundException("error.msg.ecl.model.product.not.linked",
                "Loan product " + loanProductId + " is not on expected credit loss model " + modelId, modelId, loanProductId);
    }
}
