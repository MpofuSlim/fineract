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
package org.apache.fineract.portfolio.loanproduct.code.api;

import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;

/** Swagger shapes of the loan code endpoints. */
final class LoanProductCodesApiResourceSwagger {

    private LoanProductCodesApiResourceSwagger() {}

    @Schema(description = "A loan code")
    public static final class LoanProductCode {

        private LoanProductCode() {}

        @Schema(example = "4")
        public Long id;
        @Schema(example = "2")
        public Long productId;
        @Schema(example = "SAL12")
        public String code;
        @Schema(example = "Salary loan, 12 months")
        public String name;
        @Schema(example = "1.5", description = "The rate per period every loan of the code has; absent when not fixed")
        public BigDecimal interestRatePerPeriod;
        @Schema(example = "12", description = "The number of repayments every loan of the code has; absent when not fixed")
        public Integer numberOfRepayments;
        @Schema(example = "500", description = "The smallest principal; absent when not fixed")
        public BigDecimal minPrincipal;
        @Schema(example = "5000", description = "The largest principal; absent when not fixed")
        public BigDecimal maxPrincipal;
        @Schema(example = "true", description = "A switched-off code takes no new loans")
        public Boolean active;
        @Schema(example = "3", description = "How many loans name the code")
        public Long loanCount;
    }

    @Schema(description = "Create or change a loan code")
    public static final class PostLoanProductCodeRequest {

        private PostLoanProductCodeRequest() {}

        @Schema(example = "SAL12")
        public String code;
        @Schema(example = "Salary loan, 12 months")
        public String name;
        @Schema(example = "1.5")
        public BigDecimal interestRatePerPeriod;
        @Schema(example = "12")
        public Integer numberOfRepayments;
        @Schema(example = "500")
        public BigDecimal minPrincipal;
        @Schema(example = "5000")
        public BigDecimal maxPrincipal;
        @Schema(example = "true")
        public Boolean active;
        @Schema(example = "en")
        public String locale;
    }

    @Schema(description = "The result of a command")
    public static final class CommandResponse {

        private CommandResponse() {}

        @Schema(example = "4", description = "The code's id")
        public Long resourceId;
        @Schema(example = "2", description = "The product's id")
        public Long subResourceId;
    }
}
