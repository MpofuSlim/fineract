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
package org.apache.fineract.portfolio.loanproduct.code.data;

import java.math.BigDecimal;

/**
 * A loan code: a named variant of one loan product that fixes some of its terms. A term left null is not fixed by the
 * code; the loan takes it from the product's range as usual.
 *
 * @param interestRatePerPeriod
 *            the nominal interest rate per period every loan of this code must have, or null
 * @param numberOfRepayments
 *            the number of repayments every loan of this code must have, or null
 * @param minPrincipal
 *            the smallest principal a loan of this code may have, or null
 * @param maxPrincipal
 *            the largest principal a loan of this code may have, or null
 * @param loanCount
 *            how many loans name this code; a code with loans can be switched off but not deleted
 */
public record LoanProductCodeData(Long id, Long productId, String code, String name, BigDecimal interestRatePerPeriod,
        Integer numberOfRepayments, BigDecimal minPrincipal, BigDecimal maxPrincipal, boolean active, long loanCount) {
}
