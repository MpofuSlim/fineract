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
package org.apache.fineract.portfolio.loanaccount.block.exception;

import org.apache.fineract.infrastructure.core.exception.AbstractPlatformResourceNotFoundException;

/**
 * The loan does not exist, or belongs to an office the caller cannot see. One answer for both, so the block endpoints
 * do not say which loan ids exist elsewhere in the bank.
 */
public class LoanBlockLoanNotFoundException extends AbstractPlatformResourceNotFoundException {

    public LoanBlockLoanNotFoundException(final Long loanId) {
        super("error.msg.loan.id.invalid", "Loan with identifier " + loanId + " does not exist", loanId);
    }
}
