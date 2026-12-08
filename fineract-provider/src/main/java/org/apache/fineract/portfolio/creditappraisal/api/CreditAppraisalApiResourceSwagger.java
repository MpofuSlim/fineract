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
package org.apache.fineract.portfolio.creditappraisal.api;

import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/** Request shapes for the credit appraisal endpoints. */
final class CreditAppraisalApiResourceSwagger {

    private CreditAppraisalApiResourceSwagger() {}

    @Schema(description = "PostFinancialStatementRequest")
    public static final class PostStatement {

        @Schema(example = "31 December 2026")
        public String periodEnd;
        @Schema(example = "12")
        public Integer periodMonths;
        @Schema(example = "AUDITED", description = "AUDITED, MANAGEMENT, PROJECTED or TAX_RETURN")
        public String basis;
        @Schema(example = "USD")
        public String currencyCode;
        @Schema(description = "optional: one of the client's loans")
        public Long loanId;
        public String notes;
        @Schema(example = "{\"CASH\": 20000, \"RECEIVABLES\": 30000, \"PAYABLES\": 25000, \"EQUITY\": 25000, \"REVENUE\": 240000}")
        public Map<String, BigDecimal> lines;
        @Schema(example = "dd MMMM yyyy")
        public String dateFormat;
        @Schema(example = "en")
        public String locale;
    }

    @Schema(description = "PostCreditScorecardRequest")
    public static final class PostScorecard {

        @Schema(example = "SME 2027")
        public String name;
        public String description;
        public List<FactorBody> factors;
        public List<GradeBody> grades;
    }

    @Schema(description = "CreditScorecardFactor")
    public static final class FactorBody {

        @Schema(example = "CURRENT_RATIO")
        public String code;
        @Schema(example = "Liquidity")
        public String label;
        @Schema(example = "0")
        public BigDecimal missingPoints;
        public List<BandBody> bands;
    }

    @Schema(description = "CreditScorecardBand")
    public static final class BandBody {

        @Schema(example = "1", description = "inclusive; absent = no lower end")
        public BigDecimal min;
        @Schema(example = "1.5", description = "exclusive; absent = no upper end")
        public BigDecimal max;
        @Schema(example = "10")
        public BigDecimal points;
        @Schema(example = "adequate")
        public String label;
    }

    @Schema(description = "CreditRatingGrade")
    public static final class GradeBody {

        @Schema(example = "A")
        public String grade;
        @Schema(example = "80")
        public BigDecimal minScore;
        @Schema(example = "Low risk")
        public String description;
    }

    @Schema(description = "PostCreditScoreRequest")
    public static final class PostScore {

        @Schema(example = "1")
        public Long scorecardId;
        @Schema(description = "optional")
        public Long statementId;
        @Schema(description = "optional")
        public Long loanId;
        @Schema(example = "USD", description = "optional")
        public String currencyCode;
    }
}
