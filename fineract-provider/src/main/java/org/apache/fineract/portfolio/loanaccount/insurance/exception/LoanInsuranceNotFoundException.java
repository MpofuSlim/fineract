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
package org.apache.fineract.portfolio.loanaccount.insurance.exception;

import org.apache.fineract.infrastructure.core.exception.AbstractPlatformResourceNotFoundException;

/** A loan insurance record that does not exist, or that lies outside the user's offices. */
public final class LoanInsuranceNotFoundException extends AbstractPlatformResourceNotFoundException {

    private LoanInsuranceNotFoundException(final String what, final String label, final Long id) {
        super("error.msg.loan.insurance." + what + ".id.invalid", label + " " + id + " does not exist", id);
    }

    private LoanInsuranceNotFoundException(final String code, final String message, final Object... args) {
        super(code, message, args);
    }

    public static LoanInsuranceNotFoundException notOffered(final Long insuranceProductId, final Long loanProductId) {
        return new LoanInsuranceNotFoundException("error.msg.loan.insurance.not.offered",
                "Loan product " + loanProductId + " does not offer insurance product " + insuranceProductId, insuranceProductId,
                loanProductId);
    }

    public static LoanInsuranceNotFoundException product(final Long id) {
        return new LoanInsuranceNotFoundException("product", "Insurance product", id);
    }

    public static LoanInsuranceNotFoundException policy(final Long id) {
        return new LoanInsuranceNotFoundException("policy", "Insurance policy", id);
    }

    public static LoanInsuranceNotFoundException claim(final Long id) {
        return new LoanInsuranceNotFoundException("claim", "Insurance claim", id);
    }

    public static LoanInsuranceNotFoundException remittance(final Long id) {
        return new LoanInsuranceNotFoundException("remittance", "Premium remittance", id);
    }

    public static LoanInsuranceNotFoundException loanProduct(final Long id) {
        return new LoanInsuranceNotFoundException("loanproduct", "Loan product", id);
    }

    public static LoanInsuranceNotFoundException loanTransaction(final Long id) {
        return new LoanInsuranceNotFoundException("loantransaction", "Loan transaction", id);
    }
}
